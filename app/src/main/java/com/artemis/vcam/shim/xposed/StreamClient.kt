package com.artemis.vcam.shim.xposed

import android.app.Application
import android.os.Binder
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.Surface
import com.artemis.vcam.shim.ipc.VirtualCameraContract

/**
 * IPC client running inside the hooked camera app process.
 * Communicates with OpenVCam's exported [com.artemis.vcam.shim.ipc.VirtualCameraProvider].
 */
object StreamClient {
    private const val TAG = "OpenVCam-Client"
    private val deathBinder = Binder()

    internal fun currentApplication(): Application? = runCatching {
        val at = Class.forName("android.app.ActivityThread")
        at.getMethod("currentApplication").invoke(null) as? Application
    }.getOrNull()

    internal fun callProvider(method: String, arg: String? = null, extras: Bundle? = null): Bundle? {
        val app = currentApplication()
        if (app == null) {
            Log.w(TAG, "currentApplication() is null for method=$method")
            return null
        }
        val client = runCatching {
            app.contentResolver.acquireUnstableContentProviderClient(VirtualCameraContract.CONTENT_URI)
        }.onFailure {
            Log.w(TAG, "acquireUnstableContentProviderClient failed: ${it.message}")
        }.getOrNull()
        if (client == null) {
            Log.w(TAG, "Provider client is null for ${VirtualCameraContract.CONTENT_URI} from ${app.packageName}")
            return null
        }
        return try {
            client.call(method, arg, extras)
        } catch (t: Throwable) {
            Log.w(TAG, "Provider call $method failed: ${t.message}")
            null
        } finally {
            runCatching { client.close() }
        }
    }

    fun isActive(): Boolean {
        val res = callProvider(VirtualCameraContract.METHOD_STATUS) ?: return false
        val enabled = res.getBoolean(VirtualCameraContract.RESULT_ENABLED, false)
        val hasImage = res.getBoolean(VirtualCameraContract.RESULT_HAS_IMAGE, false)
        Log.i(TAG, "isActive: enabled=$enabled hasImage=$hasImage")
        return enabled && hasImage
    }

    fun attach(surface: Surface, width: Int, height: Int, format: Int): String? {
        val app = currentApplication() ?: return null
        val extras = Bundle().apply {
            putParcelable(VirtualCameraContract.EXTRA_SURFACE, surface)
            putInt(VirtualCameraContract.EXTRA_WIDTH, width)
            putInt(VirtualCameraContract.EXTRA_HEIGHT, height)
            putInt(VirtualCameraContract.EXTRA_FORMAT, format)
            putBinder(VirtualCameraContract.EXTRA_DEATH, deathBinder)
        }
        val res = callProvider(VirtualCameraContract.METHOD_ATTACH, app.packageName, extras) ?: return null
        val err = res.getString(VirtualCameraContract.RESULT_ERROR)
        if (err != null) {
            Log.w(TAG, "attach error: $err")
            return null
        }
        return res.getString(VirtualCameraContract.RESULT_STREAM_ID)
    }

    fun detach(streamId: String) {
        callProvider(VirtualCameraContract.METHOD_DETACH, streamId, null)
    }

    fun renderNv21(width: Int, height: Int): ByteArray? {
        val extras = Bundle().apply {
            putInt(VirtualCameraContract.EXTRA_WIDTH, width)
            putInt(VirtualCameraContract.EXTRA_HEIGHT, height)
        }
        val res = callProvider(VirtualCameraContract.METHOD_RENDER_NV21, null, extras) ?: return null
        return res.getByteArray(VirtualCameraContract.RESULT_BYTES)
    }

    fun renderJpeg(width: Int, height: Int, quality: Int = 92): ByteArray? {
        val extras = Bundle().apply {
            putInt(VirtualCameraContract.EXTRA_WIDTH, width)
            putInt(VirtualCameraContract.EXTRA_HEIGHT, height)
            putInt(VirtualCameraContract.EXTRA_QUALITY, quality)
        }
        val res = callProvider(VirtualCameraContract.METHOD_RENDER_JPEG, null, extras) ?: return null
        return res.getByteArray(VirtualCameraContract.RESULT_BYTES)
    }

    fun sendHeartbeat(active: Boolean, width: Int = 0, height: Int = 0) {
        runCatching {
            val app = currentApplication() ?: return
            val extras = Bundle().apply {
                putBoolean(VirtualCameraContract.EXTRA_ACTIVE, active)
                putInt(VirtualCameraContract.EXTRA_WIDTH, width)
                putInt(VirtualCameraContract.EXTRA_HEIGHT, height)
            }
            callProvider(VirtualCameraContract.METHOD_HEARTBEAT, app.packageName, extras)
        }
    }

    /** Opens the active image/MP4 exposed by OpenVCam's provider (legacy hook loaders). */
    fun openActiveMedia(): ParcelFileDescriptor? {
        val app = currentApplication() ?: return null
        return runCatching {
            app.contentResolver.openFileDescriptor(VirtualCameraContract.ACTIVE_MEDIA_URI, "r")
        }.onFailure {
            Log.w(TAG, "openActiveMedia failed: ${it.message}")
        }.getOrNull()
    }
}
