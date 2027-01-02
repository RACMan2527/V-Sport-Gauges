package com.aatorque.stats

import android.os.SystemClock
import android.icu.math.BigDecimal
import android.icu.text.NumberFormat
import androidx.lifecycle.MutableLiveData
import com.aatorque.datastore.Coloring
import com.aatorque.datastore.Display
import com.aatorque.datastore.Operation
import com.ezylang.evalex.BaseException
import com.ezylang.evalex.Expression
import com.ezylang.evalex.data.EvaluationValue
import timber.log.Timber
import java.util.concurrent.ScheduledFuture
import java.util.ArrayDeque

class GaugeData(var display: Display) {
    companion object {
        const val PREFIX = "torque_"
        val drawableRegex = Regex("res/drawable/(?<name>.+)\\.[a-z]+")
        val twoPlaces: NumberFormat = NumberFormat.getNumberInstance()
        val intPlaces: NumberFormat = NumberFormat.getIntegerInstance()
    }

    init {
        twoPlaces.maximumFractionDigits = 2
        twoPlaces.minimumFractionDigits = 0
        twoPlaces.isGroupingUsed = true
        intPlaces.isGroupingUsed = true
        twoPlaces.roundingMode = BigDecimal.ROUND_HALF_UP
        twoPlaces.roundingMode = BigDecimal.ROUND_HALF_UP
    }

    // Modifier notation is presentation-only; persisted PID units remain unchanged.
    val formattedUnit: String
        get() {
            val unit = if (AccessoryPids.isText(display.pid)) VirtualPid.find(display.pid)?.unit.orEmpty() else display.unit.trim()
            if (AccessoryPids.isText(display.pid)) return unit
            return if (!display.modifierEnabled || unit.isEmpty()) unit else when (display.modifierType) {
                1 -> "Δ$unit"
                2 -> "[$unit]"
                else -> unit
            }
        }

    var pid: String? = null
        get() {
            return if (display.disabled || VirtualPid.retired(display.pid)) null else field
        }
    var minValue: Double = Double.POSITIVE_INFINITY
    var maxValue: Double = Double.NEGATIVE_INFINITY
    private var expression: Expression? = null
    var lastDataStr: String = "-"
    var refreshTimer: ScheduledFuture<*>? = null
    var hasReceivedNonZero = false
    var hasReceivedReading = false
    var lastNativePairAt = -1L
    var lastGpsFixMs = -1L
    private val gaugeCursor = GaugePidCursor()
    internal fun consumeGaugeQuality(quality: PidValidator.Result, generation: Long?): PidValidator.Result =
        gaugeCursor.consume(quality, generation)

    /** Invalidate the live value without discarding historical peaks. */
    fun invalidateGpsReading(): Boolean {
        val changed = hasReceivedReading || lastDataStr != "--"
        if (changed) {
            resetStatisticalHistory()
            lastDataStr = "--"
            currentAlarm.postValue(null)
        }
        lastNativePairAt = -1L
        lastGpsFixMs = -1L
        return changed
    }
    // A modifier must observe a source update after activation before seeding history.
    @Volatile var modifierAwaitingFreshSample = display.modifierEnabled && display.modifierType in 1..2
    var allowInitialZeroUpdates = false
    var currentAlarm = MutableLiveData<Coloring?>()

    var notifyUpdate: ((GaugeData) -> Unit)? = null
        set(value) {
            field = value
            value?.let { it(this) }
        }

    val presentationValue: Double get() = lastData
    val presentationString: String get() = lastDataStr
    val virtualRollingUnavailable: Boolean get() = display.modifierEnabled && display.modifierType == 2 && VirtualPid.find(display.pid) != null
    val presentationUnavailable: Boolean get() = !hasReceivedReading &&
        (AccessoryPids.owns(display.pid) || VirtualPid.retired(display.pid) || virtualRollingUnavailable || VirtualPid.find(display.pid)?.let { VirtualPid.isRollingFuel(it.id) || VirtualPid.isFuelComparison(it.id) || VirtualPid.nativeOnly(it.id) } == true)

    var lastData: Double = 0.0
        private set

    // Stage 1 of the statistical modifiers: apply Trend AFTER unit/script conversion.
    // A zero window preserves the original gauge behavior and existing saved settings.
    private data class TrendSample(val elapsedMs: Long, val convertedValue: Double)
    private val trendSamples = ArrayDeque<TrendSample>()
    private var trendWindowMs: Long = 0L
    var trendWindowComplete: Boolean = true
        private set

    @Synchronized
    fun configureTrendWindow(windowSeconds: Int) {
        require(windowSeconds >= 0) { "Trend window must be non-negative" }
        val newWindow = windowSeconds.toLong() * 1000L
        if (trendWindowMs != newWindow) {
            trendWindowMs = newWindow
            trendSamples.clear()
            trendWindowComplete = newWindow == 0L
        }
    }

