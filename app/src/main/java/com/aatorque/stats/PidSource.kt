package com.aatorque.stats

import com.aatorque.stats.TelemetrySource

/** Read the local acquisition snapshot. Values and timestamps must use the same ordered PID list. */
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
