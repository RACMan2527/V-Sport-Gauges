package com.aatorque.prefs

import com.aatorque.stats.DiagnosticLog
import com.aatorque.stats.VirtualPid
import com.aatorque.stats.AccessoryPids
import com.aatorque.stats.TireLincPids
import com.aatorque.stats.TireLincForeground

import android.content.ComponentName
import android.content.ServiceConnection
import android.graphics.Color
import android.os.Bundle
import android.os.IBinder
import android.text.InputType
import androidx.lifecycle.lifecycleScope
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.aatorque.datastore.Display
import com.aatorque.datastore.MaxControl
import com.aatorque.datastore.Screen
import com.aatorque.stats.R
import com.aatorque.stats.GaugeScale
import com.aatorque.stats.NativePidPicker
import com.aatorque.stats.PidInfo
import com.aatorque.stats.GaugeScaleSettings
import com.aatorque.stats.AllTimePeakStore
import com.aatorque.stats.PidCatalogService
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import timber.log.Timber
import kotlin.math.ceil
import kotlin.math.floor


class SettingsPIDFragment:  PreferenceFragmentCompat() {
    lateinit var prefCat: PreferenceCategory
    var mBound: Boolean = false

    var isHorizontal = false
    var isClock = true
    var screen = 0
    var index = 0

    lateinit var display: Display
    lateinit var enabledPref: SwitchPreferenceCompat
    lateinit var pidPref: ListPreference
    lateinit var showLabelPref: SwitchPreferenceCompat
    lateinit var labelPref: EditTextPreference
    lateinit var imagePref: ImageListPreference
    lateinit var minValuePref: EditTextPreference
    lateinit var maxValuePref: EditTextPreference
    lateinit var unitPref: EditTextPreference
    lateinit var modifierEnabledPref: SwitchPreferenceCompat
    lateinit var modifierTypePref: ListPreference
    lateinit var modifierWindowPref: EditTextPreference
    lateinit var runcustomScriptPref: SwitchPreferenceCompat
    lateinit var jsPref: FormulaPreference
    lateinit var wholeNumberPref: SwitchPreferenceCompat
    lateinit var gaugeSettings: PreferenceCategory
    lateinit var ticksActivePref: SwitchPreferenceCompat
    private lateinit var scaleTicksPref: ListPreference
    private lateinit var scaleLabelsPref: ListPreference
    private lateinit var centerValuePref: EditTextPreference
    private lateinit var centerZeroPref: SwitchPreferenceCompat
    lateinit var maxMarksActivePref: ListPreference
    lateinit var allTimePeakActivePref: SwitchPreferenceCompat
    lateinit var allTimePeakValuePref: EditTextPreference
    lateinit var highVisActivePref: SwitchPreferenceCompat
    lateinit var colorPref: ColorPreference

    var telemetryService: PidCatalogService? = null

    var catalogConnection = object : ServiceConnection {
        override fun onServiceConnected(className: ComponentName, service: IBinder) {
            telemetryService = (service as PidCatalogService.LocalBinder).getService()
            telemetryService!!.loadPidInformation(false) {
                pids ->
                requireActivity().runOnUiThread {
                    updatePidPicker(pids)
                    prefCat.isEnabled = true
                    prefCat.summary = null
                }
            }
        }

        override fun onServiceDisconnected(arg0: ComponentName) {
            telemetryService = null
        }
    }

    private fun updatePidPicker(pids: PidInfo) {
        val valuesQuery = pids.map { "torque_${it.first}" }.toTypedArray()
        val names = pids.map { entry ->
            NativePidPicker.selectorLabel(entry.first, entry.second)
        }.toTypedArray()
        val available = VirtualPid.definitions.filter { !isClock || !AccessoryPids.isText(it.id) }
        pidPref.entryValues = arrayOf("") + valuesQuery +
            available.map { VirtualPid.PREFIX + it.id }.toTypedArray()
        pidPref.entries = arrayOf(getString(R.string.element_none)) + names +
            available.map { "V-Sport — " + it.name }.toTypedArray()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.pid_setting)
        preferenceScreen.vsStyle()
        prefCat = findPreference("pidCategory")!!
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val args = requireArguments()
        val prefix = args.getString("prefix")
        isHorizontal = args.getString("prefix")?.startsWith("horizontal_") == true
        isClock = args.getBoolean("isClock") || isHorizontal
        screen = args.getInt("screen")
        index = args.getInt("index")
        preferenceManager.sharedPreferencesName = null

