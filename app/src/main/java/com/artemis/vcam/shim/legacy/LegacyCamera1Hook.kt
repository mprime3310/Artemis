package com.artemis.vcam.shim.legacy

import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.Camera
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import com.artemis.vcam.shim.xposed.LocalSurfaceFeeder
import com.artemis.vcam.shim.xposed.RemoteConfigBridge
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Classic-API port of [com.artemis.vcam.shim.xposed.Camera1Hook] (android.hardware.Camera). */
@Suppress("DEPRECATION")
object LegacyCamera1Hook {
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

    fun install() {
        val camClass = Camera::class.java

        runCatching {
            LegacyHook.before(camClass.getDeclaredMethod("setPreviewDisplay", SurfaceHolder::class.java)) { p ->
                val cam = p.thisObject as? Camera ?: return@before
                val holder = p.args[0] as? SurfaceHolder
                val st = stateFor(cam)
                if (st.ownsTargetSurface) st.targetSurface?.release()
                st.targetSurface = holder?.surface
                st.ownsTargetSurface = false
            }
        }

        runCatching {
            LegacyHook.before(camClass.getDeclaredMethod("setPreviewTexture", SurfaceTexture::class.java)) { p ->
                val cam = p.thisObject as? Camera ?: return@before
                val tex = p.args[0] as? SurfaceTexture
                val st = stateFor(cam)
                if (st.ownsTargetSurface) st.targetSurface?.release()
                st.targetSurface = tex?.let { Surface(it) }
                st.ownsTargetSurface = tex != null
            }
        }

        runCatching {
            LegacyHook.before(camClass.getDeclaredMethod("setPreviewCallback", Camera.PreviewCallback::class.java)) { p ->
                val cam = p.thisObject as? Camera ?: return@before
                stateFor(cam).previewCallback = p.args[0] as? Camera.PreviewCallback
            }
        }

        runCatching {
            LegacyHook.before(camClass.getDeclaredMethod("setPreviewCallbackWithBuffer", Camera.PreviewCallback::class.java)) { p ->
                val cam = p.thisObject as? Camera ?: return@before
                stateFor(cam).previewCallback = p.args[0] as? Camera.PreviewCallback
            }
        }

        runCatching {
            LegacyHook.before(camClass.getDeclaredMethod("setOneShotPreviewCallback", Camera.PreviewCallback::class.java)) { p ->
                val cam = p.thisObject as? Camera ?: return@before
                stateFor(cam).oneShotCallback = p.args[0] as? Camera.PreviewCallback
            }
        }

        runCatching {
            LegacyHook.before(camClass.getDeclaredMethod("addCallbackBuffer", ByteArray::class.java)) { p ->
                val cam = p.thisObject as? Camera ?: return@before
                stateFor(cam).callbackBuffer = p.args[0] as? ByteArray
            }
        }

        runCatching {
            LegacyHook.before(camClass.getDeclaredMethod("startPreview")) { p ->
                val cam = p.thisObject as? Camera ?: return@before
                if (RemoteConfigBridge.isUsbLive() || !RemoteConfigBridge.isActive()) return@before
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
            }
        }

        runCatching {
            LegacyHook.before(camClass.getDeclaredMethod("stopPreview")) { p ->
                (p.thisObject as? Camera)?.let { stateFor(it).stopStream() }
            }
        }

        runCatching {
            LegacyHook.before(camClass.getDeclaredMethod("release")) { p ->
                val cam = p.thisObject as? Camera ?: return@before
                states.remove(System.identityHashCode(cam))?.releaseAll()
            }
        }

        for (m in camClass.declaredMethods.filter { it.name == "takePicture" }) {
            LegacyHook.before(m) { p ->
                val cam = p.thisObject as? Camera ?: return@before
                if (RemoteConfigBridge.isUsbLive() || !RemoteConfigBridge.isActive()) return@before

                val args = p.args
                val shutter = args.getOrNull(0) as? Camera.ShutterCallback
                val jpegCb = args.lastOrNull() as? Camera.PictureCallback ?: return@before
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
                p.setResult(null) // skip the real takePicture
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
