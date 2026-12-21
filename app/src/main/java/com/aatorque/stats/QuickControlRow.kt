package com.aatorque.stats

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** One selectable target per menu row, including decorative switches and values. */
internal class QuickControlRow(
    context: Context,
    private val label: String,
    selected: Boolean = false,
    value: String? = null,
    toggle: Boolean? = null,
    submenu: Boolean = false,
    centered: Boolean = false,
    tint: Int = Color.WHITE,
    verticalPadding: Int = 9
) : LinearLayout(context) {
    private fun dp(n: Int) = QuickControlsTheme.dp(context, n)
    private val switchIndicator: ToggleIndicator?
    private val valueText: String? = value

    init {
        require(value == null || toggle == null)
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(verticalPadding), dp(14), dp(verticalPadding))
        background = QuickControlsTheme.surface(context,
            if (selected) QuickControlsTheme.SELECTED else QuickControlsTheme.ROW)
        isClickable = true
        isFocusable = false
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        val hasTrailing = value != null || toggle != null || submenu
        addView(TextView(context).apply {
            text = label
            textSize = 17f
            setTextColor(tint)
            gravity = if (centered && !hasTrailing) Gravity.CENTER else Gravity.CENTER_VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        if (value != null) {
            addView(TextView(context).apply {
                text = value
                textSize = 17f
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                setTextColor(QuickControlsTheme.ICE)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 0.8f).apply { marginStart = dp(8) })
        }
        switchIndicator = toggle?.let { enabled ->
            ToggleIndicator(context, enabled).also {
                addView(it, LayoutParams(dp(42), dp(22)).apply { marginStart = dp(8) })
            }
        }
        if (submenu) {
            addView(TextView(context).apply {
                text = "›"
                textSize = 22f
                includeFontPadding = false
                setTextColor(QuickControlsTheme.ICE)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            })
        }
        updateDescription(toggle)
    }

    private fun updateDescription(toggle: Boolean?) {
        contentDescription = when {
            toggle != null -> "$label, ${if (toggle) "On" else "Off"}"
            valueText != null -> "$label, $valueText"
            else -> label
        }
    }

    fun setToggleState(enabled: Boolean) {
        switchIndicator?.checked = enabled
        updateDescription(enabled)
    }

    private class ToggleIndicator(context: Context, initial: Boolean) : View(context) {
        var checked = initial
            set(value) { field = value; invalidate() }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        init {
            isClickable = false
            isFocusable = false
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            paint.color = if (checked) QuickControlsTheme.GREEN else Color.rgb(88, 97, 107)
            canvas.drawRoundRect(0f, 0f, w, h, h / 2, h / 2, paint)
            paint.color = Color.WHITE
            canvas.drawCircle(if (checked) w - h / 2 else h / 2, h / 2, h * .36f, paint)
        }
    }
}