        enabledPref = findPreference("enabled")!!
        pidPref = findPreference("pidList")!!
        showLabelPref = findPreference("showLabel")!!
        labelPref = findPreference("label")!!
        imagePref = findPreference("image")!!
        minValuePref = findPreference("minValue")!!
        maxValuePref = findPreference("maxValue")!!
        unitPref = findPreference("unit")!!
        modifierEnabledPref = findPreference("modifierEnabled")!!
        modifierTypePref = findPreference("modifierType")!!
        modifierWindowPref = findPreference("modifierWindow")!!
        modifierEnabledPref.setOnPreferenceChangeListener { _, newValue ->
            val active = (newValue as Boolean) && !pidPref.value.isNullOrBlank()
            modifierTypePref.isEnabled = active
            modifierWindowPref.isEnabled = active
            true
        }
        modifierTypePref.entries = arrayOf("Trend", "Rolling Average")
        modifierTypePref.entryValues = arrayOf("1", "2")
        modifierTypePref.setOnPreferenceChangeListener { _, value ->
            if (value != modifierTypePref.value) {
                modifierWindowPref.text = "30"
            }
            true
        }
        modifierTypePref.summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
        modifierWindowPref.summaryProvider = EditTextPreference.SimpleSummaryProvider.getInstance()
        modifierWindowPref.setOnBindEditTextListener { it.inputType = InputType.TYPE_CLASS_NUMBER }
        modifierWindowPref.setOnPreferenceChangeListener { _, value ->
            val seconds = (value as? String)?.toIntOrNull()
            if (seconds == null || seconds !in 1..3600) {
                android.widget.Toast.makeText(requireContext(), "Enter 1 to 3600 seconds", android.widget.Toast.LENGTH_SHORT).show()
                false
            } else true
        }
        runcustomScriptPref = findPreference("runcustomScript")!!
        jsPref = findPreference("customScript")!!
        wholeNumberPref = findPreference("wholeNumbers")!!
        gaugeSettings = findPreference("gaugeSettings")!!
        ticksActivePref = findPreference("ticksActive")!!
        scaleTicksPref = findPreference("scaleTickCount")!!
        scaleLabelsPref = findPreference("scaleLabelCount")!!
        centerZeroPref = findPreference("centerZero")!!
        centerZeroPref.isVisible = isClock
        centerValuePref = findPreference("centerValue")!!
        centerValuePref.isVisible = isClock
        centerValuePref.summaryProvider = EditTextPreference.SimpleSummaryProvider.getInstance()
        centerValuePref.setOnBindEditTextListener {
            it.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL
        }
        centerValuePref.setOnPreferenceChangeListener { _, input ->
            val raw = input.toString().trim().replace(',', '.')
            val number = raw.toDoubleOrNull()
            val keep = isHorizontal && ::display.isInitialized && pidPref.value == display.pid
            val lo = if (keep && display.hasHorizontalMinValue()) display.horizontalMinValue else minValuePref.text?.toDoubleOrNull() ?: 0.0
            val hi = if (keep && display.hasHorizontalMaxValue()) display.horizontalMaxValue else maxValuePref.text?.toDoubleOrNull() ?: 100.0
            if (raw.isNotEmpty() && (number == null || !number.isFinite() || number <= minOf(lo,hi) || number >= maxOf(lo,hi))) {
                android.widget.Toast.makeText(requireContext(), "Center must be inside the scale", android.widget.Toast.LENGTH_SHORT).show()
            } else {
                centerValuePref.text = raw
                refreshScaleChoices()
            }
            false
        }
        centerZeroPref.setOnPreferenceChangeListener { _, value ->
            centerZeroPref.isChecked = value as Boolean
            refreshScaleChoices()
            false
        }
        scaleTicksPref.isVisible = isClock
        scaleLabelsPref.isVisible = isClock
        scaleTicksPref.entries = GaugeScale.tickCounts.map(Int::toString).toTypedArray()
        scaleTicksPref.entryValues = scaleTicksPref.entries
        scaleTicksPref.setOnPreferenceChangeListener { _, value ->
            refreshScaleChoices((value as String).toInt(), scaleLabelsPref.value?.toIntOrNull() ?: 0)
            false
        }
        scaleLabelsPref.setOnPreferenceChangeListener { _, value ->
            refreshScaleChoices(scaleTicksPref.value?.toIntOrNull() ?: 11, (value as String).toInt())
            false
        }
        minValuePref.setOnPreferenceChangeListener { _, value ->
            refreshScaleChoices(minimumText = value as String)
            true
        }
        maxValuePref.setOnPreferenceChangeListener { _, value ->
            refreshScaleChoices(maximumText = value as String)
            true
        }
        maxMarksActivePref = findPreference("maxMarksActive")!!
        allTimePeakActivePref = findPreference("allTimePeakActive")!!
        allTimePeakValuePref = findPreference("allTimePeakValue")!!
        highVisActivePref = findPreference("highVisActive")!!
        colorPref = findPreference("chartColor")!!
        if (!isClock) {
            // Numeric Views share the existing range fields, not gauge geometry or markers.
            findPreference<PreferenceCategory>("records")!!.isVisible = false
            listOf(colorPref, highVisActivePref, ticksActivePref,
                maxMarksActivePref, allTimePeakActivePref, allTimePeakValuePref).forEach { it.isVisible = false }
            gaugeSettings.title = "Display range"
        }
        findPreference<Preference>("indicatorColor")!!.extras.putCharSequence("prefix", prefix)
        if (isHorizontal) {
            gaugeSettings.title = "Bar scale"
            findPreference<Preference>("indicatorColor")!!.isVisible = false
            imagePref.isVisible = false
            colorPref.isVisible = false
            highVisActivePref.isVisible = false
        }

