package com.aatorque.stats

import com.aatorque.stats.TelemetrySource

/**
 * The sole adapter for Torque's PID data and PID-specific metadata API.
 * Torque collects ECU data; these calls retrieve its current values and source timestamps.
 *
 * Migration phase 1: deliberately transparent. Callers still own their existing
 * recovery gate, threading, timing, exception handling and validation. No added
 * IPC, cache, synchronization, allocation, statistics, or retry is introduced here.
 * In particular, values and timestamps remain separate transactions.
 */
internal object PidSource {
    fun readValues(api: TelemetrySource, ids: Array<String>) = api.getPIDValuesAsDouble(ids)
    fun readUpdateTimes(api: TelemetrySource, ids: Array<String>) = api.getPIDUpdateTime(ids)
    fun readMetadata(api: TelemetrySource, ids: Array<String>) = api.getPIDInformation(ids)
    fun availablePidIds(api: TelemetrySource) = api.listAllPIDs()
    fun activePidIds(api: TelemetrySource) = api.listActivePIDs()
    fun adapterReadRate(api: TelemetrySource) = api.getPIDReadSpeed()
    fun adapterErrorCount(api: TelemetrySource) = api.getDataErrorCount()
    fun protocolNumber(api: TelemetrySource) = api.getProtocolNumber()

}
