package com.aatorque.stats

import java.io.Reader
import kotlin.math.roundToInt

/** Pure CSV playback data. Never publishes to the live PID cache. */
internal object AplPlayback {
    enum class Channel(val key: String, val label: String, val unit: String, val color: Int,
                       val low: Double, val high: Double, val multiplier: Double = 1.0) {
        POWER("horsepower", "Power", "hp", 0xff8dbce8.toInt(), -100.0, 500.0),
        TORQUE("torque", "Torque", "lb-ft", 0xffffb95e.toInt(), -100.0, 550.0),
        RPM("rpm", "RPM", "rpm", 0xffa9dca1.toInt(), 0.0, 6000.0),
        SPEED("vehicle_speed", "Speed", "mph", 0xfff0f0f0.toInt(), 0.0, 80.0, 0.621371192237334),
        GEAR("gear", "Gear", "", 0xffdf9adf.toInt(), 0.0, 10.0),
        PEDAL("pedal", "Pedal", "%", 0xff8dbce8.toInt(), 0.0, 100.0),
        THROTTLE("throttle", "Throttle", "%", 0xffffb95e.toInt(), 0.0, 100.0),
        LOAD("engine_load", "Load", "%", 0xffa9dca1.toInt(), 0.0, 100.0),
        TIMING("timing_advance", "Timing", "°", 0xfff0f0f0.toInt(), -30.0, 60.0),
        OIL("oil_pressure", "Oil pressure", "psi", 0xffdf9adf.toInt(), 0.0, 100.0);

        fun display(value: Double?): String = value?.let { 
            if (this == GEAR || this == RPM) it.roundToInt().toString()
            else String.format(java.util.Locale.US, "%.1f", it)
        } ?: "—"
    }
    data class Reading(val value: Double, val cached: Boolean)
    data class Row(val relativeMs: Long, val readings: Map<Channel, Reading>)
    data class Run(val rows: List<Row>) {
        val firstMs = rows.first().relativeMs
        val lastMs = rows.last().relativeMs
        val durationMs = lastMs - firstMs
        fun indexAt(elapsedMs: Long): Int {
            val time = firstMs + elapsedMs.coerceIn(0L, durationMs)
            var lo = 0
            var hi = rows.lastIndex
            while (lo < hi) {
                val mid = (lo + hi + 1) / 2
                if (rows[mid].relativeMs <= time) lo = mid else hi = mid - 1
            }
            return lo
        }
        fun range(channel: Channel): Pair<Double, Double> {
            val values = rows.mapNotNull { it.readings[channel]?.value }
            return minOf(channel.low, values.minOrNull() ?: channel.low) to
                maxOf(channel.high, values.maxOrNull() ?: channel.high)
        }
    }

    fun parse(reader: Reader): Run = reader.buffered().use { input ->
        val header = input.readLine()?.removePrefix("\uFEFF")?.split(',') ?: error("Missing header")
        require(header.take(4) == listOf("local_time", "relative_ms", "session", "event_end_reason"))
        val columns = Channel.values().associateWith { c ->
            listOf("raw", "quality", "age_ms", "age_limit_ms").map { header.indexOf(c.key + "_" + it) }
                .also { require(it.all { index -> index >= 0 }) }
        }
        val rows = mutableListOf<Row>()
        input.lineSequence().filter { it.isNotBlank() }.forEach { line ->
            val fields = line.split(',')
            require(fields.size == header.size)
            val relative = fields[1].toLong()
            require(rows.lastOrNull()?.let { relative > it.relativeMs } ?: true)
            val readings = mutableMapOf<Channel, Reading>()
            columns.forEach { (channel, indices) ->
                val raw = fields[indices[0]].toDoubleOrNull()
                val quality = fields[indices[1]]
                val age = fields[indices[2]].toLongOrNull()
                val limit = fields[indices[3]].toLongOrNull()
                if (raw != null && raw.isFinite() && (quality == "VALID" || quality == "STALE") &&
                    age != null && limit != null && age in 0L..limit) {
                    readings[channel] = Reading(raw * channel.multiplier, quality == "STALE")
                }
            }
            rows.add(Row(relative, readings))
            require(rows.size <= AplRecordingTiming.MAX_ROWS) { "APL recording exceeds supported capacity" }
        }
        require(rows.isNotEmpty())
        Run(rows)
    }

    /** A monotonic playback clock; skipped UI frames never delete recorded points. */
    fun elapsed(anchorPosition: Long, anchorClock: Long, now: Long, speed: Double, duration: Long): Long =
        (anchorPosition + ((now - anchorClock).coerceAtLeast(0) * speed).toLong()).coerceIn(0L, duration)
}
