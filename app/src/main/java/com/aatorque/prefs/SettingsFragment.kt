package com.aatorque.prefs

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import androidx.lifecycle.lifecycleScope
import androidx.preference.SwitchPreferenceCompat
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SeekBarPreference
import com.aatorque.datastore.UserPreference
import com.aatorque.stats.AndroidAutoDisplayController
import com.aatorque.stats.GaugeRefresher
import com.aatorque.stats.R
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.Collections

class SettingsFragment : PreferenceFragmentCompat() {
    lateinit var numScreensPref: EditTextPreference
    lateinit var dashboardsCat: PreferenceCategory
    lateinit var backgroundPref: ImageListPreference
    lateinit var themePref: ImageListPreference
    lateinit var fontPref: ImageListPreference
    lateinit var centerGaugeLargePref: SwitchPreferenceCompat
    lateinit var refreshIntervalPref: SeekBarPreference
    private lateinit var autoLaunchEnabledPref: SwitchPreferenceCompat
    private lateinit var autoLaunchRespectLastPref: SwitchPreferenceCompat
    private var autoLaunchPrefs: android.content.SharedPreferences? = null
    private val autoLaunchPreferenceListener =
        android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (isAdded && (key == AndroidAutoDisplayController.LAUNCH_ENABLED ||
                    key == AndroidAutoDisplayController.LAUNCH_RESPECT_LAST)) {
                syncAutoLaunchPreferences()
            }
        }

    private fun syncAutoLaunchPreferences() {
        val context = requireContext()
        autoLaunchEnabledPref.isChecked = AndroidAutoDisplayController.autoLaunchEnabled(context)
        autoLaunchRespectLastPref.isChecked = AndroidAutoDisplayController.autoLaunchRespectLast(context)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        preferenceManager.sharedPreferencesName = null
        autoLaunchEnabledPref = findPreference("aaAutoLaunchEnabled")!!
        autoLaunchRespectLastPref = findPreference("aaAutoLaunchRespectLastDisplay")!!
        syncAutoLaunchPreferences()
        autoLaunchEnabledPref.setOnPreferenceChangeListener { _, value ->
            AndroidAutoDisplayController.setAutoLaunchEnabled(requireContext(), value as Boolean)
            true
        }
        autoLaunchRespectLastPref.setOnPreferenceChangeListener { _, value ->
            AndroidAutoDisplayController.setAutoLaunchRespectLast(requireContext(), value as Boolean)
            true
        }
        dashboardsCat = findPreference("dashboardsCat")!!
        numScreensPref = findPreference("dashboardCount")!!
        backgroundPref = findPreference("selectedBackground")!!
        themePref = findPreference("selectedTheme")!!
        fontPref = findPreference("selectedFont")!!
        centerGaugeLargePref = findPreference("centerGaugeLarge")!!
        refreshIntervalPref = findPreference("refreshIntervalMs")!!
        themePref.summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
        fontPref.summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
        backgroundPref.summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
        numScreensPref.summaryProvider = EditTextPreference.SimpleSummaryProvider.getInstance()
        numScreensPref.setOnPreferenceChangeListener { _, newValue ->
            val intVal = (newValue as String).toInt()
            if (intVal in 1..10) {
                lifecycleScope.launch {
                    requireContext().dataStore.updateData { currentSettings ->
                        var bldr = currentSettings.toBuilder()
                        if (bldr.screensCount > intVal) {
                            val keeping = bldr.screensList.subList(0, intVal)
                            bldr = bldr.clearScreens().addAllScreens(keeping)
                        } else if (currentSettings.screensCount < intVal) {
                            val newItms = Collections.nCopies(
                                intVal - currentSettings.screensCount,
                                UserPreferenceSerializer.defaultScreen.build()
                            )
                            bldr = bldr.addAllScreens(newItms.toMutableList())
                            Timber.i("${newItms.size} added, ${intVal} specified")
                        }
                        return@updateData bldr.build()
                    }
                }
                return@setOnPreferenceChangeListener true
            }
            return@setOnPreferenceChangeListener false
        }

        themePref.setOnPreferenceChangeListener {
            _, newValue ->
            updateDatastorePref {
                it.setSelectedTheme(newValue as String)
            }
            return@setOnPreferenceChangeListener true
        }
        fontPref.setOnPreferenceChangeListener {
                preference, newValue ->
            updateDatastorePref {
                it.setSelectedFont(newValue as String)
            }
            Timber.i("Setting font $newValue")
            return@setOnPreferenceChangeListener true
        }
        backgroundPref.setOnPreferenceChangeListener {
                preference, newValue ->
            updateDatastorePref {
                it.setSelectedBackground(newValue as String)
            }
            return@setOnPreferenceChangeListener true
        }
        centerGaugeLargePref.setOnPreferenceChangeListener {
                preference, newValue ->
            updateDatastorePref {
                it.setCenterGaugeLarge(newValue as Boolean)
            }
            return@setOnPreferenceChangeListener true
        }
        refreshIntervalPref.setOnPreferenceChangeListener { _, newValue ->
            updateDatastorePref {
                it.setRefreshIntervalMs(newValue as Int)
            }
            return@setOnPreferenceChangeListener true
        }


        numScreensPref.setOnBindEditTextListener {
            it.inputType = InputType.TYPE_CLASS_NUMBER
        }

        lifecycleScope.launch {
            requireContext().dataStore.data.collect {
                themePref.value = it.selectedTheme
                fontPref.value = it.selectedFont
                backgroundPref.value = it.selectedBackground
                centerGaugeLargePref.isChecked = it.centerGaugeLarge
                val refreshInterval =
                    if (it.refreshIntervalMs == 0) 300 else it.refreshIntervalMs
                
                refreshIntervalPref.value = refreshInterval
                GaugeRefresher.REFRESH_INTERVAL = refreshInterval.toLong()

            }
        }
        lifecycleScope.launch {
            requireContext().dataStore.data.distinctUntilChangedBy{
                it.screensList.map { it.title }
            }.collect { userPreference ->
                numScreensPref.text = userPreference.screensCount.toString()
                dashboardsCat.removeAll()
                userPreference.screensList.forEachIndexed {
                        i, screen ->
                    dashboardsCat.addPreference(Preference(requireContext()).also {
                        it.title = "Dashboard " + (i + 1)
                        it.vsRow(R.drawable.vs_layoutdashboard,true)
                        it.key = "dashboard_$i"
                        it.fragment = SettingsDashboard::class.java.canonicalName
                        it.summary = screen.title
                    })
                }
            }
        }
    }

    @OptIn(DelicateCoroutinesApi::class)
    private fun updateDatastorePref(updateBuilder: (obj: UserPreference.Builder) -> UserPreference.Builder) {
        GlobalScope.launch(Dispatchers.IO) {
            requireContext().dataStore.updateData { currentSettings ->
                updateBuilder(currentSettings.toBuilder()).build()
            }
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.settings)
        val page = arguments?.getString("prefix") ?: "dash"
        val visibility = mapOf("dash" to listOf("layoutGroup","dashboardsCat"),
            "look" to listOf("appearanceGroup","timingGroup"), "aa" to listOf("launchGroup"))
        visibility.forEach { (key, groups) ->
            groups.forEach { findPreference<PreferenceCategory>(it)!!.isVisible = key == page }
        }
        preferenceScreen.vsStyle()
        if (page == "aa") {
            val tools = preferenceScreen.section("Developer tools")
            tools.entry("test","Open test screen","Preview Android Auto dimensions",R.drawable.vs_monitorcog,true) {
                (requireActivity() as SettingsActivity).settingsAction(R.id.action_aa_test_screen)
            }
            tools.entry("reset","Reset test screen","Restore test dimensions",R.drawable.vs_rotateccw,true) {
                (requireActivity() as SettingsActivity).settingsAction(R.id.action_reset_test_screen)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        autoLaunchPrefs = requireContext().getSharedPreferences(
            AndroidAutoDisplayController.LAUNCH_PREFS, android.content.Context.MODE_PRIVATE
        ).also { it.registerOnSharedPreferenceChangeListener(autoLaunchPreferenceListener) }
        syncAutoLaunchPreferences()
        (requireActivity() as SettingsActivity).supportActionBar!!.subtitle = null
    }

    override fun onStop() {
        autoLaunchPrefs?.unregisterOnSharedPreferenceChangeListener(autoLaunchPreferenceListener)
        autoLaunchPrefs = null
        super.onStop()
    }

}
