package com.aatorque.stats

import org.prowl.torque.remote.ITorqueService
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Classifies Torque's cached PID values without issuing any extra ECU requests.
 * An API return is not proof of a new ECU sample: getPIDUpdateTime is inspected.
 *
 * Timestamp units are deliberately not assumed. Only positive, changed tokens
 * count as new source updates; repeated numeric values are allowed.
 */
object PidValidator {
    enum class Quality { VALID, STALE, SUSPECT }
    data class Result(val quality: Quality, val updateTime: Long, val requestFailed: Boolean = false,
                      val suspectReason: String? = null)
    data class Snapshot(val valid: Long, val stale: Long, val suspect: Long) {
        val total: Long get() = valid + stale + suspect
    }

    // Independent, passive freshness diagnostic. Existing quality and suspect accounting stay intact.
    private data class SourceAge(val token: Long, val observedAtMs: Long)
    private data class AgeObservation(val atMs: Long, val expired: Boolean)
    private val sourceAges = ConcurrentHashMap<String, SourceAge>()
    private val recentAges = ArrayDeque<AgeObservation>()
    private data class QualityObservation(val atMs: Long, val quality: Quality)
    private val recentQuality = ArrayDeque<QualityObservation>()
    private const val WINDOW_MS = 60_000L
    internal fun freshnessLimitMs(pid: String): Long {
        val id = pid.lowercase(java.util.Locale.US).replace(" ", "")
        // Standard OBD temperature modes; GM extended temperatures require field calibration.
        return when {
            // Torque supplies standard PIDs as "05,0" and extended GM PIDs
            // as "221940,1981320"; the header suffix is not part of the PID.
            // Confirmed temperature PIDs: coolant (05), intake (0f),
            // transmission (221940), and engine oil (221154).
            id.substringBefore(',') in setOf("05", "0f", "46", "5c",
                "0105", "010f", "0146", "015c", "221940", "221154") -> 15_000L
            id.contains("trip") -> 10_000L
            else -> 2_000L
        }
    }

    private fun recordFreshness(pid: String, timestamp: Long, eligible: Boolean) {
        if (!eligible || timestamp <= 0L) return
        val now = android.os.SystemClock.elapsedRealtime()
        // An initial cached token is not proof of a fresh ECU sample.
        val old = sourceAges[pid]
        val updated = if (old == null || old.token != timestamp) {
            SourceAge(timestamp, now)
        } else old
        sourceAges[pid] = updated
        val expired = old != null && old.token == timestamp &&
            now - updated.observedAtMs > freshnessLimitMs(pid)
        synchronized(recentAges) {
            recentAges.addLast(AgeObservation(now, expired))
            while (recentAges.isNotEmpty() && now - recentAges.first().atMs > WINDOW_MS) {
                recentAges.removeFirst()
            }
        }
    }

    /** Guard uses actual source age where available, without changing dashboard diagnostics. */
    fun sourceExpired(pid: String, token: Long, now: Long = android.os.SystemClock.elapsedRealtime(),
                      wall: Long = System.currentTimeMillis()): Boolean {
        if (token <= 0L) return false
        if (token >= 1_000_000_000_000L) return token > wall || wall - token > freshnessLimitMs(pid)
        val observed = sourceAges[pid] ?: return false
        return observed.token == token && now - observed.observedAtMs > freshnessLimitMs(pid)
    }

    data class ExpiredSnapshot(val expired: Int, val total: Int)
    fun expiredSnapshot(): ExpiredSnapshot {
        val now = android.os.SystemClock.elapsedRealtime()
        synchronized(recentAges) {
            while (recentAges.isNotEmpty() && now - recentAges.first().atMs > WINDOW_MS) {
                recentAges.removeFirst()
            }
            return ExpiredSnapshot(recentAges.count { it.expired }, recentAges.size)
        }
    }

    /** Bounds are supplied by Torque Pro, not by a gauge's display range. */
    data class Bounds(val minimum: Double, val maximum: Double, val unit: String)
    private val metadata = ConcurrentHashMap<String, Bounds>()
    private val names = ConcurrentHashMap<String, String>()
    internal fun displayName(pid: String): String = names[pid] ?: pid
    private val metadataLoadLock = Any()
    @Volatile private var metadataLoading = false
    @Volatile private var metadataLoaded = false
    private const val BOUND_TOLERANCE = 1.0

    fun bounds(pid: String): Bounds? = metadata[pid]

