package com.artemis.vcam.overlay

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import kotlin.math.roundToInt

internal class OverlayStyle(private val context: Context) {
    enum class Tone { NEUTRAL, TONAL, PRIMARY }

    private data class Palette(
        val surface: Int,
        val neutral: Int,
        val tonal: Int,
        val accent: Int,
        val onAccent: Int,
        val text: Int,
        val muted: Int,
        val outline: Int
    )

    private val palette = resolvePalette()
    val mutedColor get() = palette.muted
    val accentColor get() = palette.accent
    val guideColor get() = ColorUtils.setAlphaComponent(palette.muted, 65)

    fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

    fun card(): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(10), dp(8), dp(10), dp(10))
        background = shape(palette.surface, 24, outlined = true)
        elevation = dp(8).toFloat()
        isMotionEventSplittingEnabled = false
    }

    fun row(): LinearLayout = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
    }

    fun label(value: CharSequence = "", size: Float = 13f, strong: Boolean = false): TextView =
        TextView(context).apply {
            text = value
            textSize = size
            setTextColor(if (strong) palette.text else palette.muted)
            if (strong) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }

    fun button(
        value: CharSequence,
        description: CharSequence? = null,
        size: Float = 14f,
        radius: Int = 13,
        tone: Tone = Tone.NEUTRAL,
        action: () -> Unit
    ): Button = Button(context).apply {
        text = value
        contentDescription = description
        textSize = size
        setAllCaps(false)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        letterSpacing = 0f
        gravity = Gravity.CENTER
        minWidth = dp(48)
        minHeight = dp(48)
        minimumWidth = dp(48)
        minimumHeight = dp(48)
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
        setPadding(dp(4), dp(4), dp(4), dp(4))
        stateListAnimator = null
        backgroundTintList = null
        setOnClickListener { action() }
        paint(this, tone, radius)
    }

    fun paint(button: Button, tone: Tone, radius: Int = 13) {
        val fill = when (tone) {
            Tone.NEUTRAL -> palette.neutral
            Tone.TONAL -> palette.tonal
            Tone.PRIMARY -> palette.accent
        }
        val ink = if (tone == Tone.PRIMARY) palette.onAccent else palette.text
        button.setTextColor(ink)
        button.background = RippleDrawable(
            ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 30)),
            shape(fill, radius),
            null
        )
    }

    fun padBackground(): GradientDrawable = shape(palette.neutral, 15, outlined = true)

    fun tintBackground(): GradientDrawable = shape(palette.neutral, 13)

    private fun shape(color: Int, radius: Int, outlined: Boolean = false) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(color)
        if (outlined) setStroke(dp(1), palette.outline)
    }

    private fun resolvePalette(): Palette {
        val dark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            fun color(id: Int) = ContextCompat.getColor(context, id)
            return if (dark) Palette(
                color(android.R.color.system_neutral1_900), color(android.R.color.system_neutral1_800),
                color(android.R.color.system_accent1_700), color(android.R.color.system_accent1_200),
                color(android.R.color.system_accent1_900), color(android.R.color.system_neutral1_50),
                color(android.R.color.system_neutral2_200), color(android.R.color.system_neutral2_600)
            ) else Palette(
                color(android.R.color.system_neutral1_50), color(android.R.color.system_neutral1_100),
                color(android.R.color.system_accent1_100), color(android.R.color.system_accent1_700),
                Color.WHITE, color(android.R.color.system_neutral1_900),
                color(android.R.color.system_neutral2_700), color(android.R.color.system_neutral2_200)
            )
        }
        return if (dark) Palette(
            0xFF111827.toInt(), 0xFF1E293B.toInt(), 0xFF004D66.toInt(), 0xFF7DD3FC.toInt(),
            0xFF003547.toInt(), 0xFFF1F5F9.toInt(), 0xFFCBD5E1.toInt(), 0xFF475569.toInt()
        ) else Palette(
            0xFFF8FAFC.toInt(), 0xFFE8EEF5.toInt(), 0xFFD6ECFD.toInt(), 0xFF075985.toInt(),
            Color.WHITE, 0xFF172033.toInt(), 0xFF3E4B5E.toInt(), 0xFFBDCAD8.toInt()
        )
    }
}