        pidPref.summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
        pidPref.setOnPreferenceClickListener {
            // Refresh the visible Native rows from the existing global frame immediately
            // before opening the list. No PID is subscribed or requested here.
            telemetryService?.pids?.let(::updatePidPicker)
            false
        }
        imagePref.setSummaryProvider {
            return@setSummaryProvider if (imagePref.value == "") {
                resources.getString(R.string.icon_null_desc)
            } else {
                ListPreference.SimpleSummaryProvider.getInstance().provideSummary(imagePref)
            }
        }
        imagePref.bgColor = R.color.accent
        labelPref.summaryProvider = EditTextPreference.SimpleSummaryProvider.getInstance()
        minValuePref.summaryProvider = EditTextPreference.SimpleSummaryProvider.getInstance()
        maxValuePref.summaryProvider = EditTextPreference.SimpleSummaryProvider.getInstance()
        unitPref.summaryProvider = EditTextPreference.SimpleSummaryProvider.getInstance()
        showLabelPref.setSummaryProvider {
            val ref = if (isClock) R.string.show_label_desc_clock else R.string.show_label_desc
            resources.getString(ref)
        }

        val editListen = EditTextPreference.OnBindEditTextListener {
            it.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED
        }
        minValuePref.setOnBindEditTextListener(editListen)
        maxValuePref.setOnBindEditTextListener(editListen)
        maxMarksActivePref.summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()

