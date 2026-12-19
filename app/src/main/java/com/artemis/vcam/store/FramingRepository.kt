package com.artemis.vcam.store

import android.content.Context
import android.content.Intent
import com.artemis.vcam.ipc.VirtualCameraContract
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import com.artemis.vcam.engine.UsbLiveSource
import androidx.exifinterface.media.ExifInterface
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import com.artemis.vcam.diagnostics.DiagnosticExporter
import com.artemis.vcam.model.AspectRatioPreset
import com.artemis.vcam.model.CameraLensFilter
import com.artemis.vcam.model.FramingParameter
import com.artemis.vcam.model.FramingPreset
import com.artemis.vcam.model.FramingState
import com.artemis.vcam.model.MediaItem
import com.artemis.vcam.model.MediaType
import com.artemis.vcam.model.PlaylistItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.roundToInt
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

object FramingRepository {
    private const val TAG = "OpenVCam-Repo"
    const val REMOTE_PREFS_GROUP = "framing"
    const val REMOTE_IMAGE_NAME = "active_source.png"
    private const val VIDEO_PREFIX = "video_"
    fun remoteVideoName(version: Long) = "$VIDEO_PREFIX$version.mp4"
    fun remoteImageName(version: Long) = "image_$version.png"

    private const val PREFS_NAME = "openvcam_framing"
    const val KEY_ENABLED = "enabled"
    const val KEY_IMAGE_PATH = "image_path"
    const val KEY_IMAGE_VERSION = "image_version"
    const val KEY_ASPECT = "aspect"
    const val KEY_ZOOM = "zoom"
    const val KEY_HORIZONTAL = "horizontal"
    const val KEY_VERTICAL = "vertical"
    const val KEY_ROTATION = "rotation"
    const val KEY_ROTATION_FLOAT = "rotation_deg"
    const val KEY_MIRROR = "mirror"
    const val KEY_LENS_FILTER = "lens_filter"
    const val KEY_TARGET_FPS = "target_fps"
    const val KEY_MEDIA_TYPE = "media_type"
    const val KEY_PLAYING = "playing"
    const val KEY_LOOP = "loop"
    const val KEY_SPEED = "playback_speed"
    const val KEY_FREEZE = "freeze_frame"
    const val KEY_RESTART_TOKEN = "restart_token"
    const val KEY_VIDEO_DURATION_MS = "video_duration_ms"
    const val KEY_SEEK_TARGET_MS = "seek_target_ms"
    const val KEY_SEEK_TOKEN = "seek_token"
    const val KEY_VIDEO_ANCHOR_POS = "video_anchor_pos"
    const val KEY_VIDEO_ANCHOR_TIME = "video_anchor_time"
    private const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
    private const val KEY_KEEP_ALIVE_ENABLED = "keep_alive_enabled"
    private const val KEY_AUTO_START_BOOT = "auto_start_boot"
    private const val KEY_LIBRARY_JSON = "library_json"
    private const val KEY_PRESETS_JSON = "presets_json"
    private const val KEY_PLAYLIST_JSON = "playlist_json"
    private const val KEY_PLAYLIST_LOOP = "playlist_loop"
    private const val LIBRARY_DIR_NAME = "library"
    private const val MAX_DECODE_DIM = 2048

    private val _state = MutableStateFlow(FramingState())
    val state: StateFlow<FramingState> = _state.asStateFlow()

    private val _library = MutableStateFlow<List<MediaItem>>(emptyList())
    val library: StateFlow<List<MediaItem>> = _library.asStateFlow()

    private val _presets = MutableStateFlow<Map<Int, FramingPreset>>(emptyMap())
    val presets: StateFlow<Map<Int, FramingPreset>> = _presets.asStateFlow()

    private val _activePresetSlot = MutableStateFlow<Int?>(null)
    val activePresetSlot: StateFlow<Int?> = _activePresetSlot.asStateFlow()

    private val _xposedActive = MutableStateFlow(false)
    val xposedServiceConnected: StateFlow<Boolean> = _xposedActive.asStateFlow()

    private val _scopedPackages = MutableStateFlow<List<String>>(emptyList())
    val scopedPackages: StateFlow<List<String>> = _scopedPackages.asStateFlow()

    // The libxposed service exposes a scope snapshot, but no listener for Manager edits.
    // Schedule queries only while the list or stream is in use, off the UI/render threads.
    private const val SCOPE_REFRESH_MS = 1800L
    private val scopeExecutor by lazy {
        Executors.newSingleThreadExecutor { work -> Thread(work, "OpenVCam-Scope").apply { isDaemon = true } }
    }
    // Scope scheduling and URI changes are serialized on the main looper.
    private var scopeActivityVisible = false
    private var scopeOverlayVisible = false
    private var scopeReadFor: XposedService? = null
    private var didClearStatusVisibility = false
    private val manualStatusVisibility = mutableSetOf<String>()
    private val grantedStatusVisibility = mutableSetOf<String>()
    private val scopeRefresh = Runnable { refreshScope() }

    private val _onboardingCompleted = MutableStateFlow(true)
    val onboardingCompleted: StateFlow<Boolean> = _onboardingCompleted.asStateFlow()

