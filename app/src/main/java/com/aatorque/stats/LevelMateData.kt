package com.aatorque.stats

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * Read-only LevelMate protocol adapted from timsys512/home-assistant-levelmate
 * and K5PTB/home-assistant-levelmate (MIT; see assets/licenses/levelmate.txt).
 * All incoming samples retain their actual callback timestamp.
 */
internal class LevelMateData {
    enum class Channel { SIDE, FRONT, TEMPERATURE }
    private data class Reading(val value: Double, val receivedAt: Long)
    data class Snapshot(val sideIn: Double?, val frontIn: Double?, val tempF: Double?,
                        val sideAt: Long? = null, val frontAt: Long? = null, val tempAt: Long? = null) {
        /** FL, FR, RL, RR, relative to the highest corner. Positive means raise. */
        fun corners(): List<Double>? {
            val s = sideIn ?: return null
            val f = frontIn ?: return null
            val left = maxOf(0.0, -s)
            val right = maxOf(0.0, s)
            val front = maxOf(0.0, f)
            val rear = maxOf(0.0, -f)
            return listOf(left + front, right + front, left + rear, right + rear)
        }
    }
    private val readings = mutableMapOf<Channel, Reading>()
    @Synchronized fun clear() = readings.clear()
    @Synchronized fun accept(channel: Channel, bytes: ByteArray, at: Long): Boolean {
        val size = if (channel == Channel.TEMPERATURE) 4 else 2
        if (at < 0L || bytes.size != size) return false
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val value = if (channel == Channel.TEMPERATURE) buffer.float.toDouble() * 1.8 + 32.0
                    else buffer.short.toDouble() * 0.25
        if (!value.isFinite() || (readings[channel]?.receivedAt ?: Long.MIN_VALUE) > at) return false
        readings[channel] = Reading(value, at)
        return true
    }
    @Synchronized fun snapshot(now: Long): Snapshot {
        fun fresh(channel: Channel) = readings[channel]?.takeIf {
            now >= it.receivedAt && now - it.receivedAt <= FRESH_MS
        }
        val side = fresh(Channel.SIDE)
        val front = fresh(Channel.FRONT)
        val temp = fresh(Channel.TEMPERATURE)
        return Snapshot(side?.value, front?.value, temp?.value, side?.receivedAt, front?.receivedAt, temp?.receivedAt)
    }
    companion object {
        const val FRESH_MS = 20_000L
        val EMPTY = Snapshot(null, null, null)
    }
}

/** Shared presentation contract for accessory telemetry, not ECU PIDs. */
internal data class AccessoryValue(val number: Double?, val text: String, val sourceTimes: List<Long> = emptyList())

internal object LevelMatePids {
    const val PREFIX = "VS_LVL_"
    val definitions = listOf(
        VirtualPid.Definition(PREFIX+"SIDE", "LVL SIDE", "in", 6, -6),
        VirtualPid.Definition(PREFIX+"END", "LVL F/R", "in", 6, -6),
        VirtualPid.Definition(PREFIX+"FL", "LVL FL", "in", 12),
        VirtualPid.Definition(PREFIX+"FR", "LVL FR", "in", 12),
        VirtualPid.Definition(PREFIX+"RL", "LVL RL", "in", 12),
        VirtualPid.Definition(PREFIX+"RR", "LVL RR", "in", 12),
        VirtualPid.Definition(PREFIX+"TEMP", "LVL TEMP", "°F", 150, -40),
        VirtualPid.Definition(PREFIX+"SIDE_RAISE", "LVL SIDE RAISE", "in", 6),
        VirtualPid.Definition(PREFIX+"END_RAISE", "LVL F/R RAISE", "in", 6)
    )
    fun isLevelMate(selection: String) = selection.removePrefix(VirtualPid.PREFIX).startsWith(PREFIX)
    fun isText(selection: String) = isLevelMate(selection) && selection.endsWith("_RAISE")
    fun value(selection: String, sample: LevelMateData.Snapshot): AccessoryValue? {
        val id = selection.removePrefix(VirtualPid.PREFIX).removePrefix(PREFIX)
        fun format(value: Double) = String.format(Locale.US, "%.2f", value)
        fun numeric(value: Double?, vararg at: Long?) = value?.let { AccessoryValue(it, format(it), at.filterNotNull()) }
        fun raise(value: Double?, positive: String, negative: String, at: Long?) = value?.let {
            val text = when {
                it > 0 -> positive + " " + format(it)
                it < 0 -> negative + " " + format(-it)
                else -> "LEVEL " + format(0.0)
            }
            AccessoryValue(null, text, listOfNotNull(at))
        }
        return when (id) {
            "SIDE" -> numeric(sample.sideIn, sample.sideAt)  // positive = raise right
            "END" -> numeric(sample.frontIn, sample.frontAt)  // positive = raise front
            "TEMP" -> sample.tempF?.let { AccessoryValue(it, String.format(Locale.US,"%.1f",it), listOfNotNull(sample.tempAt)) }
            "SIDE_RAISE" -> raise(sample.sideIn, "R", "L", sample.sideAt)
            "END_RAISE" -> raise(sample.frontIn, "F", "REAR", sample.frontAt)
            "FL", "FR", "RL", "RR" -> numeric(sample.corners()?.get(listOf("FL","FR","RL","RR").indexOf(id)), sample.sideAt, sample.frontAt)
            else -> null
        }
    }
}

internal object AccessoryPids {
    fun owns(selection: String) = TireLincPids.isTrailer(selection) || LevelMatePids.isLevelMate(selection)
    fun isText(selection: String) = TireLincPids.isPair(selection) || LevelMatePids.isText(selection)
    fun missingText(selection: String) = if (TireLincPids.isPair(selection)) "-- / --" else "--"
}
