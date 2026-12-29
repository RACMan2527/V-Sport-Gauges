package com.aatorque.stats

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources.NotFoundException
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.BlendModeColorFilterCompat
import androidx.core.graphics.BlendModeCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import com.aatorque.datastore.Coloring
import com.aatorque.datastore.MaxControl
import com.aatorque.prefs.SettingsViewModel
import com.aatorque.stats.databinding.FragmentGaugeBinding
import com.aatorque.utils.AwareObserver
import com.github.anastr.speedviewlib.RaySpeedometer
import com.github.anastr.speedviewlib.Speedometer
import com.github.anastr.speedviewlib.components.Section
import com.github.anastr.speedviewlib.components.indicators.Indicator
import com.github.anastr.speedviewlib.components.indicators.TriangleIndicator
import timber.log.Timber
import java.util.Locale

const val NUM_TICKS = 3
val MIN_MAX_DEFAULT = Pair(0f, 100f)
class RoundGauge : DashboardRenderFragment() {

    private var rootView: View? = null
    private val mClock: RoundGaugeView
        get() {
            return binding.dial
        }
    private val mRayClock: RaySpeedometer
        get() {
            return binding.ray
        }
    private val mMax: Speedometer
        get() {
            return binding.dialMax
        }
    private val mMin: Speedometer
        get() = binding.dialMin
    private val mAllTime: Speedometer
        get() {
            return binding.dialAllTime
        }
    private val peakLabelHandler = Handler(Looper.getMainLooper())
    private val unitBlinkHandler = Handler(Looper.getMainLooper())
    private var unitBlinkTask: Runnable? = null
    private var unitBlinkUntil = 0L
    private var dailyMaxSeen: Double? = null
    private var dailyMinSeen: Double? = null
    private var hidePeakLabelRunnable: Runnable? = null
    private var allTimePeakSeen: Double? = null
    private var allTimePeakEnabled = false
    private var allTimePeakKey: String? = null
    lateinit var settingsViewModel: SettingsViewModel

    private var currentGaugeData: GaugeData? = null
    private var lastRenderedParked = false
    private var rayOn = false
    private var gpsSavedIndicator: Indicator<*>? = null

    private fun setGpsUnavailable(unavailable: Boolean) {
        if (unavailable && !mClock.readingUnavailable) {
            gpsSavedIndicator = mClock.indicator
            mClock.setIndicator(Indicator.Indicators.NoIndicator)
            mRayClock.visibility = View.INVISIBLE
        } else if (!unavailable && mClock.readingUnavailable) {
            gpsSavedIndicator?.let { mClock.indicator = it }
            gpsSavedIndicator = null
            mRayClock.visibility = if (rayOn) View.VISIBLE else View.INVISIBLE
        }
        mClock.readingUnavailable = unavailable
    }
    private lateinit var binding: FragmentGaugeBinding


