package com.aatorque.stats

import android.content.Context
import android.view.ViewGroup
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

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
            OverspeedTone.DESCENDING, 30)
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
}
