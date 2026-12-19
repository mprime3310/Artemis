package com.artemis.vcam.shim.legacy

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Adds "picture stretch" controls (height / width of the picture only) to Open-Vcam's floating overlay.
 * Values live in a private prefs file; the bridge provider hands them to the hooked app, so only the
 * output picture changes, never the app's own preview.
 */
object StretchRows {
    const val PREFS = "ovc_stretch"
    const val KEY_X = "sx"
    const val KEY_Y = "sy"
    private const val STEP = 0.01f
    private const val MIN = 0.20f
    private const val MAX = 3.00f

    private val handler = Handler(Looper.getMainLooper())

    /** Live values read by the bridge provider (same process); persisted in [PREFS]. */
    @Volatile @JvmField var sx = 1f
    @Volatile @JvmField var sy = 1f

    /** Set by the provider every time the hooked app polls; lets the overlay show whether Firefox is syncing. */
    @Volatile @JvmField var lastPollMs = 0L

    private var loaded = false

    @JvmStatic
    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val p = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        sx = p.getFloat(KEY_X, 1f).coerceIn(MIN, MAX)
        sy = p.getFloat(KEY_Y, 1f).coerceIn(MIN, MAX)
    }

    private fun save(ctx: Context) {
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat(KEY_X, sx).putFloat(KEY_Y, sy).apply()
    }

    @JvmStatic
    fun addTo(content: LinearLayout) {
        runCatching { build(content) }.onFailure { Log.w("OpenVCam-Stretch", "build failed: ${it.message}") }
    }

    private fun build(content: LinearLayout) {
        val ctx = content.context
        load(ctx)
        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).roundToInt()
        fun pct(v: Float) = "${(v * 100).roundToInt()}%"

        fun block(v: View, top: Int) = content.addView(
            v, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(top) }
        )

        fun fill(color: Int) = GradientDrawable().apply { cornerRadius = dp(13).toFloat(); setColor(color) }

        // Same construction as the overlay's own buttons: click listener + press-and-hold repeat.
        fun repeatButton(text: String, action: () -> Unit): Button = Button(ctx).apply {
            this.text = text
            isAllCaps = false
            textSize = 15f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            minWidth = dp(48); minHeight = dp(48); minimumWidth = dp(48); minimumHeight = dp(48)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            stateListAnimator = null
            backgroundTintList = null
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_pressed), fill(0xFF7A7A7A.toInt()))
                addState(intArrayOf(), fill(0xFF4A4A4A.toInt()))
            }
            isClickable = true
            setOnClickListener { action() }
            val repeat = object : Runnable {
                override fun run() {
                    if (!isAttachedToWindow || !isShown || !isPressed) return
                    action()
                    handler.postDelayed(this, 60L)
                }
            }
            setOnLongClickListener {
                action()
                if (isPressed) handler.postDelayed(repeat, 60L)
                true
            }
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    handler.removeCallbacks(repeat)
                }
                false
            }
        }

        val title = TextView(ctx).apply {
            setTextColor(0xFFDDDDDD.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }
        fun syncLabel(): String {
            val age = android.os.SystemClock.elapsedRealtime() - lastPollMs
            return if (lastPollMs != 0L && age < 2500L) "Firefox: live" else "Firefox: not syncing"
        }
        fun refreshTitle() { title.text = "Picture stretch (image only) • ${syncLabel()}" }
        refreshTitle()
        val ticker = object : Runnable {
            override fun run() {
                if (!title.isAttachedToWindow) return
                refreshTitle()
                handler.postDelayed(this, 500L)
            }
        }
        title.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { handler.post(ticker) }
            override fun onViewDetachedFromWindow(v: View) { handler.removeCallbacks(ticker) }
        })
        block(title, 12)

        val readouts = mutableListOf<Pair<TextView, () -> String>>()
        fun axisRow(label: String, getV: () -> Float, setV: (Float) -> Unit) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; layoutDirection = View.LAYOUT_DIRECTION_LTR; gravity = Gravity.CENTER_VERTICAL }
            val readout = TextView(ctx).apply {
                gravity = Gravity.CENTER
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            }
            val show = { "$label ${pct(getV())}" }
            readout.text = show()
            readouts.add(readout to show)
            fun change(delta: Float) { setV((getV() + delta).coerceIn(MIN, MAX)); save(ctx); readout.text = show() }
            val minus = repeatButton("$label −") { change(-STEP) }
            val plus = repeatButton("$label +") { change(STEP) }
            row.addView(minus, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(readout, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f))
            row.addView(plus, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(4) })
            block(row, 4)
        }
        axisRow("H", { sy }) { sy = it }   // height of the picture
        axisRow("W", { sx }) { sx = it }   // width (length) of the picture

        val reset = repeatButton("Reset stretch") {
            sx = 1f; sy = 1f; save(ctx)
            readouts.forEach { (tv, show) -> tv.text = show() }
        }
        block(reset, 4)
    }
}