    // Passive observation of already validated OBD speed; no new Torque calls.
    private data class RollingSpeed(val binder: android.os.IBinder, val token: Long,
                                    val value: Double)
    @Volatile private var rollingSpeed: RollingSpeed? = null
    fun rollingStationary(ts: ITorqueService): Boolean? {
        cachedObdMph()?.let { return it == 0.0 }
        val s = rollingSpeed ?: return null
        if (s.binder != ts.asBinder() || s.token < 1_000_000_000_000L ||
            !BackgroundCoreReadiness.current(s.token, EngineState.connectionStartedAt(), System.currentTimeMillis())) return null
        return s.value == 0.0
    }

    fun cachedObdMph(): Double? {
        val data = PidDataManager.process.data
        val session = data.activeSession() ?: return null
        val sample = data.currentReading(session, CorePidInventory.OBD_SPEED) ?: return null
        val raw = sample.value
        if (raw !in 0.0..255.0 ||
            !BackgroundCoreReadiness.current(sample.sourceToken, EngineState.connectionStartedAt(),
                System.currentTimeMillis())) return null
        return when (bounds(CorePidInventory.OBD_SPEED)?.unit?.trim()?.lowercase(java.util.Locale.US)) {
            "km/h", "kph", "kmh" -> raw / 1.609344
            "mph" -> raw
            else -> null
        }
    }

    /** Metadata is fetched once per Torque connection, off the polling thread. */
    fun loadMetadataAsync(ts: ITorqueService) {
        synchronized(metadataLoadLock) {
            if (metadataLoading || metadataLoaded) return
            metadataLoading = true
        }
        Thread({
            val admitted = TorqueRecoveryGate.enter()
            try {
                if (!admitted) return@Thread
                val ids = TorquePidSource.availablePidIds(ts)
                val info = TorquePidSource.readMetadata(ts, ids)
                val loaded = HashMap<String, Bounds>()
                val loadedNames = HashMap<String, String>()
                ids.zip(info).forEach { (id, csv) ->
                    val fields = csv.split(",")
                    fields.firstOrNull()?.takeIf { it.isNotBlank() }?.let { loadedNames[id.lowercase(java.util.Locale.US).replace(" ", "")] = it }
                    if (fields.size >= 5) {
                        val max = fields[3].trim().toDoubleOrNull()
                        val min = fields[4].trim().toDoubleOrNull()
                        if (min != null && max != null && min.isFinite() &&
                            max.isFinite() && min < max) {
                            loaded[id] = Bounds(min, max, fields[2].trim())
                        }
                    }
                }
                metadata.clear()
                metadata.putAll(loaded)
                names.clear(); names.putAll(loadedNames)
                metadataLoaded = true
                DiagnosticLog.event("PID_BOUNDS_LOADED",
                    "available=${loaded.size} total=${ids.size} tolerance=$BOUND_TOLERANCE")
            } catch (e: Exception) {
                DiagnosticLog.event("PID_BOUNDS_LOAD_FAILED", "reason=${e.javaClass.simpleName}")
            } finally {
                if (admitted) TorqueRecoveryGate.leave()
                synchronized(metadataLoadLock) { metadataLoading = false }
            }
        }, "V-Sport-PID-Metadata").apply { isDaemon = true }.start()
    }

    fun resetMetadata() {
        metadata.clear(); names.clear()
        metadataLoaded = false
    }

    private val previousUpdates = ConcurrentHashMap<String, Long>()
    private val validCount = AtomicLong()
    private val staleCount = AtomicLong()
    private val suspectCount = AtomicLong()
    private val suspectReasons = ConcurrentHashMap<String, AtomicLong>()
    private fun recordSuspect(pid: String, reason: String, value: Double?, bounds: Bounds?, timestamp: Long, consumer: String, effectiveUpper: Double) {
        val count = suspectReasons.computeIfAbsent("$pid|$reason") { AtomicLong() }.incrementAndGet()
        // Bounded diagnostics: first event and each 100th occurrence per PID/reason.
        DiagnosticLog.repeatedSuspect(pid, reason,
            "pid=$pid consumer=$consumer raw=$value unit=${bounds?.unit ?: "unknown"} " +
            "min=${bounds?.minimum ?: "unknown"} max=${bounds?.maximum ?: "unknown"} " +
            "tolerance=$BOUND_TOLERANCE effectiveUpper=$effectiveUpper sourceTimestamp=$timestamp count=$count")

    }

