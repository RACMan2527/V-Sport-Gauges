package com.aatorque.stats

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View

/** Compact posted speed sign. Never substitutes an inferred limit for an unknown value. */
class PostedSpeedSignView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var limit: Int? = null
    private var dataUnavailable = false
    private var fallback = false
    private var disagreement = false

    init { contentDescription = "Posted speed limit unavailable" }

    fun setLimit(mph: Int?, unavailable: Boolean = false, osmFallback: Boolean = false, sourcesDisagree: Boolean = false) {
        val warning = mph == null && unavailable
        val amber = mph != null && sourcesDisagree
        val blue = mph != null && osmFallback && !amber
        if (limit == mph && dataUnavailable == warning && fallback == blue && disagreement == amber) return
        limit = mph
        dataUnavailable = warning
        fallback = blue
        disagreement = amber
        contentDescription = when {
            warning -> "Road speed limit data unavailable"
            mph == null -> "Posted speed limit unknown"
            else -> "Posted speed limit $mph miles per hour, " + if (disagreement) "sources disagree, lower limit selected" else if (fallback) "OSM only" else "official state data"
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        val edge = w * 0.075f
        paint.style = Paint.Style.FILL
        paint.color = if (dataUnavailable) Color.rgb(255, 204, 80) else Color.WHITE
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, w * .10f, w * .10f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = w * .035f
        paint.color = when {
            disagreement -> Color.rgb(229, 163, 40)
            fallback -> Color.rgb(141, 188, 232)
            else -> Color.BLACK
        }
        rect.set(edge, edge, w - edge, h - edge)
        canvas.drawRoundRect(rect, w * .06f, w * .06f, paint)
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        paint.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = h * .62f
        val label = limit?.toString() ?: if (dataUnavailable) "!" else "--"
        val measured = paint.measureText(label)
        if (measured > w * .78f) paint.textSize *= w * .78f / measured
        canvas.drawText(label, w / 2f, h / 2f - (paint.ascent() + paint.descent()) / 2f, paint)
    }
}
