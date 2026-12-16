package com.aatorque.stats

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/** Shared visual treatment for dashboard menus and their information panels. */
internal object QuickControlsTheme {
    val ICE = Color.rgb(141, 188, 232)
    val PANEL = Color.rgb(32, 37, 44)
    val ROW = Color.rgb(40, 46, 54)
    val SELECTED = Color.rgb(57, 85, 115)
    val DATA = Color.rgb(32, 47, 63)
    val GREEN = Color.rgb(84, 216, 121)
    val RED = Color.rgb(232, 92, 92)
    val MUTED = Color.rgb(170, 200, 225)
    val YELLOW = Color.rgb(255, 204, 80)

    fun dp(context: Context, n: Int) = (n * context.resources.displayMetrics.density + .5f).toInt()
    fun surface(context: Context, color: Int, radius: Int = 5) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(context, radius).toFloat()
    }
    fun tint(color: Int) = ColorStateList.valueOf(color)

    // One non-interactive child so height-aware menus keep title + rule outside scrolling.
    fun heading(context: Context, title: String) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(context).apply {
            text = title.uppercase(java.util.Locale.ROOT)
            textSize = 24f
            setTextColor(ICE)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding(0, dp(context, 3), 0, dp(context, 5))
        }, LinearLayout.LayoutParams(-1, -2))
        addView(View(context).apply { setBackgroundColor(ICE) },
            LinearLayout.LayoutParams(-1, dp(context, 1).coerceAtLeast(1)))
        setPadding(0, 0, 0, dp(context, 5))
    }

    fun dischargeColor(rate: Double?): Int = when {
        rate == null || !rate.isFinite() || rate < 0 -> MUTED
        rate <= 0.5 -> GREEN
        else -> RED
    }
}
