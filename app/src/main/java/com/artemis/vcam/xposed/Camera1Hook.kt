package com.artemis.vcam.xposed

import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.Camera
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hooks legacy [android.hardware.Camera] (Camera1 API) for apps that still use it.
 */
@Suppress("DEPRECATION")
object Camera1Hook {
    private const val TAG = "OpenVCam-Cam1"

    private class Cam1State {
        var targetSurface: Surface? = null
        var ownsTargetSurface: Boolean = false
        var dummyTexture: SurfaceTexture? = null
        var feeder: LocalSurfaceFeeder? = null
        var previewCallback: Camera.PreviewCallback? = null
        var oneShotCallback: Camera.PreviewCallback? = null
        var callbackBuffer: ByteArray? = null
        val running = AtomicBoolean(false)
        var callbackThread: Thread? = null

        fun stopStream() {
            running.set(false)
            callbackThread?.interrupt()
            callbackThread = null
            feeder?.stop()
            feeder = null
            dummyTexture?.let { runCatching { it.release() } }
            dummyTexture = null
        }

        fun releaseAll() {
            stopStream()
            if (ownsTargetSurface) {
                targetSurface?.let { runCatching { it.release() } }
            }
            targetSurface = null
            ownsTargetSurface = false
            previewCallback = null
            oneShotCallback = null
            callbackBuffer = null
        }
    }

    private val states = ConcurrentHashMap<Int, Cam1State>()
    private val mainHandler = Handler(Looper.getMainLooper())

    private fun stateFor(camera: Any): Cam1State =
        states.computeIfAbsent(System.identityHashCode(camera)) { Cam1State() }

    fun install(module: XposedModule) {
        val camClass = Camera::class.java

        runCatching {
            module.hook(camClass.getDeclaredMethod("setPreviewDisplay", SurfaceHolder::class.java))
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    val cam = chain.thisObject as? Camera ?: return@intercept chain.proceed()
                    val holder = chain.args[0] as? SurfaceHolder
                    val st = stateFor(cam)
                    if (st.ownsTargetSurface) st.targetSurface?.release()
                    st.targetSurface = holder?.surface
                    st.ownsTargetSurface = false
                    chain.proceed()
                }
        }