        allTimePeakValuePref.setOnBindEditTextListener {
            it.inputType = InputType.TYPE_CLASS_NUMBER or
                InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        }
        allTimePeakValuePref.setOnPreferenceChangeListener { _, newValue ->
            val entered = (newValue as? String)?.trim()?.toDoubleOrNull()
            val selectedPid = pidPref.value ?: display.pid
            if (entered == null || !entered.isFinite() || selectedPid.isBlank()) {
                android.widget.Toast.makeText(requireContext(), "Enter a valid finite number", android.widget.Toast.LENGTH_SHORT).show()
                false
            } else {
                AllTimePeakStore.set(requireContext(), selectedPid, entered)
                allTimePeakValuePref.summary = "Saved peak: $entered ${unitPref.text ?: ""}".trim()
                true
            }
        }
        pidPref.setOnPreferenceChangeListener { _, newValue ->
            val selectedId = (newValue as String).removePrefix("torque_")
            if (isClock && AccessoryPids.isText(selectedId)) return@setOnPreferenceChangeListener false
            if (TireLincPids.isTrailer(selectedId) && android.os.Build.VERSION.SDK_INT >= 31 &&
                !TireLincForeground.permitted(requireContext())) {
                // Ask only after the owner explicitly selects a TireLinc PID.
                requestPermissions(arrayOf(android.Manifest.permission.BLUETOOTH_SCAN,
                    android.Manifest.permission.BLUETOOTH_CONNECT), 4117)
            }
            if (telemetryService?.canSelectPid(selectedId) == false) {
                android.widget.Toast.makeText(requireContext(),
                    "This PID is unavailable from the selected source.", android.widget.Toast.LENGTH_SHORT).show()
                return@setOnPreferenceChangeListener false
            }
            if (newValue != pidPref.value) {
                centerValuePref.text = ""
                // A different PID must never inherit an active modifier or its duration.
                modifierEnabledPref.isChecked = false
                modifierTypePref.value = "1"
                modifierWindowPref.text = "30"
            }
            if (newValue == "") {

                enableItems(false)
                refreshAllTimePeakPreference("")
            } else {
                val selected = newValue as String

                VirtualPid.find(selected)?.let { native ->
                    labelPref.text = native.name
                    minValuePref.text = native.minimum.toString()
                    maxValuePref.text = native.maximum.toString()
                    unitPref.text = native.unit
                }
                val pidOnly = selected.removePrefix("torque_")
                telemetryService?.pids?.firstOrNull {
                    it.first == pidOnly
                }?.let {entryVal ->
                    // Torque getPIDInformation CSV: name, short name, unit, MAX, MIN, scale.
                    val rawMax = entryVal.second.getOrNull(3)?.trim()?.toDoubleOrNull()
                    val rawMin = entryVal.second.getOrNull(4)?.trim()?.toDoubleOrNull()
                    var minVal = rawMin?.takeIf { it.isFinite() }?.let { floor(it).toInt() } ?: 0
                    var maxVal = rawMax?.takeIf { it.isFinite() }?.let { ceil(it).toInt() } ?: 100
                    if (minVal >= maxVal) {
                        minVal = 0
                        maxVal = 100
                    }
                    labelPref.text = entryVal.second[1]
                    minValuePref.text = minVal.toString()
                    maxValuePref.text = maxVal.toString()
                    unitPref.text = entryVal.second[2]
                }
                enableItems(true)
                refreshAllTimePeakPreference(newValue as String)
                if (AccessoryPids.isText(selected)) {
                    showLabelPref.isChecked = true
                    modifierEnabledPref.isChecked = false
                    runcustomScriptPref.isChecked = false
                    wholeNumberPref.isChecked = TireLincPids.isTrailer(selected)
                    maxMarksActivePref.value = "0"
                    allTimePeakActivePref.isChecked = false
                    disableAccessoryOptions()
                }
                refreshScaleChoices(selectedPid = newValue)
            }
            return@setOnPreferenceChangeListener true
        }

        mBound = PidCatalogService.runStartIntent(requireContext(), catalogConnection)
        showLabelPref.setOnPreferenceChangeListener { _, newValue ->
            if (!isClock) {
                labelPref.isEnabled = (newValue as Boolean)
                imagePref.isEnabled = !newValue
            }
            return@setOnPreferenceChangeListener true
        }

