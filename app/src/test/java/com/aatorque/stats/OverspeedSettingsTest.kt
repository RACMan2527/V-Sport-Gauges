package com.aatorque.stats

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.view.ViewGroup
import android.widget.FrameLayout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class OverspeedSettingsTest {
    private lateinit var context: Context

    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        OverspeedSettings.prefs(context).edit().clear().commit()
    }

    @Test fun defaultsAndOlderBackup() {
        assertEquals(OverspeedSettings(), OverspeedSettings.read(context))
        OverspeedSettings.restore(context, JSONObject())
        assertEquals(OverspeedSettings(), OverspeedSettings.read(context))
    }

    @Test fun globalSettingsRoundTripAndPartialRestore() {
        val expected = OverspeedSettings(false, false, 7, OverspeedDisplayMode.WITHOUT_DELTA,
            OverspeedTone.DESCENDING, 30, assumedLimitEnabled = false)
        OverspeedSettings.restore(context, expected.toJson())
        assertEquals(expected, OverspeedSettings.read(context))
        OverspeedSettings.restore(context, JSONObject().put("amount", 9))
        assertEquals(expected.copy(amount = 9), OverspeedSettings.read(context))
        OverspeedSettings.restore(context, JSONObject().put("amount", 999).put("displayMode", "BAD"))
        assertEquals(expected.copy(amount = 9), OverspeedSettings.read(context))
    }

    @Test fun signExtendsOnlyItsWidthAndRestoresOriginalDimensions() {
        val sign = PostedSpeedSignView(context)
        sign.layoutParams = ViewGroup.LayoutParams(34, 40)
        sign.setLimit(55)
        assertEquals(34, sign.layoutParams.width)
        sign.setLimit(55, currentSpeed = 60)
        assertTrue(sign.layoutParams.width >= 68)
        assertEquals(40, sign.layoutParams.height)
        assertTrue(sign.contentDescription.toString().contains("current speed 60"))
        sign.setLimit(55, currentSpeed = 105)
        assertTrue(sign.layoutParams.width >= 68)
        sign.setLimit(55, osmFallback = true)
        assertEquals(34, sign.layoutParams.width)
        assertEquals(40, sign.layoutParams.height)
        assertTrue(sign.contentDescription.toString().contains("OSM only"))
        sign.setLimit(null, unavailable = true, currentSpeed = 60)
        assertEquals(34, sign.layoutParams.width)
        assertEquals("Road speed limit data unavailable", sign.contentDescription)
    }

    @Test fun attachedSignAnimatesAndReversesWithoutRestartingForNewDigits() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val host = FrameLayout(activity.get())
            val sign = PostedSpeedSignView(activity.get())
            host.addView(sign, FrameLayout.LayoutParams(34, 40))
            activity.get().setContentView(host)
            assertTrue(sign.isAttachedToWindow)
            fun animation(): ValueAnimator = ReflectionHelpers.getField(sign, "revealAnimator")

            sign.setLimit(55)
            sign.setLimit(55, currentSpeed = 60)
            val opening = animation()
            assertEquals(1000L, opening.duration)
            val expandedWidth = sign.layoutParams.width
            assertTrue(expandedWidth >= 68)
            opening.currentPlayTime = 500L
            val halfway = sign.revealFraction
            assertEquals(.5f, halfway, .02f)
            assertEquals(expandedWidth, sign.layoutParams.width)
            sign.setLimit(55, currentSpeed = 61)
            assertSame(opening, animation())
            assertEquals(halfway, sign.revealFraction, .02f)

            sign.setLimit(55)
            val closing = animation()
            assertNotSame(opening, closing)
            assertEquals(halfway, sign.revealFraction, .02f)
            assertEquals(expandedWidth, sign.layoutParams.width)
            closing.currentPlayTime = closing.duration / 2L
            val partiallyClosed = sign.revealFraction
            assertTrue(partiallyClosed > 0f && partiallyClosed < halfway)
            sign.setLimit(55, currentSpeed = 62)
            val reopening = animation()
            assertEquals(partiallyClosed, sign.revealFraction, .02f)
            reopening.end()
            assertEquals(1f, sign.revealFraction, .001f)
            assertEquals(expandedWidth, sign.layoutParams.width)

            sign.setLimit(55)
            val fullClose = animation()
            assertEquals(1000L, fullClose.duration)
            fullClose.end()
            assertEquals(0f, sign.revealFraction, .001f)
            assertEquals(34, sign.layoutParams.width)
            assertEquals(40, sign.layoutParams.height)
        } finally {
            activity.pause().stop().destroy()
        }
    }

    @Test fun invalidSpeedOrLimitImmediatelyClearsEvenDuringClosing() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup()
        try {
            val host = FrameLayout(activity.get())
            val sign = PostedSpeedSignView(activity.get())
            host.addView(sign, FrameLayout.LayoutParams(34, 40))
            activity.get().setContentView(host)
            sign.setLimit(55, currentSpeed = 60)
            ReflectionHelpers.getField<ValueAnimator>(sign, "revealAnimator").end()
            sign.setLimit(55)
            ReflectionHelpers.getField<ValueAnimator>(sign, "revealAnimator").currentPlayTime = 500L
            assertTrue(sign.revealFraction > 0f)
            sign.setLimit(55, animateTransition = false)
            assertEquals(0f, sign.revealFraction, .001f)
            assertEquals(34, sign.layoutParams.width)
            sign.setLimit(55, currentSpeed = 60)
            ReflectionHelpers.getField<ValueAnimator>(sign, "revealAnimator").currentPlayTime = 500L
            sign.setLimit(null, unavailable = true)
            assertEquals(0f, sign.revealFraction, .001f)
            assertEquals(34, sign.layoutParams.width)
            assertEquals("Road speed limit data unavailable", sign.contentDescription)
        } finally {
            activity.pause().stop().destroy()
        }
    }

    @Test fun fallbackIsDefaultOnAndRoundTripsWithoutOverwritingOlderBackups() {
        assertTrue(OverspeedSettings.read(context).assumedLimitEnabled)
        OverspeedSettings.restore(context, JSONObject().put("assumedLimitEnabled", false))
        assertFalse(OverspeedSettings.read(context).assumedLimitEnabled)
        OverspeedSettings.restore(context, JSONObject().put("notification", false))
        assertFalse(OverspeedSettings.read(context).assumedLimitEnabled)
        assertFalse(OverspeedSettings.read(context).notification)
        OverspeedSettings.restore(context, OverspeedSettings().toJson())
        assertTrue(OverspeedSettings.read(context).assumedLimitEnabled)
        assertTrue(OverspeedSettings.read(context).notification)
    }

    @Test fun assumedSignShowsCurrentSpeedAndRestoresOriginalDimensions() {
        val sign = PostedSpeedSignView(context)
        sign.layoutParams = ViewGroup.LayoutParams(34, 40)
        sign.setLimit(55, currentSpeed = 60)
        assertTrue(sign.layoutParams.width >= 68)
        sign.setLimit(25, currentSpeed = 30, assumedLimit = true)
        assertTrue(sign.layoutParams.width >= 68)
        assertEquals(40, sign.layoutParams.height)
        assertEquals("Assumed speed limit 25 miles per hour, not a confirmed posted limit; current speed 30 miles per hour", sign.contentDescription)
        assertEquals(1f, sign.revealFraction, .001f)
        sign.setLimit(25, assumedLimit = true)
        assertEquals(34, sign.layoutParams.width)
        assertEquals(40, sign.layoutParams.height)
        assertEquals(0f, sign.revealFraction, .001f)
        sign.setLimit(25, osmFallback = true)
        assertTrue(sign.contentDescription.toString().contains("OSM only"))
        sign.setLimit(25)
        assertTrue(sign.contentDescription.toString().contains("official state data"))
        sign.setLimit(null)
        assertEquals("Posted speed limit unknown", sign.contentDescription)
    }

    @Test fun controllerFallbackSuppliesOverspeedAndDeltaAndInvalidGpsClearsTheSign() {
        val controller = SpeedLimitController
        val names = listOf("active", "gpsEligible", "previousPoint", "previousPointMs",
            "missingLimitFixMs", "latestFixMph", "reading")
        val fields = names.associateWith { name ->
            controller.javaClass.getDeclaredField(name).apply { isAccessible = true }
        }
        val saved = fields.mapValues { it.value.get(controller) }
        val areasField = controller.javaClass.getDeclaredField("areas").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        val areas = areasField.get(controller) as ArrayList<OverpassRoadProvider.Area>
        val savedAreas = areas.toList()
        fun set(name: String, value: Any?) = fields.getValue(name).set(controller, value)
        try {
            val now = android.os.SystemClock.elapsedRealtime()
            val point = SpeedLimitRoads.Point(39.0, -75.0)
            set("active", true)
            set("gpsEligible", true)
            set("previousPoint", point)
            set("previousPointMs", now)
            set("missingLimitFixMs", now)
            set("latestFixMph", 30.0)
            set("reading", null)
            areas.clear()
            areas.add(OverpassRoadProvider.Area(38.0, -76.0, 40.0, -74.0, emptyList()))
            assertEquals(25, controller.signState().assumedLimitMph)
            assertNull(controller.signState().reading)
            assertEquals(30.0, controller.signState().currentMph!!, .001)
            assertNull(controller.current()) // never publish assumed as confirmed
            assertEquals(25, controller.currentForDelta(context)?.postedMph)
            assertTrue(controller.currentForDelta(context)?.assumed == true)
            assertTrue(OverspeedPolicy().observe(controller.signState().effectiveLimitMph,
                controller.signState().currentMph, 5, true))
            assertNull(controller.signState(false).assumedLimitMph)
            OverspeedSettings.restore(context, JSONObject().put("assumedLimitEnabled", false))
            assertNull(controller.currentForDelta(context))
            OverspeedSettings.restore(context, JSONObject().put("assumedLimitEnabled", true))
            set("previousPoint", null)
            assertNull(controller.signState().effectiveLimitMph)
            assertNull(controller.currentForDelta(context))
            set("previousPoint", point)

            val confirmed = SpeedLimitController.Reading(35, 0.0, now)
            set("reading", confirmed)
            assertEquals(35, controller.signState().reading?.postedMph)
            assertEquals(confirmed, controller.currentForDelta(context))
            assertNull(controller.signState().assumedLimitMph)
            set("previousPoint", null)
            assertNull(controller.signState().reading)
            assertNull(controller.signState().assumedLimitMph)
            assertFalse(controller.signState().dataUnavailable)
            assertEquals(confirmed, controller.current())
        } finally {
            areas.clear()
            areas.addAll(savedAreas)
            for ((name, value) in saved) set(name, value)
        }
    }

    @Test fun assumedBorderUsesLongerDashesWithoutChangingGap() {
        assertArrayEquals(floatArrayOf(8.5f, 2.55f), PostedSpeedSignView.assumedDashIntervals(34f), .001f)
        assertArrayEquals(floatArrayOf(17f, 5.1f), PostedSpeedSignView.assumedDashIntervals(68f), .001f)
    }
}
