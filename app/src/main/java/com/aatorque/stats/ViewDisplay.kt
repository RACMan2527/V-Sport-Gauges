package com.aatorque.stats

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Resources
import android.graphics.Typeface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.ViewModelProvider
import com.aatorque.datastore.Coloring
import com.aatorque.prefs.SettingsViewModel
import com.aatorque.stats.databinding.FragmentDisplayBinding
import com.aatorque.utils.AwareObserver
import timber.log.Timber


class ViewDisplay : DashboardRenderFragment() {
    lateinit var rootView: View
    private var unit = ""
    private var formulaFormatter: java.text.NumberFormat? = null

    private val bottomBacking = MutableLiveData(false)
    var isBottomDisplay
        get() = bottomBacking.value
        set(value) {
            bottomBacking.value = value
        }
    private lateinit var binding: FragmentDisplayBinding
    lateinit var settingsViewModel: SettingsViewModel

    override fun onAttach(context: Context) {
        super.onAttach(context)
        settingsViewModel = ViewModelProvider(requireParentFragment())[SettingsViewModel::class.java]
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        Timber.i("onCreateView")
        binding = FragmentDisplayBinding.inflate(inflater, container, false)
        applyViewTypography()
        settingsViewModel.typefaceLiveData.observe(viewLifecycleOwner, this::setupTypeface)
        rootView = binding.root
        bottomBacking.observeForever {
            binding.showBottom = it
        }
        binding.showBottom = isBottomDisplay
        settingsViewModel.chartVisible.observe(viewLifecycleOwner) {
            binding.showSide = it
        }
        return binding.root
    }
    // this sets all the labels/values in an initial state, depending on the chosen options
    fun setupElement(data: GaugeData) {
        unit = data.formattedUnit
        val precision = ViewFormulaPrecision.digits(data.display.customScript)
        // Apply explicit final ROUND precision at the last display boundary,
        // including intermediate presentation values. Do not change the
        // conversion, modifier calculations or recorded values.
        formulaFormatter = if (data.display.enableScript &&
            !data.display.wholeNumbers && precision != null)
            ViewFormulaPrecision.formatter(precision) else null
        if (precision != null) {
            DiagnosticLog.event("VIEW_ROUND_CONFIG", "pid=${data.display.pid} enabled=${data.display.enableScript} modifier=${data.display.modifierEnabled} whole=${data.display.wholeNumbers} digits=$precision")
        }

        data.notifyUpdate = this::onUpdate

        var icon = data.getDrawableName() ?: "ic_none"
        binding.iconText = ""
        binding.value = ""
        binding.icon = null

        if (data.pid != null) {
            if (data.display.showLabel || data.display.icon == "" || data.display.icon == "ic_none") {
                binding.iconText = data.display.label
                binding.icon = R.drawable.ic_none
            } else {
                binding.iconText = ""
                binding.icon = (
                    try {
                        resources.getIdentifier(
                            icon,
                            "drawable",
                            requireContext().packageName,
                        )
                    } catch (e: Resources.NotFoundException) {
                        R.drawable.ic_none
                    }
                )
            }
            binding.value = "-"
        }

        alarmObserver.bind(viewLifecycleOwner, data.currentAlarm)
    }

    fun applyViewTypography() {
        if (!::binding.isInitialized) return
        val level = requireContext().getSharedPreferences("gauge_typography", Context.MODE_PRIVATE)
            .getInt("view_font", 1).coerceIn(0, 2)
        binding.iconElement.textSize = floatArrayOf(14f, 17f, 19f)[level]
        binding.valueElement.textSize = floatArrayOf(23f, 25f, 27f)[level]
    }

    fun setupTypeface(typeface: Typeface) {
        binding.font = typeface
    }

    @SuppressLint("SetTextI18n")
    fun onUpdate(data: GaugeData) {
        currentDisplayData = data
        if (TireLincPids.isTrailer(data.display.pid)) {
            binding.value = if (data.hasReceivedReading) data.presentationString + data.formattedUnit
                else if (TireLincPids.isPair(data.display.pid)) "-- / --" else "--"
            binding.valueElement.setTextColor(android.graphics.Color.WHITE)
            return
        }
        val presentation = data.presentationValue
        val bounded = ViewRange.bound(presentation, data.display.minValue, data.display.maxValue)
        val number = if (data.hasReceivedReading && presentation.isFinite()) {
            val existing = data.presentationString
            val numeric = if (bounded != presentation) {
                val parse = java.text.ParsePosition(0)
                GaugeData.twoPlaces.parse(existing, parse) != null && parse.index == existing.length
            } else false
            if (numeric) {
                formulaFormatter?.format(bounded) ?:
                    (if (data.display.wholeNumbers) GaugeData.intPlaces else GaugeData.twoPlaces).format(bounded)
            } else formulaFormatter?.format(presentation) ?: existing
        } else data.presentationString
        binding.value = if (data.presentationUnavailable || (VirtualPid.isSpeedLimitDelta(data.display.pid) && !data.hasReceivedReading)) "--" else number + unit
        binding.valueElement.setTextColor(
            if (data.currentAlarm.value != null) data.currentAlarm.value!!.color else
                if (data.modifierWindowIncomplete) android.graphics.Color.rgb(0, 223, 255) else android.graphics.Color.WHITE
        )
    }

    private var currentDisplayData: GaugeData? = null

    val alarmObserver = object : AwareObserver<Coloring>() {
        override fun onChanged(value: Coloring?) {
            binding.alarm = value?.color
            binding.valueElement.setTextColor(value?.color ?: if (currentDisplayData?.modifierWindowIncomplete == true) android.graphics.Color.rgb(0, 223, 255) else android.graphics.Color.WHITE)
        }
    }
}