    private val _keepAliveEnabled = MutableStateFlow(false)
    val keepAliveEnabled: StateFlow<Boolean> = _keepAliveEnabled.asStateFlow()

    private val _autoStartOnBoot = MutableStateFlow(false)
    val autoStartOnBoot: StateFlow<Boolean> = _autoStartOnBoot.asStateFlow()

    private val _playlist = MutableStateFlow<List<PlaylistItem>>(emptyList())
    val playlist: StateFlow<List<PlaylistItem>> = _playlist.asStateFlow()

    private val _playlistActive = MutableStateFlow(false)
    val playlistActive: StateFlow<Boolean> = _playlistActive.asStateFlow()

    private val _playlistLoop = MutableStateFlow(true)
    val playlistLoop: StateFlow<Boolean> = _playlistLoop.asStateFlow()

    private val _playlistIndex = MutableStateFlow(0)
    val playlistIndex: StateFlow<Int> = _playlistIndex.asStateFlow()

    private val _activeHookPackage = MutableStateFlow<String?>(null)
    val activeHookPackage: StateFlow<String?> = _activeHookPackage.asStateFlow()

    private val _activeHookResolution = MutableStateFlow<String?>(null)
    val activeHookResolution: StateFlow<String?> = _activeHookResolution.asStateFlow()

    @Volatile
    private var lastHookHeartbeatMs: Long = 0L

    private val hookStaleRunnable = Runnable {
        if (SystemClock.elapsedRealtime() - lastHookHeartbeatMs >= 5000L) {
            _activeHookPackage.value = null
            _activeHookResolution.value = null
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var playlistRunnable: Runnable? = null

    @Volatile
    private var videoAnchorPosMs: Long = 0L

    @Volatile
    private var videoAnchorWallMs: Long = SystemClock.elapsedRealtime()

    @Volatile
    private var initialized = false

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var cachedBitmap: Bitmap? = null

    @Volatile
    private var cachedVersion: Long = -1L

    @Volatile
    private var xposedService: XposedService? = null

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val app = context.applicationContext
            appContext = app
            val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            _usbTargetLens.value = CameraLensFilter.fromName(prefs.getString(KEY_USB_TARGET_LENS, null))
            val savedPath = prefs.getString(KEY_IMAGE_PATH, null)
            val validPath = savedPath?.takeIf { File(it).isFile }

            val loadedLib = MediaItem.listFromJsonString(prefs.getString(KEY_LIBRARY_JSON, null))
                .filter { File(it.filePath).isFile }
                .toMutableList()

            // Migrate legacy active_source.png into library if not yet tracked
            if (validPath != null && loadedLib.none { it.filePath == validPath || it.thumbnailPath == validPath }) {
                loadedLib.add(
                    0,
                    MediaItem(
                        id = UUID.randomUUID().toString(),
                        name = "Image 1",
                        filePath = validPath,
                        addedAt = File(validPath).lastModified()
                    )
                )
            }
            _library.value = loadedLib

            val loadedPresets = FramingPreset.mapFromJsonString(prefs.getString(KEY_PRESETS_JSON, null))
                .filterValues { it.imagePath == null || File(it.imagePath).isFile }
            _presets.value = loadedPresets

            val validMediaIds = loadedLib.map { it.id }.toSet()
            _playlist.value = PlaylistItem.listFromJsonString(prefs.getString(KEY_PLAYLIST_JSON, null))
                .filter { it.mediaItemId in validMediaIds }
            _playlistLoop.value = prefs.getBoolean(KEY_PLAYLIST_LOOP, true)

            _onboardingCompleted.value = prefs.getBoolean(KEY_ONBOARDING_COMPLETED, false)
            _keepAliveEnabled.value = prefs.getBoolean(KEY_KEEP_ALIVE_ENABLED, false)
            _autoStartOnBoot.value = prefs.getBoolean(KEY_AUTO_START_BOOT, false)

            val savedRotation = if (prefs.contains(KEY_ROTATION_FLOAT)) {
                prefs.getFloat(KEY_ROTATION_FLOAT, 0f)
            } else {
                prefs.getInt(KEY_ROTATION, 0).toFloat()
            }

            val loaded = FramingState(
                enabled = prefs.getBoolean(KEY_ENABLED, true),
                imagePath = validPath ?: loadedLib.firstOrNull()?.filePath,
                imageVersion = prefs.getLong(
                    KEY_IMAGE_VERSION,
                    if (validPath != null) File(validPath).lastModified() else 0L
                ),
                aspectRatio = AspectRatioPreset.fromName(prefs.getString(KEY_ASPECT, null)),
                zoom = prefs.getFloat(KEY_ZOOM, 1.0f),
                horizontal = prefs.getFloat(KEY_HORIZONTAL, 0.0f),
                vertical = prefs.getFloat(KEY_VERTICAL, 0.0f),
                rotationDegrees = savedRotation,
                mirror = prefs.getBoolean(KEY_MIRROR, false),
                lensFilter = CameraLensFilter.fromName(prefs.getString(KEY_LENS_FILTER, null)),
                targetFps = prefs.getInt(KEY_TARGET_FPS, 30),
                mediaType = MediaType.fromName(prefs.getString(KEY_MEDIA_TYPE, null)),
                playing = prefs.getBoolean(KEY_PLAYING, true),
                loop = prefs.getBoolean(KEY_LOOP, true),
                playbackSpeed = prefs.getFloat(KEY_SPEED, 1.0f),
                freezeFrame = prefs.getBoolean(KEY_FREEZE, false),
                restartToken = prefs.getLong(KEY_RESTART_TOKEN, 0L),
                videoDurationMs = prefs.getLong(KEY_VIDEO_DURATION_MS, 0L),
                seekTargetMs = prefs.getLong(KEY_SEEK_TARGET_MS, 0L),
                seekToken = prefs.getLong(KEY_SEEK_TOKEN, 0L)
            ).clamped()
            _state.value = loaded
            persistLibraryAndPresets()
            registerXposedService()
            initialized = true
        }
    }

