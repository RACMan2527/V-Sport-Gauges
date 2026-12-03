package com.aatorque.stats

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import kotlin.math.cos
import kotlin.math.sin

/** Cadillac source image: 480px square, tick radius 201..217px, 270-degree sweep. */
internal class RoundGaugeTicks(private val count: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeCap = Paint.Cap.BUTT
    }
    private val directions = List(count) {
        val a = Math.toRadians(-135.0 + 270.0 * it / (count - 1))
        sin(a).toFloat() to -cos(a).toFloat()
    }

    override fun draw(canvas: Canvas) {
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        val sx = bounds.width() / 480f
        val sy = bounds.height() / 480f
        paint.strokeWidth = 4f * minOf(sx, sy)
        for ((x, y) in directions) {
            canvas.drawLine(cx + x * 201f * sx, cy + y * 201f * sy,
                cx + x * 217f * sx, cy + y * 217f * sy, paint)
        }
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha; invalidateSelf() }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter; invalidateSelf() }
    @Deprecated("Deprecated in Android")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
