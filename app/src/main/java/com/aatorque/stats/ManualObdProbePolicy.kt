package com.aatorque.stats

import java.util.Locale

/** A fixed read-only allowlist, independent of the PID catalog. */
internal object ManualObdProbePolicy {
    enum class Target(val label: String, val header: String, val did: String, val replyHeader: String) {
        OIL_CONTROL("Oil Pressure (Control)", "14DA11F1", "2345", "142AF111"),
        POWER_MIRROR("System Power Mode", "14DA80F1", "F085", "14DAF180"),
        IGNITION_MODE("Ignition Power Mode", "14DA11F1", "207E", "142AF111"),
        IGNITION_INPUT("Ignition Input Status", "14DA11F1", "20D0", "142AF111");

        val command: String get() = "22$did"
    }

    data class Decoded(val status: String, val value: Int? = null, val headerVerified: Boolean = false)

    /** Accept a matching single-byte positive response, with optional header/PCI
     * and padding. Do not silently treat a zero, negative response, or wrong
     * header as a valid ignition state. Headerless values are marked as such. */
    fun decode(target: Target, responses: Array<out String?>?): Decoded {
        if (responses.isNullOrEmpty() || responses.all { it.isNullOrBlank() })
            return Decoded("NO_RESPONSE")
        val positive = Regex("^62" + target.did + "([0-9A-F]{2})$")
        val framedPositive = Regex("^0462" + target.did + "([0-9A-F]{2})(?:[0-9A-F]{2}){0,3}$")
        val negative = Regex("^(?:03)?7F22([0-9A-F]{2})(?:[0-9A-F]{2}){0,4}$")
        val values = mutableSetOf<Int>()
        val negatives = mutableSetOf<String>()
        var verified = false
        var noData = false
        for (line in responses) {
            val compact = line.orEmpty().uppercase(Locale.ROOT).replace(Regex("\\s+"), "")
            if (compact == "NODATA") noData = true
            val hasHeader = compact.startsWith(target.replyHeader)
            val payload = if (hasHeader) compact.substring(target.replyHeader.length).removePrefix(":") else compact
            val match = positive.matchEntire(payload) ?: framedPositive.matchEntire(payload)
            if (match != null) {
                values.add(match.groupValues[1].toInt(16))
                verified = verified || hasHeader
            } else {
                negative.matchEntire(payload)?.let { negatives.add(it.groupValues[1]) }
            }
        }
        if (values.size > 1 || (values.isNotEmpty() && negatives.isNotEmpty()) || negatives.size > 1)
            return Decoded("AMBIGUOUS")
        if (values.size == 1) return Decoded("VALUE", values.first(), verified)
        if (negatives.size == 1) return Decoded("NEGATIVE_" + negatives.first())
        return Decoded(if (noData) "NO_DATA" else "UNDECODED")
    }

    /** No retries or scheduler. A slow call makes the next manual attempt wait
     * longer; a call that has not returned never releases its admission slot. */
    internal class Admission {
        private var busy = false
        private var nextAllowed = 0L

        @Synchronized fun begin(now: Long): Boolean {
            if (busy || now < nextAllowed) return false
            busy = true
            return true
        }

        @Synchronized fun waitMs(now: Long): Long = (nextAllowed - now).coerceAtLeast(0L)

        @Synchronized fun finish(now: Long, sent: Boolean, durationMs: Long) {
            if (sent) nextAllowed = now + if (durationMs >= 1000L) 60_000L else 15_000L
            busy = false
        }
    }

    /** Fresh stationary evidence is mandatory; an explicit moving GPS fix
     * overrides a zero OBD value. Unknown speed alone does not authorize a read. */
    fun stationary(obdSpeed: Double?, gpsStationary: Boolean?): Boolean =
        gpsStationary != false && (if (obdSpeed != null) obdSpeed.isFinite() && obdSpeed == 0.0 else gpsStationary == true)
}