    @Synchronized
    fun resetTrendHistory() {
        trendSamples.clear()
        trendWindowComplete = trendWindowMs == 0L
    }

    // Trend is the current converted value's deviation from its time-weighted
    // rolling mean. Use trapezoidal integration between actual observations,
    // including an interpolated value at the window boundary.
    // Never treat a polling interruption as elapsed observed history.
    private fun trendValue(converted: Double, nowMs: Long): Double {
        if (trendWindowMs == 0L) return converted
        val previous = trendSamples.peekLast()
        val gapLimitMs = maxOf(2000L, minOf(10000L, trendWindowMs / 4L))
        if (previous != null && (nowMs <= previous.elapsedMs ||
                    nowMs - previous.elapsedMs > gapLimitMs)) {
            trendSamples.clear()
        }
        trendSamples.addLast(TrendSample(nowMs, converted))
        val cutoff = nowMs - trendWindowMs
        while (trendSamples.size > 1 && trendSamples.elementAt(1).elapsedMs <= cutoff) {
            trendSamples.removeFirst()
        }
        val first = trendSamples.peekFirst()
        trendWindowComplete = first.elapsedMs <= cutoff
        if (trendSamples.size == 1) return 0.0

        var area = 0.0
        var startMs = maxOf(cutoff, first.elapsedMs)
        var previousValue = first.convertedValue
        var previousMs = first.elapsedMs
        for (sample in trendSamples.drop(1)) {
            if (sample.elapsedMs <= startMs) {
                previousMs = sample.elapsedMs
                previousValue = sample.convertedValue
                continue
            }
            val span = (sample.elapsedMs - previousMs).toDouble()
            val startValue = if (startMs > previousMs && span > 0.0) {
                previousValue + (sample.convertedValue - previousValue) *
                    (startMs - previousMs).toDouble() / span
            } else previousValue
            val duration = (sample.elapsedMs - startMs).toDouble()
            area += (startValue + sample.convertedValue) * 0.5 * duration
            startMs = sample.elapsedMs
            previousMs = sample.elapsedMs
            previousValue = sample.convertedValue
        }
        val duration = nowMs - maxOf(cutoff, first.elapsedMs)
        return if (duration > 0L) converted - area / duration.toDouble() else 0.0
    }

    // Stage 2: a rolling arithmetic mean of valid, post-conversion samples.
    // Only one statistical modifier may be active on a gauge at a time.
    enum class StatisticalModifier { NONE, TREND, ROLLING_AVERAGE }
    private var modifier = StatisticalModifier.NONE
    // A single startup zero is unconfirmed, not a Trend/average baseline.
    private var pendingInitialZero = false
    private var averageWindowMs = 0L
    private val averageSamples = ArrayDeque<TrendSample>()
    private var averageSum = 0.0
    var averageWindowComplete: Boolean = true
        private set
    private var averageStartedMs: Long? = null

    // Freeze the statistical clock while this gauge is not being polled.
    // A retained raw sample, never the displayed delta/mean, remains the baseline.
    private var modifierPausedAtMs: Long? = null

    @Synchronized
    fun pauseModifierHistory() {
        if (modifier == StatisticalModifier.NONE || modifierPausedAtMs != null) return
        modifierPausedAtMs = SystemClock.elapsedRealtime()
    }

    @Synchronized
    fun resumeModifierHistory() {
        val pausedAt = modifierPausedAtMs ?: return
        modifierPausedAtMs = null
        val now = SystemClock.elapsedRealtime()
        val awayMs = (now - pausedAt).coerceAtLeast(0L)
        val windowMs = when (modifier) {
            StatisticalModifier.TREND -> trendWindowMs
            StatisticalModifier.ROLLING_AVERAGE -> averageWindowMs
            else -> 0L
        }
        if (windowMs <= 0L || awayMs > windowMs) {
            resetStatisticalHistory()
            // The caller already verified a new Torque timestamp.
            modifierAwaitingFreshSample = false
            return
        }
        if (awayMs == 0L) return
        val shiftedTrend = trendSamples.map { it.copy(elapsedMs = it.elapsedMs + awayMs) }
        trendSamples.clear()
        trendSamples.addAll(shiftedTrend)
        val shiftedAverage = averageSamples.map { it.copy(elapsedMs = it.elapsedMs + awayMs) }
        averageSamples.clear()
        averageSamples.addAll(shiftedAverage)
        averageStartedMs = averageStartedMs?.plus(awayMs)
    }