    private fun registerXposedService() {
        runCatching {
            XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
                override fun onServiceBind(service: XposedService) {
                    mainHandler.post {
                        if (xposedService !== service) {
                            Log.i(TAG, "XposedService bound")
                            DiagnosticExporter.record(TAG, "XposedService bound")
                            xposedService = service
                            applyScope(emptyList())
                            scopeExecutor.execute {
                                runCatching { "${service.frameworkName} api=${service.apiVersion}" }
                                    .onSuccess { DiagnosticExporter.record(TAG, "Xposed framework: $it") }
                            }
                            _xposedActive.value = true
                            scheduleFramingPublish()
                        }
                        refreshScope()
                    }
                }

                override fun onServiceDied(service: XposedService) {
                    mainHandler.post {
                        if (xposedService !== service) return@post
                        Log.w(TAG, "XposedService died")
                        DiagnosticExporter.record(TAG, "XposedService died")
                        xposedService = null
                        _xposedActive.value = false
                        applyScope(emptyList())
                        mainHandler.removeCallbacks(scopeRefresh)
                    }
                }
            })
        }.onFailure {
            Log.w(TAG, "XposedServiceHelper registration failed: ${it.message}")
        }
    }

    fun setScopeActivityVisible(visible: Boolean) {
        scopeActivityVisible = visible
        if (visible) refreshScope() else scheduleScopePoll()
    }

    fun setScopeOverlayVisible(visible: Boolean) {
        scopeOverlayVisible = visible
        if (visible) refreshScope() else scheduleScopePoll()
    }

    private fun refreshScope() {
        mainHandler.removeCallbacks(scopeRefresh)
        val service = xposedService ?: return
        if (scopeReadFor === service) return
        scopeReadFor = service
        scopeExecutor.execute {
            val result = runCatching { service.scope.distinct().sorted() }
            mainHandler.post {
                if (scopeReadFor !== service) return@post
                scopeReadFor = null
                if (xposedService !== service) return@post
                // If the current scope cannot be verified, don't retain USB access.
                applyScope(result.getOrDefault(emptyList()))
                scheduleScopePoll()
            }
        }
    }

    private fun scheduleScopePoll() {
        mainHandler.removeCallbacks(scopeRefresh)
        if (xposedService != null && (scopeActivityVisible || scopeOverlayVisible || _usbLive.value)) {
            mainHandler.postDelayed(scopeRefresh, SCOPE_REFRESH_MS)
        }
    }

    private fun applyScope(packages: List<String>) {
        if (_scopedPackages.value != packages) {
            _scopedPackages.value = packages
            manualStatusVisibility.retainAll(packages.toSet())
            val active = _activeHookPackage.value
            if (active != null && active !in packages) reportHookHeartbeat(active, false, 0, 0)
        }
        if (!didClearStatusVisibility || _usbLive.value || manualStatusVisibility.isNotEmpty() ||
            grantedStatusVisibility.isNotEmpty()) {
            updateStatusVisibility()
        }
    }

    private val _framingLocks = MutableStateFlow<Set<FramingParameter>>(emptySet())
    val framingLocks = _framingLocks.asStateFlow()

    fun toggleFramingLock(parameter: FramingParameter) {
        val current = _framingLocks.value
        _framingLocks.value = if (parameter in current) current - parameter else current + parameter
    }

    private val framingExecutor by lazy { ScheduledThreadPoolExecutor(1) }
    private val framingPublishPending = AtomicBoolean(false)
    private var syncedService: XposedService? = null
    private var syncedVersion = -1L
    private val persistFraming = Runnable { persist(_state.value) }

    private fun scheduleFramingPublish() {
        if (!framingPublishPending.compareAndSet(false, true)) return
        framingExecutor.schedule({
            framingPublishPending.set(false)
            xposedService?.let { syncAllToRemote(it) }
        }, 33L, TimeUnit.MILLISECONDS)
    }

    fun update(clearPresetHighlight: Boolean = true, transform: (FramingState) -> FramingState) {
        val prev = _state.value
        val candidate = transform(prev)
        val locks = _framingLocks.value
        val next = candidate.copy(
            zoom = if (FramingParameter.ZOOM in locks) prev.zoom else candidate.zoom,
            rotationDegrees = if (FramingParameter.ROTATION in locks) prev.rotationDegrees else candidate.rotationDegrees,
            horizontal = if (FramingParameter.HORIZONTAL in locks) prev.horizontal else candidate.horizontal,
            vertical = if (FramingParameter.VERTICAL in locks) prev.vertical else candidate.vertical
        ).clamped()
        if (next == prev) return

        // Keep estimated video position anchor accurate across play/pause/speed/restart/seek transitions
        val now = SystemClock.elapsedRealtime()
        if (next.imageVersion != prev.imageVersion || next.restartToken != prev.restartToken) {
            videoAnchorPosMs = 0L
            videoAnchorWallMs = now
        } else if (next.seekToken != prev.seekToken) {
            videoAnchorPosMs = next.seekTargetMs
            videoAnchorWallMs = now
        } else if (next.playing != prev.playing || next.freezeFrame != prev.freezeFrame || next.playbackSpeed != prev.playbackSpeed) {
            videoAnchorPosMs = computeEstimatedPosition(prev, now)
            videoAnchorWallMs = now
        }

        if (clearPresetHighlight) {
            _activePresetSlot.value = null
        }
        _state.value = next
        val framingOnly = next.copy(zoom = prev.zoom, rotationDegrees = prev.rotationDegrees,
            horizontal = prev.horizontal, vertical = prev.vertical) == prev
        mainHandler.removeCallbacks(persistFraming)
        if (framingOnly) {
            mainHandler.postDelayed(persistFraming, 180L)
            scheduleFramingPublish()
        } else {
            persist(next)
            scheduleFramingPublish()
        }
    }

    fun estimatedVideoPositionMs(): Long = computeEstimatedPosition(_state.value, SystemClock.elapsedRealtime())

    private fun computeEstimatedPosition(st: FramingState, nowMs: Long): Long {
        val dur = st.videoDurationMs
        if (st.mediaType != MediaType.VIDEO || dur <= 0L) return 0L
        if (!st.playing || st.freezeFrame) return videoAnchorPosMs.coerceIn(0L, dur)
        val elapsed = ((nowMs - videoAnchorWallMs).coerceAtLeast(0L) * st.playbackSpeed).toLong()
        val raw = videoAnchorPosMs + elapsed
        return if (st.loop && dur > 0L) raw % dur else raw.coerceIn(0L, dur)
    }

    fun seekVideoTo(positionMs: Long) {
        val dur = _state.value.videoDurationMs
        val target = if (dur > 0L) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
        update(clearPresetHighlight = false) {
            it.copy(seekTargetMs = target, seekToken = it.seekToken + 1L)
        }
    }

    fun seekVideoBy(deltaMs: Long) {
        val current = estimatedVideoPositionMs()
        seekVideoTo(current + deltaMs)
    }

    fun resetFraming() {
        update {
            it.copy(
                zoom = 1.0f,
                horizontal = 0.0f,
                vertical = 0.0f,
                rotationDegrees = 0f,
                mirror = false
            )
        }
    }

    fun setOnboardingCompleted(completed: Boolean) {
        _onboardingCompleted.value = completed
        val app = appContext ?: return
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ONBOARDING_COMPLETED, completed)
            .apply()
    }

    fun setKeepAliveEnabled(enabled: Boolean) {
        _keepAliveEnabled.value = enabled
        val app = appContext ?: return
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_KEEP_ALIVE_ENABLED, enabled)
            .apply()
    }

    fun setAutoStartOnBoot(enabled: Boolean) {
        _autoStartOnBoot.value = enabled
        val app = appContext ?: return
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_AUTO_START_BOOT, enabled)
            .apply()
    }

    fun localVideoPath(state: FramingState): String? {
        if (state.mediaType != MediaType.VIDEO) return null
        return _library.value.firstOrNull {
            it.type == MediaType.VIDEO && (it.filePath == state.imagePath || it.thumbnailPath == state.imagePath)
        }?.filePath
    }

    suspend fun importMedia(context: Context, uri: Uri): Boolean {
        ensureInitialized(context)
        val app = context.applicationContext
        val item = withContext(Dispatchers.IO) {
            runCatching { prepareImport(app, uri) }.onFailure {
                Log.w(TAG, "Media import failed", it)
            }.getOrNull()
        } ?: return false
        _library.value = listOf(item) + _library.value
        persistLibraryAndPresets()
        activateMedia(item, resetFraming = true)
        return true
    }

    private fun prepareImport(app: Context, uri: Uri): MediaItem? {
        val video = app.contentResolver.getType(uri).orEmpty().startsWith("video/")
        val id = UUID.randomUUID().toString()
        val dir = File(app.filesDir, LIBRARY_DIR_NAME).apply { mkdirs() }
        val file = File(dir, if (video) "$id.mp4" else "$id.png")
        val thumb = File(dir, "${id}_thumb.png")
        var success = false
        try {
            var duration = 0L
            if (video) {
                app.contentResolver.openInputStream(uri)?.use { input -> file.outputStream().use { input.copyTo(it) } }
                    ?: return null
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(file.absolutePath)
                    if (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != "yes") return null
                    duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                    val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                    val factor = (960f / maxOf(w, h, 1)).coerceAtMost(1f)
                    val frame = if (android.os.Build.VERSION.SDK_INT >= 27 && w > 0 && h > 0) {
                        retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                            (w * factor).toInt().coerceAtLeast(1), (h * factor).toInt().coerceAtLeast(1))
                    } else retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    frame?.let { bitmap ->
                        try { thumb.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) } }
                        finally { bitmap.recycle() }
                    }
                } finally { retriever.release() }
            } else {
                val bitmap = decodeOrientedBitmap(app, uri) ?: return null
                val encoded = try { file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                    finally { bitmap.recycle() }
                if (!encoded) return null
            }
            success = true
            return MediaItem(id, "${if (video) "Video" else "Image"} ${_library.value.size + 1}",
                file.absolutePath, System.currentTimeMillis(), if (video) MediaType.VIDEO else MediaType.IMAGE,
                thumb.takeIf { it.isFile && it.length() > 0 }?.absolutePath, duration)
        } finally {
            if (!success) { file.delete(); thumb.delete() }
        }
    }

    private fun activateMedia(item: MediaItem, resetFraming: Boolean = false) {
        val version = maxOf(System.currentTimeMillis(), _state.value.imageVersion + 1)
        update {
            it.copy(imagePath = item.filePath, imageVersion = version, mediaType = item.type,
                playing = true, freezeFrame = false, videoDurationMs = item.durationMs, seekTargetMs = 0,
                zoom = if (resetFraming) 1f else it.zoom,
                horizontal = if (resetFraming) 0f else it.horizontal,
                vertical = if (resetFraming) 0f else it.vertical)
        }
    }

    fun selectMediaItem(context: Context, itemId: String): Boolean {
        ensureInitialized(context)
        val item = _library.value.firstOrNull { it.id == itemId } ?: return false
        if (!File(item.filePath).isFile) return false
        activateMedia(item)
        return true
    }

    fun deleteMediaItem(context: Context, itemId: String) {
        ensureInitialized(context)
        val existing = _library.value.firstOrNull { it.id == itemId } ?: return
        val remaining = _library.value.filterNot { it.id == itemId }
        _library.value = remaining

        // Clear any presets and playlist items pointing to this file
        val updatedPresets = _presets.value.filterValues { it.imagePath != existing.filePath && it.imagePath != existing.thumbnailPath }
        _presets.value = updatedPresets
        _playlist.value = _playlist.value.filterNot { it.mediaItemId == itemId }
        if (_playlist.value.isEmpty() && _playlistActive.value) {
            stopPlaylistScheduler()
            _playlistActive.value = false
        }
        persistLibraryAndPresets()

        runCatching { File(existing.filePath).delete() }

        existing.thumbnailPath?.let { runCatching { File(it).delete() } }
        if (_state.value.imagePath == existing.filePath ||
            (existing.thumbnailPath != null && _state.value.imagePath == existing.thumbnailPath)) {
            val fallback = remaining.firstOrNull()
            if (fallback != null) {
                activateMedia(fallback)
            } else {
                synchronized(this) {
                    cachedBitmap = null
                    cachedVersion = -1L
                }
                update { it.copy(imagePath = null, imageVersion = 0L, mediaType = MediaType.IMAGE, videoDurationMs = 0L) }
            }
        }
    }

    fun savePreset(slot: Int) {
        if (slot !in 1..4) return
        val st = _state.value
        val preset = FramingPreset(
            slot = slot,
            imagePath = st.imagePath,
            aspectRatio = st.aspectRatio,
            zoom = st.zoom,
            horizontal = st.horizontal,
            vertical = st.vertical,
            rotationDegrees = st.rotationDegrees,
            mirror = st.mirror
        )
        val nextMap = _presets.value.toMutableMap()
        nextMap[slot] = preset
        _presets.value = nextMap
        _activePresetSlot.value = slot
        persistLibraryAndPresets()
    }

    fun applyPreset(context: Context, slot: Int): Boolean {
        ensureInitialized(context)
        val preset = _presets.value[slot] ?: return false
        if (preset.imagePath != null && preset.imagePath != _state.value.imagePath) {
            val media = _library.value.firstOrNull { it.filePath == preset.imagePath || it.thumbnailPath == preset.imagePath }
            if (media == null || !File(media.filePath).isFile) return false
            activateMedia(media)
        }
        _activePresetSlot.value = slot
        update(clearPresetHighlight = false) {
            it.copy(
                aspectRatio = preset.aspectRatio,
                zoom = preset.zoom,
                horizontal = preset.horizontal,
                vertical = preset.vertical,
                rotationDegrees = preset.rotationDegrees,
                mirror = preset.mirror
            )
        }
        return true
    }

    fun clearPreset(slot: Int) {
        if (slot !in 1..4) return
        val nextMap = _presets.value.toMutableMap()
        nextMap.remove(slot)
        _presets.value = nextMap
        if (_activePresetSlot.value == slot) {
            _activePresetSlot.value = null
        }
        persistLibraryAndPresets()
    }

    // ---- Playlist Management ----

    fun addToPlaylist(mediaItemId: String) {
        if (_library.value.none { it.id == mediaItemId }) return
        val entry = PlaylistItem(
            id = UUID.randomUUID().toString(),
            mediaItemId = mediaItemId
        )
        _playlist.value = _playlist.value + entry
        persistLibraryAndPresets()
    }

    fun removeFromPlaylist(playlistItemId: String) {
        val next = _playlist.value.filterNot { it.id == playlistItemId }
        _playlist.value = next
        if (next.isEmpty()) {
            stopPlaylistScheduler()
            _playlistActive.value = false
            _playlistIndex.value = 0
        } else if (_playlistIndex.value >= next.size) {
            _playlistIndex.value = 0
        }
        persistLibraryAndPresets()
    }

    fun movePlaylistItem(index: Int, delta: Int) {
        val list = _playlist.value.toMutableList()
        val target = index + delta
        if (index !in list.indices || target !in list.indices) return
        val item = list.removeAt(index)
        list.add(target, item)
        _playlist.value = list
        if (_playlistIndex.value == index) {
            _playlistIndex.value = target
        } else if (_playlistIndex.value == target) {
            _playlistIndex.value = index
        }
        persistLibraryAndPresets()
    }

    fun clearPlaylist() {
        stopPlaylistScheduler()
        _playlistActive.value = false
        _playlistIndex.value = 0
        _playlist.value = emptyList()
        persistLibraryAndPresets()
    }

    fun setPlaylistLoop(loop: Boolean) {
        _playlistLoop.value = loop
        persistLibraryAndPresets()
    }

    fun setPlaylistActive(context: Context, active: Boolean) {
        ensureInitialized(context)
        if (!active || _playlist.value.isEmpty()) {
            stopPlaylistScheduler()
            _playlistActive.value = false
            return
        }
        _playlistActive.value = true
        val idx = _playlistIndex.value.coerceIn(0, _playlist.value.lastIndex)
        activatePlaylistIndex(context, idx)
    }

    fun playlistNext(context: Context) {
        ensureInitialized(context)
        val list = _playlist.value
        if (list.isEmpty()) return
        val nextIdx = (_playlistIndex.value + 1) % list.size
        activatePlaylistIndex(context, nextIdx)
    }

    fun playlistPrev(context: Context) {
        ensureInitialized(context)
        val list = _playlist.value
        if (list.isEmpty()) return
        val prevIdx = (_playlistIndex.value - 1 + list.size) % list.size
        activatePlaylistIndex(context, prevIdx)
    }

    private fun activatePlaylistIndex(context: Context, index: Int) {
        val list = _playlist.value
        if (index !in list.indices) {
            stopPlaylistScheduler()
            _playlistActive.value = false
            return
        }
        _playlistIndex.value = index
        val entry = list[index]
        val media = _library.value.firstOrNull { it.id == entry.mediaItemId }
        if (media != null) {
            selectMediaItem(context, media.id)
        }
        if (_playlistActive.value) {
            scheduleNextPlaylistStep(context, entry, media)
        }
    }

    private fun scheduleNextPlaylistStep(context: Context, entry: PlaylistItem, media: MediaItem?) {
        stopPlaylistScheduler()
        val delayMs = when {
            media == null -> 1500L
            media.type == MediaType.VIDEO -> {
                val dur = if (media.durationMs > 0L) media.durationMs else 5000L
                val speed = _state.value.playbackSpeed.coerceIn(0.5f, 2.0f)
                (dur / speed).toLong().coerceAtLeast(2000L)
            }
            else -> entry.imageDurationSec * 1000L
        }
        val app = context.applicationContext
        val r = Runnable {
            if (!_playlistActive.value) return@Runnable
            val list = _playlist.value
            if (list.isEmpty()) {
                _playlistActive.value = false
                return@Runnable
            }
            val nextIdx = _playlistIndex.value + 1
            if (nextIdx >= list.size) {
                if (_playlistLoop.value) {
                    activatePlaylistIndex(app, 0)
                } else {
                    _playlistActive.value = false
                }
            } else {
                activatePlaylistIndex(app, nextIdx)
            }
        }
        playlistRunnable = r
        mainHandler.postDelayed(r, delayMs)
    }

    private fun stopPlaylistScheduler() {
        playlistRunnable?.let { mainHandler.removeCallbacks(it) }
        playlistRunnable = null
    }

    const val KEY_USB_TARGET_LENS = "usb_target_lens"
    private val _usbTargetLens = MutableStateFlow(CameraLensFilter.ALL)
    val usbTargetLens = _usbTargetLens.asStateFlow()

    fun setUsbTargetLens(lens: CameraLensFilter) {
        _usbTargetLens.value = lens
        appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)?.edit()
            ?.putString(KEY_USB_TARGET_LENS, lens.name)?.apply()
        scheduleFramingPublish()
    }

    const val KEY_USB_LIVE = "usb_live"
    private val _usbLive = MutableStateFlow(false)
    val usbLive = _usbLive.asStateFlow()

    fun setUsbLive(enabled: Boolean) {
        if (_usbLive.value == enabled) return
        _usbLive.value = enabled
        if (enabled) refreshScope() else {
            manualStatusVisibility.clear()
            scheduleScopePoll()
        }
        updateStatusVisibility()
        UsbLiveSource.setRunning(enabled)
        scheduleFramingPublish()
    }

    /** Package visibility for the existing status channel; not a grant of camera scope. */
    fun grantScopedStatusVisibility(packageName: String): Boolean {
        if (packageName !in _scopedPackages.value) return false
        manualStatusVisibility += packageName
        updateStatusVisibility()
        return packageName in grantedStatusVisibility
    }

    private fun updateStatusVisibility() {
        val context = appContext ?: return
        val uri = VirtualCameraContract.STATUS_VISIBILITY_URI
        val flag = Intent.FLAG_GRANT_READ_URI_PERMISSION
        if (!didClearStatusVisibility) {
            // The previous process may have left temporary status grants behind.
            runCatching { context.revokeUriPermission(uri, flag) }
                .onFailure { Log.w(TAG, "Could not clear previous status grants", it) }
                .onSuccess { didClearStatusVisibility = true }
        }
        val wanted = if (_usbLive.value) _scopedPackages.value.toSet() else manualStatusVisibility
        for (target in grantedStatusVisibility - wanted) {
            runCatching { context.revokeUriPermission(target, uri, flag) }
                .onFailure { Log.w(TAG, "Could not revoke status visibility for $target", it) }
                .onSuccess { grantedStatusVisibility -= target }
        }
        for (target in wanted - grantedStatusVisibility) {
            runCatching { context.grantUriPermission(target, uri, flag) }
                .onFailure { Log.w(TAG, "Could not grant status visibility to $target", it) }
                .onSuccess { grantedStatusVisibility += target }
        }
    }

    fun getLocalMediaBitmap(context: Context): Bitmap? {
        ensureInitialized(context)
        val current = _state.value
        val source = current.imagePath ?: return null
        val path = if (current.mediaType == MediaType.VIDEO) {
            _library.value.firstOrNull { it.filePath == source || it.thumbnailPath == source }?.thumbnailPath ?: return null
        } else source
        val bmp = cachedBitmap
        if (bmp != null && !bmp.isRecycled && cachedVersion == current.imageVersion) {
            return bmp
        }
        return loadBitmapInternal(path, current.imageVersion)
    }

    fun getActivePreviewBitmap(context: Context): Bitmap? {
        val source = getLocalMediaBitmap(context) ?: return null
        val largest = maxOf(source.width, source.height)
        if (largest <= 1200) return source
        val scale = 1200f / largest
        return Bitmap.createScaledBitmap(source, (source.width * scale).toInt().coerceAtLeast(1),
            (source.height * scale).toInt().coerceAtLeast(1), true)
    }

    fun reportHookHeartbeat(packageName: String, active: Boolean, width: Int, height: Int) {
        if (!active) {
            if (_activeHookPackage.value == packageName) {
                _activeHookPackage.value = null
                _activeHookResolution.value = null
            }
            return
        }
        val prev = _activeHookPackage.value
        lastHookHeartbeatMs = SystemClock.elapsedRealtime()
        _activeHookPackage.value = packageName
        _activeHookResolution.value = if (width > 0 && height > 0) "${width}×${height}" else null
        if (prev != packageName) {
            DiagnosticExporter.record(TAG, "Hook live stream connected: $packageName (${width}x${height})")
        }
        mainHandler.removeCallbacks(hookStaleRunnable)
        mainHandler.postDelayed(hookStaleRunnable, 5500L)
    }

    private fun syncAllToRemote(service: XposedService) {
        val snapshot = _state.value
        val version = snapshot.imageVersion
        val mediaChanged = service !== syncedService || version != syncedVersion
        if (mediaChanged) {
            val source = snapshot.imagePath
            if (source != null && version > 0) {
                if (snapshot.mediaType == MediaType.VIDEO) {
                    val video = localVideoPath(snapshot) ?: return
                    if (!syncFileToRemote(service, File(video), remoteVideoName(version))) return
                    val thumb = _library.value.firstOrNull { it.filePath == video }?.thumbnailPath
                    if (thumb != null) syncFileToRemote(service, File(thumb), remoteImageName(version))
                } else if (!syncFileToRemote(service, File(source), remoteImageName(version))) return
            }
            syncedService = service
            syncedVersion = version
        }
        val latest = _state.value
        if (latest.imageVersion != version || xposedService !== service) return
        writeRemotePrefs(service, latest)
        if (!mediaChanged) return
        // File descriptors already opened by clients remain valid after unlink.
        runCatching {
            service.listRemoteFiles().filter {
                (it.startsWith(VIDEO_PREFIX) && it.endsWith(".mp4") && it != remoteVideoName(version)) ||
                    (it.startsWith("image_") && it.endsWith(".png") && it != remoteImageName(version)) ||
                    it == "active_video.mp4" || it == REMOTE_IMAGE_NAME
            }.forEach { service.deleteRemoteFile(it) }
        }
    }

    private fun syncFileToRemote(service: XposedService, localFile: File, remoteName: String): Boolean = runCatching {
        val pfd: ParcelFileDescriptor = service.openRemoteFile(remoteName)
        ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { out ->
            out.channel.truncate(0)
            FileInputStream(localFile).use { input -> input.copyTo(out, 128 * 1024) }
        }
        Log.i(TAG, "Synced $remoteName (${localFile.length()} bytes) to Xposed remote file")
        true
    }.onFailure { Log.w(TAG, "Failed to sync $remoteName", it) }.getOrDefault(false)

    private fun writeRemotePrefs(service: XposedService, state: FramingState) {
        runCatching {
            val remotePrefs: SharedPreferences = service.getRemotePreferences(REMOTE_PREFS_GROUP)
            remotePrefs.edit()
                .putBoolean(KEY_USB_LIVE, _usbLive.value)
                .putString(KEY_USB_TARGET_LENS, _usbTargetLens.value.name)
                .putBoolean(KEY_ENABLED, state.enabled)
                .putLong(KEY_IMAGE_VERSION, state.imageVersion)
                .putString(KEY_ASPECT, state.aspectRatio.name)
                .putFloat(KEY_ZOOM, state.zoom)
                .putFloat(KEY_HORIZONTAL, state.horizontal)
                .putFloat(KEY_VERTICAL, state.vertical)
                .putFloat(KEY_ROTATION_FLOAT, state.rotationDegrees)
                .putInt(KEY_ROTATION, state.rotationDegrees.roundToInt())
                .putBoolean(KEY_MIRROR, state.mirror)
                .putString(KEY_LENS_FILTER, state.lensFilter.name)
                .putInt(KEY_TARGET_FPS, state.targetFps)
                .putString(KEY_MEDIA_TYPE, state.mediaType.name)
                .putBoolean(KEY_PLAYING, state.playing)
                .putBoolean(KEY_LOOP, state.loop)
                .putFloat(KEY_SPEED, state.playbackSpeed)
                .putBoolean(KEY_FREEZE, state.freezeFrame)
                .putLong(KEY_RESTART_TOKEN, state.restartToken)
                .putLong(KEY_VIDEO_DURATION_MS, state.videoDurationMs)
                .putLong(KEY_SEEK_TARGET_MS, state.seekTargetMs)
                .putLong(KEY_SEEK_TOKEN, state.seekToken)
                .putLong(KEY_VIDEO_ANCHOR_POS, videoAnchorPosMs)
                .putLong(KEY_VIDEO_ANCHOR_TIME, videoAnchorWallMs)
                .apply()
        }.onFailure {
            Log.w(TAG, "Failed to write Xposed remote prefs: ${it.message}")
        }
    }

    private fun loadBitmapInternal(path: String, version: Long): Bitmap? = synchronized(this) {
        val file = File(path)
        if (!file.isFile) return null
        val decoded = BitmapFactory.decodeFile(file.absolutePath) ?: return null
        cachedBitmap = decoded
        cachedVersion = version
        decoded
    }

    private fun decodeOrientedBitmap(context: Context, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while (bounds.outWidth / sampleSize > MAX_DECODE_DIM ||
            bounds.outHeight / sampleSize > MAX_DECODE_DIM
        ) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: return null

        val orientation = context.contentResolver.openInputStream(uri)?.use {
            runCatching {
                ExifInterface(it).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return raw
        }
        val oriented = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        if (oriented !== raw) raw.recycle()
        return oriented
    }

    private fun persist(state: FramingState) {
        val app = appContext ?: return
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean(KEY_ENABLED, state.enabled)
            .putString(KEY_IMAGE_PATH, state.imagePath)
            .putLong(KEY_IMAGE_VERSION, state.imageVersion)
            .putString(KEY_ASPECT, state.aspectRatio.name)
            .putFloat(KEY_ZOOM, state.zoom)
            .putFloat(KEY_HORIZONTAL, state.horizontal)
            .putFloat(KEY_VERTICAL, state.vertical)
            .putFloat(KEY_ROTATION_FLOAT, state.rotationDegrees)
            .putInt(KEY_ROTATION, state.rotationDegrees.roundToInt())
            .putBoolean(KEY_MIRROR, state.mirror)
            .putString(KEY_LENS_FILTER, state.lensFilter.name)
            .putInt(KEY_TARGET_FPS, state.targetFps)
            .putString(KEY_MEDIA_TYPE, state.mediaType.name)
            .putLong(KEY_VIDEO_DURATION_MS, state.videoDurationMs)
            .apply()
    }

    private fun persistLibraryAndPresets() {
        val app = appContext ?: return
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString(KEY_LIBRARY_JSON, MediaItem.listToJsonString(_library.value))
            .putString(KEY_PRESETS_JSON, FramingPreset.mapToJsonString(_presets.value))
            .putString(KEY_PLAYLIST_JSON, PlaylistItem.listToJsonString(_playlist.value))
            .putBoolean(KEY_PLAYLIST_LOOP, _playlistLoop.value)
            .apply()
    }
}
