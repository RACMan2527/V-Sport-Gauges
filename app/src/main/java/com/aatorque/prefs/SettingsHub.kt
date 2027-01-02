package com.aatorque.prefs

import android.os.Bundle
import android.os.SystemClock
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import androidx.preference.*
import com.aatorque.stats.AplStatus
import com.aatorque.stats.BuildConfig
import com.aatorque.stats.NativeConnection
import com.aatorque.stats.NativeFeed
import com.aatorque.stats.LevelMateForeground
import com.aatorque.stats.R

internal fun Preference.vsRow(symbol: Int, arrow: Boolean = false) {
    layoutResource = if (this is SeekBarPreference) R.layout.vs_interval else R.layout.vs_setting
    if (symbol != 0) setIcon(symbol)
    if (arrow) widgetLayoutResource = R.layout.vs_arrow
}

internal fun PreferenceGroup.vsStyle() {
    for (i in 0 until preferenceCount) {
        val p = getPreference(i)
        if (p is PreferenceCategory) {
            p.layoutResource = R.layout.vs_section
            p.vsStyle()
            continue
        }
        val symbol = when (p.key) {
            "selectedTheme" -> R.drawable.vs_palette
            "selectedFont","label","performanceTitle","showLabel" -> R.drawable.vs_type
            "selectedBackground","image" -> R.drawable.vs_image
            "dashboardCount" -> R.drawable.vs_panelstopleft
            "centerGaugeLarge" -> R.drawable.vs_maximize
            "refreshIntervalMs","modifierWindow" -> R.drawable.vs_timer
            "aaAutoLaunchEnabled","enabled" -> R.drawable.vs_power
            "aaAutoLaunchRespectLastDisplay" -> R.drawable.vs_monitor
            "pidList" -> R.drawable.vs_activity
            "indicatorColor" -> R.drawable.vs_bell
            "wholeNumbers","scaleLabelCount" -> R.drawable.vs_hash
            "maxMarksActive" -> R.drawable.vs_bookmark
            "allTimePeakActive" -> R.drawable.vs_trophy
            "allTimePeakValue" -> R.drawable.vs_pencil
            "centerZero","centerValue" -> R.drawable.vs_crosshair
            "maxValue" -> R.drawable.vs_arrowup
            "minValue" -> R.drawable.vs_arrowdown
            "unit","ticksActive","scaleTickCount" -> R.drawable.vs_ruler
            "highVisActive" -> R.drawable.vs_gauge
            "runcustomScript","customScript" -> R.drawable.vs_codexml
            "chartColor" -> 0
            "modifierEnabled","modifierType" -> R.drawable.vs_slidershorizontal
            else -> R.drawable.vs_database
        }
        p.vsRow(symbol, p.fragment != null || (p is DialogPreference && p.widgetLayoutResource == 0))
    }
}

internal fun PreferenceGroup.section(label: String) = PreferenceCategory(context).also {
    it.title = label
    it.layoutResource = R.layout.vs_section
    addPreference(it)
}

internal fun PreferenceGroup.entry(id: String, label: String, detail: String, symbol: Int,
                                    navigate: Boolean = false, action: (() -> Unit)? = null) =
    Preference(context).also { row ->
        row.key = id
        row.isPersistent = false
        row.title = label
        row.summary = detail
        row.isSelectable = action != null || navigate
        row.vsRow(symbol,navigate)
        if (action != null) row.setOnPreferenceClickListener { action(); true }
        addPreference(row)
    }

