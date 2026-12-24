package com.aatorque.stats

import android.graphics.Color
import android.widget.FrameLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class PostedSpeedSignViewTest {
    @Test fun thickerStrokePreservesOriginalWhiteEdge() {
        val w = 100f
        val stroke = PostedSpeedSignView.borderWidth(w)
        assertEquals(6f, stroke, 0.01f)
        assertEquals(5.75f, PostedSpeedSignView.borderInset(w) - stroke / 2f, 0.01f)
    }

    @Test fun sourceDescriptionChangesWithoutChangingSignSize() {
        val view = PostedSpeedSignView(RuntimeEnvironment.getApplication())
        view.layoutParams = FrameLayout.LayoutParams(40, 48)
        view.setLimit(45, sourcesAgree = true, animateTransition = false)
        assertTrue(view.contentDescription.toString().contains("official state and OSM agree"))
        assertEquals(Color.BLACK, view.insetBorderColor())
        assertEquals(Color.rgb(83, 220, 143), RoadSourcePalette.AGREED)
        view.setLimit(45, osmFallback = true, sourcesDisagree = true, animateTransition = false)
        assertTrue(view.contentDescription.toString().contains("lower limit selected from OSM"))
        assertEquals(RoadSourcePalette.OSM, view.insetBorderColor())
        view.setLimit(45, sourcesDisagree = true, animateTransition = false)
        assertTrue(view.contentDescription.toString().contains("lower limit selected from official state data"))
        assertEquals(RoadSourcePalette.STATE, view.insetBorderColor())
        assertEquals(40, view.layoutParams.width)
        assertEquals(48, view.layoutParams.height)
    }

    @Test fun assumedSignRevealsCurrentSpeedWithoutChangingBaseDimensions() {
        val view = PostedSpeedSignView(RuntimeEnvironment.getApplication())
        view.layoutParams = FrameLayout.LayoutParams(40, 48)
        view.setLimit(25, assumedLimit = true, animateTransition = false)
        assertEquals(RoadSourcePalette.ASSUMED, view.insetBorderColor())
        assertEquals(40, view.layoutParams.width)
        assertEquals(0f, view.revealFraction, 0f)
        view.setLimit(25, currentSpeed = 30, assumedLimit = true, animateTransition = false)
        assertTrue(view.layoutParams.width >= 80)
        assertEquals(48, view.layoutParams.height)
        assertEquals(1f, view.revealFraction, 0f)
        assertTrue(view.contentDescription.toString().contains("Assumed speed limit 25"))
        assertTrue(view.contentDescription.toString().contains("current speed 30"))
        view.setLimit(25, assumedLimit = true, animateTransition = false)
        assertEquals(40, view.layoutParams.width)
        assertEquals(48, view.layoutParams.height)
        assertEquals(0f, view.revealFraction, 0f)
        view.setLimit(null, currentSpeed = 35)
        assertEquals(40, view.layoutParams.width)
        assertEquals(0f, view.revealFraction, 0f)
    }
}
