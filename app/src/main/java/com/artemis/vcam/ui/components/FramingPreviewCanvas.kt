package com.artemis.vcam.ui.components

import android.graphics.Bitmap
import android.graphics.RectF
import android.view.HapticFeedbackConstants
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.artemis.vcam.R
import com.artemis.vcam.model.AspectRatioPreset
import com.artemis.vcam.model.FramingParameter
import com.artemis.vcam.model.FramingState
import kotlin.math.roundToInt

/** Interactive preview supporting pan, pinch-to-zoom, and magnetic two-finger rotation. */
@Composable
internal fun FramingPreviewCanvas(
    bitmap: Bitmap?,
    liveFrames: State<Bitmap?>?,
    liveSourceSize: State<IntSize>?,
    videoPath: String?,
    mediaVersion: Long,
    videoAudible: Boolean,
    locks: Set<FramingParameter>,
    state: State<FramingState>,
    onTransform: (PreviewGesture) -> Unit,
    onPickImage: () -> Unit,
    modifier: Modifier = Modifier
) {
    val poster = bitmap?.takeUnless { it.isRecycled }
    val posterSize = if (poster == null) IntSize.Zero else IntSize(poster.width, poster.height)
    val videoSize = remember(videoPath, mediaVersion) { mutableStateOf(IntSize.Zero) }
    val sourceSize by rememberUpdatedState<(IntSize) -> IntSize>({ view ->
        if (liveFrames != null) liveSourceSize?.value ?: IntSize.Zero
        else videoSize.value.takeUnless { it == IntSize.Zero }
            ?: posterSize.takeUnless { it == IntSize.Zero }
            ?: if (videoPath != null) view else IntSize.Zero
    })
    val latestLocks by rememberUpdatedState(locks)
    val latestOnTransform by rememberUpdatedState(onTransform)
    val currentView by rememberUpdatedState(LocalView.current)
    val hasSource = poster != null || videoPath != null || liveFrames != null
    val shape = RoundedCornerShape(24.dp)
    val frameAccent = MaterialTheme.colorScheme.primary
    val borderColor = MaterialTheme.colorScheme.outlineVariant

    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(4f / 3f)
            .clip(shape)
            .background(Color.Black)
            .border(1.dp, borderColor, shape)
            .then(
                if (hasSource) {
                    // Restart only on source switches, not on transform, playback, or frame updates.
                    Modifier.pointerInput(liveFrames, videoPath, if (liveFrames != null) 0L else mediaVersion) {
                        detectPreviewGestures(
                            framing = { state.value },
                            locks = { latestLocks },
                            sourceSize = { sourceSize(it) },
                            onSnap = { currentView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) },
                            onTransform = { latestOnTransform(it) }
                        )
                    }
                } else {
                    Modifier.clickable(onClick = onPickImage)
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        if (!hasSource) {
            EmptyPreview()
        } else {
            if (liveFrames != null || poster != null) {
                Canvas(modifier = Modifier.matchParentSize()) {
                    val src = liveFrames?.value ?: poster
                    if (src != null) {
                        drawIntoCanvas { canvas ->
                            state.value.drawToCanvas(canvas.nativeCanvas, src, size.width.toInt(), size.height.toInt())
                        }
                    }
                }
            }
            if (videoPath != null) {
                StudioVideoPreview(
                    path = videoPath,
                    state = state,
                    audible = videoAudible,
                    modifier = Modifier.matchParentSize(),
                    onVideoSizeChanged = { videoSize.value = it }
                )
            }
            PreviewGuides(state, { sourceSize(it) }, frameAccent, Modifier.matchParentSize())
            PreviewBadge(state, videoPath != null, frameAccent, Modifier.align(Alignment.TopEnd).padding(12.dp))
        }
    }
}

@Composable
private fun EmptyPreview() {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier.padding(24.dp)
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.size(56.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.AddPhotoAlternate,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(28.dp)
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = stringResource(R.string.preview_empty_title),
            style = MaterialTheme.typography.titleSmall,
            color = Color.White.copy(alpha = 0.9f)
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = stringResource(R.string.preview_empty_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.6f)
        )
    }
}

@Composable
private fun PreviewGuides(
    state: State<FramingState>,
    sourceSize: (IntSize) -> IntSize,
    accent: Color,
    modifier: Modifier
) {
    val aspect = state.select { it.aspectRatio }
    val angleForOriginal = state.select { if (it.aspectRatio == AspectRatioPreset.ORIGINAL) it.rotationDegrees else 0f }
    Box(modifier.drawWithCache {
        val w = size.width
        val h = size.height
        val vp = if (w <= 0f || h <= 0f) null else when (val preset = aspect.value) {
            AspectRatioPreset.CAMERA_FRAME -> RectF(0f, 0f, w, h)
            AspectRatioPreset.ORIGINAL -> {
                val source = sourceSize(IntSize(w.toInt(), h.toInt()))
                val angle = angleForOriginal.value
                val frame = FramingState(aspectRatio = preset, rotationDegrees = angle)
                val (effW, effH) = frame.effectiveSourceBounds(
                    source.width.takeIf { it > 0 }?.toFloat() ?: w,
                    source.height.takeIf { it > 0 }?.toFloat() ?: h
                )
                frame.computeViewportRect(w, h, effW, effH)
            }
            else -> FramingState(aspectRatio = preset).computeViewportRect(w, h, w, h)
        }
        val frameColor = accent.copy(alpha = 0.85f)
        val frameStroke = Stroke(width = 1.75.dp.toPx())
        val guideColor = Color.White.copy(alpha = 0.22f)
        val guideStroke = 0.75.dp.toPx()
        onDrawBehind {
            if (vp != null) {
                drawRect(frameColor, Offset(vp.left, vp.top), Size(vp.width(), vp.height()), style = frameStroke)
                for (i in 1..2) {
                    val x = vp.left + vp.width() * i / 3f
                    val y = vp.top + vp.height() * i / 3f
                    drawLine(guideColor, Offset(x, vp.top), Offset(x, vp.bottom), guideStroke)
                    drawLine(guideColor, Offset(vp.left, y), Offset(vp.right, y), guideStroke)
                }
            }
        }
    })
}

private data class BadgeValues(val zoom: Int, val angle: Int, val mirror: Boolean)

@Composable
private fun PreviewBadge(state: State<FramingState>, video: Boolean, accent: Color, modifier: Modifier) {
    val badge by state.select { BadgeValues((it.zoom * 100f).roundToInt(), it.rotationDegrees.roundToInt() % 360, it.mirror) }
    val mirrorBadge = stringResource(R.string.badge_mirror_short)
    Surface(shape = RoundedCornerShape(100.dp), color = Color.Black.copy(alpha = 0.56f), modifier = modifier) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (video) Text(stringResource(R.string.badge_mp4), style = MaterialTheme.typography.labelSmall, color = accent)
            Text(
                text = "${badge.zoom}% · ${badge.angle}°" + if (badge.mirror) " · $mirrorBadge" else "",
                style = MaterialTheme.typography.labelSmall,
                color = Color.White
            )
        }
    }
}
