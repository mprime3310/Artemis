package com.artemis.vcam.model

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** Host-only checks. The Android SDK jar is only for class loading; no Android code is called. */
fun main() {
    fun close(a: Float, b: Float, tolerance: Float = 0.001f) =
        check(abs(a - b) <= tolerance) { "$a != $b (±$tolerance)" }

    val base = FramingState()
    val tiny = base.copy(zoom = 0f)
    val width = 800f
    val height = 600f
    fun FramingState.frame() = geometry(width, height, 800f, 600f)
    fun FramingState.gesture(
        dx: Float = 0f, dy: Float = 0f, factor: Float = 1f, angle: Float? = null,
        x: Float = 400f, y: Float = 300f, locks: Set<FramingParameter> = emptySet()
    ) = applyPreviewGesture(dx, dy, factor, angle, x, y, width, height, 800, 600, locks)

    close(base.frame().scale, 1f)
    close(tiny.frame().scale, 0.1f)
    close(base.copy(zoom = -5f).clamped().zoom, 0f)
    close(base.copy(zoom = 5f).clamped().zoom, 3f)
    close(base.copy(zoom = Float.NaN).clamped().zoom, 1f)
    close(base.copy(zoom = 3f).frame().scale, 3f)
    close(tiny.zoomBy(0.5f), 0f)
    check(tiny.zoomBy(1.2f) > 0f)
    close(tiny.copy(zoom = tiny.zoomBy(2f)).frame().scale, 0.2f)
    close(base.copy(zoom = 3f).zoomBy(1.2f), 3f)
    close(base.zoomBy(Float.NaN), 1f)
    close(base.zoomBy(-1f), 1f)
    println("PASS: visible 0%, 100% baseline, %300 maximum, floor-aware pinch")

    val panned = base.copy(horizontal = 0.35f, vertical = -0.2f)
    // The old pan denominator went from ~280px to ~1px on this pair of inputs.
    val below = panned.copy(zoom = 1.002f)
    val above = panned.copy(zoom = 1.003f)
    close(below.frame().panRangeX, above.frame().panRangeX)
    close(below.gesture(dx = 8f).horizontal, above.gesture(dx = 8f).horizontal)
    check(above.gesture(dx = 8f).horizontal in 0.35f..0.40f)
    close(above.gesture(dx = 8f, dy = -6f).let { it.frame().centerX(it.horizontal) },
        above.frame().centerX(above.horizontal) + 8f)
    close(above.gesture(dx = 10_000f).horizontal, 1f)
    close(above.gesture(dx = -10_000f).horizontal, -1f)
    check(panned.gesture(dx = Float.NaN) === panned)
    println("PASS: continuous pan, small movement, bounds and invalid movement")

    fun FramingState.sourcePoint(x: Float, y: Float): Pair<Float, Float> {
        val f = frame()
        val radians = Math.toRadians(rotationDegrees.toDouble())
        val c = cos(radians).toFloat()
        val s = sin(radians).toFloat()
        val mirrorSign = if (mirror) -1f else 1f
        return f.centerX(horizontal) + (x * c - y * s) * f.scale * mirrorSign to
            f.centerY(vertical) + (x * s + y * c) * f.scale
    }
    for (mirror in listOf(false, true)) {
        for (aspect in listOf(AspectRatioPreset.CAMERA_FRAME, AspectRatioPreset.ORIGINAL, AspectRatioPreset.RATIO_9_16)) {
            val old = base.copy(aspectRatio = aspect, zoom = 1.2f, horizontal = 0.05f,
                vertical = -0.07f, rotationDegrees = 356f, mirror = mirror)
            val (focusX, focusY) = old.sourcePoint(50f, 40f)
            val moved = old.gesture(dx = 18f, dy = -11f, factor = 1.2f, angle = 9f, x = focusX, y = focusY)
            val (outX, outY) = moved.sourcePoint(50f, 40f)
            close(outX, focusX + 18f, 0.004f)
            close(outY, focusY - 11f, 0.004f)
        }
    }
    println("PASS: focal anchor across zoom/rotation wrap, mirror and aspect ratios")

    val locked = above.gesture(dx = 18f, dy = -12f, factor = 1.3f, angle = 30f,
        locks = setOf(FramingParameter.ZOOM, FramingParameter.ROTATION, FramingParameter.HORIZONTAL))
    close(locked.zoom, above.zoom)
    close(locked.rotationDegrees, above.rotationDegrees)
    close(locked.horizontal, above.horizontal)
    check(locked.vertical < above.vertical)
    val yLocked = panned.gesture(dx = 3f, dy = 25f, factor = 0.85f, angle = 3f,
        locks = setOf(FramingParameter.VERTICAL))
    close(yLocked.vertical, panned.vertical)
    check(yLocked.zoom < panned.zoom)
    close(yLocked.rotationDegrees, 3f)
    check(panned.gesture() === panned)
    println("PASS: per-axis locks and no-op gesture")
}