class SettingsHub : PreferenceFragmentCompat() {
    val page get() = arguments?.getString("prefix") ?: "home"
    private val host get() = requireActivity() as SettingsActivity
    private var group: PreferenceGroup? = null
    private fun destination(key: String, label: String, detail: String, icon: Int, target: Class<*>) {
        requireNotNull(group).entry(key,label,detail,icon,true).fragment = target.name
    }
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        val root = preferenceManager.createPreferenceScreen(requireContext())
        preferenceScreen = root
        when (page) {
            "home" -> {
                group = root.section("Vehicle")
                destination("obd","OBD connection","Choose a paired adapter",R.drawable.vs_bluetooth,SettingsHub::class.java)
                destination("levelmate","LevelMate","Trailer leveling",R.drawable.levelmate_connected,SettingsHub::class.java)
                destination("dash","Dashboards","Configure gauges and readouts",R.drawable.vs_layoutdashboard,SettingsFragment::class.java)
                destination("look","Appearance","Theme, font, background and refresh",R.drawable.vs_palette,SettingsFragment::class.java)
                group = root.section("Driving")
                destination("roadData","Road data","Speed limit databases and storage",R.drawable.vs_map,RoadDataSettingsFragment::class.java)
                destination("aa","Android Auto","Launch and display preferences",R.drawable.vs_carfront,SettingsFragment::class.java)
                destination("apl","Performance logging","Automatic logging (APL)",R.drawable.vs_activity,SettingsHub::class.java)
                group = root.section("System")
                destination("files","Data & logs","Dashboard backups and log export",R.drawable.vs_folderopen,SettingsHub::class.java)
                destination("updates","Updates","QueenInstaller",R.drawable.vs_download,SettingsHub::class.java)
                destination("about","About","Version and credits",R.drawable.vs_info,SettingsHub::class.java)
            }
            "obd" -> {
                val status = root.section("Selected adapter")
                status.entry("adapter","Bluetooth","",R.drawable.vs_bluetooth)
                status.entry("ecu","Engine control unit","",R.drawable.vs_cpu)
                status.entry("samples","PID data","",R.drawable.vs_activity)
                val tools = root.section("Connection tools")
                tools.entry("choose","Choose paired adapter","Use a device paired in Android",R.drawable.vs_listchecks,true) { host.chooseAdapter() }
                tools.entry("retry","Reconnect adapter","Retry the selected Bluetooth device",R.drawable.vs_refreshcw) { NativeConnection.retry(requireContext()) }
                tools.entry("cadence","PID polling","Automatic · Native OBD",R.drawable.vs_timer)
                root.section("Adapter details").entry("details","Connection status","",R.drawable.vs_info)
            }
            "levelmate" -> {
                val accessory = root.section("LevelMate Bluetooth")
                accessory.addPreference(SwitchPreferenceCompat(requireContext()).apply {
                    key = "levelmateEnabled"
                    isPersistent = false
                    title = "Enable LevelMate"
                    summary = "Connect only while V-Sport is in the foreground"
                    vsRow(R.drawable.levelmate_connected)
                    isChecked = LevelMateForeground.enabled(context)
                    setOnPreferenceChangeListener { _, value ->
                        val enabled = value as Boolean
                        LevelMateForeground.setEnabled(context,enabled)
                        if (enabled && !LevelMateForeground.permitted(context))
                            requestPermissions(LevelMateForeground.permissions(), 4118)
                        true
                    }
                })
                accessory.entry("levelmateStatus","Connection",LevelMateForeground.status(requireContext()),R.drawable.vs_bluetooth)
                accessory.entry("levelmateForget","Forget saved LevelMate","Allow a different leveling sensor",R.drawable.vs_rotateccw) {
                    LevelMateForeground.forget(requireContext())
                }
            }
            "apl" -> root.section("Automatic performance logging").addPreference(SwitchPreferenceCompat(requireContext()).apply {
                key = "aplEnabled"
                isPersistent = false
                title = "Enable APL"
                summary = "Capture qualifying performance events"
                vsRow(R.drawable.vs_activity)
                isChecked = AplStatus.enabled(context)
                setOnPreferenceChangeListener { _, value -> AplStatus.setEnabled(context,value as Boolean); true }
            })
            "files" -> {
                val backups = root.section("Dashboard configuration")
                backups.entry("export","Export dashboards","Save a backup",R.drawable.vs_fileoutput,true) { host.settingsAction(R.id.action_export_dashboards) }
                backups.entry("import","Import dashboards","Restore a backup",R.drawable.vs_fileinput,true) { host.settingsAction(R.id.action_import_dashboards) }
                root.section("Diagnostics").entry("logs","Copy logs to clipboard","For troubleshooting",R.drawable.vs_copy) { host.settingsAction(R.id.action_copy_logs) }
            }
            "updates" -> root.section("QueenInstaller").entry("update","Check for updates","Installed version " + BuildConfig.VERSION_NAME,R.drawable.vs_download,true) { host.settingsAction(R.id.force_update) }
            "about" -> {
                val about = root.section("V-Sport Gauges")
                about.entry("version","Version",BuildConfig.VERSION_NAME,R.drawable.vs_info)
                about.entry("credits","Credits","Contributors and licenses",R.drawable.vs_users,true) { host.settingsAction(R.id.action_credits) }
                about.entry("icons","Settings icons","Lucide · License",R.drawable.vs_info,true) {
                    android.app.AlertDialog.Builder(requireContext()).setTitle("Lucide icons")
                        .setMessage(requireContext().assets.open("licenses/lucide.txt").bufferedReader().use { it.readText() })
                        .setPositiveButton(android.R.string.ok,null).show()
                }
            }
        }
    }

    private fun status(value: String): CharSequence {
        val tint = when (value) {
            "Bluetooth connected","Responding","Fresh samples received" -> 0xff83dfbc
            "Waiting for ECU","Waiting for samples","Awaiting fresh data","Connecting Bluetooth" -> 0xffffcf7b
            "ECU not responding","ECU data lost" -> 0xffff928c
            else -> 0xffb6c3d0
        }
        return SpannableString(value).apply { setSpan(ForegroundColorSpan(tint.toInt()),0,length,33) }
    }

    private val refresh = object : Runnable {
        override fun run() {
            val surface = view ?: return
            if (!isResumed) return
            findPreference<Preference>("levelmate")?.summary = LevelMateForeground.status(requireContext())
            findPreference<Preference>("levelmateStatus")?.summary = LevelMateForeground.status(requireContext())
            if (page == "levelmate") {
                surface.postDelayed(this,1000L)
                return
            }
            val name = NativeConnection.adapter(requireContext())
            val now = SystemClock.elapsedRealtime()
            val frame = NativeFeed.fresh(now)
            val snapshot = ConnectionLabels.from(NativeConnection.busy,NativeConnection.progress(),
                NativeFeed.standby, now, frame?.sample?.sampledAt?.values.orEmpty())
            findPreference<Preference>("obd")?.summary = if (name.startsWith("Choose")) "Choose a paired adapter" else name + " · " + snapshot.short
            findPreference<Preference>("adapter")?.apply { title = if(name.startsWith("Choose")) "No adapter selected" else name; summary = status(snapshot.bluetooth) }
            findPreference<Preference>("ecu")?.summary = status(snapshot.ecu)
            findPreference<Preference>("samples")?.summary = status(snapshot.pid)
            findPreference<Preference>("details")?.summary = NativeConnection.summary()
            surface.postDelayed(this,1000L)
        }
    }
    override fun onResume() {
        super.onResume()
        if (page == "home" || page == "obd" || page == "levelmate") refresh.run()
        if (page == "apl") findPreference<SwitchPreferenceCompat>("aplEnabled")?.isChecked = AplStatus.enabled(requireContext())
    }
    @Suppress("DEPRECATION")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 4118) LevelMateForeground.resumeIfEnabled()
    }
    override fun onPause() { view?.removeCallbacks(refresh); super.onPause() }
}
