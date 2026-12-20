package com.aatorque.stats

import android.content.Context

/** Durable contact evidence, deliberately independent of engine RUNNING and fuel. */
internal class EcuContactJournal(context: Context) {
    private val storage = context.getSharedPreferences("ecu_contact_evidence", Context.MODE_PRIVATE)
    private var startWall = 0L

    init {
        val interrupted = storage.getLong("open_start", 0L)
        if (interrupted > 0L) {
            // Service/process death provides no proof of physical ECU shutdown.
            storage.edit().putLong("interrupted_start", interrupted).remove("open_start").commit()
            DiagnosticLog.event("ECU_CONTACT_INTERRUPTED", "startWall=$interrupted reason=service_recreated")
        }
    }

    fun connected(wall: Long) {
        if (startWall > 0L) return
        startWall = wall
        if (!storage.edit().putLong("open_start", wall).commit())
            DiagnosticLog.event("ECU_CONTACT_PERSIST_ERROR", "startWall=$wall")
        DiagnosticLog.event("ECU_CONTACT_START", "startWall=$wall engineRunning=unconfirmed")
    }

    fun disconnected(wall: Long, reason: String) {
        if (startWall == 0L) return
        val start = startWall
        startWall = 0L
        if (!storage.edit().remove("open_start").putLong("last_start", start)
                .putLong("last_end", wall).putString("last_reason", reason).commit())
            DiagnosticLog.event("ECU_CONTACT_PERSIST_ERROR", "startWall=$start endWall=$wall")
        DiagnosticLog.event("ECU_CONTACT_END", "startWall=$start endWall=$wall reason=$reason contactOnly=true")
    }
}
