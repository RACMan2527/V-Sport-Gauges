package com.aatorque.prefs

import com.aatorque.datastore.Display
import com.aatorque.datastore.UserPreference

/** Legacy dashboard import only. Wire identifier 3 was Smooth; never reuse it. */
internal object DashboardImportCompatibility {
    fun normalize(display: Display): Display = if (display.modifierType != 3) display else
        display.toBuilder().setModifierType(2)
            .setModifierWindowSeconds(display.modifierWindowSeconds.takeIf { it in 1..3600 } ?: 2)
            .build()

    fun normalize(preferences: UserPreference): UserPreference {
        val builder = preferences.toBuilder()
        preferences.screensList.forEachIndexed { index, screen ->
            val updated = screen.toBuilder()
            screen.gaugesList.forEachIndexed { i, display -> updated.setGauges(i, normalize(display)) }
            screen.displaysList.forEachIndexed { i, display -> updated.setDisplays(i, normalize(display)) }
            if (screen.hasHorizontalGauge()) updated.setHorizontalGauge(normalize(screen.horizontalGauge))
            builder.setScreens(index, updated)
        }
        if (preferences.hasHorizontalBarDisplay()) builder.setHorizontalBarDisplay(normalize(preferences.horizontalBarDisplay))
        return builder.build()
    }

}
