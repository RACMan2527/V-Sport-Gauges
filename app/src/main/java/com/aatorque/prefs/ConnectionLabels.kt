package com.aatorque.prefs

/** Display only. No transport requests, subscriptions or PID validation changes. */
internal data class ConnectionLabels(val bluetooth: String, val ecu: String, val pid: String, val short: String) {
    companion object {
        fun from(busy: Boolean, progress: String, standby: Boolean, now: Long, samples: Collection<Long>): ConnectionLabels {
            val stage = progress.substringBefore(" · ")
            val open = busy && stage in setOf("Bluetooth OK","Waiting for ECU","ECU connected","Native OBD","Native")
            if (!open) {
                val state = if (busy) stage else "Disconnected"
                val fault = listOf("ECU not responding","ECU data lost").firstOrNull { progress.contains(it) }
                return ConnectionLabels(state,fault ?: "Unavailable","No live samples",fault ?: state)
            }
            val recent = samples.any { it > 0L && now - it in 0L..2000L }
            val ecu = when {
                standby -> "Standby"
                stage == "Bluetooth OK" -> "Initializing adapter"
                stage == "Waiting for ECU" -> "Waiting for ECU"
                recent -> "Responding"
                else -> "Awaiting fresh data"
            }
            val pid = when {
                standby -> "Monitoring for engine start"
                ecu == "Responding" -> "Fresh samples received"
                else -> "Waiting for samples"
            }
            return ConnectionLabels("Bluetooth connected",ecu,pid,if (ecu == "Responding") "ECU responding" else ecu)
        }
    }
}
