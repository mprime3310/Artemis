package com.artemis.vcam.xposed

import android.app.Application
import android.content.Context
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.media.ImageReader
import android.util.ArraySet
import android.util.Log
import android.view.Surface
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import com.artemis.vcam.model.CameraLensFilter
import java.lang.reflect.Field
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Hooks Android Camera2 internals (also used underneath by CameraX) to redirect
 * preview surfaces and ImageReader (YUV_420_888 / JPEG) surfaces to OpenVCam.
 */
object Camera2Hook {
    private const val TAG = "OpenVCam-Cam2"

    private data class SurfaceMeta(
        val width: Int,
        val height: Int,
        val format: Int
    )

    private class DeviceSession(
        val dummyTexture: SurfaceTexture,
        val dummySurface: Surface,
        val feeders: MutableList<LocalSurfaceFeeder> = mutableListOf(),
        val hostStreams: MutableList<String> = mutableListOf()
    ) {
        fun release() {
            feeders.forEach { it.stop() }
            feeders.clear()
            hostStreams.forEach(StreamClient::detach)
            hostStreams.clear()
            runCatching { dummySurface.release() }
            runCatching { dummyTexture.release() }
        }
    }

    private val surfaceMetaMap = ConcurrentHashMap<Int, SurfaceMeta>()
    private val deviceSessions = ConcurrentHashMap<Int, DeviceSession>()

    @Volatile
    private var surfaceSetField: Field? = null

    fun install(module: XposedModule) {
        hookImageReader(module)
        hookCameraDeviceImpl(module)
    }

    private fun hookImageReader(module: XposedModule) {
        runCatching {
            val getSurfaceMethod = ImageReader::class.java.getDeclaredMethod("getSurface")
            module.hook(getSurfaceMethod).intercept { chain ->
                val result = chain.proceed()
                val reader = chain.thisObject as? ImageReader
                val surface = result as? Surface
                if (reader != null && surface != null) {
                    surfaceMetaMap[System.identityHashCode(surface)] = SurfaceMeta(
                        width = reader.width,
                        height = reader.height,
                        format = reader.imageFormat
                    )
                }
                result
            }
        }.onFailure {
            module.log(Log.WARN, TAG, "ImageReader.getSurface hook failed: ${it.message}")
        }
    }

    private fun hookCameraDeviceImpl(module: XposedModule) {
        val deviceImplClass = runCatching {
            Class.forName("android.hardware.camera2.impl.CameraDeviceImpl")
        }.getOrNull() ?: return

        val createMethods = deviceImplClass.declaredMethods.filter { m ->
            m.name == "createCaptureSessionInternal" &&
                m.parameterTypes.any { it == List::class.java }
        }

        for (method in createMethods) {
            val listIndices = method.parameterTypes.indices.filter { method.parameterTypes[it] == List::class.java }
            if (listIndices.isEmpty()) continue

            module.hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    val origArgs = chain.args.toTypedArray()
                    val listArgIndex = listIndices.firstOrNull { idx ->
                        val candidate = origArgs.getOrNull(idx) as? List<*>
                        candidate != null && candidate.any { it is OutputConfiguration }
                    } ?: listIndices.first()

                    val active = RemoteConfigBridge.isActive()
                    val device = chain.thisObject ?: return@intercept chain.proceed()
                    val lensOk = shouldHookDevice(device)
                    Log.i(TAG, "createCaptureSessionInternal called, active=$active lensOk=$lensOk")
                    if (!active || !lensOk) {
                        return@intercept chain.proceed()
                    }
                    val outputConfigs = origArgs[listArgIndex] as? List<*>
                        ?: return@intercept chain.proceed()

                    val targetSurfaces = mutableListOf<Surface>()
                    for (item in outputConfigs) {
                        if (item is OutputConfiguration) {
                            item.surfaces.forEach { s ->
                                if (s != null && s.isValid) targetSurfaces.add(s)
                            }
                        }
                    }
                    if (targetSurfaces.isEmpty()) {
                        return@intercept chain.proceed()
                    }

                    val deviceKey = System.identityHashCode(device)
                    deviceSessions.remove(deviceKey)?.release()

                    val dummyTex = SurfaceTexture(false).apply {
                        setDefaultBufferSize(640, 480)
                    }
                    val dummySurface = Surface(dummyTex)
                    val session = DeviceSession(dummyTex, dummySurface)

                    for (surface in targetSurfaces) {
                        val meta = surfaceMetaMap[System.identityHashCode(surface)]
                        if (RemoteConfigBridge.isUsbLive()) {
                            val id = StreamClient.attach(surface, meta?.width ?: 0, meta?.height ?: 0,
                                meta?.format ?: ImageFormat.PRIVATE)
                            if (id == null) {
                                session.release()
                                return@intercept chain.proceed()
                            }
                            session.hostStreams.add(id)
                            continue
                        }
                        val feeder = LocalSurfaceFeeder(
                            surface = surface,
                            requestedWidth = meta?.width ?: 0,
                            requestedHeight = meta?.height ?: 0,
                            format = meta?.format ?: ImageFormat.PRIVATE
                        )
                        feeder.start()
                        session.feeders.add(feeder)
                    }

                    deviceSessions[deviceKey] = session
                    origArgs[listArgIndex] = listOf(OutputConfiguration(dummySurface))
                    Log.i(TAG, "Redirected ${session.feeders.size + session.hostStreams.size} Camera2 surface(s) to OpenVCam")
                    chain.proceed(origArgs)
                }
        }