    override fun onAttach(context: Context) {
        super.onAttach(context)
        settingsViewModel = ViewModelProvider(requireParentFragment())[SettingsViewModel::class.java]
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!::binding.isInitialized) return
        outState.putBoolean("ticksOn", binding.ticksOn == true)
        outState.putDouble("scaleCenter", mClock.scaleCenter)
        outState.putBoolean("centerZero", mClock.centerZero)
        outState.putInt("scaleTicks", mClock.scaleCounts.ticks)
        outState.putInt("scaleLabels", mClock.scaleCounts.labels)
        outState.putInt("maxMarksOn", binding.showLimitMarked?.number ?: MaxControl.OFF_VALUE)
        outState.putInt("maxOn", binding.showLimitBelow?.number ?: MaxControl.OFF_VALUE)
        outState.putFloat("torqueMin", binding.minMax?.first ?: MIN_MAX_DEFAULT.first)
        outState.putFloat("torqueMax", binding.minMax?.second ?: MIN_MAX_DEFAULT.second)
        outState.putBoolean("rayOn", rayOn)
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        Timber.i("onCreateView")
        binding = FragmentGaugeBinding.inflate(inflater, container, false)
        settingsViewModel.typefaceLiveData.observe(viewLifecycleOwner, this::setupTypeface)
        val view = binding.root
        rootView = view
       return rootView
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        InstrumentLifecycle.changes.observe(viewLifecycleOwner) { parked ->
            if (parked != lastRenderedParked) currentGaugeData?.let(::onUpdate)
        }
        mMax.indicator = TriangleIndicator(requireContext())
        mMax.indicator.color = requireContext().theme.obtainStyledAttributes(intArrayOf(R.attr.themedNeedleColor)).getColor(0, Color.RED)
        mMin.indicator = TriangleIndicator(requireContext())
        mMin.indicator.color = Color.CYAN
        mMin.clearSections()
        mMin.addSections(Section(0f, 1f, android.R.color.transparent))
        mAllTime.indicator = TriangleIndicator(requireContext())
        mAllTime.indicator.color = Color.WHITE
        mAllTime.clearSections()
        mAllTime.addSections(Section(0f, 1f, android.R.color.transparent))
        mMax.clearSections()
        mMax.addSections(
            Section(
                0f, 1f,
                android.R.color.transparent
            )
        )
        mRayClock.clearSections()
        mRayClock.addSections(
            Section(
                0f, 1f,
                requireContext().theme.obtainStyledAttributes(intArrayOf(R.attr.themedNeedleColor))
                    .getColor(
                        0, Color.WHITE
                    )
            )
        )
        savedInstanceState?.let {
            state ->
            val savedMin = state.getFloat("torqueMin", MIN_MAX_DEFAULT.first).toInt()
            val savedMax = state.getFloat("torqueMax", MIN_MAX_DEFAULT.second).toInt()
            mClock.scaleCenter = state.getDouble("scaleCenter", 0.0)
            mClock.centerZero = state.getBoolean("centerZero", true)
            mClock.scaleCounts = GaugeScaleSettings.normalize(
                state.getInt("scaleTicks", 11), state.getInt("scaleLabels", 3), round = true,
                crossesZero = mClock.centerZero && minOf(savedMin, savedMax) < mClock.scaleCenter && maxOf(savedMin, savedMax) > mClock.scaleCenter
            )
            setMinMax(savedMin, savedMax)
            binding.executePendingBindings()
            turnMinMaxMarksEnabled(
                MaxControl.forNumber(
                    state.getInt(
                        "maxMarksOn",
                        MaxControl.OFF_VALUE
                    )
                )
            )
            turnMinMaxTextViewsEnabled(
                MaxControl.forNumber(
                    state.getInt(
                        "maxOn",
                        MaxControl.OFF_VALUE
                    )
                )
            )
            turnRaysEnabled(state.getBoolean("rayOn", false))
            turnTickEnabled(state.getBoolean("ticksOn", false))
        }
        binding.unitOverlay.dial = mClock
        mClock.unitOverlay = binding.unitOverlay
        applyGaugeTypography()
        mClock.overlayUnitColor = requireContext().theme.obtainStyledAttributes(intArrayOf(R.attr.themedGaugeLabelColor)).let { attrs ->
            try { attrs.getColor(0, mClock.unitTextColor) } finally { attrs.recycle() }
        }
        mClock.unitTextColor = Color.TRANSPARENT
        mClock.invalidate()
    }

    fun applyGaugeTypography(tickOffsetPreview: Int? = null) {
        if (!isAdded || !::binding.isInitialized) return
        val prefs = requireContext().getSharedPreferences("gauge_typography", Context.MODE_PRIVATE)
        mClock.textSize = intArrayOf(10, 15, 20)[prefs.getInt("round_font", 1).coerceIn(0, 2)] * resources.displayMetrics.scaledDensity
        val attributes = requireContext().theme.obtainStyledAttributes(intArrayOf(com.github.anastr.speedviewlib.R.attr.sv_tickPadding))
        val baseline = try { attributes.getDimension(0, 0f) } finally { attributes.recycle() }
        mClock.tickPadding = baseline + (tickOffsetPreview ?: prefs.getInt("round_tick_offset", 0)).coerceIn(-25, 25) * resources.displayMetrics.density
        setBackground(mClock, if (binding.ticksOn == true) NUM_TICKS else 0)
        mClock.invalidate()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        mClock.invalidate()
        mRayClock.invalidate()
    }

    fun setupTypeface(typeface: Typeface) {
        binding.font = typeface
    }

    fun turnMinMaxMarksEnabled(enabled: MaxControl) {
        binding.showLimitMarked = MaxControl.OFF // Marker visibility is controlled individually by updateDailyMarkers().
    }

    fun turnMinMaxTextViewsEnabled(enabled: MaxControl) {
        binding.showLimitBelow = enabled
    }

    fun turnTickEnabled(enabled: Boolean) {
        binding.ticksOn = enabled
        setBackground(mClock, if (enabled) NUM_TICKS else 0)
    }

    fun turnWholeNumbers(enabled: Boolean) {
        binding.wholeNumbers = enabled
    }

    fun turnRaysEnabled(enabled: Boolean) {
        rayOn = enabled
        mRayClock.visibility = if (enabled) View.VISIBLE else View.INVISIBLE
        if (enabled) {
            //also hide the needle on the clocks
            mRayClock.setIndicator(Indicator.Indicators.NoIndicator)
        }

        //this is to enable an image as indicator.
        val indicatorDrawable =
            requireContext().theme.obtainStyledAttributes(intArrayOf(R.attr.themedNeedle))
                .getDrawable(0)
        val imageIndicator = SizedImageIndicator(requireContext(), indicatorDrawable!!)
        val color = mClock.indicator.color
        Timber.i("IndicatorColor: $color")
        if (color == 1996533487) {       // if indicator color in the style is @color:aqua, make it an imageindicator
            mClock.indicator = imageIndicator
            mRayClock.indicatorLightColor = Color.parseColor("#00FFFFFF")
        } else {
            //mClockLeft.setIndicator(Indicator.Indicators.HalfLineIndicator);
            //mClockCenter.setIndicator(Indicator.Indicators.HalfLineIndicator);
            //mClockRight.setIndicator(Indicator.Indicators.HalfLineIndicator);

            // do something to get the other type of indicator
        }

        // if rays on, turn off everything else.
        // it doesn't look too efficient at the moment, but that's to prevent the theme from adding an indicator to the rays.
        if (enabled) {
            mClock.setIndicator(Indicator.Indicators.NoIndicator)
            mRayClock.setIndicator(Indicator.Indicators.NoIndicator)

            //make indicatorlight color transparent if you don't need it:
            mClock.indicatorLightColor = Color.parseColor("#00FFFFFF")
            //
            mRayClock.indicatorLightColor = Color.parseColor("#00FFFFFF")
        } else if (color == -14575885) {
            //if theme has transparent indicator color, give clocks a custom image indicator
            //todo: do this on other fragments as well
            mClock.indicator = imageIndicator
            mClock.indicatorLightColor = Color.parseColor("#00FFFFFF")
            mRayClock.indicatorLightColor = Color.parseColor("#00FFFFFF")
        }
    }

    fun setupClock(data: GaugeData) {
        setGpsUnavailable(false)
        val customCenter = GaugeScaleSettings.center(data.display, true)
        mClock.scaleCenter = customCenter ?: 0.0
        mClock.centerZero = customCenter != null || !data.display.hasCenterZero() || data.display.centerZero
        mClock.scaleCounts = GaugeScaleSettings.read(data.display, round = true)
        binding.visible = data.pid != null


        val iconDrawableName = data.getDrawableName() ?: "ic_none"
        val iconText = if (data.display.showLabel) data.display.label else ""

        // get min/max values and unit from torque
        val context = requireContext()

        val drawable = if (iconDrawableName != "ic_none") try {
            context.theme.getDrawable(
                resources.getIdentifier(
                    iconDrawableName,
                    "drawable",
                    context.packageName,
                )
            )
        } catch (e: NotFoundException) {
            null
        } else null

        binding.title = iconText
        stopUnitBlink()
        mClock.unit = data.formattedUnit
        dailyMaxSeen = DailyPeakStore.get(context, data.display)
        dailyMinSeen = DailyPeakStore.get(context, data.display, true)
        binding.unitOverlay.invalidate()

        drawable?.colorFilter = BlendModeColorFilterCompat.createBlendModeColorFilterCompat(
            mClock.unitTextColor,
            BlendModeCompat.SRC_ATOP,
        )

        binding.icon = drawable
        setMinMax(data.display.minValue, data.display.maxValue)
        // Apply the new gauge range before restoring saved values, or setSpeedAt() may clamp them to the previous range.
        binding.executePendingBindings()
        lastRenderedParked = InstrumentLifecycle.isParked
        val initialPosition = if (lastRenderedParked) mClock.scalePosition(0f) else mClock.minSpeed
        mClock.setSpeedAt(initialPosition)
        mMax.setSpeedAt(mMax.minSpeed)
        mMin.setSpeedAt(mMin.minSpeed)
        mAllTime.setSpeedAt(mAllTime.minSpeed)
        mRayClock.setSpeedAt(if (lastRenderedParked) initialPosition else mRayClock.minSpeed)
        binding.limitValue = "-"
        turnTickEnabled(data.display.ticksActive)
        turnMinMaxMarksEnabled(data.display.maxMarksActive)
        mMax.indicator.color = requireContext().theme.obtainStyledAttributes(intArrayOf(R.attr.themedNeedleColor)).getColor(0, Color.RED)
        turnMinMaxTextViewsEnabled(data.display.maxValuesActive)
        turnRaysEnabled(data.display.highVisActive)
        turnWholeNumbers(data.display.wholeNumbers)
        hidePeakLabelRunnable?.let(peakLabelHandler::removeCallbacks)
        hidePeakLabelRunnable = null
        binding.textAllTimePeak.visibility = View.GONE
        allTimePeakEnabled = data.display.allTimePeakActive
        allTimePeakKey = data.display.pid.takeIf { it.isNotBlank() }?.let { AllTimePeakStore.key(it) }
        allTimePeakSeen = null
        mAllTime.visibility = View.INVISIBLE
        updateDailyMarkers(data.display)
        if (allTimePeakEnabled) {
            val savedPeak = data.display.pid.takeIf { it.isNotBlank() }
                ?.let { AllTimePeakStore.get(requireContext(), data.display) }
            if (savedPeak != null && savedPeak.isFinite()) {
                mAllTime.setSpeedAt(mClock.scalePosition(savedPeak.toFloat()))
                mAllTime.visibility = View.VISIBLE
                allTimePeakSeen = savedPeak
                showAllTimePeakLabel(savedPeak, data.display.wholeNumbers)
            }
        }

        alarmObserver.bind(viewLifecycleOwner, data.currentAlarm)
        // Register last: GaugeData invokes this callback immediately and may already hold a reading.
        data.notifyUpdate = this::onUpdate
    }

    private fun showAllTimePeakLabel(value: Double, wholeNumbers: Boolean) {
        hidePeakLabelRunnable?.let(peakLabelHandler::removeCallbacks)
        val formatter = if (wholeNumbers) GaugeData.intPlaces else GaugeData.twoPlaces
        binding.textAllTimePeak.text = "PEAK: ${formatter.format(value)}"
        binding.textAllTimePeak.visibility = View.VISIBLE
        val hideLabel = Runnable {
            if (::binding.isInitialized) {
                binding.textAllTimePeak.visibility = View.GONE
            }
            hidePeakLabelRunnable = null
        }
        hidePeakLabelRunnable = hideLabel
        peakLabelHandler.postDelayed(hideLabel, 15_000L)
    }

    private fun stopUnitBlink() {
        unitBlinkTask?.let(unitBlinkHandler::removeCallbacks)
        unitBlinkTask = null
        unitBlinkUntil = 0L
        if (::binding.isInitialized) binding.unitOverlay.alpha = 1f
    }

    private fun startUnitBlink() {
        if (!::binding.isInitialized || mClock.unit.isEmpty()) return
        unitBlinkTask?.let(unitBlinkHandler::removeCallbacks)
        unitBlinkUntil = android.os.SystemClock.uptimeMillis() + 3_000L
        binding.unitOverlay.alpha = 1f
        val task = object : Runnable {
            override fun run() {
                if (!isAdded || !::binding.isInitialized) return
                if (android.os.SystemClock.uptimeMillis() >= unitBlinkUntil) {
                    stopUnitBlink()
                    return
                }
                binding.unitOverlay.alpha = if (binding.unitOverlay.alpha > 0f) 0f else 1f
                unitBlinkHandler.postDelayed(this, 500L)
            }
        }
        unitBlinkTask = task
        unitBlinkHandler.postDelayed(task, 500L)
    }

    override fun onDestroyView() {
        currentGaugeData?.notifyUpdate = null
        currentGaugeData = null
        stopUnitBlink()
        if (::binding.isInitialized) mClock.unitOverlay = null
        hidePeakLabelRunnable?.let(peakLabelHandler::removeCallbacks)
        hidePeakLabelRunnable = null
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()
        if (!::binding.isInitialized) return
        applyGaugeTypography()
        if (!allTimePeakEnabled) return
        val key = allTimePeakKey ?: return
        val peak = requireContext().getSharedPreferences("all_time_peaks", Context.MODE_PRIVATE)
            .getString(key, null)?.toDoubleOrNull()
        if (peak != null && peak.isFinite()) {
            mAllTime.setSpeedAt(mClock.scalePosition(peak.toFloat()))
            mAllTime.visibility = View.VISIBLE
        } else {
            mAllTime.visibility = View.INVISIBLE
        }
    }

    private fun setMinMax(minspeed: Int, maxspeed: Int) {
        val minimum = minspeed.toFloat()
        var maximum = maxspeed.toFloat()
        if (minspeed > maxspeed) {
            Timber.e("Maxspeed is not greater than minspeed min:${minspeed} max:${maxspeed}")
        } else if (minimum == maximum) {
            Timber.e("Maxspeed is equal to minspeed min:${minspeed} max:${maxspeed}")
            maximum += 1f
        }
        val minLimit = minimum.coerceAtMost(maximum)
        val maxLimit = maximum.coerceAtLeast(minimum)
        val format = if (
            (maxLimit - minLimit) < (NUM_TICKS - 1)
        ) "%.1f" else "%.0f"
        binding.minMax = Pair(minLimit, maxLimit)
        val locale = Locale.getDefault()
        binding.tickFormatter = { _, speed ->
            if (mClock.usesSelectableScale) {
                val scale = mClock.scaleCounts
                val zero = mClock.centerZero && minLimit < mClock.scaleCenter && maxLimit > mClock.scaleCenter
                val labels = scale.labelsFor(zero)
                val precision = GaugeScale.labelPrecision(minLimit.toDouble(), maxLimit.toDouble(), labels, mClock.centerZero, mClock.scaleCenter)
                // Use the actual angular position supplied by SpeedView, not
                // a callback index that may refer to a previous tick list.
                val position = ((speed.toDouble() - minLimit) / (maxLimit - minLimit)).coerceIn(0.0, 1.0)
                val actual = GaugeScale.valueAt(position, minLimit.toDouble(), maxLimit.toDouble(), mClock.centerZero, mClock.scaleCenter)
                GaugeScale.formatLabel(actual, locale, precision)
            }
            else format.format(locale, speed)
        }
    }

    private fun updateDailyMarkers(display: com.aatorque.datastore.Display) {
        val showMax = display.maxMarksActive == MaxControl.MAX || display.maxMarksActive == MaxControl.BOTH
        val showMin = display.maxMarksActive == MaxControl.MIN || display.maxMarksActive == MaxControl.BOTH
        val dailyMax = if (showMax) DailyPeakStore.get(requireContext(), display) else null
        val dailyMin = if (showMin) DailyPeakStore.get(requireContext(), display, true) else null
        mMax.visibility = if (dailyMax != null) View.VISIBLE else View.INVISIBLE
        mMin.visibility = if (dailyMin != null) View.VISIBLE else View.INVISIBLE
        dailyMax?.let { mMax.setSpeedAt(mClock.scalePosition(it.toFloat())) }
        dailyMin?.let { mMin.setSpeedAt(mClock.scalePosition(it.toFloat())) }
        if (display.maxValuesActive == MaxControl.MIN)
            binding.showLimitBelow = if (dailyMin == null) MaxControl.OFF else MaxControl.MIN
    }

    private fun updateModifierValueColor(data: GaugeData) {
        mClock.speedTextColor = if (data.currentAlarm.value != null) data.currentAlarm.value!!.color else
            if (data.modifierWindowIncomplete) Color.rgb(0, 223, 255) else Color.WHITE
    }

    private fun onUpdate(data: GaugeData) {
        currentGaugeData = data
        val parked = InstrumentLifecycle.isParked
        val wasParked = lastRenderedParked
        lastRenderedParked = parked
        val unavailable = !parked && (data.presentationUnavailable || (VirtualPid.isSpeedLimitDelta(data.display.pid) && !data.hasReceivedReading))
        setGpsUnavailable(unavailable)
        updateModifierValueColor(data)
        if (unavailable) {
            mClock.speedTextColor = Color.TRANSPARENT
            updateDailyMarkers(data.display)
            return
        }
        val fVal = if (parked) 0f else data.presentationValue.toFloat()
        if (data.hasReceivedReading && data.lastData.isFinite() && allTimePeakEnabled) {
            val saved = AllTimePeakStore.get(requireContext(), data.display)
            if (saved != null && saved.isFinite()) {
                mAllTime.setSpeedAt(mClock.scalePosition(saved.toFloat()))
                mAllTime.visibility = View.VISIBLE
                val previous = allTimePeakSeen
                allTimePeakSeen = saved
                if (previous == null || saved > previous) {
                    showAllTimePeakLabel(saved, data.display.wholeNumbers)
                }
            }
        }
        val positionValue = mClock.scalePosition(fVal)
        if (!parked || !wasParked) {
            mClock.speedTo(positionValue, GaugeRefresher.REFRESH_INTERVAL)
            mRayClock.speedTo(positionValue, GaugeRefresher.REFRESH_INTERVAL)
        }
        updateDailyMarkers(data.display)
        // A null prior record is the day's initial baseline, not a notification.
        val latestMax = DailyPeakStore.get(requireContext(), data.display)
        val latestMin = DailyPeakStore.get(requireContext(), data.display, true)
        val newMax = dailyMaxSeen != null && latestMax != null && latestMax > dailyMaxSeen!!
        val newMin = dailyMinSeen != null && latestMin != null && latestMin < dailyMinSeen!!
        val blinkMax = DailyPeakStore.shouldBlink(data.display, false, latestMax, newMax)
        val blinkMin = DailyPeakStore.shouldBlink(data.display, true, latestMin, newMin)
        dailyMaxSeen = latestMax
        dailyMinSeen = latestMin
        if (blinkMax || blinkMin) startUnitBlink()
        if (data.display.maxValuesActive != MaxControl.OFF) {
            val possibleValue =
                if (data.display.maxValuesActive == MaxControl.MAX) data.maxValue else data.minValue
            if (possibleValue.isFinite()) {
                binding.limitValue = "%.${
                    if (possibleValue >= 1000 || data.display.wholeNumbers) '0' else '1'
                }f".format(
                    Locale.getDefault(),
                    possibleValue
                )
            }
        }
    }

    val alarmObserver = object: AwareObserver<Coloring>() {
        override fun onChanged(value: Coloring?) {
            mClock.setAlarm(value)
            // The alarm overrides the temporary modifier warm-up indicator.
            mClock.speedTextColor = if (mClock.readingUnavailable) Color.TRANSPARENT else if (value != null) value.color else
                if (currentGaugeData?.modifierWindowIncomplete == true) Color.rgb(0, 223, 255) else Color.WHITE
        }
    }
}
