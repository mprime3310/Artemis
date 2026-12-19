package com.artemis.vcam.shim.legacy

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
import com.artemis.vcam.shim.model.CameraLensFilter
import com.artemis.vcam.shim.xposed.LocalSurfaceFeeder
import com.artemis.vcam.shim.xposed.RemoteConfigBridge
import java.lang.reflect.Field
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Classic-API port of [com.artemis.vcam.shim.xposed.Camera2Hook]. Redirects Camera2 / CameraX output
 * surfaces to OpenVCam. Live-USB streaming is not supported in legacy mode.
 */
object LegacyCamera2Hook {
    private const val TAG = "OpenVCam-Cam2"
    private const val EXTRA_ORIGINALS = "openvcam_orig_surfaces"

    private data class SurfaceMeta(val width: Int, val height: Int, val format: Int)

    private class DeviceSession(
        val dummyTexture: SurfaceTexture,
        val dummySurface: Surface,
        val feeders: MutableList<LocalSurfaceFeeder> = mutableListOf()
    ) {
        fun release() {
            feeders.forEach { it.stop() }
            feeders.clear()
            runCatching { dummySurface.release() }
            runCatching { dummyTexture.release() }
        }
    }

    private val surfaceMetaMap = ConcurrentHashMap<Int, SurfaceMeta>()
    private val deviceSessions = ConcurrentHashMap<Int, DeviceSession>()

    @Volatile
    private var surfaceSetField: Field? = null

    fun install() {
        hookImageReader()
        hookCameraDeviceImpl()
    }

    private fun hookImageReader() {
        runCatching {
            LegacyHook.after(ImageReader::class.java.getDeclaredMethod("getSurface")) { p ->
                val reader = p.thisObject as? ImageReader
                val surface = p.result as? Surface
                if (reader != null && surface != null) {
                    surfaceMetaMap[System.identityHashCode(surface)] = SurfaceMeta(
                        width = reader.width,
                        height = reader.height,
                        format = reader.imageFormat
                    )
                }
            }
        }.onFailure {
            LegacyHook.log("ImageReader.getSurface hook failed: ${it.message}")
        }
    }

    private fun hookCameraDeviceImpl() {
        val deviceImplClass = runCatching {
            Class.forName("android.hardware.camera2.impl.CameraDeviceImpl")
        }.getOrNull() ?: return

        val createMethods = deviceImplClass.declaredMethods.filter { m ->
            m.name == "createCaptureSessionInternal" && m.parameterTypes.any { it == List::class.java }
        }

        for (method in createMethods) {
            val listIndices = method.parameterTypes.indices.filter { method.parameterTypes[it] == List::class.java }
            if (listIndices.isEmpty()) continue

            LegacyHook.before(method) { p ->
                val args = p.args
                val listArgIndex = listIndices.firstOrNull { idx ->
                    val candidate = args.getOrNull(idx) as? List<*>
                    candidate != null && candidate.any { it is OutputConfiguration }
                } ?: listIndices.first()

                val active = RemoteConfigBridge.isActive()
                val device = p.thisObject ?: return@before
                val lensOk = shouldHookDevice(device)
                Log.i(TAG, "createCaptureSessionInternal called, active=$active lensOk=$lensOk")
                if (!active || !lensOk) return@before
                val outputConfigs = args[listArgIndex] as? List<*> ?: return@before

                val targetSurfaces = mutableListOf<Surface>()
                for (item in outputConfigs) {
                    if (item is OutputConfiguration) {
                        item.surfaces.forEach { s -> if (s != null && s.isValid) targetSurfaces.add(s) }
                    }
                }
                if (targetSurfaces.isEmpty()) return@before

                val deviceKey = System.identityHashCode(device)
                deviceSessions.remove(deviceKey)?.release()

                val dummyTex = SurfaceTexture(false).apply { setDefaultBufferSize(640, 480) }
                val dummySurface = Surface(dummyTex)
                val session = DeviceSession(dummyTex, dummySurface)

                for (surface in targetSurfaces) {
                    val meta = surfaceMetaMap[System.identityHashCode(surface)]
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
                args[listArgIndex] = listOf(OutputConfiguration(dummySurface))
                Log.i(TAG, "Redirected ${session.feeders.size} Camera2 surface(s) to OpenVCam")
            }
        }

        val submitMethods = deviceImplClass.declaredMethods.filter { m ->
            m.name == "submitCaptureRequest" && m.parameterTypes.isNotEmpty() && m.parameterTypes[0] == List::class.java
        }

        for (method in submitMethods) {
            LegacyHook.around(
                method,
                before = { p ->
                    val device = p.thisObject
                    val session = if (device != null) deviceSessions[System.identityHashCode(device)] else null
                    val requests = p.args[0] as? List<*>
                    if (session != null && requests != null) {
                        val originals = IdentityHashMap<CaptureRequest, ArraySet<Surface>>()
                        for (reqObj in requests) {
                            val req = reqObj as? CaptureRequest ?: continue
                            swapRequestSurfaces(req, session.dummySurface)?.let { originals[req] = it }
                        }
                        p.setObjectExtra(EXTRA_ORIGINALS, originals)
                    }
                },
                after = { p ->
                    @Suppress("UNCHECKED_CAST")
                    val originals = p.getObjectExtra(EXTRA_ORIGINALS) as? IdentityHashMap<CaptureRequest, ArraySet<Surface>>
                    if (originals != null) {
                        for ((req, origSet) in originals) restoreRequestSurfaces(req, origSet)
                    }
                }
            )
        }

        runCatching {
            LegacyHook.before(deviceImplClass.getDeclaredMethod("close")) { p ->
                p.thisObject?.let { deviceSessions.remove(System.identityHashCode(it))?.release() }
            }
        }

        LegacyHook.log("Hooked ${createMethods.size} createCaptureSessionInternal, ${submitMethods.size} submitCaptureRequest")
    }

    private fun shouldHookDevice(device: Any): Boolean {
        val filter = RemoteConfigBridge.currentState.lensFilter
        if (filter == CameraLensFilter.ALL) return true
        val cameraId = (device as? CameraDevice)?.id ?: return true
        val facing = runCatching {
            val at = Class.forName("android.app.ActivityThread")
            val app = at.getMethod("currentApplication").invoke(null) as? Application ?: return true
            val cm = app.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return true
            cm.getCameraCharacteristics(cameraId).get(CameraCharacteristics.LENS_FACING)
        }.getOrNull() ?: return true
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
            field.set(req, ArraySet<Surface>(1).apply { add(dummySurface) })
            copy
        }.getOrNull()
    }

    private fun restoreRequestSurfaces(req: CaptureRequest, origSet: ArraySet<Surface>) {
        val field = getSurfaceSetField() ?: return
        runCatching { field.set(req, origSet) }
    }
}
