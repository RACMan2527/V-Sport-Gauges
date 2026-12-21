package com.aatorque.stats

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

internal enum class QuickSliderSpec(val title: String, val minimum: Int, val maximum: Int,
                                    val step: Int, val unit: String, val parentPage: String) {
    POLLING("PID POLLING", 50, 500, 5, " ms", "timing"),
    REFRESH("SCREEN REFRESH", 50, 500, 5, " ms", "timing"),
    AMOUNT("OVERSPEED AMOUNT", 1, 20, 1, " mph", "speedLimit"),
    VOLUME("ALERT VOLUME", 0, 100, 5, "%", "speedLimit"),
    TICK_OFFSET("ROUND TICK OFFSET", -25, 25, 1, " dp", "fonts");

    fun format(value: Int) = (if (this == TICK_OFFSET && value > 0) "+" else "") + value + unit
    fun rotate(value: Int, direction: Int) = minimum +
        QuickMenuNavigation.sliderProgress(value - minimum, direction, maximum - minimum, step)
    fun touch(value: Int) = (minimum + ((value - minimum + step / 2) / step) * step).coerceIn(minimum, maximum)
}

/** Shared visual and interaction behavior; settings are owned by the caller. */
internal class QuickControlSlider(context: Context, val spec: QuickSliderSpec, initial: Int,
                                  onPreview: (Int) -> Unit, onSave: () -> Unit, onCancel: () -> Unit)
    : LinearLayout(context) {
    private fun dp(n: Int) = QuickControlsTheme.dp(context, n)
    val original = initial.coerceIn(spec.minimum, spec.maximum)
    private var updating = false
    private val slider = SeekBar(context)
    private val valueLabel = TextView(context)
    val value: Int get() = spec.minimum + slider.progress

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(dp(28), dp(22), dp(28), dp(20))
        background = QuickControlsTheme.surface(context, QuickControlsTheme.PANEL, 12)
        isClickable = true
        addView(QuickControlsTheme.heading(context, spec.title), LayoutParams(-1, -2))
        valueLabel.apply {
            text = spec.format(original)
            textSize = 27f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(QuickControlsTheme.ICE)
            gravity = Gravity.CENTER
        }
        addView(valueLabel, LayoutParams(-1, -2).apply { topMargin = dp(8) })
        slider.apply {
            max = spec.maximum - spec.minimum
            progress = original - spec.minimum
            progressTintList = QuickControlsTheme.tint(QuickControlsTheme.ICE)
            thumbTintList = QuickControlsTheme.tint(QuickControlsTheme.ICE)
            contentDescription = spec.title
        }
        addView(slider, LayoutParams(-1, -2).apply { topMargin = dp(8) })
        val limits = LinearLayout(context).apply { orientation = HORIZONTAL }
        listOf(spec.minimum, spec.maximum).forEachIndexed { i, n ->
            limits.addView(TextView(context).apply {
                text = spec.format(n)
                textSize = 13f
                setTextColor(QuickControlsTheme.MUTED)
                gravity = if (i == 0) Gravity.START else Gravity.END
            }, LayoutParams(0, -2, 1f))
        }
        addView(limits, LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        val buttons = LinearLayout(context).apply { orientation = HORIZONTAL }
        buttons.addView(QuickControlRow(context, "CANCEL", centered = true).apply {
            setOnClickListener { onCancel() }
        }, LayoutParams(0, -2, 1f).apply { marginEnd = dp(10) })
        buttons.addView(QuickControlRow(context, "SAVE", selected = true, centered = true).apply {
            setOnClickListener { onSave() }
        }, LayoutParams(0, -2, 1f))
        addView(buttons, LayoutParams(-1, -2))
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (updating) return
                val next = if (fromUser) spec.touch(spec.minimum + progress) else spec.minimum + progress
                if (next != spec.minimum + progress) {
                    updating = true
                    slider.progress = next - spec.minimum
                    updating = false
                }
                valueLabel.text = spec.format(next)
                onPreview(next)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
    }

    fun rotate(direction: Int) {
        slider.progress = spec.rotate(value, direction) - spec.minimum
    }
}
