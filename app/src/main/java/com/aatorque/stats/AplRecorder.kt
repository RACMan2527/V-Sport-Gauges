package com.aatorque.stats

import android.os.SystemClock
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Full-window quality is separate from trigger readiness. Cached values within
 * their own age limit are legitimate samples; missing/expired/suspect values are not. */
internal object AplWindowQuality {
    fun usable(row: AplRecorder.Row, id: String): Boolean {
        val sample = row.samples[id] ?: return false
        val age = sample.ageMs(row.elapsedMs) ?: return false
        return sample.pid == id && sample.quality != PidValidator.Quality.SUSPECT &&
            AplReadPolicy.plausible(id, sample.value, sample.sourceToken) &&
            age in 0L..sample.freshnessLimitMs
    }

    fun qualified(row: AplRecorder.Row): Boolean = AplPidInventory.requirements.all { usable(row, it.id) }

    fun qualifiedRows(rows: Iterable<AplRecorder.Row>): Int = rows.count(::qualified)

    fun incompletePids(rows: Iterable<AplRecorder.Row>): List<String> =
        AplPidInventory.requirements.filter { pid -> rows.any { !usable(it, pid.id) } }.map { it.key }
}

/** Separate 100 ms recording clock; no IPC and no disk access here.
 * Only the lifecycle owner starts/stops this recorder. */
class AplRecorder(private val writer: AplLogWriter, private val triggerVerified: (Long) -> Boolean = { false }) {
    enum class State { WAITING, INITIALIZING, ARMED, RECORDING, SAVED }
    data class Row(val elapsedMs: Long, val wallMs: Long,
                   val samples: Map<String, PidSampleCache.Sample>)
    data class Event(val session: Long, val triggerMs: Long, val triggerWallMs: Long,
                     val reason: String, val rows: List<Row>)

