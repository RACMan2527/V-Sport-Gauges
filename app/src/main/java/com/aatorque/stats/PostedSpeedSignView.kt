package com.aatorque.stats

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator

/** Compact speed sign with an explicitly distinguished assumed-limit display. */
class PostedSpeedSignView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {
    companion object {
        internal fun borderWidth(width: Float) = width * .06f
        internal fun borderInset(width: Float) = width * .0575f + borderWidth(width) / 2f
        internal fun assumedDashIntervals(width: Float) = floatArrayOf(width * .25f, width * .075f)
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val glyphBounds = Rect()
    private var limit: Int? = null
    private var dataUnavailable = false
    private var fallback = false
    private var disagreement = false
    private var agreement = false
    private var assumed = false
    private var dashWidth = 0f
    private var dashedBorder: DashPathEffect? = null
    private var currentMph: Int? = null
    private var originalWidth = 0
    private var renderedMph: Int? = null
    private var revealAnimator: ValueAnimator? = null
    internal var revealFraction = 0f
        private set

    init { contentDescription = "Posted speed limit unavailable" }

    fun setLimit(mph: Int?, unavailable: Boolean = false, osmFallback: Boolean = false, sourcesDisagree: Boolean = false, currentSpeed: Int? = null, animateTransition: Boolean = true, assumedLimit: Boolean = false, sourcesAgree: Boolean = false) {
        val warning = mph == null && unavailable
        val gray = mph != null && assumedLimit
        val conflict = mph != null && sourcesDisagree && !gray
        val match = mph != null && sourcesAgree && !gray && !conflict
        val blue = mph != null && osmFallback && !match && !gray
        val speed = currentSpeed.takeIf { mph != null }
        val canAnimate = animateTransition && mph != null && isAttachedToWindow
        if (!canAnimate && speed == null && (revealFraction != 0f || revealAnimator != null || renderedMph != null)) {
            settleReveal(null)
        }
        if (limit == mph && dataUnavailable == warning && fallback == blue && disagreement == conflict && agreement == match && assumed == gray && currentMph == speed) return
        val wasShowing = currentMph != null
        currentMph = speed
        limit = mph
        dataUnavailable = warning
        fallback = blue
        disagreement = conflict
        agreement = match
        assumed = gray
        contentDescription = when {
            warning -> "Road speed limit data unavailable"
            mph == null -> "Posted speed limit unknown"
            assumed -> "Assumed speed limit $mph miles per hour, not a confirmed posted limit"
            else -> "Posted speed limit $mph miles per hour, " + if (agreement) "official state and OSM agree" else if (disagreement) "sources disagree, lower limit selected from " + (if (fallback) "OSM" else "official state data") else if (fallback) "OSM only" else "official state data"
        }
        if (speed != null) contentDescription = "$contentDescription; current speed $speed miles per hour"
        if (speed != null) {
            renderedMph = speed
            reserveWidthForSpeed(speed)
        }
        when {
            !canAnimate -> settleReveal(speed)
            wasShowing != (speed != null) -> animateReveal(speed != null)
        }
        invalidate()
    }

    private fun labelSize(label: String, w: Float, h: Float): Float {
        paint.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
        paint.textSize = h * .62f
        val measured = paint.measureText(label)
        if (measured > w * .78f) paint.textSize *= w * .78f / measured
        return paint.textSize
    }

    // Allocate the extension once, not on every animation frame. The sign remains
    // anchored by its existing end constraint while the canvas reveals to the left.
    private fun reserveWidthForSpeed(speed: Int) {
        val params = layoutParams ?: return
        if (originalWidth == 0) originalWidth = params.width
        if (originalWidth <= 0 || params.height <= 0) return
        val base = originalWidth.toFloat()
        labelSize(limit.toString(), base, params.height.toFloat())
        val digits = paint.measureText(speed.toString()) + base * .22f
        paint.textSize = params.height * .40f
        val label = paint.measureText("MPH") + base * .12f
        val extra = maxOf(originalWidth, kotlin.math.ceil(maxOf(digits,label)).toInt())
        val desired = originalWidth + extra
        // Do not resize on ordinary digit changes or while closing. Grow only if
        // a wider number requires it; release the extra space when fully closed.
        if (params.width < desired) {
            params.width = desired
            layoutParams = params
        }
    }

    private fun cancelReveal() {
        val previous = revealAnimator
        revealAnimator = null
        previous?.cancel()
    }

    private fun settleReveal(speed: Int?) {
        cancelReveal()
        renderedMph = speed
        revealFraction = if (speed == null) 0f else 1f
        if (speed == null) {
            val params = layoutParams
            if (params != null && originalWidth > 0 && params.width != originalWidth) {
                params.width = originalWidth
                layoutParams = params
            }
        } else reserveWidthForSpeed(speed)
        invalidate()
    }

    private fun animateReveal(open: Boolean) {
        cancelReveal()
        val target = if (open) 1f else 0f
        if (revealFraction == target) {
            settleReveal(if (open) currentMph else null)
            return
        }
        val animation = ValueAnimator.ofFloat(revealFraction, target).apply {
            duration = (1000L * kotlin.math.abs(target - revealFraction)).toLong().coerceAtLeast(1L)
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                revealFraction = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (revealAnimator !== animation) return
                    revealAnimator = null
                    settleReveal(if (open) currentMph else null)
                }
            })
        }
        revealAnimator = animation
        animation.start()
    }

    override fun onDetachedFromWindow() {
        settleReveal(currentMph)
        super.onDetachedFromWindow()
    }

    internal fun insetBorderColor(): Int = when {
        limit == null -> Color.BLACK
        assumed -> RoadSourcePalette.ASSUMED
        agreement -> Color.BLACK
        fallback -> RoadSourcePalette.OSM
        else -> RoadSourcePalette.STATE
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = (if (originalWidth > 0) originalWidth else width).toFloat()
        val extra = (width.toFloat() - w).coerceAtLeast(0f)
        val left = extra * (1f - revealFraction)
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        val edge = borderInset(w)
        paint.style = Paint.Style.FILL
        paint.color = if (dataUnavailable) Color.rgb(255, 204, 80) else Color.WHITE
        rect.set(left, 0f, width.toFloat(), h)
        canvas.drawRoundRect(rect, w * .10f, w * .10f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = borderWidth(w)
        paint.color = insetBorderColor()
        rect.set(extra + edge, edge, extra + w - edge, h - edge)
        if (assumed) {
            if (dashedBorder == null || dashWidth != w) {
                dashWidth = w
                dashedBorder = DashPathEffect(assumedDashIntervals(w), 0f)
            }
            paint.pathEffect = dashedBorder
        }
        canvas.drawRoundRect(rect, w * .06f, w * .06f, paint)
        paint.pathEffect = null
        paint.style = Paint.Style.FILL
        paint.color = Color.BLACK
        paint.textAlign = Paint.Align.CENTER
        val label = limit?.toString() ?: if (dataUnavailable) "!" else "--"
        val numberSize = labelSize(label, w, h)
        val baseline = h / 2f - (paint.ascent() + paint.descent()) / 2f
        canvas.drawText(label, extra + w / 2f, baseline, paint)
        renderedMph?.takeIf { extra > 0f && revealFraction > 0f }?.let {
            val saved = canvas.save()
            canvas.clipRect(left, 0f, extra, h)
            val textAlpha = (255 * revealFraction).toInt()
            paint.color = Color.rgb(198, 40, 40)
            paint.alpha = textAlpha
            paint.textSize = numberSize
            val digits = it.toString()
            paint.getTextBounds(digits,0,digits.length,glyphBounds)
            canvas.drawText(digits,extra/2f,h*.29f-(glyphBounds.top+glyphBounds.bottom)/2f,paint)
            paint.color = Color.BLACK
            paint.alpha = textAlpha
            paint.textSize = h * .40f
            paint.getTextBounds("MPH",0,3,glyphBounds)
            canvas.drawText("MPH",extra/2f,h*.79f-(glyphBounds.top+glyphBounds.bottom)/2f,paint)
            paint.alpha = 255
            canvas.restoreToCount(saved)
        }
    }
}
