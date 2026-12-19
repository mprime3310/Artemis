package com.artemis.vcam.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.artemis.vcam.model.FramingParameter
import com.artemis.vcam.model.FramingState
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max

internal data class PreviewGesture(
    val pan: Offset,
    val zoomFactor: Float,
    val rotationDegrees: Float?,
    val focus: Offset,
    val viewSize: IntSize,
    val sourceSize: IntSize
)

private val MinPinchSpan = 24.dp
private const val MAX_ZOOM_STEP = 1.33f
private const val MAX_TURN_STEP = 30f
private const val MAX_PAN_STEP_FRACTION = 0.45f
private const val SNAP_RELEASE_DEGREES = 7f
private const val DEG_PER_RAD = 57.29578f

internal suspend fun PointerInputScope.detectPreviewGestures(
    framing: () -> FramingState,
    locks: () -> Set<FramingParameter>,
    sourceSize: (IntSize) -> IntSize,
    onSnap: () -> Unit,
    onTransform: (PreviewGesture) -> Unit
) {
    val minSpan = MinPinchSpan.toPx()
    val slop = viewConfiguration.touchSlop

    awaitEachGesture {
        val down = awaitFirstDown()
        var primaryId = down.id
        var secondaryId: PointerId? = null
        var previousView = size
        var previousSource = sourceSize(previousView)
        var previousLocks = locks()
        var ownsGesture = false
        var pastSlop = false
        var pendingPan = Offset.Zero
        var pendingZoom = 1f
        var pendingTurn = 0f
        var angle = MagneticAngle(framing().rotationDegrees)

        while (true) {
            val event = awaitPointerEvent()
            if (event.changes.any { it.isConsumed }) break
            var first: PointerInputChange? = null
            var second: PointerInputChange? = null
            var count = 0
            var membershipChanged = false
            for (change in event.changes) {
                if (change.pressed != change.previousPressed) membershipChanged = true
                if (!change.pressed) continue
                count++
                if (first == null) first = change else if (second == null) second = change
            }
            val leading = first ?: break
            // Keep the vector oriented from the same pointer, even if Android reorders the list.
            val a = if (second != null && second.id == primaryId) second else leading
            val b = if (a === leading) second else leading
            val view = size
            val source = sourceSize(view)
            val activeLocks = locks()
            val hasGeometry = view.width > 0 && view.height > 0 && source.width > 0 && source.height > 0
            // A stationary second finger halves the centroid motion. Reserve a pinch before the
            // parent scroll reaches slop on the moving finger, but don't transform until our own slop.
            if (count == 2 && hasGeometry && activeLocks.size < FramingParameter.entries.size) {
                ownsGesture = true
            }
            val rebase = membershipChanged || count > 2 || primaryId != a.id || secondaryId != b?.id ||
                view != previousView || source != previousSource || activeLocks != previousLocks
            if (rebase) {
                primaryId = a.id
                secondaryId = b?.id
                previousView = view
                previousSource = source
                previousLocks = activeLocks
                pastSlop = false
                pendingPan = Offset.Zero
                pendingZoom = 1f
                pendingTurn = 0f
                angle = MagneticAngle(framing().rotationDegrees)
            } else if (hasGeometry) {
                val focus = if (b == null) a.previousPosition else (a.previousPosition + b.previousPosition) / 2f
                val center = if (b == null) a.position else (a.position + b.position) / 2f
                val pan = center - focus
                val unlockedPan = Offset(
                    if (FramingParameter.HORIZONTAL in activeLocks) 0f else pan.x,
                    if (FramingParameter.VERTICAL in activeLocks) 0f else pan.y
                )
                var zoom = 1f
                var turn = 0f
                var radius = 0f
                val maxPan = max(view.width, view.height) * MAX_PAN_STEP_FRACTION
                var validSample = focus.x.isFinite() && focus.y.isFinite() &&
                    pan.getDistanceSquared() <= maxPan * maxPan
                if (b != null) {
                    val before = b.previousPosition - a.previousPosition
                    val after = b.position - a.position
                    val beforeSpan = before.getDistance()
                    val afterSpan = after.getDistance()
                    if (beforeSpan >= minSpan && afterSpan >= minSpan) {
                        val factor = afterSpan / beforeSpan
                        val cross = before.x * after.y - before.y * after.x
                        val dot = before.x * after.x + before.y * after.y
                        val delta = atan2(cross, dot) * DEG_PER_RAD
                        // Drop impossible steps rather than turning bad pinch samples into pan.
                        validSample = validSample &&
                            factor in (1f / MAX_ZOOM_STEP)..MAX_ZOOM_STEP && abs(delta) <= MAX_TURN_STEP
                        radius = beforeSpan * 0.5f
                        if (FramingParameter.ZOOM !in activeLocks) zoom = factor
                        if (FramingParameter.ROTATION !in activeLocks) turn = delta
                    }
                }
                if (!validSample) {
                    pendingPan = Offset.Zero
                    pendingZoom = 1f
                    pendingTurn = 0f
                } else {
                    if (!pastSlop) {
                        pendingPan += unlockedPan
                        if (radius > 0f) {
                            pendingZoom *= zoom
                            pendingTurn += turn
                        } else {
                            pendingZoom = 1f
                            pendingTurn = 0f
                        }
                        pastSlop = pendingPan.getDistance() > slop ||
                            abs(1f - pendingZoom) * radius > slop ||
                            abs(pendingTurn / DEG_PER_RAD) * radius > slop
                    }
                    if (pastSlop) {
                        ownsGesture = true
                        // The mirror is applied after model rotation, so reverse that angle on screen.
                        val rotation = if (turn == 0f) null else {
                            angle.advance(if (framing().mirror) -turn else turn, onSnap)
                        }
                        if (unlockedPan != Offset.Zero || zoom != 1f || rotation != null) {
                            onTransform(PreviewGesture(pan, zoom, rotation, focus, view, source))
                        }
                    }
                }
            }
            if (ownsGesture) {
                for (change in event.changes) {
                    if (change.pressed && change.position != change.previousPosition) change.consume()
                }
            } else if (awaitPointerEvent(PointerEventPass.Final).changes.any { it.isConsumed }) {
                // If the surrounding scroll container claimed the drag, do not steal it later.
                break
            }
        }
    }
}

private class MagneticAngle(initial: Float) {
    private var raw = initial
    private var emitted = initial
    private var heldSnap = FramingState.snapAngle(initial).let { (angle, snapped) ->
        angle.takeIf { snapped && it == initial }
    }

    fun advance(delta: Float, onSnap: () -> Unit): Float? {
        raw += delta
        val oldSnap = heldSnap
        heldSnap = if (oldSnap != null && FramingState.angularDistance(raw, oldSnap) <= SNAP_RELEASE_DEGREES) {
            oldSnap
        } else {
            val (angle, snapped) = FramingState.snapAngle(raw)
            angle.takeIf { snapped }
        }
        val next = heldSnap ?: FramingState.normalizeRotation(raw)
        if (heldSnap != null && heldSnap != oldSnap) onSnap()
        return if (next == emitted) null else next.also { emitted = it }
    }
}
