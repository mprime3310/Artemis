package com.artemis.vcam.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/** Relative gesture surface; moving this view's window is handled separately by its title bar. */
@SuppressLint("ClickableViewAccessibility") // Gesture-only surface; the panel has discrete framing buttons.
internal class FramingTouchpadView(
    context: Context,
    guideColor: Int,
    private val onTransform: (panX: Float, panY: Float, zoomFactor: Float, rotation: Float) -> Unit
) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val minSpan = 22f * density
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = guideColor
        strokeWidth = density
    }

    var twistEnabled = false

    private var firstId = NO_POINTER
    private var secondId = NO_POINTER
    private var lastX = 0f
    private var lastY = 0f
    private var lastVectorX = 0f
    private var lastVectorY = 0f
    private var lastSpan = 0f
    private var hasBaseline = false
    private var dragging = false

    init {
        setWillNotDraw(false)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val inset = 12f * density
        val guideWidth = width - 2f * inset
        val guideHeight = height - 2f * inset
        if (guideWidth <= 0f || guideHeight <= 0f) return
        for (i in 1..2) {
            val x = inset + guideWidth * i / 3f
            val y = inset + guideHeight * i / 3f
            canvas.drawLine(x, inset, x, height - inset, guidePaint)
            canvas.drawLine(inset, y, width - inset, y, guidePaint)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        hasBaseline = false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                firstId = event.getPointerId(0)
                secondId = NO_POINTER
                dragging = false
                rebase(event)
            }
            MotionEvent.ACTION_POINTER_DOWN -> rebase(event)
            MotionEvent.ACTION_POINTER_UP -> rebase(event, event.actionIndex)
            MotionEvent.ACTION_MOVE -> if (!readSample(event, applyDelta = true)) rebase(event)
            MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_UP -> {
                firstId = NO_POINTER
                secondId = NO_POINTER
                hasBaseline = false
                dragging = false
            }
            else -> return false
        }
        return true
    }

    private fun rebase(event: MotionEvent, liftedIndex: Int = -1) {
        fun isPresent(id: Int): Boolean = event.findPointerIndex(id).let { it >= 0 && it != liftedIndex }
        // Keep the original pair even if an untracked third finger is added or lifted.
        if (!isPresent(firstId)) {
            firstId = if (isPresent(secondId)) secondId else NO_POINTER
            secondId = NO_POINTER
        } else if (!isPresent(secondId)) {
            secondId = NO_POINTER
        }
        for (i in 0 until event.pointerCount) {
            if (i == liftedIndex) continue
            val id = event.getPointerId(i)
            if (firstId == NO_POINTER) firstId = id
            else if (secondId == NO_POINTER && id != firstId) secondId = id
        }
        hasBaseline = false
        readSample(event, applyDelta = false)
    }

    private fun readSample(event: MotionEvent, applyDelta: Boolean): Boolean {
        val first = event.findPointerIndex(firstId)
        val second = event.findPointerIndex(secondId)
        if (first < 0 || (secondId != NO_POINTER && second < 0)) return false
        val firstX = event.getX(first)
        val firstY = event.getY(first)
        val vectorX = if (second >= 0) event.getX(second) - firstX else 0f
        val vectorY = if (second >= 0) event.getY(second) - firstY else 0f
        val x = firstX + vectorX * 0.5f
        val y = firstY + vectorY * 0.5f
        val span = if (second >= 0) sqrt(vectorX * vectorX + vectorY * vectorY) else 0f
        if (!x.isFinite() || !y.isFinite() || !span.isFinite()) {
            hasBaseline = false
            return true
        }

        if (applyDelta && hasBaseline && width > 0 && height > 0) {
            val dx = x - lastX
            val dy = y - lastY
            if (!dragging && second < 0 && maxOf(abs(dx), abs(dy)) < touchSlop) return true
            dragging = true
            // Don't divide or infer twist from nearly coincident fingers.
            val ratio = if (span >= minSpan && lastSpan >= minSpan) span / lastSpan else 0f
            val validPinch = ratio >= 1f / MAX_SPAN_RATIO && ratio <= MAX_SPAN_RATIO
            val zoomFactor = if (validPinch) ratio else 1f
            val rotation = if (validPinch && twistEnabled) {
                val cross = lastVectorX * vectorY - lastVectorY * vectorX
                val dot = lastVectorX * vectorX + lastVectorY * vectorY
                (atan2(cross, dot) * 57.29578f).takeIf { abs(it) <= 60f } ?: 0f
            } else 0f
            if (dx.isFinite() && dy.isFinite() &&
                (dx != 0f || dy != 0f || zoomFactor != 1f || rotation != 0f)
            ) {
                onTransform(2f * dx / width, 2f * dy / height, zoomFactor, rotation)
            }
        }

        lastX = x
        lastY = y
        lastVectorX = vectorX
        lastVectorY = vectorY
        lastSpan = span
        hasBaseline = true
        return true
    }

    companion object {
        private const val NO_POINTER = -1
        private const val MAX_SPAN_RATIO = 1.4f
    }
}
