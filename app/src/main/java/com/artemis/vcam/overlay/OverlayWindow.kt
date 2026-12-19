package com.artemis.vcam.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.Point
import android.os.Build
import android.util.Log
import android.util.Size
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.roundToInt

/** One touchable overlay window, with a position in the display's usable area. */
@SuppressLint("RtlHardcoded") // Coordinates and drag deltas are physical, including in RTL locales.
internal class OverlayWindow(
    context: Context,
    private val windowManager: WindowManager,
    title: String,
    initialX: Int,
    initialY: Int,
    private val savePosition: (Int, Int) -> Unit
) : FrameLayout(context) {
    private val windowParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.LEFT
        setTitle(title)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            setFitInsetsTypes(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            setFitInsetsIgnoringVisibility(true)
        }
    }
    private var desiredX = initialX
    private var desiredY = initialY
    private var area = Size(1, 1)
    private var maxHeight = 1
    private var added = false
    private val settlePosition = Runnable { place(desiredX, desiredY, height) }

    val windowX: Int get() = windowParams.x
    val windowY: Int get() = windowParams.y

    init {
        clipChildren = false
        clipToPadding = false
    }

    fun show(): Boolean = runCatching {
        windowManager.addView(this, windowParams)
        added = true
    }.onFailure { Log.w(TAG, "Could not add overlay window", it) }.isSuccess

    fun dismiss() {
        removeCallbacks(settlePosition)
        if (!added) return
        added = false
        runCatching { windowManager.removeView(this) }
            .onFailure { Log.w(TAG, "Could not remove overlay window", it) }
    }

    fun fit(available: Size, preferredWidth: Int, heightLimit: Int, heightHint: Int = height) {
        area = available
        val edge = dp(EDGE_DP) * 2
        val width = preferredWidth.coerceAtMost((available.width - edge).coerceAtLeast(1))
        val limit = heightLimit.coerceAtMost((available.height - edge).coerceAtLeast(1))
        val widthChanged = windowParams.width != width
        windowParams.width = width
        if (maxHeight != limit) {
            maxHeight = limit
            requestLayout()
        }
        place(desiredX, desiredY, heightHint, widthChanged)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val bound = when (MeasureSpec.getMode(heightMeasureSpec)) {
            MeasureSpec.UNSPECIFIED -> maxHeight
            else -> minOf(MeasureSpec.getSize(heightMeasureSpec), maxHeight)
        }
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(bound, MeasureSpec.AT_MOST))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        removeCallbacks(settlePosition)
        post(settlePosition)
    }

    private fun place(x: Int, y: Int, contentHeight: Int, force: Boolean = false) {
        fun clamp(value: Int, content: Int, available: Int): Int {
            val last = (available - content).coerceAtLeast(0)
            val margin = minOf(dp(EDGE_DP), last / 2)
            return value.coerceIn(margin, last - margin)
        }
        val nextX = clamp(x, windowParams.width, area.width)
        val nextY = clamp(y, contentHeight.coerceAtMost(maxHeight), area.height)
        if (!force && nextX == windowParams.x && nextY == windowParams.y) return
        windowParams.x = nextX
        windowParams.y = nextY
        if (added) runCatching { windowManager.updateViewLayout(this, windowParams) }
    }

    @SuppressLint("ClickableViewAccessibility") // Only the bubble is a click target; use performClick for it.
    fun makeDraggable(handle: View) {
        val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        var pointerId = -1
        var startX = 0
        var startY = 0
        var downX = 0f
        var downY = 0f
        var dragging = false
        var singleTouch = true

        fun finish(view: View, allowClick: Boolean) {
            if (pointerId == -1) return
            pointerId = -1
            view.isPressed = false
            if (dragging) savePosition(desiredX, desiredY)
            else if (allowClick && singleTouch && view.isClickable) view.performClick()
        }

        handle.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pointerId = event.getPointerId(0)
                    startX = windowX
                    startY = windowY
                    downX = event.rawX
                    downY = event.rawY
                    singleTouch = true
                    dragging = false
                    view.isPressed = view.isClickable
                }
                MotionEvent.ACTION_POINTER_DOWN -> singleTouch = false
                MotionEvent.ACTION_MOVE -> {
                    // rawX/rawY address index 0 on all supported Android versions. Don't hand off a drag.
                    if (event.getPointerId(0) == pointerId) {
                        val dx = (event.rawX - downX).roundToInt()
                        val dy = (event.rawY - downY).roundToInt()
                        if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                            dragging = true
                            view.isPressed = false
                        }
                        if (dragging) {
                            place(startX + dx, startY + dy, height)
                            desiredX = windowX
                            desiredY = windowY
                        }
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    if (event.getPointerId(event.actionIndex) == pointerId) finish(view, false)
                }
                MotionEvent.ACTION_UP -> finish(view, true)
                MotionEvent.ACTION_CANCEL -> finish(view, false)
            }
            true
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).roundToInt()

    companion object {
        private const val TAG = "OpenVCam-Overlay"
        private const val EDGE_DP = 8

        @Suppress("DEPRECATION")
        fun availableSize(context: Context, windowManager: WindowManager): Size {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val metrics = windowManager.currentWindowMetrics
                val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                return Size(
                    (metrics.bounds.width() - insets.left - insets.right).coerceAtLeast(1),
                    (metrics.bounds.height() - insets.top - insets.bottom).coerceAtLeast(1)
                )
            }
            val area = Point().also { windowManager.defaultDisplay.getSize(it) }
            // Legacy Display.getSize may include the status bar; keep clearance before height capping.
            val statusClearance = (24 * context.resources.displayMetrics.density).roundToInt()
            return Size(area.x.coerceAtLeast(1), (area.y - statusClearance).coerceAtLeast(1))
        }
    }
}
