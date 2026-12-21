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
    private var currentMph: Int? = null
    private var originalWidth = 0

    init { contentDescription = "Posted speed limit unavailable" }

    fun setLimit(mph: Int?, unavailable: Boolean = false, osmFallback: Boolean = false, sourcesDisagree: Boolean = false, currentSpeed: Int? = null) {
        val warning = mph == null && unavailable
        val amber = mph != null && sourcesDisagree
        val blue = mph != null && osmFallback && !amber
        val speed = currentSpeed.takeIf { mph != null }
        if (limit == mph && dataUnavailable == warning && fallback == blue && disagreement == amber && currentMph == speed) return
        currentMph = speed
        limit = mph
        dataUnavailable = warning
        fallback = blue
        disagreement = amber
        contentDescription = when {
            warning -> "Road speed limit data unavailable"
            mph == null -> "Posted speed limit unknown"
            else -> "Posted speed limit $mph miles per hour, " + if (disagreement) "sources disagree, lower limit selected" else if (fallback) "OSM only" else "official state data"
        }
        if (speed != null) contentDescription = "$contentDescription; current speed $speed miles per hour"
        resizeForSpeed()
        invalidate()
    }

    private fun labelSize(label: String, w: Float, h: Float): Float {
        paint.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        paint.textSize = h * .62f
        val measured = paint.measureText(label)
        if (measured > w * .78f) paint.textSize *= w * .78f / measured
        return paint.textSize
    }

    private fun resizeForSpeed() {
        val params = layoutParams ?: return
        if (originalWidth == 0) originalWidth = params.width
        if (originalWidth <= 0 || params.height <= 0) return
        val base = originalWidth.toFloat()
        val extra = currentMph?.let {
            labelSize(limit.toString(), base, params.height.toFloat())
            maxOf(originalWidth, kotlin.math.ceil(paint.measureText(it.toString()) + base * .22f).toInt())
        } ?: 0
        val desired = originalWidth + extra
        if (params.width != desired) {
            params.width = desired
            layoutParams = params
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = (if (originalWidth > 0) originalWidth else width).toFloat()
        val extra = width.toFloat() - w
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        val edge = w * 0.075f
        paint.style = Paint.Style.FILL
        paint.color = if (dataUnavailable) Color.rgb(255, 204, 80) else Color.WHITE
        rect.set(0f, 0f, width.toFloat(), h)
        canvas.drawRoundRect(rect, w * .10f, w * .10f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = w * .035f
        paint.color = when {
            disagreement -> Color.rgb(229, 163, 40)
            fallback -> Color.rgb(141, 188, 232)
            else -> Color.BLACK
        }
        rect.set(extra + edge, edge, extra + w - edge, h - edge)
        canvas.drawRoundRect(rect, w * .06f, w * .06f, paint)
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        paint.textAlign = Paint.Align.CENTER
        val label = limit?.toString() ?: if (dataUnavailable) "!" else "--"
        val numberSize = labelSize(label, w, h)
        val baseline = h / 2f - (paint.ascent() + paint.descent()) / 2f
        canvas.drawText(label, extra + w / 2f, baseline, paint)
        currentMph?.takeIf { extra > 0f }?.let {
            paint.color = Color.rgb(198, 40, 40)
            paint.textSize = numberSize
            canvas.drawText(it.toString(), extra / 2f, baseline - h * .15f, paint)
            paint.color = Color.BLACK
            paint.textSize = h * .20f
            canvas.drawText("mph", extra / 2f, h * .91f - paint.descent(), paint)
        }
    }
}
