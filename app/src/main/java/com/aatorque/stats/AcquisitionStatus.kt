package com.aatorque.stats

import android.content.Context

/** Source selection and presentation metadata only. No gauge, health or engine decisions. */
internal object AcquisitionStatus {
    val direct get() = NativeFeed.active
    val name get() = "Native OBD"
    val inactive get() = "Offline"
    val heading get() = "NATIVE PID ACQUISITION"
    val readsLabel get() = "Native Reads"
    val peakLabel get() = "Adapter Peak"
    val peakDescription get() = "Adapter peak rate"
    val responseLabel get() = "Avg Adapter Response"
    val responseDescription get() = "Average adapter response"
    val badgeBackground get() = android.graphics.Color.rgb(118,67,20)
    val badgeForeground get() = android.graphics.Color.rgb(255,204,80)
    val noFuel get() = "Awaiting fuel data"
    val color get() = when {
        !direct -> 0
        NativeSource.batch != null -> 0xff49dc90.toInt()
        NativeConnection.busy -> 0xff8acfff.toInt()
        else -> 0xffffb340.toInt()
    }
    data class Flow(val gallonsPerHour: Double?, val litersPerHour: Double?, val sourceLabel: String,
        val ecuCurrent: Double?, val ecuAverage: Double?, val mafCurrent: Double?, val mafAverage: Double?)
    fun flow(now: Long, connected: Boolean = true): Flow? {
        if (!direct) return null
        val frame = NativeFeed.fresh(now)?.sample?.takeIf { connected }
        val effective = frame?.fuelRate?.takeIf { it.fresh(now) }
        val averages = NativeFuelAverages.process.snapshot()
        val label = when (effective?.source) {
            NativeFuelRate.Source.BLEND -> "Blend"
            NativeFuelRate.Source.DIRECT_015E, NativeFuelRate.Source.DIRECT_22005E -> "ECU"
            NativeFuelRate.Source.ESTIMATED_MAF_0110 -> "MAF"
            null -> noFuel
        }
        return Flow(effective?.gallonsPerHour,effective?.litersPerHour,label,
            frame?.ecuFuelRate?.takeIf { it.fresh(now) }?.gallonsPerHour,averages.ecu.gallonsPerHour,
            frame?.mafFuelRate?.takeIf { it.fresh(now) }?.gallonsPerHour,averages.maf.gallonsPerHour)
    }
    // Display only. Never substitute inferred engine state for the BCM byte.
    fun ignition(connected: Boolean, now: Long): String = when {
        !direct -> "N/A"
        !connected -> "—"
        else -> NativeFeed.freshIgnition(now)?.display ?: "No data"
    }
    fun readRate(serviceRate: Double?) = if (direct) NativeSource.reads else serviceRate
    fun responseTime(serviceMs: Double?) = if (direct) NativeSource.meanResponseMs else serviceMs
    fun summary() = NativeConnection.summary()
    fun adapter(context: Context) = NativeConnection.adapter(context)
    fun retry(context: Context) = NativeConnection.retry(context)
}
