package com.artemis.vcam.ui.components

import android.content.Context
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.util.Log
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.artemis.vcam.model.AspectRatioPreset
import com.artemis.vcam.model.FramingState
import com.artemis.vcam.store.FramingRepository

@Composable
internal fun StudioVideoPreview(
    path: String,
    state: State<FramingState>,
    audible: Boolean,
    modifier: Modifier,
    onVideoSizeChanged: (IntSize) -> Unit
) {
    val owner = LocalLifecycleOwner.current
    val resumed = remember(owner) { mutableStateOf(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    val sizeCallback = rememberUpdatedState(onVideoSizeChanged)
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, _ ->
            resumed.value = owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    AndroidView(
        factory = { context -> VideoTextureView(context) { sizeCallback.value(it) } },
        update = { it.configure(path, state.value, resumed.value, audible) },
        onRelease = { it.close() },
        onReset = null,
        modifier = modifier
    )
}

private class VideoTextureView(context: Context, private val onVideoSizeChanged: (IntSize) -> Unit) :
    TextureView(context), TextureView.SurfaceTextureListener {
    private var path: String? = null
    private var state = FramingState()
    private var resumed = false
    private var audible = false
    private var surface: Surface? = null
    private var player: MediaPlayer? = null
    private var ready = false
    private var seeking = false
    private var pendingSeek: Long? = null
    private var seekOnPrepare: Long? = null
    private var videoSize = IntSize.Zero
    private var duration = 0L
    private var geometry: Geometry? = null
    private var appliedLoop: Boolean? = null
    private var appliedVolume: Float? = null
    private var speed = 1f
    private val clipBoundsInView = Rect()

    private data class Geometry(
        val view: IntSize, val source: IntSize, val zoom: Float, val x: Float, val y: Float,
        val angle: Float, val mirror: Boolean, val aspect: AspectRatioPreset
    )

    init {
        isOpaque = false
        alpha = 0f // Keep the poster visible until decoded video is actually rendering.
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRect(clipBoundsInView)
        }
        clipToOutline = true
        surfaceTextureListener = this
    }

    fun configure(nextPath: String, next: FramingState, nextResumed: Boolean, nextAudible: Boolean) {
        val previous = state
        val newSource = path != nextPath || previous.imageVersion != next.imageVersion
        val explicitSeek = when {
            next.restartToken != previous.restartToken -> 0L
            next.seekToken != previous.seekToken -> next.seekTargetMs
            else -> null
        }
        val resuming = nextResumed && !resumed
        val playbackChanged = explicitSeek != null || resumed != nextResumed || audible != nextAudible ||
            previous.playing != next.playing || previous.loop != next.loop ||
            previous.playbackSpeed != next.playbackSpeed || previous.freezeFrame != next.freezeFrame ||
            previous.videoDurationMs != next.videoDurationMs
        path = nextPath
        state = next
        resumed = nextResumed
        audible = nextAudible
        if (newSource) {
            closePlayer()
            open()
        } else {
            if (ready) {
                val position = explicitSeek ?: if (resuming) FramingRepository.estimatedVideoPositionMs() else null
                if (position != null) seek(position)
            } else if (explicitSeek != null) {
                seekOnPrepare = explicitSeek
            }
            if (playbackChanged) applyPlayback()
        }
        updateGeometry()
    }

    private fun open() {
        val input = path ?: return
        val output = surface ?: return
        val p = MediaPlayer()
        player = p
        try {
            p.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            p.setDataSource(input)
            p.setSurface(output)
            p.setOnVideoSizeChangedListener { source, w, h ->
                if (source === player) setVideoSize(w, h)
            }
            p.setOnInfoListener { source, what, _ ->
                if (source === player && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) alpha = 1f
                false
            }
            p.setOnErrorListener { source, what, extra ->
                if (source === player) {
                    Log.w("OpenVCam-Studio", "MediaPlayer error $what/$extra")
                    closePlayer()
                }
                true
            }
            p.setOnSeekCompleteListener { source ->
                if (source === player) {
                    seeking = false
                    val pending = pendingSeek
                    pendingSeek = null
                    if (pending != null) seek(pending) else applyPlayback()
                }
            }
            p.setOnPreparedListener { source ->
                if (source === player) {
                    ready = true
                    duration = source.duration.toLong()
                    setVideoSize(source.videoWidth, source.videoHeight)
                    val command = seekOnPrepare
                    seekOnPrepare = null
                    val position = command ?: FramingRepository.estimatedVideoPositionMs()
                    if (command != null || position > 0L) seek(position)
                    applyPlayback()
                }
            }
            p.prepareAsync()
        } catch (error: Exception) {
            Log.w("OpenVCam-Studio", "Unable to open video", error)
            closePlayer()
        }
    }

    private fun seek(ms: Long) {
        val p = player ?: return
        if (seeking) { pendingSeek = ms; return }
        val position = ms.coerceIn(0L, (duration - 1L).coerceAtLeast(0L))
        runCatching {
            seeking = true
            p.seekTo(position, MediaPlayer.SEEK_CLOSEST)
        }.onFailure { seeking = false }
    }

    private fun applyPlayback() {
        val p = player?.takeIf { ready } ?: return
        runCatching {
            if (appliedLoop != state.loop) {
                p.isLooping = state.loop
                appliedLoop = state.loop
            }
            val volume = if (audible && resumed) 1f else 0f
            if (appliedVolume != volume) {
                p.setVolume(volume, volume)
                appliedVolume = volume
            }
            if (resumed && state.playing && !state.freezeFrame && !seeking) {
                val ended = !state.loop && state.videoDurationMs > 0 &&
                    FramingRepository.estimatedVideoPositionMs() >= state.videoDurationMs
                if (!ended) {
                    if (speed != state.playbackSpeed) {
                        p.playbackParams = p.playbackParams.setSpeed(state.playbackSpeed)
                        speed = state.playbackSpeed
                    }
                    if (!p.isPlaying) p.start()
                }
            } else if (p.isPlaying) p.pause()
        }.onFailure { Log.w("OpenVCam-Studio", "Cannot apply playback", it) }
    }

    private fun setVideoSize(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val next = IntSize(w, h)
        if (videoSize != next) {
            videoSize = next
            onVideoSizeChanged(next)
        }
        updateGeometry()
    }

    private fun updateGeometry() {
        val w = width
        val h = height
        if (!ready || w <= 0 || h <= 0 || videoSize == IntSize.Zero) return
        val key = Geometry(IntSize(w, h), videoSize, state.zoom, state.horizontal, state.vertical,
            state.rotationDegrees, state.mirror, state.aspectRatio)
        if (geometry == key) return
        geometry = key
        val srcW = videoSize.width.toFloat()
        val srcH = videoSize.height.toFloat()
        val (effW, effH) = state.effectiveSourceBounds(srcW, srcH)
        val rect = state.computeViewportRect(w.toFloat(), h.toFloat(), effW, effH)
        val matrix = state.sourceMatrix(srcW, srcH, rect, effW, effH)
        // TextureView's starting texture is stretched to the view bounds.
        matrix.preScale(srcW / w, srcH / h)
        setTransform(matrix)
        val left = rect.left.toInt()
        val top = rect.top.toInt()
        val right = rect.right.toInt()
        val bottom = rect.bottom.toInt()
        if (clipBoundsInView.left != left || clipBoundsInView.top != top ||
            clipBoundsInView.right != right || clipBoundsInView.bottom != bottom) {
            clipBoundsInView.set(left, top, right, bottom)
            invalidateOutline()
        }
    }

    private fun closePlayer() {
        val p = player
        player = null
        ready = false
        seeking = false
        pendingSeek = null
        seekOnPrepare = null
        geometry = null
        duration = 0L
        appliedLoop = null
        appliedVolume = null
        speed = 1f
        alpha = 0f
        if (videoSize != IntSize.Zero) {
            videoSize = IntSize.Zero
            onVideoSizeChanged(IntSize.Zero)
        }
        p?.release()
    }

    fun close() {
        closePlayer()
        surface?.release()
        surface = null
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        surface = Surface(texture)
        open()
    }
    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = updateGeometry()
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) { if (ready && alpha == 0f) alpha = 1f }
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean { close(); return true }
}
