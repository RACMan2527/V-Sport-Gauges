package com.aatorque.stats

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/** Process-wide status only; the foreground service owns actual worker instances. */
object AplStatus {
    private const val PREFS = "apl_settings"
    private const val ENABLED = "enabled"
    private const val UNREAD_RECORDING = "unread_recording"

    /** Durable attention flag, independent of the active ECU/recorder session. */
    fun hasUnreadRecording(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(UNREAD_RECORDING, false)

    @Synchronized fun recordingSaved(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(UNREAD_RECORDING, true).apply()
    }

    @Synchronized fun acknowledgeRecording(context: Context) {
        if (hasUnreadRecording(context)) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(UNREAD_RECORDING, false).apply()
            DiagnosticLog.event("APL_RECORDING_ACKNOWLEDGED", "source=apl_menu")
        }
    }
    @Volatile internal var recorder: AplRecorder? = null
    @Volatile internal var acquisition: CoreAplPidAcquisition? = null
    fun recorderStats() = recorder?.stats()
    fun acquisitionStats() = acquisition?.stats()
    fun enabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ENABLED, true)
    @Volatile internal var engineStandby = false
    fun state(): AplRecorder.State = recorder?.state ?: AplRecorder.State.WAITING
    internal fun headerState(): AplRecorder.HeaderState? = recorder?.headerState()
    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(ENABLED, enabled).apply()
        requestService(context)
    }
    fun requestService(context: Context) {
        try {
            ContextCompat.startForegroundService(context,
                Intent(context, BackgroundFuelService::class.java))
        } catch (e: Exception) {
            DiagnosticLog.event("APL_SERVICE_START_FAILED", e.javaClass.simpleName)
        }
    }
}

/** One owner per foreground service; dashboard visibility never owns APL. */
class AplController(private val context: Context, private val telemetry: TelemetryService) {
    private var generation: Long? = null
    private var acquisition: CoreAplPidAcquisition? = null
    private var recorder: AplRecorder? = null
    private val writer by lazy { AplLogWriter(context) }
    private var writerUsed = false

    private var lastEngineState: EngineState.State? = null

    fun update(connected: Boolean, fullOperation: Boolean, engine: EngineState.State) {
        if (!connected) {
            AplStatus.engineStandby = false
            lastEngineState = null
            stop("ecu_disconnected")
            return
        }
        val session = generation ?: PidSampleCache.beginSession(android.os.SystemClock.elapsedRealtime(),
            EngineState.connectionStartedAt()).also {
            generation = it
            PidDataManager.process.checkpointCatalog(context)
            acquisition = PidDataManager.process.coreAplAcquisition(telemetry) { PidDataManager.process.checkpointCatalog(context) }.also { acquire ->
                acquire.setOperation(fullOperation, false)
                acquire.start(it)
            }
            DiagnosticLog.event("CORE_SESSION_START", "session=$it")
        }
        val acquire = acquisition ?: return
        val enabled = AplStatus.enabled(context)
        val folder = enabled && PublicDocuments.hasFolderAccess(context)
        if (lastEngineState != engine) {
            DiagnosticLog.event("APL_ENGINE_STATE", "old=$lastEngineState new=$engine")
            lastEngineState = engine
        }
        AplStatus.engineStandby = folder && !fullOperation
        val recordingAllowed = folder && fullOperation
        acquire.setOperation(fullOperation, recordingAllowed)
        if (!acquire.isRunning(session)) {
            DiagnosticLog.event("BACKGROUND_WORKER_RESTART", "op=core_acquisition session=$session reason=worker_terminated")
            acquire.start(session)
        }
        if (!recordingAllowed) {
            stopRecording(if (!enabled) "disabled" else if (!folder) "folder_unavailable"
                else if (engine == EngineState.State.OFF) "engine_off" else "engine_unknown")
            return
        }
        if (recorder?.isRunning(session) == true) return
        // A recorder worker can stop itself on an unexpected exception.
        // Recover within the existing ECU/cache session, never on a display change.
        if (recorder != null) {
            stopRecording("recorder_recovery")
            DiagnosticLog.event("APL_RECORDER_RESTART", "session=$session")
        }
        writerUsed = true
        val record = AplRecorder(writer, acquire::triggerVerified)
        recorder = record
        AplStatus.recorder = record
        AplStatus.acquisition = acquire
        record.start(session)
        DiagnosticLog.event("APL_SESSION_START", "session=$session")
    }

    private fun stopRecording(reason: String) {
        if (AplStatus.acquisition === acquisition) AplStatus.acquisition = null
        val record = recorder ?: return
        recorder = null
        record.stop(reason)
        record.close()
        if (AplStatus.recorder === record) AplStatus.recorder = null
        DiagnosticLog.event("APL_SESSION_END", "session=$generation reason=$reason")
    }

    fun close() {
        AplStatus.engineStandby = false
        stop("app_stopped")
        if (writerUsed) writer.close()
    }

    fun stop(reason: String) {
        val session = generation ?: return
        stopRecording(reason)
        generation = null
        PidSampleCache.endSession(session)
        PidDataManager.process.checkpointCatalog(context)
        acquisition?.close()
        acquisition = null
        DiagnosticLog.event("CORE_SESSION_END", "session=$session reason=$reason")
    }
}