    private val worker = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "V-Sport-APL-recorder").apply { isDaemon = true }
    }
    private val lock = Any()
    private var task: ScheduledFuture<*>? = null
    private var session: Long? = null
    private val ring = ArrayDeque<Row>(AplRecordingTiming.BUFFER_ROWS)
    private var event: ArrayList<Row>? = null
    private var triggerMs = 0L
    private var triggerWallMs = 0L
    private var saved = false
    private var count = 0
    private var failures = 0
    private var lastSaved: Long? = null
    private var ticks = 0L
    private var firstTick = 0L
    private var readinessReason = "Filling pre-trigger buffer"
    private var lastReadyAt: Long? = null
    private var qualifiedRows = 0
    private var triggerReady = false
    private var telemetryReady = false
    private var lastTelemetryReady = false
    private var testPending = false
    private var nextTestCheck = 0L
    private var readinessChanges = 0
    private var lastReadinessReport = 0L
    private var loggedReadiness = ""
    data class Stats(val buffer: Int, val durationMs: Long?, val count: Int, val failures: Int,
                     val lastSaved: Long?, val hz: Double?, val reason: String,
                     val qualifiedRows: Int, val triggerReady: Boolean, val telemetryReady: Boolean)
    fun isRunning(generation: Long): Boolean = synchronized(lock) {
        session == generation && task?.let { !it.isCancelled && !it.isDone } == true
    }
    fun stats(): Stats = synchronized(lock) {
        Stats(ring.size, if (event != null) (lastTick - triggerMs).coerceAtLeast(0L) else null,
            count, failures, lastSaved, if (ticks > 1 && lastTick > firstTick)
                (ticks - 1) * 1000.0 / (lastTick - firstTick) else null, readinessReason,
            qualifiedRows, triggerReady, telemetryReady)
    }
    private var lastTick = 0L
    private val detector = AplEventDetector()
    // Publish state and transition time together so the header can notice
    // re-arming even if the dashboard was in the background.
    internal data class HeaderState(val state: State, val changedAt: Long)
    @Volatile private var headerState = HeaderState(State.WAITING, 0L)
    val state: State get() = headerState.state
    internal fun headerState(): HeaderState = headerState
    private fun transitionState(next: State) {
        if (next != state) headerState = HeaderState(next, SystemClock.elapsedRealtime())
    }

    fun start(generation: Long) = synchronized(lock) {
        if (session == generation) return@synchronized
        stopLocked("session_changed")
        session = generation
        transitionState(State.INITIALIZING)
        task = worker.scheduleAtFixedRate({
            synchronized(lock) {
                if (session == generation) {
                    try { tick(generation) }
                    catch (e: Exception) {
                        DiagnosticLog.event("APL_RECORDER_ERROR", e.javaClass.simpleName)
                        stopLocked("recorder_error")
                    }
                }
            }
        }, 0, AplRecordingTiming.PERIOD_MS, TimeUnit.MILLISECONDS)
    }

    private fun input(row: Row): AplEventDetector.Input? {
        fun fresh(id: String): PidSampleCache.Sample? {
            val s = row.samples[id] ?: return null
            val age = s.ageMs(row.elapsedMs) ?: return null
            return s.takeIf { it.quality != PidValidator.Quality.SUSPECT &&
                it.sourceToken > 0 && age <= it.freshnessLimitMs && it.value?.isFinite() == true }
        }
        val rpm = fresh(AplPidInventory.RPM) ?: return null
        val pedal = fresh("49,0") ?: return null
        val load = fresh("04,0") ?: return null
        return AplEventDetector.Input(rpm.value!!, pedal.value!!, load.value!!,
            rpm.sourceToken, pedal.sourceToken, load.sourceToken)
    }

    private fun tick(generation: Long) {
        if (PidSampleCache.generation() != generation) return
        val now = SystemClock.elapsedRealtime()
        // Scheduled executor catch-up must never fabricate multiple rows.
        if (lastTick > 0L && now - lastTick < AplRecordingTiming.MIN_TICK_SPACING_MS) return
        if (lastTick > 0L && now - lastTick > AplRecordingTiming.MAX_GAP_MS) {
            ring.clear()
            qualifiedRows = 0
            if (!detector.recording) detector.reset()
        }
        lastTick = now
        if (ticks == 0L) {
            firstTick = now
            DiagnosticLog.event("BACKGROUND_OP_START", "op=apl_buffer stage=first_tick session=$generation")
        }
        ticks++
        val row = Row(now, System.currentTimeMillis(), PidSampleCache.snapshot(generation))
        val signal = if (triggerVerified(generation)) input(row) else null
        // Trigger inputs use bounded adaptive freshness. Optional telemetry may have
        // slower native update rates (GPS/gear), and is quality-tagged in every CSV row.
        val bufferReady = AplRecordingTiming.bufferReady(ring.size,
            ring.firstOrNull()?.let { now - it.elapsedMs } ?: 0L)
        val ready = bufferReady && signal != null
        if (ready) {
            if (lastReadyAt == null) DiagnosticLog.event("BACKGROUND_OP_START", "op=apl_trigger stage=armed session=$generation buffer=${ring.size}")
            lastReadyAt = now
        }
        triggerReady = ready
        // Qualify the actual pre-trigger rows that would be written, not just
        // the newest row. No new PID reads, no timestamp rewriting.
        val rowQualified = AplWindowQuality.qualified(row)
        telemetryReady = ready && qualifiedRows == AplRecordingTiming.BUFFER_ROWS && rowQualified
        if (telemetryReady != lastTelemetryReady) {
            DiagnosticLog.event("APL_TELEMETRY_STATE",
                "qualified=$telemetryReady rows=$qualifiedRows/${AplRecordingTiming.BUFFER_ROWS} triggerReady=$ready" +
                    " incomplete=${AplWindowQuality.incompletePids(ring).joinToString(";")}" +
                    " currentMissing=${AplPidInventory.requirements.filterNot { AplWindowQuality.usable(row, it.id) }.joinToString(";") { it.key }}" +
                    " rpmAgeMs=${row.samples[AplPidInventory.RPM]?.ageMs(now)} rpmLimitMs=${row.samples[AplPidInventory.RPM]?.freshnessLimitMs} rpmQuality=${row.samples[AplPidInventory.RPM]?.quality}")
            lastTelemetryReady = telemetryReady
        }
        if (telemetryReady) {
            // Folder listing and saving run on the writer, not the recording clock.
            // Recheck infrequently so deleting all CSVs permits another test.
            if (!testPending && now >= nextTestCheck) {
                testPending = true
                nextTestCheck = now + 60_000L
                writer.submit(Event(generation, now, row.wallMs, "first_ready_test", ring.toList())) { success ->
                    synchronized(lock) {
                        testPending = false
                        if (!success) nextTestCheck = SystemClock.elapsedRealtime() + 30_000L
                    }
                }
            }
        }
        val displayReady = bufferReady && triggerVerified(generation) &&
            (ready || lastReadyAt?.let { now - it <= 1000L } == true)
        readinessReason = when {
            !triggerVerified(generation) -> "Waiting for trigger PID metadata"
            signal == null -> "Waiting: " + AplPidInventory.requirements.filter { it.id in AplPidInventory.triggerIds }
                .filter { pid -> row.samples[pid.id]?.let { s -> s.quality != PidValidator.Quality.SUSPECT &&
                    s.sourceToken > 0 && (s.ageMs(now) ?: Long.MAX_VALUE) <= s.freshnessLimitMs } != true }
                .joinToString(",") { it.key }
            !bufferReady -> "Filling pre-trigger buffer"
            telemetryReady -> "Full telemetry ready"
            else -> "Trigger ready; telemetry $qualifiedRows/${AplRecordingTiming.BUFFER_ROWS}"
        }
        if (readinessReason != loggedReadiness) { readinessChanges++; loggedReadiness = readinessReason }
        if (lastReadinessReport == 0L || now - lastReadinessReport >= 60_000L) {
            DiagnosticLog.event("APL_READINESS", "reason=$readinessReason buffer=${ring.size} qualifiedRows=$qualifiedRows triggerReady=$triggerReady telemetryReady=$telemetryReady changes=$readinessChanges")
            lastReadinessReport = now
            readinessChanges = 0
        }
        val existing = event
        if (existing != null && existing.size < AplRecordingTiming.MAX_ROWS) existing.add(row)
        when (detector.update(now, signal, ready)) {
            AplEventDetector.Action.START -> {
                triggerMs = now
                triggerWallMs = row.wallMs
                event = ArrayList<Row>(AplRecordingTiming.MAX_ROWS).apply {
                    addAll(ring)
                    add(row)
                }
                DiagnosticLog.event("APL_TRIGGER", "session=$generation")
            }
            AplEventDetector.Action.FINISH -> finishLocked("event_complete")
            AplEventDetector.Action.NONE -> Unit
        }
        if (event?.size == AplRecordingTiming.MAX_ROWS) {
            finishLocked("capacity_limit")
            detector.capacityReached()
        }
        if (ring.size == AplRecordingTiming.BUFFER_ROWS && AplWindowQuality.qualified(ring.removeFirst()))
            qualifiedRows--
        ring.addLast(row)
        if (rowQualified) qualifiedRows++
        val nextState = when {
            event != null -> State.RECORDING
            !displayReady -> State.INITIALIZING
            saved -> State.SAVED
            else -> State.ARMED
        }
        if (nextState != state) {
            val triggerDetails = AplPidInventory.requirements.filter { it.id in AplPidInventory.triggerIds }
                .joinToString(" ") { pid ->
                    val sample = row.samples[pid.id]
                    "${pid.key}AgeMs=${sample?.ageMs(now)} ${pid.key}LimitMs=${sample?.freshnessLimitMs} ${pid.key}Quality=${sample?.quality}"
                }
            DiagnosticLog.event("APL_STATE", "old=$state new=$nextState reason=$readinessReason guard=${AplStatus.acquisitionStats()?.mode} buffer=${ring.size} $triggerDetails")
            transitionState(nextState)
        }
    }

    private fun finishLocked(reason: String) {
        val rows = event ?: return
        val generation = session ?: return
        event = null
        writer.submit(Event(generation, triggerMs, triggerWallMs, reason, rows)) { success ->
            synchronized(lock) {
                if (session == generation) {
                    if (success) { saved = true; count++; lastSaved = System.currentTimeMillis() }
                    else failures++
                }
            }
        }
    }

    private fun stopLocked(reason: String) {
        lastReadyAt = null
        qualifiedRows = 0
        triggerReady = false
        telemetryReady = false
        lastTelemetryReady = false
        lastReadinessReport = 0L
        readinessChanges = 0
        loggedReadiness = ""
        task?.cancel(false)
        task = null
        finishLocked(reason)
        ring.clear()
        event = null
        detector.reset()
        session = null
        lastTick = 0L
        saved = false
        count = 0
        failures = 0
        lastSaved = null
        ticks = 0
        firstTick = 0
        transitionState(State.WAITING)
    }

    fun stop(reason: String) = synchronized(lock) { stopLocked(reason) }
    fun close() {
        stop("app_stopped")
        worker.shutdown()
        // Writer is owned by the service controller and drains across ECU sessions.
    }
}