        runCatching {
            module.hook(camClass.getDeclaredMethod("setPreviewTexture", SurfaceTexture::class.java))
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    val cam = chain.thisObject as? Camera ?: return@intercept chain.proceed()
                    val tex = chain.args[0] as? SurfaceTexture
                    val st = stateFor(cam)
                    if (st.ownsTargetSurface) st.targetSurface?.release()
                    st.targetSurface = tex?.let { Surface(it) }
                    st.ownsTargetSurface = tex != null
                    chain.proceed()
                }
        }

        runCatching {
            module.hook(camClass.getDeclaredMethod("setPreviewCallback", Camera.PreviewCallback::class.java))
                .intercept { chain ->
                    val cam = chain.thisObject as? Camera ?: return@intercept chain.proceed()
                    stateFor(cam).previewCallback = chain.args[0] as? Camera.PreviewCallback
                    chain.proceed()
                }
        }

        runCatching {
            module.hook(camClass.getDeclaredMethod("setPreviewCallbackWithBuffer", Camera.PreviewCallback::class.java))
                .intercept { chain ->
                    val cam = chain.thisObject as? Camera ?: return@intercept chain.proceed()
                    stateFor(cam).previewCallback = chain.args[0] as? Camera.PreviewCallback
                    chain.proceed()
                }
        }

        runCatching {
            module.hook(camClass.getDeclaredMethod("setOneShotPreviewCallback", Camera.PreviewCallback::class.java))
                .intercept { chain ->
                    val cam = chain.thisObject as? Camera ?: return@intercept chain.proceed()
                    stateFor(cam).oneShotCallback = chain.args[0] as? Camera.PreviewCallback
                    chain.proceed()
                }
        }

        runCatching {
            module.hook(camClass.getDeclaredMethod("addCallbackBuffer", ByteArray::class.java))
                .intercept { chain ->
                    val cam = chain.thisObject as? Camera ?: return@intercept chain.proceed()
                    stateFor(cam).callbackBuffer = chain.args[0] as? ByteArray
                    chain.proceed()
                }
        }

        runCatching {
            module.hook(camClass.getDeclaredMethod("startPreview"))
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    val cam = chain.thisObject as? Camera ?: return@intercept chain.proceed()
                    if (RemoteConfigBridge.isUsbLive() || !RemoteConfigBridge.isActive()) {
                        return@intercept chain.proceed()
                    }
                    val st = stateFor(cam)
                    val target = st.targetSurface
                    if (target != null && target.isValid) {
                        st.stopStream()
                        val dummy = SurfaceTexture(false).apply { setDefaultBufferSize(640, 480) }
                        st.dummyTexture = dummy
                        runCatching { cam.setPreviewTexture(dummy) }
                        val size = runCatching { cam.parameters.previewSize }.getOrNull()
                        val w = size?.width ?: 1280
                        val h = size?.height ?: 720
                        st.feeder = LocalSurfaceFeeder(target, w, h, ImageFormat.PRIVATE).apply { start() }
                        st.running.set(true)
                        startCallbackFeeder(cam, st, w, h)
                        Log.i(TAG, "Redirected Camera1 preview (${w}x${h}) to OpenVCam")
                    }
                    chain.proceed()
                }
        }

        runCatching {
            module.hook(camClass.getDeclaredMethod("stopPreview"))
                .intercept { chain ->
                    val cam = chain.thisObject as? Camera
                    if (cam != null) stateFor(cam).stopStream()
                    chain.proceed()
                }
        }

        runCatching {
            module.hook(camClass.getDeclaredMethod("release"))
                .intercept { chain ->
                    val cam = chain.thisObject as? Camera
                    if (cam != null) states.remove(System.identityHashCode(cam))?.releaseAll()
                    chain.proceed()
                }
        }

        for (m in camClass.declaredMethods.filter { it.name == "takePicture" }) {
            module.hook(m).intercept { chain ->
                val cam = chain.thisObject as? Camera ?: return@intercept chain.proceed()
                if (RemoteConfigBridge.isUsbLive() || !RemoteConfigBridge.isActive()) return@intercept chain.proceed()

                val args = chain.args
                val shutter = args.getOrNull(0) as? Camera.ShutterCallback
                val jpegCb = args.lastOrNull() as? Camera.PictureCallback
                if (jpegCb != null) {
                    val picSize = runCatching { cam.parameters.pictureSize }.getOrNull()
                    val w = picSize?.width ?: 1280
                    val h = picSize?.height ?: 720
                    Thread {
                        val bytes = RemoteConfigBridge.renderJpeg(w, h)
                        mainHandler.post {
                            runCatching { shutter?.onShutter() }
                            if (bytes != null) {
                                runCatching { jpegCb.onPictureTaken(bytes, cam) }
                            }
                        }
                    }.start()
                    return@intercept null
                }
                chain.proceed()
            }
        }
    }

    private fun startCallbackFeeder(cam: Camera, st: Cam1State, w: Int, h: Int) {
        st.callbackThread = Thread({
            try {
                while (st.running.get()) {
                    val cb = st.previewCallback
                    val oneShot = st.oneShotCallback
                    if (cb != null || oneShot != null) {
                        val nv21 = RemoteConfigBridge.renderNv21(w, h)
                        if (nv21 != null) {
                            mainHandler.post {
                                if (oneShot != null) {
                                    st.oneShotCallback = null
                                    runCatching { oneShot.onPreviewFrame(nv21, cam) }
                                }
                                if (cb != null) {
                                    val buf = st.callbackBuffer
                                    if (buf != null && buf.size >= nv21.size) {
                                        System.arraycopy(nv21, 0, buf, 0, nv21.size)
                                        runCatching { cb.onPreviewFrame(buf, cam) }
                                    } else {
                                        runCatching { cb.onPreviewFrame(nv21, cam) }
                                    }
                                }
                            }
                        }
                    }
                    Thread.sleep(66L)
                }
            } catch (_: InterruptedException) {
                // shutdown
            }
        }, "OpenVCam-Cam1CB").apply {
            isDaemon = true
            start()
        }
    }
}
