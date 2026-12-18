package com.aatorque.stats

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class FuelPopupNavigationTest {
    @Test fun notificationSelectAlwaysAcknowledges() {
        for (key in listOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER))
            assertEquals(FuelPopupNavigation.Target.OK, FuelPopupNavigation.select(true, false, key))
    }
    @Test fun previewCanOperateFocusedCheckbox() {
        assertEquals(FuelPopupNavigation.Target.TOGGLE,
            FuelPopupNavigation.select(true, true, KeyEvent.KEYCODE_DPAD_CENTER))
    }
    @Test fun normalDashboardAndOtherKeysRemainUnchanged() {
        assertNull(FuelPopupNavigation.select(false, false, KeyEvent.KEYCODE_DPAD_CENTER))
        assertNull(FuelPopupNavigation.select(true, false, KeyEvent.KEYCODE_DPAD_LEFT))
    }
}
