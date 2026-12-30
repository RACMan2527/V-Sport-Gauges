package com.aatorque.prefs

import android.content.ComponentName
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.drawable.DrawableCompat
import androidx.lifecycle.lifecycleScope
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import com.aatorque.stats.R
import com.aatorque.stats.PidCatalogService
import com.aatorque.stats.VirtualPid
import kotlinx.coroutines.launch
import timber.log.Timber

class SettingsDashboard : PreferenceFragmentCompat() {

    lateinit var performanceTitle: EditTextPreference
    lateinit var mainCat: PreferenceCategory
    lateinit var optionsCat: PreferenceCategory

    val clockText = arrayOf(
        R.string.pref_leftclock,
        R.string.pref_centerclock,
        R.string.pref_rightclock,
    )
    var mBound = false

    var catalogConnection = object : ServiceConnection {
        override fun onServiceConnected(className: ComponentName, service: IBinder) {
            mBound = true
            val telemetryService = (service as PidCatalogService.LocalBinder).getService()
            telemetryService.loadPidInformation(false) { pids ->
                activity?.let {
                    it.runOnUiThread {
                    mainCat.title = "Layout"
                        val dbIndex = dashboardIndex()
                        lifecycleScope.launch {
                            requireContext().dataStore.data.collect { userPreference ->
                                val screen = userPreference.getScreens(dbIndex)
                                performanceTitle.text = screen.title
                            performanceTitle.title = "Dashboard title"
                            optionsCat.removeAll()
                            val views = findPreference<PreferenceCategory>("readouts")!!
                            val bar = findPreference<PreferenceCategory>("bar")!!
                            views.removeAll()
                            bar.removeAll()
                                val sources = arrayOf(screen.gaugesList, screen.displaysList)
                                val texts = arrayOf(
                                    clockText.map(requireContext()::getString),
                                    (1..4).map {
                                        resources.getString(R.string.pref_view, it)
                                    }
                                )
                                arrayOf("clock", "display").forEachIndexed { i, type ->
                                    sources[i].forEachIndexed { j, screen ->
                                    (if (i == 0) optionsCat else views).addPreference(
                                            Preference(requireContext()).also {
                                                it.key = "${type}_${dbIndex}_${j}"
                                                it.summary = VirtualPid.find(screen.pid)?.name
                                                    ?: pids.firstOrNull { pid ->
                                                        "torque_${pid.first}" == screen.pid
                                                    }?.second?.get(0) ?: ""
                                            it.title = if (i == 0) listOf("Left gauge","Center gauge","Right gauge").getOrNull(j) ?: texts[i][j] else texts[i][j]
                                            it.vsRow(if(i == 0) R.drawable.vs_gauge else R.drawable.vs_hash,true)
                                                it.fragment = SettingsPIDFragment::class.java.canonicalName
                                            }
                                        )
                                    }
                                }
                            bar.addPreference(Preference(requireContext()).also {
                                it.vsRow(R.drawable.vs_chartbar,true)
                                    it.key = "horizontal_${dbIndex}_0"
                                    it.title = "Horizontal Gauge"
                                    it.summary = VirtualPid.find(screen.horizontalGauge.pid)?.name
                                        ?: pids.firstOrNull { pid ->
                                            "torque_${pid.first}" == screen.horizontalGauge.pid
                                        }?.second?.get(0) ?: "PID not set"
                                    it.fragment = SettingsPIDFragment::class.java.canonicalName
                                })
                            }
                        }
                    }

                }
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            mBound = false
        }
    }

    fun dashboardIndex(): Int {
        return requireArguments().getCharSequence("prefix")?.split("_")!!.last().toInt()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mBound = PidCatalogService.runStartIntent(requireContext(), catalogConnection)
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.display_setting)
        preferenceScreen.vsStyle()
        mainCat = findPreference("displayCat")!!
        optionsCat = findPreference("displayOptions")!!
        performanceTitle = findPreference("performanceTitle")!!
        performanceTitle.summaryProvider = EditTextPreference.SimpleSummaryProvider.getInstance()
        performanceTitle.setOnPreferenceChangeListener { _, newValue ->
            lifecycleScope.launch {
                requireContext().dataStore.updateData {
                    val screen =
                        it.getScreens(dashboardIndex()).toBuilder().setTitle(newValue as String)
                    return@updateData it.toBuilder().setScreens(dashboardIndex(), screen).build()
                }
            }
            return@setOnPreferenceChangeListener true
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (mBound) {
            try {
                requireActivity().unbindService(catalogConnection)
            } catch (e: IllegalArgumentException) {
                Timber.e("Failed to unbind service", e)
            }
            mBound = false
        }
    }

}