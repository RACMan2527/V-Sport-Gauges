package com.aatorque.prefs

import android.content.SharedPreferences
import android.os.Bundle
import androidx.preference.CheckBoxPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SeekBarPreference
import com.aatorque.stats.OverspeedAudio
import com.aatorque.stats.OverspeedDisplayMode
import com.aatorque.stats.OverspeedSettings
import com.aatorque.stats.OverspeedTone

class SpeedLimitSettingsFragment : PreferenceFragmentCompat() {
    private lateinit var display: CheckBoxPreference
    private lateinit var assumedLimit: CheckBoxPreference
    private lateinit var notification: CheckBoxPreference
    private lateinit var amount: SeekBarPreference
    private lateinit var mode: ListPreference
    private lateinit var tone: ListPreference
    private lateinit var volume: SeekBarPreference
    private var preferences: SharedPreferences? = null
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        if (isAdded) sync()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val ctx = requireContext()
        preferenceScreen = preferenceManager.createPreferenceScreen(ctx)
        fun add(pref: Preference) {
            pref.isPersistent = false
            preferenceScreen.addPreference(pref)
        }
        fun update(change: (OverspeedSettings) -> OverspeedSettings): Boolean {
            OverspeedSettings.save(ctx, change(OverspeedSettings.read(ctx)))
            return true
        }
        display = CheckBoxPreference(ctx).apply {
            title = "Display Speed Limit"
            setOnPreferenceChangeListener { _, value -> update { it.copy(displayLimit = value as Boolean) } }
        }.also(::add)
        assumedLimit = CheckBoxPreference(ctx).apply {
            title = "25 MPH Fallback"
            summary = "Show an assumed limit with a dashed gray border when GPS and road coverage are valid but no limit is available."
            setOnPreferenceChangeListener { _, value -> update { it.copy(assumedLimitEnabled = value as Boolean) } }
        }.also(::add)
        notification = CheckBoxPreference(ctx).apply {
            title = "Overspeed Notification"
            setOnPreferenceChangeListener { _, value -> update { it.copy(notification = value as Boolean) } }
        }.also(::add)
        amount = SeekBarPreference(ctx).apply {
            title = "Overspeed Amount (mph)"
            min = 1
            max = 20
            showSeekBarValue = true
            setOnPreferenceChangeListener { _, value -> update { it.copy(amount = value as Int) } }
        }.also(::add)
        mode = ListPreference(ctx).apply {
            title = "Current Speed When Overspeed"
            entries = OverspeedDisplayMode.values().map { it.label }.toTypedArray()
            entryValues = OverspeedDisplayMode.values().map { it.name }.toTypedArray()
            summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
            setOnPreferenceChangeListener { _, value ->
                update { it.copy(displayMode = OverspeedDisplayMode.valueOf(value as String)) }
            }
        }.also(::add)
        tone = ListPreference(ctx).apply {
            title = "Two-tone Sound"
            entries = OverspeedTone.values().map { it.label }.toTypedArray()
            entryValues = OverspeedTone.values().map { it.name }.toTypedArray()
            summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
            setOnPreferenceChangeListener { _, value ->
                update { it.copy(tone = OverspeedTone.valueOf(value as String)) }
            }
        }.also(::add)
        volume = SeekBarPreference(ctx).apply {
            title = "Notification Volume (%)"
            min = 0
            max = 100
            seekBarIncrement = 10
            showSeekBarValue = true
            setOnPreferenceChangeListener { _, value -> update { it.copy(volume = value as Int) } }
        }.also(::add)
        add(Preference(ctx).apply {
            title = "Test Notification Sound"
            setOnPreferenceClickListener {
                OverspeedAudio.play(ctx, OverspeedSettings.read(ctx), source = "phone_test")
                true
            }
        })
        sync()
    }

    override fun onStart() {
        super.onStart()
        preferences = OverspeedSettings.prefs(requireContext()).also {
            it.registerOnSharedPreferenceChangeListener(listener)
        }
        sync()
    }

    override fun onStop() {
        preferences?.unregisterOnSharedPreferenceChangeListener(listener)
        preferences = null
        super.onStop()
    }

    private fun sync() {
        val settings = OverspeedSettings.read(requireContext())
        display.isChecked = settings.displayLimit
        assumedLimit.isChecked = settings.assumedLimitEnabled
        notification.isChecked = settings.notification
        amount.value = settings.amount
        mode.value = settings.displayMode.name
        tone.value = settings.tone.name
        volume.value = settings.volume
    }
}
