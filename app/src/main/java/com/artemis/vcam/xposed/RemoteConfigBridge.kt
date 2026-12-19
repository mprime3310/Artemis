package com.artemis.vcam.xposed

import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.Log
import io.github.libxposed.api.XposedModule
import com.artemis.vcam.engine.YuvJpegConverter
import com.artemis.vcam.model.AspectRatioPreset
import com.artemis.vcam.model.CameraLensFilter
import com.artemis.vcam.model.FramingState
import com.artemis.vcam.model.MediaType
import com.artemis.vcam.store.FramingRepository

/**
 * Reads live framing configuration and the active image/video inside the hooked target app
 * directly via libXposed's RemotePreferences and RemoteFile APIs.
 */
object RemoteConfigBridge {
    private const val TAG = "OpenVCam-Bridge"

    @Volatile
    private var moduleRef: XposedModule? = null

    @Volatile
    private var remotePrefs: SharedPreferences? = null

    @Volatile
    private var videoDecoder: VideoFrameDecoder? = null

    @Volatile
    var currentState: FramingState = FramingState(enabled = false)
        private set

    @Volatile
    private var cachedBitmap: Bitmap? = null

    @Volatile
    private var cachedVersion: Long = -1L

    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, _ ->
        refreshStateFrom(prefs)
    }

    fun init(module: XposedModule) {
        moduleRef = module
        videoDecoder = VideoFrameDecoder(module)
        runCatching {
            val prefs = module.getRemotePreferences(FramingRepository.REMOTE_PREFS_GROUP)
            remotePrefs = prefs
            prefs.registerOnSharedPreferenceChangeListener(prefsListener)
            refreshStateFrom(prefs)
            module.log(
                Log.INFO,
                TAG,
                "RemotePrefs initialized: enabled=${currentState.enabled} type=${currentState.mediaType} ver=${currentState.imageVersion}"
            )
        }.onFailure {
            module.log(Log.WARN, TAG, "Failed to init RemotePreferences: ${it.message}")
        }
    }

    fun isUsbLive(): Boolean = remotePrefs?.getBoolean(FramingRepository.KEY_USB_LIVE, false) == true

    fun usbTargetLens(): CameraLensFilter = CameraLensFilter.fromName(
        remotePrefs?.getString(FramingRepository.KEY_USB_TARGET_LENS, null)
    )

    fun isActive(): Boolean {
        remotePrefs?.let { refreshStateFrom(it) }
        val st = currentState
        if (!st.enabled) return false
        if (!isUsbLive() && st.imageVersion <= 0L) return false
        if (isUsbLive()) return StreamClient.isActive()
        return st.mediaType == MediaType.VIDEO || getActiveBitmap() != null
    }

    fun getActiveBitmap(): Bitmap? {
        val st = currentState
        if (!st.enabled || st.imageVersion <= 0L) return null

        if (st.mediaType == MediaType.VIDEO) {
            val dec = videoDecoder
            if (dec != null) {
                dec.ensureRunning(st.imageVersion)
                val videoFrame = dec.frameFor(st.imageVersion)
                if (videoFrame != null && !videoFrame.isRecycled) {
                    return videoFrame
                }
            }
            // Fallback to synced first-frame thumbnail until decoder produces frame 1
        } else {
            videoDecoder?.stop()
        }

        val bmp = cachedBitmap
        if (bmp != null && !bmp.isRecycled && cachedVersion == st.imageVersion) {
            return bmp
        }
        val mod = moduleRef ?: return null
        return synchronized(this) {
            val again = cachedBitmap
            if (again != null && !again.isRecycled && cachedVersion == st.imageVersion) {
                return@synchronized again
            }
            runCatching {
                mod.openRemoteFile(FramingRepository.remoteImageName(st.imageVersion)).use { pfd ->
                    BitmapFactory.decodeFileDescriptor(pfd.fileDescriptor)
                }
            }.onFailure {
                Log.w(TAG, "openRemoteFile failed: ${it.message}")
            }.getOrNull()?.also { decoded ->
                cachedBitmap = decoded
                cachedVersion = st.imageVersion
                Log.i(TAG, "Loaded remote image ${decoded.width}x${decoded.height} ver=${st.imageVersion}")
            }
        }
    }

    fun renderNv21(width: Int, height: Int): ByteArray? {
        val src = getActiveBitmap() ?: return null
        val st = currentState
        val w = width.coerceIn(64, 4096)
        val h = height.coerceIn(64, 4096)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        st.drawToCanvas(Canvas(out), src, w, h)
        val bytes = YuvJpegConverter.bitmapToNv21(out, w, h)
        out.recycle()
        return bytes
    }

    fun renderJpeg(width: Int, height: Int, quality: Int = 92): ByteArray? {
        val src = getActiveBitmap() ?: return null
        val st = currentState
        val w = width.coerceIn(64, 4096)
        val h = height.coerceIn(64, 4096)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        st.drawToCanvas(Canvas(out), src, w, h)
        val bytes = YuvJpegConverter.bitmapToJpeg(out, quality)
        out.recycle()
        return bytes
    }

    private fun refreshStateFrom(prefs: SharedPreferences) {
        currentState = FramingState(
            enabled = prefs.getBoolean(FramingRepository.KEY_ENABLED, false),
            imagePath = null,
            imageVersion = prefs.getLong(FramingRepository.KEY_IMAGE_VERSION, 0L),
            aspectRatio = AspectRatioPreset.fromName(prefs.getString(FramingRepository.KEY_ASPECT, null)),
            zoom = prefs.getFloat(FramingRepository.KEY_ZOOM, 1.0f),
            horizontal = prefs.getFloat(FramingRepository.KEY_HORIZONTAL, 0.0f),
            vertical = prefs.getFloat(FramingRepository.KEY_VERTICAL, 0.0f),
            rotationDegrees = if (prefs.contains(FramingRepository.KEY_ROTATION_FLOAT)) {
                prefs.getFloat(FramingRepository.KEY_ROTATION_FLOAT, 0f)
            } else {
                prefs.getInt(FramingRepository.KEY_ROTATION, 0).toFloat()
            },
            mirror = prefs.getBoolean(FramingRepository.KEY_MIRROR, false),
            lensFilter = CameraLensFilter.fromName(prefs.getString(FramingRepository.KEY_LENS_FILTER, null)),
            targetFps = prefs.getInt(FramingRepository.KEY_TARGET_FPS, 30),
            mediaType = MediaType.fromName(prefs.getString(FramingRepository.KEY_MEDIA_TYPE, null)),
            playing = prefs.getBoolean(FramingRepository.KEY_PLAYING, true),
            loop = prefs.getBoolean(FramingRepository.KEY_LOOP, true),
            playbackSpeed = prefs.getFloat(FramingRepository.KEY_SPEED, 1.0f),
            freezeFrame = prefs.getBoolean(FramingRepository.KEY_FREEZE, false),
            restartToken = prefs.getLong(FramingRepository.KEY_RESTART_TOKEN, 0L),
            videoDurationMs = prefs.getLong(FramingRepository.KEY_VIDEO_DURATION_MS, 0L),
            seekTargetMs = prefs.getLong(FramingRepository.KEY_SEEK_TARGET_MS, 0L),
            seekToken = prefs.getLong(FramingRepository.KEY_SEEK_TOKEN, 0L),
            videoAnchorPosition = prefs.getLong(FramingRepository.KEY_VIDEO_ANCHOR_POS, 0L),
            videoAnchorTime = prefs.getLong(FramingRepository.KEY_VIDEO_ANCHOR_TIME, 0L)
        ).clamped()
    }
}
