package com.aatorque.stats

import org.prowl.torque.remote.ITorqueService

/**
 * The sole adapter for Torque's PID data and PID-specific metadata API.
 * Torque collects ECU data; these calls retrieve its current values and source timestamps.
 *
 * Migration phase 1: deliberately transparent. Callers still own their existing
 * recovery gate, threading, timing, exception handling and validation. No added
 * IPC, cache, synchronization, allocation, statistics, or retry is introduced here.
 * In particular, values and timestamps remain separate transactions.
 */
internal object TorquePidSource {
    fun capture(api: ITorqueService): Int? {
        val connected = runCatching { api.isConnectedToECU() }.getOrDefault(false)
        val number = runCatching { protocolNumber(api) }.getOrNull()
        fun field(read: () -> Any?) = runCatching { read()?.toString()?.take(96)
            ?.replace('\r',' ')?.replace('\n',' ') }.getOrNull() ?: "-"
        DiagnosticLog.event("OBD_TORQUE_SNAPSHOT",
            "connected=$connected protocol=$number name=${field { api.getProtocolName() }} " +
            "header=${field { api.getCurrentHeader() }} speed=${field { api.getConfiguredSpeed() }} " +
            "rate=${field { adapterReadRate(api) }} errors=${field { adapterErrorCount(api) }} " +
            "rpmRaw=${field { api.getPIDRawResponse("010C")?.joinToString(limit=3) }}")
        return number?.takeIf { connected && it in 1..9 }
    }

    fun readValues(api: ITorqueService, ids: Array<String>) = api.getPIDValuesAsDouble(ids)
    fun readUpdateTimes(api: ITorqueService, ids: Array<String>) = api.getPIDUpdateTime(ids)
    fun readMetadata(api: ITorqueService, ids: Array<String>) = api.getPIDInformation(ids)
    fun availablePidIds(api: ITorqueService) = api.listAllPIDs()
    fun activePidIds(api: ITorqueService) = api.listActivePIDs()
    fun adapterReadRate(api: ITorqueService) = api.getPIDReadSpeed()
    fun adapterErrorCount(api: ITorqueService) = api.getDataErrorCount()
    fun protocolNumber(api: ITorqueService) = api.getProtocolNumber()

    /** Existing recovery-only legacy refresh for a standard PID. No extended IDs. */
    fun requestStandardPidRefresh(api: ITorqueService, encodedPid: Long) =
        api.getValueForPid(encodedPid, true)
}
