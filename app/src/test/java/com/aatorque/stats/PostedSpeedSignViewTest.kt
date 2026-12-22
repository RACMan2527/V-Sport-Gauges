package com.aatorque.stats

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
    @Test fun assumedSignRevealsCurrentSpeedWithoutChangingBaseDimensions() {
        val view = PostedSpeedSignView(RuntimeEnvironment.getApplication())
        view.layoutParams = FrameLayout.LayoutParams(40, 48)
        view.setLimit(25, assumedLimit = true, animateTransition = false)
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