    @Synchronized
    fun configureRollingAverageWindow(windowSeconds: Int) {
        require(windowSeconds > 0) { "Rolling average window must be positive" }
        val newWindow = windowSeconds.toLong() * 1000L
        if (modifier != StatisticalModifier.ROLLING_AVERAGE ||
            averageWindowMs != newWindow) {
            averageWindowMs = newWindow
            modifier = StatisticalModifier.ROLLING_AVERAGE
            resetStatisticalHistory()
        }
    }

    @Synchronized
    fun selectTrend(windowSeconds: Int) {
        require(windowSeconds > 0) { "Trend window must be positive" }
        val changed = modifier != StatisticalModifier.TREND
        modifier = StatisticalModifier.TREND
        configureTrendWindow(windowSeconds)
        if (changed) resetStatisticalHistory()
    }

    @Synchronized
    fun clearStatisticalModifier() {
        modifier = StatisticalModifier.NONE
        resetStatisticalHistory()
    }

    @Synchronized
    fun resetStatisticalHistory() {
        modifierPausedAtMs = null
        resetTrendHistory()
        modifierAwaitingFreshSample = modifier != StatisticalModifier.NONE
        hasReceivedReading = false
        pendingInitialZero = false
        averageSamples.clear()
        averageSum = 0.0
        averageStartedMs = null
        averageWindowComplete = modifier != StatisticalModifier.ROLLING_AVERAGE
    }

    private fun rollingAverage(converted: Double, nowMs: Long): Double {
        val previous = averageSamples.peekLast()
        val gapLimitMs = maxOf(2000L, minOf(10000L, averageWindowMs / 4L))
        if (previous != null && (nowMs <= previous.elapsedMs ||
                    nowMs - previous.elapsedMs > gapLimitMs)) {
            averageSamples.clear()
            averageSum = 0.0
            averageStartedMs = null
        }
        if (averageStartedMs == null) averageStartedMs = nowMs
        averageSamples.addLast(TrendSample(nowMs, converted))
        averageSum += converted
        val cutoff = nowMs - averageWindowMs
        // The window is complete only after a continuous observation interval.
        averageWindowComplete = nowMs - (averageStartedMs ?: nowMs) >= averageWindowMs
        while (averageSamples.size > 1 &&
            averageSamples.peekFirst().elapsedMs < cutoff) {
            averageSum -= averageSamples.removeFirst().convertedValue
        }
        return averageSum / averageSamples.size
    }

    val modifierWindowIncomplete: Boolean
        get() = when (modifier) {
            StatisticalModifier.NONE -> false
            StatisticalModifier.TREND -> !trendWindowComplete
            StatisticalModifier.ROLLING_AVERAGE -> !averageWindowComplete
        }

    // The protobuf fields travel with each Display through dashboard export/import.
    // Legacy dashboards have modifierEnabled=false and retain their original readings.
    init {
        if (display.modifierEnabled && !AccessoryPids.isText(display.pid)) {
            val seconds = display.modifierWindowSeconds.takeIf { it in 1..3600 } ?: 30
            when (display.modifierType) {
                1 -> selectTrend(seconds)
                2 -> configureRollingAverageWindow(seconds)
                else -> clearStatisticalModifier()
            }
        }
    }

    private var lastAccessoryValue: AccessoryValue? = null

    /** Numeric accessories use ordinary conversion, modifiers and alarms; text remains text.
     * Cached repeats do not masquerade as fresh physical samples. */
    internal fun updateAccessory(value: AccessoryValue?): Boolean {
        if (!AccessoryPids.isText(display.pid)) {
            if (value == null || value.number == null) {
                val changed = hasReceivedReading || lastDataStr != "--"
                if (changed) resetStatisticalHistory()
                lastAccessoryValue = null
                hasReceivedReading = false
                hasReceivedNonZero = false
                lastData = Double.NaN
                lastDataStr = "--"
                if (currentAlarm.value != null) currentAlarm.postValue(null)
                return changed
            }
            if (lastAccessoryValue == value) return false
            lastAccessoryValue = value
            modifierAwaitingFreshSample = false
            val prior = hasReceivedNonZero
            hasReceivedNonZero = true
            if (!updateReading(value.number, value.sourceTimes.maxOrNull())) {
                hasReceivedNonZero = prior
                return false
            }
            hasReceivedReading = true
            return true
        }
        val available = value != null
        val text = value?.text ?: AccessoryPids.missingText(display.pid)
        val number = value?.number ?: Double.NaN
        val changed = hasReceivedReading != available || lastDataStr != text
        hasReceivedReading = available
        hasReceivedNonZero = available
        lastData = number
        lastDataStr = text
        if (currentAlarm.value != null) currentAlarm.postValue(null)
        return changed
    }