    fun inspect(ts: ITorqueService, pid: String, value: Double?,
                minimum: Double = Double.NEGATIVE_INFINITY,
                maximum: Double = Double.POSITIVE_INFINITY,
                consumer: String = "gauges", suppliedTimestamp: Long? = null, record: Boolean = true): Result {
        // A disconnected ECU is a connection state, not a data-quality sample.
        // Preserve SUSPECT for callers that reject unusable values, but do not count it.
        var disconnected = false
        var suspectReason = "unknown"
        val pidBounds = metadata[pid]
        val lower = pidBounds?.minimum?.minus(BOUND_TOLERANCE) ?: minimum
        val upper = PidValidationOverrides.upperBound(pid, pidBounds?.maximum, maximum, BOUND_TOLERANCE)
        val result = try {
            disconnected = !ts.isConnectedToECU
            if (disconnected || value == null || !value.isFinite() ||
                kotlin.math.abs(value) >= Float.MAX_VALUE.toDouble() || value < lower || value > upper) {
                suspectReason = when {
                    disconnected -> "ecu_disconnected"
                    value == null -> "null_value"
                    !value.isFinite() -> "nonfinite_value"
                    kotlin.math.abs(value) >= Float.MAX_VALUE.toDouble() -> "sentinel_value"
                    else -> "out_of_range"
                }
                Result(Quality.SUSPECT, 0L, suspectReason = suspectReason)
            } else {
                val timestamp = suppliedTimestamp ?: TorquePidSource.readUpdateTimes(ts, arrayOf(pid)).firstOrNull() ?: 0L
                if (timestamp <= 0L) {
                    suspectReason = "missing_timestamp"
                    Result(Quality.SUSPECT, timestamp, suspectReason = suspectReason)
                }
                else {
                    val previous = previousUpdates.put("$consumer:$pid", timestamp)
                    if (previous == timestamp) Result(Quality.STALE, timestamp)
                    else Result(Quality.VALID, timestamp)
                }
            }
        } catch (e: Exception) {
            suspectReason = "exception_${e.javaClass.simpleName}"
            Result(Quality.SUSPECT, 0L, requestFailed = true, suspectReason = suspectReason)
        }
        // A consumer projection is not another Torque observation.
        if (!record) return result
        // Do not alter Quality, counters, or the existing Suspect Data denominator.
        recordFreshness(pid, result.updateTime, !disconnected && result.quality != Quality.SUSPECT)
        if (pid == "0d,0") {
            val stamp = result.updateTime
            val usable = !disconnected && result.quality != Quality.SUSPECT &&
                value != null && value in 0.0..255.0 && stamp >= 1_000_000_000_000L &&
                System.currentTimeMillis() - stamp in 0L..2000L
            rollingSpeed = if (usable && value != null) RollingSpeed(ts.asBinder(), stamp, value) else null
        }
        if (!disconnected) {
            PidAvailability.observe(pid, result.updateTime, result.quality != Quality.SUSPECT)
            val now = android.os.SystemClock.elapsedRealtime()
            synchronized(recentQuality) {
                recentQuality.addLast(QualityObservation(now, result.quality))
                while (recentQuality.isNotEmpty() && now - recentQuality.first().atMs > WINDOW_MS) recentQuality.removeFirst()
            }
        }
        when (result.quality) {
            Quality.VALID -> validCount.incrementAndGet()
            Quality.STALE -> staleCount.incrementAndGet()
            Quality.SUSPECT -> if (!disconnected) {
                suspectCount.incrementAndGet()
                recordSuspect(pid, suspectReason, value, pidBounds, result.updateTime, consumer, upper)
            }
        }
        return result
    }

    fun snapshot() = Snapshot(validCount.get(), staleCount.get(), suspectCount.get())
    fun rollingSnapshot(): Snapshot = synchronized(recentQuality) {
        val now = android.os.SystemClock.elapsedRealtime()
        while (recentQuality.isNotEmpty() && now - recentQuality.first().atMs > WINDOW_MS) recentQuality.removeFirst()
        Snapshot(recentQuality.count { it.quality == Quality.VALID }.toLong(),
            recentQuality.count { it.quality == Quality.STALE }.toLong(),
            recentQuality.count { it.quality == Quality.SUSPECT }.toLong())
    }

    // Reset source-update history when the ECU connection is lost or recreated.
    fun resetSource() { rollingSpeed = null; previousUpdates.clear(); sourceAges.clear(); synchronized(recentAges) { recentAges.clear() }; synchronized(recentQuality) { recentQuality.clear() } }
}
