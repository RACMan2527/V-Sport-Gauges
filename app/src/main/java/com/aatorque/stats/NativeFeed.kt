package com.aatorque.stats

/** A single immutable frame drives every dashboard owner. No per-gauge adapter requests. */
internal object NativeFeed {
    // Use exact custom identifiers, including the equation hash. Never guess from the label.
    fun key(id: String): String {
        val raw = id.trim().lowercase().removePrefix("torque_")
        return if (raw.length == 6 && raw.startsWith("01") && raw.endsWith(",0")) raw.drop(2) else raw
    }
    val additional = mapOf(
        "0e,0" to NativeObd.Pid.TIMING, "49,0" to NativeObd.Pid.PEDAL,
        "11,0" to NativeObd.Pid.THROTTLE, "2f,0" to NativeObd.Pid.FUEL,
        "05,0" to NativeObd.Pid.COOLANT, "0f,0" to NativeObd.Pid.INTAKE,
        "46,0" to NativeObd.Pid.AMBIENT, "5c,0" to NativeObd.Pid.OIL_TEMP)
    data class Frame(val sample: ObdFrame, val elapsed: Long, val token: Long, val wallOffset: Long = token-elapsed) {
        fun sourceToken(at: Long?) = if (at == null) token else wallOffset + at
        fun fresh(now: Long) = now - elapsed in 0L..2000L
        fun value(pid: String): Double? = when (val id = key(pid)) {
            CorePidInventory.RPM -> sample.rpm?.takeIf { it in 0.0..7000.0 }
            CorePidInventory.OBD_SPEED -> sample.kph
            CorePidInventory.ENGINE_LOAD -> sample.load
            "1f,0" -> sample.seconds
            "e15b07,-2138499810" -> sample.hp
            "e1a236,1880094478" -> sample.torque
            else -> sample.extra[id]
        }?.takeIf { it.isFinite() }
    }
    /** Pair physical timestamps, never the time of a gauge refresh or a blended fuel estimate. */
    fun calculated(id: String, sample: ObdFrame, now: Long): NativeSchedule.Sample? {
        val (first,second) = when (id) {
            VirtualPid.AFR -> "0110" to "22009D"
            VirtualPid.BOOST -> "010B" to "0133"
            else -> return null
        }
        val a = sample.extra[first] ?: return null
        val b = sample.extra[second] ?: return null
        val ta = sample.sampledAt[first] ?: return null
        val tb = sample.sampledAt[second] ?: return null
        if (now-ta !in 0L..2000L || now-tb !in 0L..2000L || kotlin.math.abs(ta-tb) > 200L) return null
        if (!a.isFinite() || !b.isFinite() || a <= 0 || b <= 0) return null
        val value = if (id == VirtualPid.AFR) a/b else (a-b)*0.1450377377
        return if (value.isFinite()) NativeSchedule.Sample(value,minOf(ta,tb)) else null
    }

    @Volatile var standby = false
    @Volatile var frame: Frame? = null
    @Volatile var ignition: SourceIgnition.PowerSample? = null
    @Volatile var epoch = 0L
        private set
    @Volatile var active = false
        set(value) {
            if (field != value) {
                field = value
                epoch++
            }
        }
    fun fresh(now: Long) = frame?.takeIf { active && it.fresh(now) }
    fun freshFuelRate(now: Long) = fresh(now)?.sample?.fuelRate?.takeIf { it.fresh(now) }
    fun freshIgnition(now: Long) = ignition?.takeIf { fresh(now) != null && it.fresh(now) }
}
