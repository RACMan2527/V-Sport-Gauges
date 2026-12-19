package com.aatorque.stats

import android.view.KeyEvent

/** Route only select keys while the fuel modal is present; other screens keep
 * their existing key handling. Notifications have no secondary control. */
internal object FuelPopupNavigation {
    enum class Target { OK, TOGGLE }
    fun select(visible: Boolean, toggleFocused: Boolean, keyCode: Int): Target? {
        if (!visible || keyCode !in setOf(KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)) return null
        return if (toggleFocused) Target.TOGGLE else Target.OK
    }
}