        val submitMethods = deviceImplClass.declaredMethods.filter { m ->
            m.name == "submitCaptureRequest" &&
                m.parameterTypes.isNotEmpty() &&
                m.parameterTypes[0] == List::class.java
        }

        for (method in submitMethods) {
            module.hook(method)
                .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                .intercept { chain ->
                    val device = chain.thisObject ?: return@intercept chain.proceed()
                    val session = deviceSessions[System.identityHashCode(device)]
                        ?: return@intercept chain.proceed()

                    val requests = chain.args[0] as? List<*> ?: return@intercept chain.proceed()
                    val originals = IdentityHashMap<CaptureRequest, ArraySet<Surface>>()

                    try {
                        for (reqObj in requests) {
                            val req = reqObj as? CaptureRequest ?: continue
                            val origSet = swapRequestSurfaces(req, session.dummySurface)
                            if (origSet != null) {
                                originals[req] = origSet
                            }
                        }
                        return@intercept chain.proceed()
                    } finally {
                        for ((req, origSet) in originals) {
                            restoreRequestSurfaces(req, origSet)
                        }
                    }
                }
        }

        runCatching {
            val closeMethod = deviceImplClass.getDeclaredMethod("close")
            module.hook(closeMethod).intercept { chain ->
                val device = chain.thisObject
                if (device != null) {
                    deviceSessions.remove(System.identityHashCode(device))?.release()
                }
                chain.proceed()
            }
        }

        module.log(
            Log.INFO,
            TAG,
            "Hooked ${createMethods.size} createCaptureSessionInternal, ${submitMethods.size} submitCaptureRequest"
        )
    }

    private fun shouldHookDevice(device: Any): Boolean {
        val usbLive = RemoteConfigBridge.isUsbLive()
        val filter = if (usbLive) RemoteConfigBridge.usbTargetLens() else RemoteConfigBridge.currentState.lensFilter
        if (filter == CameraLensFilter.ALL) return true
        val cameraId = (device as? CameraDevice)?.id ?: return !usbLive
        val facing = runCatching {
            val at = Class.forName("android.app.ActivityThread")
            val app = at.getMethod("currentApplication").invoke(null) as? Application ?: return !usbLive
            val cm = app.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return !usbLive
            cm.getCameraCharacteristics(cameraId).get(CameraCharacteristics.LENS_FACING)
        }.getOrNull() ?: return !usbLive
        return when (filter) {
            CameraLensFilter.ALL -> true
            CameraLensFilter.BACK -> facing == CameraCharacteristics.LENS_FACING_BACK
            CameraLensFilter.FRONT -> facing == CameraCharacteristics.LENS_FACING_FRONT
        }
    }

    private fun getSurfaceSetField(): Field? {
        surfaceSetField?.let { return it }
        val field = runCatching {
            CaptureRequest::class.java.getDeclaredField("mSurfaceSet").apply { isAccessible = true }
        }.getOrNull()
        surfaceSetField = field
        return field
    }

    @Suppress("UNCHECKED_CAST")
    private fun swapRequestSurfaces(req: CaptureRequest, dummySurface: Surface): ArraySet<Surface>? {
        val field = getSurfaceSetField() ?: return null
        return runCatching {
            val current = field.get(req) as? ArraySet<Surface> ?: return null
            val copy = ArraySet(current)
            val replacement = ArraySet<Surface>(1).apply { add(dummySurface) }
            field.set(req, replacement)
            copy
        }.getOrNull()
    }

    private fun restoreRequestSurfaces(req: CaptureRequest, origSet: ArraySet<Surface>) {
        val field = getSurfaceSetField() ?: return
        runCatching { field.set(req, origSet) }
    }
}
