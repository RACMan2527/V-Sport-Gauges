package com.aatorque.stats

/** Core ECU PIDs independent of APL recording. */
object CorePidInventory {
    const val RPM = "0c,0"
    const val OBD_SPEED = "0d,0"
    const val PEDAL = "49,0"
    const val ENGINE_LOAD = "04,0"

    val ids = setOf(
        RPM,
        OBD_SPEED,
        PEDAL,
        ENGINE_LOAD
    )
}