    // Accept only finite raw and converted readings. Rejected samples leave the
    // last valid display value, min/max, and alarm state unchanged.
    fun updateReading(value: Double, sourceTimeMs: Long? = null): Boolean {
        if (!value.isFinite() || kotlin.math.abs(value) >= Float.MAX_VALUE.toDouble()) {
            Timber.w("Rejected non-finite PID reading $value for ${display.label}")
            return false
        }

        val converted = convertValue(value)
        if (!converted.first.isFinite() || !converted.first.toFloat().isFinite() ||
            converted.second == "Error") {
            Timber.w("Rejected invalid converted PID reading $value for ${display.label}")
            return false
        }

        // Dial geometry is not PID metadata. Preserve real readings outside
        // the chosen display range; reject explicit sentinel values.
        val reading = converted.first
        if (reading == Int.MAX_VALUE.toDouble() || reading == Int.MIN_VALUE.toDouble() ||
            kotlin.math.abs(reading) >= Float.MAX_VALUE.toDouble()) {
            return false
        }

        val output = synchronized(this) {
            // Torque can briefly return zero from its cache as a dashboard starts.
            // Confirm an initial zero twice; a real sustained zero remains valid.
            val historyEmpty = when (modifier) {
                StatisticalModifier.TREND -> trendSamples.isEmpty()
                StatisticalModifier.ROLLING_AVERAGE -> averageSamples.isEmpty()
                else -> false
            }
            if (historyEmpty && reading == 0.0 && !pendingInitialZero) {
                pendingInitialZero = true
                return false
            }
            pendingInitialZero = false
            val nowMs = sourceTimeMs ?: SystemClock.elapsedRealtime()
            when (modifier) {
                StatisticalModifier.NONE -> converted.first
                StatisticalModifier.TREND -> trendValue(converted.first, nowMs)
                StatisticalModifier.ROLLING_AVERAGE -> rollingAverage(converted.first, nowMs)
            }
        }
        lastData = output
        lastDataStr = if (modifier != StatisticalModifier.NONE) {
            (if (display.wholeNumbers) intPlaces else twoPlaces).format(output)
        } else converted.second
        if (lastData > maxValue) maxValue = lastData
        if (lastData < minValue) minValue = lastData
        updateAlarm(lastData)
        return true
    }

    private fun updateAlarm(field: Double) {
        if (!hasReceivedNonZero) {
            return
        }
        val newValue = display.alarmsList.firstOrNull {
            when (it.operation) {
                Operation.GT -> field > it.value
                Operation.GTE -> field >= it.value
                Operation.EQ -> field == it.value
                Operation.LT -> field < it.value
                Operation.LTE -> field <= it.value
                else -> false
            }
        }
        if (currentAlarm.value?.color != newValue?.color) {
            currentAlarm.postValue(newValue)
        }
    }


    init {
        val value = display.pid
        if (value.startsWith(PREFIX)) {
            pid = value.substring(PREFIX.length)
        } else if (VirtualPid.find(value) != null) {
            pid = value
            allowInitialZeroUpdates = true
        }
    }

    private fun convertValue(value: Double): Pair<Double, String> {
        val numberFormatter = if (display.wholeNumbers) intPlaces else twoPlaces
        if (!display.enableScript || display.customScript == "") {
            return Pair(value, try{
                numberFormatter.format(value)
            } catch (ex: IllegalArgumentException) {
                Timber.e("Exception formatting unconverted value $value", ex)
                value.toString()
            })
        }
        if (expression == null) {
            val strExp = display.customScript.replace("[x×]".toRegex(), "*")
            Timber.i("Attempting to make expression: $strExp")
            expression = Expression(strExp)
        }
        return try {
            val result = expression!!.with("a", value).evaluate()
            val asString = if (result.dataType == EvaluationValue.DataType.STRING) {
                result.stringValue
            } else {
                numberFormatter.format(result.numberValue)
            }
            Pair(result.numberValue.toDouble(), asString)
        } catch (ex: Exception) {
            when(ex) {
                is BaseException, is NoSuchElementException, is NumberFormatException -> {
                    Timber.e("Unable to parse", ex)
                    ex.printStackTrace()
                    Pair(0.0, "Error")
                }
                else -> throw ex
            }
        }
    }

    fun getDrawableName(): String? {
        val match = drawableRegex.matchEntire(display.icon)
        if (match != null) {
            return match.groups["name"]!!.value
        }
        return display.icon
    }

    fun sendNotifyUpdate() {
        // Background polling intentionally has no attached gauge view.
        // Keep polling and peak recording active without emitting an error per sample.
        notifyUpdate?.invoke(this)
    }

    fun stopRefreshing(isDestroying: Boolean = false) {
        refreshTimer?.cancel(true)
        refreshTimer = null
        if (virtualRollingUnavailable) hasReceivedReading = false
        if (isDestroying) {
            notifyUpdate = null
        }
    }

}