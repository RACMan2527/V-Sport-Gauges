package com.aatorque.prefs

import android.content.Intent
import android.graphics.Color
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.CheckBoxPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.aatorque.stats.RoadDataSettings
import com.aatorque.stats.RoadDataManager
import kotlinx.coroutines.flow.collect
import com.aatorque.stats.RoadDataStatus
import com.aatorque.stats.RoadDatabaseProbe
import com.aatorque.stats.RoadDataStorage
import com.aatorque.stats.PublicDocuments
import com.aatorque.stats.DiagnosticLog
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import java.util.Locale

class RoadDataSettingsFragment : PreferenceFragmentCompat() {
    private lateinit var storage: Preference
    private val statuses = mutableMapOf<String, Preference>()
    private val updates = mutableMapOf<String, Preference>()
    private val stateOptions = mutableMapOf<String, CheckBoxPreference>()
    private lateinit var autoOption: CheckBoxPreference
    private lateinit var intervalOption: ListPreference

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val context = requireContext()
        preferenceScreen = preferenceManager.createPreferenceScreen(context)
        fun add(titleText: String, detail: String = "") = Preference(context).apply {
            title = titleText; summary = detail; isPersistent = false
            preferenceScreen.addPreference(this)
        }
        preferenceScreen.addPreference(Preference(context).apply {
            key = "speedLimitSettings"
            title = "Speed Limit"
            summary = "Display and overspeed notification"
            fragment = SpeedLimitSettingsFragment::class.java.name
            isPersistent = false
        })
        storage = add("Road database storage access")
        storage.setOnPreferenceClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                DiagnosticLog.event("ROAD_DATABASE_PERMISSION_REQUEST", "source=settings")
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + context.packageName)))
                } catch (_: android.content.ActivityNotFoundException) {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            }
            true
        }
        preferenceScreen.addPreference(CheckBoxPreference(context).apply {
            title = "Delaware (DelDOT)"
            stateOptions["DE"] = this
            isPersistent = false
            isChecked = RoadDataSettings.enabled(context, "DE")
            setOnPreferenceChangeListener { _, value ->
                RoadDataSettings.setEnabled(context, "DE", value as Boolean)
                RoadDataManager.refresh()
                true
            }
        })
        preferenceScreen.addPreference(CheckBoxPreference(context).apply {
            title = "Pennsylvania (PennDOT)"
            stateOptions["PA"] = this
            summary = "Download and use official road data"
            isPersistent = false
            isChecked = RoadDataSettings.enabled(context, "PA")
            setOnPreferenceChangeListener { _, value ->
                RoadDataSettings.setEnabled(context, "PA", value as Boolean)
                RoadDataManager.refresh()
                true
            }
        })
        preferenceScreen.addPreference(CheckBoxPreference(context).apply {
            title = "Maryland (MDOT SHA)"
            stateOptions["MD"] = this
            summary = "Download and use official road data"
            isPersistent = false
            isChecked = RoadDataSettings.enabled(context, "MD")
            setOnPreferenceChangeListener { _, value ->
                RoadDataSettings.setEnabled(context, "MD", value as Boolean)
                RoadDataManager.refresh()
                true
            }
        })
        preferenceScreen.addPreference(CheckBoxPreference(context).apply {
            title = "Automatic updates"; isPersistent = false
            autoOption = this
            isChecked = RoadDataSettings.auto(context)
            setOnPreferenceChangeListener { _, value ->
                RoadDataSettings.setAuto(context, value as Boolean); RoadDataManager.refresh(); true
            }
        })
        preferenceScreen.addPreference(ListPreference(context).apply {
            title = "Update interval"; isPersistent = false
            intervalOption = this
            entries = arrayOf("1 day", "3 days", "7 days", "14 days", "30 days")
            entryValues = arrayOf("1", "3", "7", "14", "30")
            value = RoadDataSettings.intervalDays(context).toString()
            summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
            setOnPreferenceChangeListener { _, newValue ->
                RoadDataSettings.setIntervalDays(context, (newValue as String).toInt()); true
            }
        })
        for ((code, name) in listOf("DE" to "Delaware", "PA" to "Pennsylvania", "MD" to "Maryland")) {
            statuses[code] = add("$name database")
            updates[code] = add("Update $name now", "Download $name immediately").apply {
                setOnPreferenceClickListener { RoadDataManager.refresh(manual = true, state = code); true }
            }
        }
    }

    override fun onViewCreated(view: android.view.View, savedInstanceState: Bundle?) {
        preferenceScreen.vsStyle()
        super.onViewCreated(view, savedInstanceState)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                RoadDataStatus.states.collect { states -> states.values.forEach { render(it) } }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        syncOptionsFromStorage()
        storage.summary = if (RoadDataStorage.hasAccess()) "Granted" else "Tap to grant all files access"
        RoadDataManager.refresh()
        RoadDataStatus.states.value.values.forEach { render(it) }
    }

    internal fun syncOptionsFromStorage() {
        val context = context ?: return
        stateOptions.forEach { (code, option) -> option.isChecked = RoadDataSettings.enabled(context, code) }
        if (::autoOption.isInitialized) autoOption.isChecked = RoadDataSettings.auto(context)
        if (::intervalOption.isInitialized) intervalOption.value = RoadDataSettings.intervalDays(context).toString()
    }

    private fun render(state: RoadDataStatus.State) {
        fun date(ms: Long) = if (ms > 0) DateFormat.getDateTimeInstance().format(Date(ms)) else "—"
        fun size(bytes: Long) = if (bytes < 0) "—" else String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
        updates[state.state]?.isEnabled = RoadDataStorage.hasAccess() && PublicDocuments.hasFolderAccess(requireContext()) &&
            RoadDataSettings.enabled(requireContext(), state.state) &&
            state.indicator != RoadDataStatus.Indicator.ACTIVE
        val summary = SpannableStringBuilder(buildString {
            append(state.phase)
            if (state.total > 0) append(" · ${state.fetched}/${state.total} records")
            if (state.skipped > 0) append("\nSkipped: ${state.skipped} · Missing geometry: ${state.missingGeometry}")
            append("\nDatabase: ${size(state.bytes)} · Free: ${size(state.availableBytes)}")
            append("\nLast checked: ${date(state.checked)}")
            append("\nLast downloaded: ${date(state.downloaded)}")
            append("\nLast content change: ${date(state.changed)}")
            if (state.elapsedMs > 0) append("\nElapsed: ${state.elapsedMs / 1000}s")
            state.error?.let { append("\n").append(it) }
        })
        RoadDatabaseProbe.coordinates(state.state)?.let { coordinates ->
            val reference = state.reference
            val (label, color) = when (reference?.outcome) {
                RoadDatabaseProbe.Outcome.BASELINE_MATCH ->
                    "Reference passed · ${reference.mph} mph" to Color.rgb(102, 187, 106)
                RoadDatabaseProbe.Outcome.MATCH_UNBASELINED ->
                    "Reference lookup OK · ${reference.mph} mph (unconfirmed)" to Color.rgb(255, 193, 7)
                RoadDatabaseProbe.Outcome.BASELINE_CHANGED ->
                    "Reference changed · ${reference.mph} mph (expected ${reference.baselineMph})" to Color.rgb(255, 193, 7)
                RoadDatabaseProbe.Outcome.NO_MATCH ->
                    "Reference lookup failed" to Color.rgb(239, 83, 80)
                null -> "Reference verification pending" to null
            }
            summary.append("\n")
            val start = summary.length
            summary.append(label)
            if (color != null) summary.setSpan(ForegroundColorSpan(color), start,
                summary.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            summary.append("\n").append(coordinates)
            if (state.state == "MD") summary.append("\nBaseline: 35 mph (official source; sign unverified)")
            if (reference != null) {
                summary.append("\nVerified: ").append(date(reference.checkedAt))
                val raw = reference.recordUpdated
                val updated = if (state.state == "DE") raw?.toLongOrNull()?.takeIf { it > 0 }?.let { date(it) } else raw
                summary.append("\nRecord updated: ").append(updated ?: "Unknown")
                summary.append("\nOSM: ").append(reference.osm.match?.mph?.let { "${kotlin.math.round(it).toInt()} mph" } ?: "—")
                    .append(" · ").append(reference.osm.status.replace('_', ' '))
                if (reference.osm.checkedAt > 0) summary.append(" · ").append(date(reference.osm.checkedAt))
                summary.append("\nSelected: ").append(reference.selectedMph?.let { "$it mph" } ?: "—")
                    .append(" · ").append(reference.comparison.replace('_',' '))
            }
        }
        statuses[state.state]?.summary = summary
    }
}
