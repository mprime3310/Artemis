package com.artemis.vcam.ipc

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.graphics.ImageFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Surface
import com.artemis.vcam.engine.FrameStreamHost
import com.artemis.vcam.engine.YuvJpegConverter
import com.artemis.vcam.engine.UsbLiveSource
import com.artemis.vcam.store.FramingRepository

/**
 * Exported ContentProvider acting as the IPC bridge between target camera apps
 * (running our LSPosed hooks) and OpenVCam's framing host.
 */
class VirtualCameraProvider : ContentProvider() {

    override fun onCreate(): Boolean {
        context?.let { FramingRepository.ensureInitialized(it) }
        return true
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context ?: return Bundle().apply {
            putString(VirtualCameraContract.RESULT_ERROR, "NO_CONTEXT")
        }
        FramingRepository.ensureInitialized(ctx)

        val usbLive = FramingRepository.usbLive.value
        val scopedCaller = callingPackage?.takeIf { it in FramingRepository.scopedPackages.value }
        // Never expose PC video via the existing exported provider to unscoped apps.
        if (usbLive && scopedCaller == null) return Bundle.EMPTY
        return when (method) {
            VirtualCameraContract.METHOD_STATUS -> {
                val st = FramingRepository.state.value
                Bundle().apply {
                    putBoolean(VirtualCameraContract.RESULT_ENABLED, st.enabled)
                    putBoolean(VirtualCameraContract.RESULT_HAS_IMAGE, if (usbLive) UsbLiveSource.currentFrame() != null else st.imagePath != null)
                }
            }

            VirtualCameraContract.METHOD_ATTACH -> {
                val bundle = extras ?: return Bundle().apply {
                    putString(VirtualCameraContract.RESULT_ERROR, "NO_EXTRAS")
                }
                bundle.classLoader = Surface::class.java.classLoader
                val surface = getSurfaceParcelable(bundle)
                    ?: return Bundle().apply {
                        putString(VirtualCameraContract.RESULT_ERROR, "NO_SURFACE")
                    }
                val width = bundle.getInt(VirtualCameraContract.EXTRA_WIDTH, 0)
                val height = bundle.getInt(VirtualCameraContract.EXTRA_HEIGHT, 0)
                val format = bundle.getInt(VirtualCameraContract.EXTRA_FORMAT, ImageFormat.PRIVATE)
                val death = bundle.getBinder(VirtualCameraContract.EXTRA_DEATH)
                val caller = callingPackage ?: arg ?: "unknown"

                val streamId = FrameStreamHost.attach(
                    context = ctx,
                    callerPackage = caller,
                    surface = surface,
                    width = width,
                    height = height,
                    format = format,
                    deathToken = death,
                    usbOnly = usbLive
                )
                Bundle().apply {
                    putString(VirtualCameraContract.RESULT_STREAM_ID, streamId)
                }
            }

            VirtualCameraContract.METHOD_DETACH -> {
                if (!arg.isNullOrEmpty()) {
                    FrameStreamHost.detach(arg)
                }
                Bundle.EMPTY
            }

            VirtualCameraContract.METHOD_RENDER_NV21 -> {
                val w = extras?.getInt(VirtualCameraContract.EXTRA_WIDTH, 640) ?: 640
                val h = extras?.getInt(VirtualCameraContract.EXTRA_HEIGHT, 480) ?: 480
                val bmp = FrameStreamHost.renderFramedBitmap(ctx, w, h, usbLive)
                    ?: return Bundle().apply {
                        putString(VirtualCameraContract.RESULT_ERROR, "NO_IMAGE")
                    }
                val bytes = YuvJpegConverter.bitmapToNv21(bmp, w, h)
                bmp.recycle()
                Bundle().apply {
                    putByteArray(VirtualCameraContract.RESULT_BYTES, bytes)
                }
            }

            VirtualCameraContract.METHOD_RENDER_JPEG -> {
                val w = extras?.getInt(VirtualCameraContract.EXTRA_WIDTH, 1280) ?: 1280
                val h = extras?.getInt(VirtualCameraContract.EXTRA_HEIGHT, 720) ?: 720
                val q = extras?.getInt(VirtualCameraContract.EXTRA_QUALITY, 92) ?: 92
                val bmp = FrameStreamHost.renderFramedBitmap(ctx, w, h, usbLive)
                    ?: return Bundle().apply {
                        putString(VirtualCameraContract.RESULT_ERROR, "NO_IMAGE")
                    }
                val bytes = YuvJpegConverter.bitmapToJpeg(bmp, q)
                bmp.recycle()
                Bundle().apply {
                    putByteArray(VirtualCameraContract.RESULT_BYTES, bytes)
                }
            }

            VirtualCameraContract.METHOD_HEARTBEAT -> {
                val caller = callingPackage ?: return Bundle.EMPTY
                if (caller !in FramingRepository.scopedPackages.value) return Bundle.EMPTY
                val active = extras?.getBoolean(VirtualCameraContract.EXTRA_ACTIVE) ?: false
                val w = extras?.getInt(VirtualCameraContract.EXTRA_WIDTH, 0) ?: 0
                val h = extras?.getInt(VirtualCameraContract.EXTRA_HEIGHT, 0) ?: 0
                FramingRepository.reportHookHeartbeat(caller, active, w, h)
                Bundle.EMPTY
            }

            else -> Bundle().apply {
                putString(VirtualCameraContract.RESULT_ERROR, "UNKNOWN_METHOD")
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun getSurfaceParcelable(bundle: Bundle): Surface? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            bundle.getParcelable(VirtualCameraContract.EXTRA_SURFACE, Surface::class.java)
        } else {
            bundle.getParcelable(VirtualCameraContract.EXTRA_SURFACE)
        }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0
}
