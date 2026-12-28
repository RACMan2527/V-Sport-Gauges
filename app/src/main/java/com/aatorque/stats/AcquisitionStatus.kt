package com.aatorque.stats

import android.content.Context

/** Source selection and presentation metadata only. No gauge, health or engine decisions. */
internal object AcquisitionStatus {
    val direct get() = NativeFeed.active
    val toggleLabel = "Use Native OBD"
    val name get() = if (direct) "Native OBD" else "Torque Pro"
    val inactive get() = if (direct) "Torque" else "Native"
    val heading get() = if (direct) "NATIVE PID ACQUISITION" else "TORQUE ACQUISITION"
    val readsLabel get() = if (direct) "Native Reads" else "V-Sport Reads"
    val peakLabel get() = if (direct) "Adapter Peak" else "Torque Peak Rate"
    val peakDescription get() = if (direct) "Adapter peak rate" else "Torque Peak Rate"
    val responseLabel get() = if (direct) "Avg Adapter Response" else "Avg Torque IPC"
    val responseDescription get() = if (direct) "Average adapter response" else "Average value IPC"
    val badgeBackground get() = if (direct) android.graphics.Color.rgb(118,67,20) else android.graphics.Color.rgb(35,75,125)
    val badgeForeground get() = if (direct) android.graphics.Color.rgb(255,204,80) else QuickControlsTheme.ICE
    val noFuel get() = if (direct) "Awaiting fuel data" else "Native only"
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
    fun switch(context: Context) = NativeConnection.switch(context,!direct)
    fun retry(context: Context) = NativeConnection.retry(context)
}
