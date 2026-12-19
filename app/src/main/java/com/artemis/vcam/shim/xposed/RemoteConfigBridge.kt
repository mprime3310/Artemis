package com.artemis.vcam.shim.xposed

import android.content.SharedPreferences
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.Log
import com.artemis.vcam.shim.engine.YuvJpegConverter
import com.artemis.vcam.shim.ipc.VirtualCameraContract
import com.artemis.vcam.shim.model.AspectRatioPreset
import com.artemis.vcam.shim.model.CameraLensFilter
import com.artemis.vcam.shim.model.FramingState
import com.artemis.vcam.shim.model.MediaType
import com.artemis.vcam.shim.store.FramingRepository

/**
 * Reads live framing configuration and the active image/video inside the hooked target app
 * directly via libXposed's RemotePreferences and RemoteFile APIs.
 */
object RemoteConfigBridge {
    private const val TAG = "OpenVCam-Bridge"

    /** Opens the active image for a given version (RemoteFile in libxposed mode, provider in legacy mode). */
    @Volatile
    private var imageOpener: ((Long) -> ParcelFileDescriptor)? = null

    @Volatile
    private var legacyMode = false

    @Volatile
    private var lastLegacyFetchMs = 0L

    private const val LEGACY_REFRESH_MS = 300L

    @Volatile
    private var lastUseMs = 0L

    @Volatile
    private var legacyPoller: Thread? = null

    private fun touch() {
        lastUseMs = SystemClock.elapsedRealtime()
    }

    /** Keeps the hooked app in sync with live changes (framing, stretch, playback) while it is streaming. */
    private fun startLegacyPoller() {
        if (legacyPoller != null) return
        synchronized(this) {
            if (legacyPoller != null) return
            legacyPoller = Thread({
                while (true) {
                    try {
                        Thread.sleep(LEGACY_REFRESH_MS)
                        val recentlyUsed = SystemClock.elapsedRealtime() - lastUseMs < 5000L
                        if (recentlyUsed) refreshLegacyIfNeeded(force = true)
                    } catch (_: InterruptedException) {
                        break
                    } catch (_: Throwable) {
                        // keep polling
                    }
                }
            }, "OpenVCam-StatePoll").apply {
                isDaemon = true
                start()
            }
        }
    }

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
        refreshStateFrom(PrefsSource(prefs))
    }

    /**
     * Legacy (classic Xposed API) mode, e.g. MochiCloner: there is no RemotePreferences/RemoteFile,
     * so state and media are pulled from OpenVCam's exported provider instead.
     */
    fun initLegacy() {
        legacyMode = true
        imageOpener = { _ -> StreamClient.openActiveMedia() ?: throw java.io.FileNotFoundException("active media") }
        videoDecoder = VideoFrameDecoder { _ ->
            StreamClient.openActiveMedia() ?: throw java.io.FileNotFoundException("active video")
        }
        touch()
        startLegacyPoller()
        refreshLegacyIfNeeded(force = true)
        Log.i(TAG, "Legacy bridge initialized: enabled=${currentState.enabled} type=${currentState.mediaType} ver=${currentState.imageVersion}")
    }

    private fun refreshLegacyIfNeeded(force: Boolean = false) {
        if (!legacyMode) return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastLegacyFetchMs < LEGACY_REFRESH_MS) return
        lastLegacyFetchMs = now
        val bundle = StreamClient.callProvider(VirtualCameraContract.METHOD_GET_STATE) ?: return
        if (bundle.containsKey(FramingRepository.KEY_ENABLED)) {
            legacyUsbLive = bundle.getBoolean(FramingRepository.KEY_USB_LIVE, false)
            refreshStateFrom(BundleSource(bundle))
        }
    }

    @Volatile
    private var legacyUsbLive = false

    private interface Source {
        fun getBoolean(key: String, def: Boolean): Boolean
        fun getString(key: String, def: String?): String?
        fun getLong(key: String, def: Long): Long
        fun getFloat(key: String, def: Float): Float
        fun getInt(key: String, def: Int): Int
        fun contains(key: String): Boolean
    }

    private class PrefsSource(private val p: SharedPreferences) : Source {
        override fun getBoolean(key: String, def: Boolean) = p.getBoolean(key, def)
        override fun getString(key: String, def: String?) = p.getString(key, def)
        override fun getLong(key: String, def: Long) = p.getLong(key, def)
        override fun getFloat(key: String, def: Float) = p.getFloat(key, def)
        override fun getInt(key: String, def: Int) = p.getInt(key, def)
        override fun contains(key: String) = p.contains(key)
    }

    private class BundleSource(private val b: Bundle) : Source {
        override fun getBoolean(key: String, def: Boolean) = b.getBoolean(key, def)
        override fun getString(key: String, def: String?) = b.getString(key, def)
        override fun getLong(key: String, def: Long) = b.getLong(key, def)
        override fun getFloat(key: String, def: Float) = b.getFloat(key, def)
        override fun getInt(key: String, def: Int) = b.getInt(key, def)
        override fun contains(key: String) = b.containsKey(key)
    }

    fun isUsbLive(): Boolean = if (legacyMode) false else remotePrefs?.getBoolean(FramingRepository.KEY_USB_LIVE, false) == true

    fun usbTargetLens(): CameraLensFilter = CameraLensFilter.fromName(
        remotePrefs?.getString(FramingRepository.KEY_USB_TARGET_LENS, null)
    )

    fun isActive(): Boolean {
        touch()
        remotePrefs?.let { refreshStateFrom(PrefsSource(it)) }
        refreshLegacyIfNeeded()
        val st = currentState
        if (!st.enabled) return false
        if (!isUsbLive() && st.imageVersion <= 0L) return false
        if (isUsbLive()) return StreamClient.isActive()
        return st.mediaType == MediaType.VIDEO || getActiveBitmap() != null
    }

    fun getActiveBitmap(): Bitmap? {
        touch()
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
        val open = imageOpener ?: return null
        return synchronized(this) {
            val again = cachedBitmap
            if (again != null && !again.isRecycled && cachedVersion == st.imageVersion) {
                return@synchronized again
            }
            runCatching {
                open(st.imageVersion).use { pfd ->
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

    private fun refreshStateFrom(prefs: Source) {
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
            videoAnchorTime = prefs.getLong(FramingRepository.KEY_VIDEO_ANCHOR_TIME, 0L),
            stretchX = prefs.getFloat("stretch_x", 1f).coerceIn(0.2f, 3f),
            stretchY = prefs.getFloat("stretch_y", 1f).coerceIn(0.2f, 3f)
        ).clamped()
    }
}