        lifecycleScope.launch {
            requireContext().dataStore.data.map {
                val screen = it.getScreens(screen)
                return@map if (isHorizontal) screen.horizontalGauge else if (isClock) screen.getGauges(index) else screen.getDisplays(index)
            }.collect{
                display = it
                enabledPref.isChecked = !display.disabled
                pidPref.value = display.pid
                showLabelPref.isChecked = display.showLabel
                labelPref.text = display.label
                imagePref.value = display.icon
                minValuePref.text = display.minValue.toString()
                maxValuePref.text = display.maxValue.toString()
                unitPref.text = display.unit

                modifierEnabledPref.isChecked = display.modifierEnabled && display.modifierType in 1..2
                modifierTypePref.value = (display.modifierType.takeIf { it in 1..2 } ?: 1).toString()
                modifierWindowPref.text = (display.modifierWindowSeconds.takeIf { it in 1..3600 } ?: 30).toString()
                runcustomScriptPref.isChecked = display.enableScript
                wholeNumberPref.isChecked = display.wholeNumbers
                ticksActivePref.isChecked = display.ticksActive
                centerValuePref.text = if (display.hasCenterValue()) display.centerValue.toString() else ""
                centerZeroPref.isChecked = !display.hasCenterZero() || display.centerZero
                refreshScaleChoices(display.scaleTickCount, display.scaleLabelCount)
                maxMarksActivePref.value = (if (isHorizontal && display.maxMarksActive == MaxControl.OFF && (!display.hasHorizontalDailyMaxEnabled() || display.horizontalDailyMaxEnabled)) MaxControl.MAX else display.maxMarksActive).number.toString()
                allTimePeakActivePref.isChecked = display.allTimePeakActive
                refreshAllTimePeakPreference(display.pid, display)
                highVisActivePref.isChecked = display.highVisActive
                colorPref.colorValue = display.chartColor.let {
                    if (!isClock) {
                        Color.WHITE
                    } else if (it == 0) {
                        resources.obtainTypedArray(R.array.chartColors).run {
                            val color = getColor(index, Color.WHITE)
                            recycle()
                            color
                        }
                    } else it
                }
                jsPref.setValue(display.customScript)
                if (pidPref.value.startsWith("torque") || VirtualPid.find(pidPref.value) != null) {
                    enableItems(true)
                    if (AccessoryPids.isText(pidPref.value)) disableAccessoryOptions()
                }
            }
        }
    }


    private fun refreshScaleChoices(
        ticks: Int = scaleTicksPref.value?.toIntOrNull() ?: 11,
        labels: Int = scaleLabelsPref.value?.toIntOrNull() ?: 0,
        minimumText: String? = minValuePref.text,
        maximumText: String? = maxValuePref.text,
        selectedPid: String? = pidPref.value
    ) {
        if (!isClock) return
        val minimum = minimumText?.toDoubleOrNull() ?: 0.0
        val maximum = maximumText?.toDoubleOrNull() ?: 100.0
        // Existing fractional horizontal overrides are used by the renderer.
        val keepOverrides = isHorizontal && ::display.isInitialized && selectedPid == display.pid
        val effectiveMin = if (keepOverrides && display.hasHorizontalMinValue()) display.horizontalMinValue else minimum
        val effectiveMax = if (keepOverrides && display.hasHorizontalMaxValue()) display.horizontalMaxValue else maximum
        val custom = centerValuePref.text?.toDoubleOrNull()?.takeIf { minOf(effectiveMin,effectiveMax) < it && it < maxOf(effectiveMin,effectiveMax) }
        centerZeroPref.isEnabled = custom == null
        val crossesZero = custom != null || centerZeroPref.isChecked && minOf(effectiveMin, effectiveMax) < 0.0 && maxOf(effectiveMin, effectiveMax) > 0.0
        val scale = GaugeScaleSettings.normalize(ticks, labels, !isHorizontal, crossesZero)
        val tickOptions = if (crossesZero) GaugeScale.crossingTicksForLabels(scale.labels)
            else GaugeScale.tickCounts
        val labelOptions = if (crossesZero) GaugeScale.crossingLabelCounts
            else GaugeScale.labelCounts(scale.ticks)
        scaleTicksPref.entries = tickOptions.map(Int::toString).toTypedArray()
        scaleTicksPref.entryValues = scaleTicksPref.entries
        scaleTicksPref.value = scale.ticks.toString()
        val themeNote = if (isHorizontal) "" else " (Cadillac theme in this build)"
        scaleTicksPref.summary = scale.ticks.toString() +
            (if (crossesZero) " (compatible with ${scale.labels} labels)" else "") + themeNote
        scaleLabelsPref.entries = labelOptions.map { count ->
            if (crossesZero) {
                val needed = GaugeScale.crossingTicks(scale.ticks, count)
                if (needed != scale.ticks) "$count ($needed ticks)" else count.toString()
            } else count.toString()
        }.toTypedArray()
        scaleLabelsPref.entryValues = labelOptions.map(Int::toString).toTypedArray()
        scaleLabelsPref.value = scale.labels.toString()
        scaleLabelsPref.summary = scale.labels.toString() + if (crossesZero) " (centered at ${custom ?: 0.0})" else ""
    }

    private fun refreshAllTimePeakPreference(pid: String, legacyDisplay: Display? = null) {
        val savedPeak = if (pid.isNotBlank()) {
            if (legacyDisplay?.pid == pid) AllTimePeakStore.get(requireContext(), legacyDisplay)
            else AllTimePeakStore.get(requireContext(), pid)
        } else null
        allTimePeakValuePref.isEnabled = pid.isNotBlank()
        allTimePeakValuePref.text = savedPeak?.toString() ?: ""
        allTimePeakValuePref.summary = if (savedPeak != null) {
            "Saved peak: $savedPeak ${unitPref.text ?: ""}".trim()
        } else {
            "No peak recorded for this PID"
        }
    }

    private fun disableAccessoryOptions() {
        unitPref.isEnabled = false
        modifierEnabledPref.isEnabled = false
        modifierTypePref.isEnabled = false
        modifierWindowPref.isEnabled = false
        runcustomScriptPref.isEnabled = false
        wholeNumberPref.isEnabled = false
        allTimePeakActivePref.isEnabled = false
        allTimePeakValuePref.isEnabled = false
        maxMarksActivePref.isEnabled = false
        findPreference<PreferenceCategory>("records")!!.isEnabled = false
    }

    fun enableItems(enabled: Boolean) {
        if (enabled) {
            wholeNumberPref.isEnabled = true
            maxMarksActivePref.isEnabled = true
            allTimePeakActivePref.isEnabled = true
        }
        unitPref.isEnabled = enabled
        modifierEnabledPref.isEnabled = enabled
        modifierTypePref.isEnabled = enabled && modifierEnabledPref.isChecked
        modifierWindowPref.isEnabled = enabled && modifierEnabledPref.isChecked
        runcustomScriptPref.isEnabled = enabled
        showLabelPref.isEnabled = enabled
        gaugeSettings.isEnabled = enabled
        findPreference<PreferenceCategory>("records")!!.isEnabled = enabled
        if (isClock) {
            imagePref.isEnabled = enabled
            labelPref.isEnabled = enabled
        } else {
            imagePref.isEnabled = if (enabled) !showLabelPref.isChecked else false
            labelPref.isEnabled = if (enabled) showLabelPref.isChecked else false
        }
    }

    override fun onPause() {
        super.onPause()
        if (pidPref.value != null && mBound) {
            saveState()
        }
    }

    @OptIn(DelicateCoroutinesApi::class)
    fun saveState() {
        fun coerce(value: String?, default: Int): Int {
            return try {
                value?.toInt() ?: default
            } catch (e: NumberFormatException) {
                default
            }
        }

        val minVal = coerce(minValuePref.text, 0)
        val maxVal = coerce(maxValuePref.text, 100)
        val oldMode = display.maxMarksActive
        val oldPid = display.pid
        var display = display.toBuilder().setDisabled(
            !enabledPref.isChecked
        ).setPid(
            pidPref.value
        ).setShowLabel(
            showLabelPref.isChecked
        ).setLabel(
            labelPref.text
        ).setMinValue(
            minVal.coerceAtMost(maxVal)
        ).setMaxValue(
            maxVal.coerceAtLeast(minVal)
        ).setUnit(
            unitPref.text
        ).setModifierEnabled(
            modifierEnabledPref.isChecked
        ).setModifierType(
            modifierTypePref.value?.toIntOrNull()?.takeIf { it in 1..2 } ?: 1
        ).setModifierWindowSeconds(
            (modifierWindowPref.text?.toIntOrNull() ?: 30).coerceIn(1, 3600)
        ).setEnableScript(
            runcustomScriptPref.isChecked
        ).setCustomScript(
            jsPref.getValue()
        ).setWholeNumbers(
            wholeNumberPref.isChecked
        ).setTicksActive(
            ticksActivePref.isChecked
        ).setMaxMarksActive(
            MaxControl.forNumber(maxMarksActivePref.value.toInt())
        ).setHighVisActive(
            highVisActivePref.isChecked
        ).setAllTimePeakActive(
            allTimePeakActivePref.isChecked
        ).setChartColor(
            colorPref.colorValue
        )
        if (AccessoryPids.isText(display.pid)) {
            display.setUnit(VirtualPid.find(display.pid)?.unit.orEmpty())
                .setModifierEnabled(false).setEnableScript(false).setWholeNumbers(TireLincPids.isTrailer(display.pid))
                .setMaxMarksActive(MaxControl.OFF).setAllTimePeakActive(false).clearAlarms()
        }
        if (isClock) {
            display.setCenterZero(centerZeroPref.isChecked)
            display.clearCenterValue()
            centerValuePref.text?.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { display.setCenterValue(it) }
            display.setScaleTickCount(scaleTicksPref.value?.toIntOrNull() ?: 11)
                .setScaleLabelCount(scaleLabelsPref.value?.toIntOrNull() ?: 0)
        }
        if (isHorizontal) {
            display = display.setHorizontalDailyMaxEnabled(display.maxMarksActive == MaxControl.MAX || display.maxMarksActive == MaxControl.BOTH)
            if (oldPid != display.pid) {
                // A new PID starts with its own Torque min/max; do not inherit
                // horizontal range overrides from the previously assigned PID.
                display = display.clearHorizontalMinValue().clearHorizontalMaxValue()
            }
        }
        if (isClock) {
            // Normalize against the final persisted range, including any
            // retained or cleared horizontal overrides.
            if (GaugeScaleSettings.center(display.build(), !isHorizontal) == null) display.clearCenterValue()
            val scale = GaugeScaleSettings.read(display.build(), round = !isHorizontal)
            display.setScaleTickCount(scale.ticks).setScaleLabelCount(scale.labels)
        }
        if (imagePref.value != null) {
            display = display.setIcon(imagePref.value)
        }
        val context = requireContext()
        if (oldMode != display.maxMarksActive) DiagnosticLog.event("MINMAX_MODE_CHANGE", "screen=$screen pid=${display.pid} old=$oldMode new=${display.maxMarksActive}")
        if (oldPid != display.pid) DiagnosticLog.event("PID_ASSIGNMENT", "screen=$screen old=$oldPid new=${display.pid}")
        GlobalScope.launch(Dispatchers.IO) {
            context.dataStore.updateData {
                    currentSettings ->
                return@updateData currentSettings.toBuilder().let { set1 ->
                    var screenObj: Screen.Builder = try {
                        set1.getScreens(screen).toBuilder()
                    } catch (e: IndexOutOfBoundsException) {
                        Screen.newBuilder()
                    }
                    screenObj = screenObj.let screen@{
                        if (isHorizontal) {
                            return@screen it.setHorizontalGauge(display)
                        } else if (isClock) {
                            return@screen it.setGauges(index, display)
                        } else {
                            return@screen it.setDisplays(index, display)
                        }
                    }
                    return@let set1.setScreens(screen, screenObj)
                }.build()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (mBound) {
            try {
                requireContext().unbindService(catalogConnection)
            }catch(e: IllegalArgumentException) {
                Timber.e("Failed to unbind service", e)
            }
            mBound = false
        }
    }
}