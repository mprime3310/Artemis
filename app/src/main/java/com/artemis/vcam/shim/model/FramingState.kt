package com.artemis.vcam.shim.model

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

enum class FramingParameter { ZOOM, ROTATION, HORIZONTAL, VERTICAL }

internal data class FrameViewport(val left: Float, val top: Float, val width: Float, val height: Float) {
    val centerX get() = left + width * 0.5f
    val centerY get() = top + height * 0.5f

    fun toRectF() = RectF(left, top, left + width, top + height)
}

internal data class FrameGeometry(
    val viewport: FrameViewport,
    val scale: Float,
    val panRangeX: Float,
    val panRangeY: Float
) {
    fun centerX(horizontal: Float) = viewport.centerX + horizontal * panRangeX
    fun centerY(vertical: Float) = viewport.centerY + vertical * panRangeY
}

/** Immutable framing configuration shared by Studio, the renderer, and camera clients. */
data class FramingState(
    val enabled: Boolean = true,
    val imagePath: String? = null,
    val imageVersion: Long = 0L,
    val aspectRatio: AspectRatioPreset = AspectRatioPreset.CAMERA_FRAME,
    val zoom: Float = 1.0f,
    val horizontal: Float = 0.0f,
    val vertical: Float = 0.0f,
    val rotationDegrees: Float = 0f,
    val mirror: Boolean = false,
    val lensFilter: CameraLensFilter = CameraLensFilter.ALL,
    val targetFps: Int = 30,
    val mediaType: MediaType = MediaType.IMAGE,
    val playing: Boolean = true,
    val loop: Boolean = true,
    val playbackSpeed: Float = 1.0f,
    val freezeFrame: Boolean = false,
    val restartToken: Long = 0L,
    val videoDurationMs: Long = 0L,
    val seekTargetMs: Long = 0L,
    val seekToken: Long = 0L,
    val videoAnchorPosition: Long = 0L,
    val videoAnchorTime: Long = 0L,
    /** Picture-only stretch (output axes). 1 = natural proportions. Not applied to the canvas/viewport. */
    val stretchX: Float = 1f,
    val stretchY: Float = 1f
) {
    fun clamped(): FramingState = copy(
        zoom = normalizeScale(zoom),
        horizontal = normalizePan(horizontal),
        vertical = normalizePan(vertical),
        rotationDegrees = normalizeRotation(rotationDegrees),
        targetFps = targetFps.coerceIn(10, 60),
        playbackSpeed = playbackSpeed.coerceIn(0.5f, 2.0f),
        videoDurationMs = videoDurationMs.coerceAtLeast(0L),
        seekTargetMs = if (videoDurationMs > 0L) seekTargetMs.coerceIn(0L, videoDurationMs) else seekTargetMs.coerceAtLeast(0L)
    )

    /** Advances to the next cardinal 90° angle. */
    fun rotatedBy90(): FramingState {
        val next = (floor((normalizeRotation(rotationDegrees) + 0.5f) / 90f) + 1f) * 90f
        return copy(rotationDegrees = normalizeRotation(next))
    }

    /** Applies a finger-span change to the rendered scale, so pinching still works at 0%. */
    fun zoomBy(factor: Float): Float {
        if (!factor.isFinite() || factor <= 0f || factor == 1f) return normalizeScale(zoom)
        val scale = (renderZoom(zoom) * factor).coerceIn(DRAW_SCALE_FLOOR, MAX_ZOOM)
        return if (scale < 1f) (scale - DRAW_SCALE_FLOOR) / (1f - DRAW_SCALE_FLOOR) else scale
    }

    /** Effective bounding dimensions after rotation. */
    fun effectiveSourceBounds(srcW: Float, srcH: Float): Pair<Float, Float> {
        val rad = Math.toRadians(normalizeRotation(rotationDegrees).toDouble())
        val c = abs(cos(rad)).toFloat()
        val s = abs(sin(rad)).toFloat()
        return max(1f, srcW * c + srcH * s) to max(1f, srcW * s + srcH * c)
    }

    fun drawToCanvas(
        targetCanvas: Canvas,
        source: Bitmap,
        outWidth: Int,
        outHeight: Int,
        paint: Paint = DEFAULT_PAINT
    ) {
        if (outWidth <= 0 || outHeight <= 0 || source.isRecycled) return
        targetCanvas.drawColor(Color.BLACK)
        val srcW = source.width.toFloat()
        val srcH = source.height.toFloat()
        val frame = geometry(outWidth.toFloat(), outHeight.toFloat(), srcW, srcH)
        val rect = frame.viewport

        targetCanvas.save()
        targetCanvas.clipRect(rect.left, rect.top, rect.left + rect.width, rect.top + rect.height)
        targetCanvas.drawBitmap(source, sourceMatrix(srcW, srcH, frame), paint)
        targetCanvas.restore()
    }

    fun sourceMatrix(srcW: Float, srcH: Float, targetRect: RectF, effSrcW: Float, effSrcH: Float): Matrix =
        sourceMatrix(srcW, srcH, geometryAt(
            FrameViewport(targetRect.left, targetRect.top, targetRect.width(), targetRect.height()), effSrcW, effSrcH
        ))

    private fun sourceMatrix(srcW: Float, srcH: Float, frame: FrameGeometry): Matrix = Matrix().apply {
        postTranslate(-srcW * 0.5f, -srcH * 0.5f)
        val rotation = normalizeRotation(rotationDegrees)
        if (rotation != 0f) postRotate(rotation)
        postScale((if (mirror) -frame.scale else frame.scale) * stretchX, frame.scale * stretchY)
        postTranslate(frame.centerX(normalizePan(horizontal)), frame.centerY(normalizePan(vertical)))
    }

    /** Active output rectangle inside the output surface according to [aspectRatio]. */
    fun computeViewportRect(outW: Float, outH: Float, effSrcW: Float, effSrcH: Float): RectF =
        viewport(outW, outH, effSrcW, effSrcH).toRectF()

    private fun viewport(outW: Float, outH: Float, effSrcW: Float, effSrcH: Float): FrameViewport {
        val outRatio = outW / outH
        val ratio = when (aspectRatio) {
            AspectRatioPreset.CAMERA_FRAME -> outRatio
            AspectRatioPreset.ORIGINAL -> effSrcW / effSrcH
            else -> aspectRatio.ratio ?: outRatio
        }
        return if (ratio > outRatio) {
            val height = outW / ratio
            FrameViewport(0f, (outH - height) * 0.5f, outW, height)
        } else {
            val width = outH * ratio
            FrameViewport((outW - width) * 0.5f, 0f, width, outH)
        }
    }

    internal fun geometry(outW: Float, outH: Float, srcW: Float, srcH: Float): FrameGeometry {
        val (effW, effH) = effectiveSourceBounds(srcW, srcH)
        return geometryAt(viewport(outW, outH, effW, effH), effW, effH)
    }

    private fun geometryAt(viewport: FrameViewport, effW: Float, effH: Float): FrameGeometry {
        val totalScale = max(viewport.width / effW, viewport.height / effH) * renderZoom(zoom)
        // Always allow a useful amount of pan. The old 1px cutoff jumped from 35% of the
        // viewport to ~1px of travel near base zoom, so small drags could hit either edge.
        return FrameGeometry(
            viewport, totalScale,
            max(viewport.width * 0.35f, (effW * totalScale - viewport.width) * 0.5f),
            max(viewport.height * 0.35f, (effH * totalScale - viewport.height) * 0.5f)
        )
    }

    /**
     * Moves the source point under the previous centroid ([focusX], [focusY]) with the
     * gesture, even when the crop, zoom, or angle changes. Rotation is an absolute angle.
     */
    fun applyPreviewGesture(
        dxPx: Float, dyPx: Float, zoomFactor: Float, rotationDegrees: Float?,
        focusX: Float, focusY: Float, viewW: Float, viewH: Float,
        srcW: Int, srcH: Int, locks: Set<FramingParameter>
    ): FramingState {
        if (!viewW.isFinite() || !viewH.isFinite() || viewW <= 0f || viewH <= 0f || srcW <= 0 || srcH <= 0 ||
            !dxPx.isFinite() || !dyPx.isFinite() || !focusX.isFinite() || !focusY.isFinite()) return this
        val nextZoom = if (FramingParameter.ZOOM in locks) zoom else zoomBy(zoomFactor)
        val nextAngle = if (FramingParameter.ROTATION !in locks && rotationDegrees?.isFinite() == true) {
            normalizeRotation(rotationDegrees)
        } else this.rotationDegrees
        val reframing = nextZoom != zoom || nextAngle != this.rotationDegrees
        if (!reframing && dxPx == 0f && dyPx == 0f) return this

        val dimensionsW = srcW.toFloat()
        val dimensionsH = srcH.toFloat()
        val before = geometry(viewW, viewH, dimensionsW, dimensionsH)
        val next = if (reframing) copy(zoom = nextZoom, rotationDegrees = nextAngle) else this
        val after = if (reframing) next.geometry(viewW, viewH, dimensionsW, dimensionsH) else before
        val oldCenterX = before.centerX(normalizePan(horizontal))
        val oldCenterY = before.centerY(normalizePan(vertical))
        var centerX = oldCenterX + dxPx
        var centerY = oldCenterY + dyPx
        if (reframing) {
            val offsetX = focusX - oldCenterX
            val offsetY = focusY - oldCenterY
            val handedness = if (mirror) -1 else 1
            val theta = Math.toRadians(((nextAngle - this.rotationDegrees) * handedness).toDouble())
            val c = cos(theta).toFloat()
            val s = sin(theta).toFloat()
            val scaleChange = after.scale / before.scale
            centerX = focusX + dxPx - (c * offsetX - s * offsetY) * scaleChange
            centerY = focusY + dyPx - (s * offsetX + c * offsetY) * scaleChange
        }

        val nextX = if (FramingParameter.HORIZONTAL in locks) horizontal else {
            normalizePan((centerX - after.viewport.centerX) / after.panRangeX.coerceAtLeast(0.0001f))
        }
        val nextY = if (FramingParameter.VERTICAL in locks) vertical else {
            normalizePan((centerY - after.viewport.centerY) / after.panRangeY.coerceAtLeast(0.0001f))
        }
        return next.copy(horizontal = nextX, vertical = nextY)
    }

    companion object {
        const val MIN_ZOOM = 0f
        const val MAX_ZOOM = 3f
        const val SNAP_THRESHOLD_DEGREES = 4.5f
        private const val DRAW_SCALE_FLOOR = 0.10f // At 0% keep a small, recoverable image instead of drawing nothing.

        private val CARDINAL_ANGLES = floatArrayOf(0f, 90f, 180f, 270f)
        private val DEFAULT_PAINT by lazy { Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG) }

        fun normalizeScale(value: Float): Float = if (value.isFinite()) value.coerceIn(MIN_ZOOM, MAX_ZOOM) else 1f

        private fun normalizePan(value: Float): Float = if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f

        private fun renderZoom(value: Float): Float {
            val clamped = normalizeScale(value)
            return if (clamped < 1f) DRAW_SCALE_FLOOR + (1f - DRAW_SCALE_FLOOR) * clamped else clamped
        }

        fun normalizeRotation(degrees: Float): Float {
            if (!degrees.isFinite()) return 0f
            val mod = ((degrees % 360f) + 360f) % 360f
            return if (mod >= 359.95f || mod < 0.05f) 0f else mod
        }

        /** Returns the nearest cardinal angle when within [threshold], and whether it snapped. */
        fun snapAngle(rawDegrees: Float, threshold: Float = SNAP_THRESHOLD_DEGREES): Pair<Float, Boolean> {
            val norm = normalizeRotation(rawDegrees)
            for (cardinal in CARDINAL_ANGLES) {
                if (angularDistance(norm, cardinal) <= threshold) return cardinal to true
            }
            return norm to false
        }

        fun angularDistance(a: Float, b: Float): Float {
            val diff = abs(normalizeRotation(a) - normalizeRotation(b))
            return min(diff, 360f - diff)
        }
    }
}
