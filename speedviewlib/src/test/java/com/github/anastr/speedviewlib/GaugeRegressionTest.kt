package com.github.anastr.speedviewlib

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Exercise actual library views and protected geometry APIs on Android 12,
 * without requiring a physical phone. Disable random needle tremble.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31], manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GaugeRegressionTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val tolerance = 0.001f

    private class Dial(context: Context) : ImageSpeedometer(context) {
        fun angleFor(value: Float) = getDegreeAtSpeed(value)
        fun valueFor(angle: Float) = getSpeedAtDegree(angle)
        fun drawnAngle() = degree
    }

    private class Ray(context: Context) : RaySpeedometer(context) {
        fun drawnAngle() = degree
    }

    private fun dial(min: Float = 0f, max: Float = 100f) = Dial(context).apply {
        withTremble = false
        setMinMaxSpeed(min, max)
        setStartEndDegree(135, 405)
    }

    private fun ray(min: Float, max: Float) = Ray(context).apply {
        withTremble = false
        isWithEffects = false
        setMinMaxSpeed(min, max)
        setStartEndDegree(135, 405)
    }

    private fun render(view: View): Bitmap {
        val dimension = 320
        val spec = View.MeasureSpec.makeMeasureSpec(dimension, View.MeasureSpec.EXACTLY)
        view.measure(spec, spec)
        view.layout(0, 0, dimension, dimension)
        return Bitmap.createBitmap(dimension, dimension, Bitmap.Config.ARGB_8888).also {
            view.draw(Canvas(it))
        }
    }

    private fun assertNotBlank(bitmap: Bitmap) {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        assertTrue("Expected visible pixels from the gauge", pixels.any { (it ushr 24) != 0 })
    }

    @Test fun conventionalScaleAndInverseMapping() {
        val gauge = dial()
        assertEquals(135f, gauge.angleFor(0f), tolerance)
        assertEquals(270f, gauge.angleFor(50f), tolerance)
        assertEquals(405f, gauge.angleFor(100f), tolerance)
        assertEquals(25f, gauge.valueFor(202.5f), tolerance)
        assertEquals(75f, gauge.valueFor(337.5f), tolerance)
    }

    @Test fun clampingAndDirectionFollowConfiguredRange() {
        val gauge = dial(-20f, 60f)
        gauge.setSpeedAt(-100f)
        assertEquals(-20f, gauge.speed, tolerance)
        assertEquals(-20f, gauge.currentSpeed, tolerance)
        assertEquals(0f, gauge.getOffsetSpeed(), tolerance)
        gauge.setSpeedAt(100f)
        assertEquals(60f, gauge.speed, tolerance)
        assertEquals(60f, gauge.currentSpeed, tolerance)
        assertEquals(100f, gauge.getPercentSpeed(), tolerance)
        assertTrue(gauge.isSpeedIncrease)
        gauge.setSpeedAt(0f)
        assertEquals(0f, gauge.currentSpeed, tolerance)
        assertEquals(25f, gauge.getPercentSpeed(), tolerance)
        assertFalse(gauge.isSpeedIncrease)
    }

    @Test fun asymmetricSignedScaleHasNonCenteredZero() {
        val gauge = dial(-20f, 60f)
        assertEquals(135f, gauge.angleFor(-20f), tolerance)
        assertEquals(202.5f, gauge.angleFor(0f), tolerance)
        assertEquals(405f, gauge.angleFor(60f), tolerance)
        assertEquals(0f, gauge.valueFor(202.5f), tolerance)
        gauge.setStartEndDegree(180, 360)
        assertEquals(225f, gauge.angleFor(0f), tolerance)
    }

    @Test fun imageDialDrawsAtNegativeZeroAndPositivePositions() {
        val gauge = dial(-20f, 60f)
        gauge.setSpeedAt(-20f)
        val negative = render(gauge)
        assertEquals(135f, gauge.drawnAngle(), tolerance)
        gauge.setSpeedAt(0f)
        val zero = render(gauge)
        assertEquals(202.5f, gauge.drawnAngle(), tolerance)
        gauge.setSpeedAt(60f)
        val positive = render(gauge)
        assertEquals(405f, gauge.drawnAngle(), tolerance)
        for (bitmap in listOf(negative, zero, positive)) assertNotBlank(bitmap)
        assertFalse(negative.sameAs(zero))
        assertFalse(zero.sameAs(positive))
    }

    @Test fun rayUsesMinimumByDefaultAndExplicitZeroForSignedRange() {
        val gauge = ray(-20f, 60f)
        assertEquals(135f, gauge.getRayStartDegree(), tolerance)
        gauge.rayStartSpeed = 0f
        assertEquals(202.5f, gauge.getRayStartDegree(), tolerance)
        gauge.setSpeedAt(-20f)
        val negative = render(gauge)
        assertEquals(135f, gauge.drawnAngle(), tolerance)
        gauge.setSpeedAt(0f)
        val zero = render(gauge)
        assertEquals(202.5f, gauge.drawnAngle(), tolerance)
        gauge.setSpeedAt(60f)
        val positive = render(gauge)
        assertEquals(405f, gauge.drawnAngle(), tolerance)
        for (bitmap in listOf(negative, zero, positive)) assertNotBlank(bitmap)
        assertFalse(negative.sameAs(zero))
        assertFalse(zero.sameAs(positive))
        gauge.rayStartSpeed = null
        assertEquals(135f, gauge.getRayStartDegree(), tolerance)
    }

    @Test fun elevenMajorTicksAndCustomOffsets() {
        val gauge = dial()
        gauge.tickNumber = 11
        assertEquals(11, gauge.ticks.size)
        for (i in 0..10) assertEquals(i / 10f, gauge.ticks[i], tolerance)
        gauge.ticks = listOf(0f, 0.2f, 0.5f, 0.95f, 1f)
        assertEquals(listOf(0f, 0.2f, 0.5f, 0.95f, 1f), gauge.ticks)
        gauge.tickNumber = 1
        assertEquals(listOf(0f), gauge.ticks)
        gauge.tickNumber = 0
        assertTrue(gauge.ticks.isEmpty())
    }

    @Test fun invalidRangesSweepsAndTicksAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { dial().setMinMaxSpeed(20f, 20f) }
        assertThrows(IllegalArgumentException::class.java) { dial().setMinMaxSpeed(20f, 10f) }
        assertThrows(IllegalArgumentException::class.java) { dial().setStartEndDegree(135, 496) }
        assertThrows(IllegalArgumentException::class.java) { dial().tickNumber = -1 }
        assertThrows(IllegalArgumentException::class.java) { dial().ticks = listOf(-0.1f, 1f) }
    }
}
