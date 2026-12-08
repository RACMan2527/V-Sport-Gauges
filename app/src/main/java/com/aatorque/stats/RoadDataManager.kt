package com.aatorque.stats

import android.content.Context
import android.location.Location
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

/** One acquisition worker, independent of ECU and gauge polling. No scheduled alarms or wake locks. */
internal object RoadDataManager {
    private const val DAY_MS = 86_400_000L
    private const val DRIVE_DELAY_MS = 600_000L
    private const val RETRY_MS = 900_000L
    private const val DRIVE_CHECK_MS = 60_000L
    private val providers = listOf(DelawareRoadProvider.source to DelawareRoadProvider::normalizeSpeed,
        PennsylvaniaRoadProvider.source to PennsylvaniaRoadProvider::normalizeSpeed)
    private val worker = Executors.newSingleThreadExecutor()
    private val requestLock = Any()
    private val marylandTestMutable = kotlinx.coroutines.flow.MutableStateFlow("Not tested")
    val marylandTest: kotlinx.coroutines.flow.StateFlow<String> = marylandTestMutable
    private var marylandTesting = false

    /** Manual preflight shares the acquisition worker; it cannot publish a road database. */
    fun testMaryland() {
        val context = app ?: return
        synchronized(requestLock) {
            if (marylandTesting) return
            marylandTesting = true
            marylandTestMutable.value = "Queued"
        }
        worker.execute {
            val started = SystemClock.elapsedRealtime()
            try {
                check(online(context)) { "Validated internet required" }
                marylandTestMutable.value = "Testing official Maryland source"
                val point = SpeedLimitRoads.Point(38.333119, -75.093288)
                val result = ArcGisRoadDownloader(context).testSource(MarylandRoadProvider.source,
                    point, MarylandRoadProvider::normalizeSpeed)
                val mph = result.match?.mph?.toInt()
                val id = result.match?.id?.ushr(32)
                val elapsed = SystemClock.elapsedRealtime() - started
                marylandTestMutable.value = "Statewide posted records: ${result.count}\n" +
                    "Reference: 38.333119, -75.093288\n" +
                    "Nearby records: ${result.records} · Geometry parts: ${result.parts}\n" +
                    "Missing geometry: ${result.missingGeometry}\n" +
                    "Reference limit: ${mph?.let { "$it mph" } ?: "No unique match"}\n" +
                    "Record ID: ${id ?: "—"} · ${elapsed / 1000}s\nNo database downloaded or activated"
                DiagnosticLog.event("ROAD_DATABASE_SOURCE_TEST_END",
                    "state=MD ok=true count=${result.count} candidates=${result.records} parts=${result.parts} " +
                        "missingGeometry=${result.missingGeometry} lat=${point.lat} lon=${point.lon} " +
                        "postedMph=${mph ?: "-"} recordId=${id ?: "-"} elapsedMs=$elapsed")
            } catch (e: Exception) {
                marylandTestMutable.value = "Test failed: ${e.message ?: e.javaClass.simpleName}"
                DiagnosticLog.event("ROAD_DATABASE_SOURCE_TEST_END",
                    "state=MD ok=false elapsedMs=${SystemClock.elapsedRealtime()-started} error=${e.javaClass.simpleName} detail=${e.message}")
            } finally {
                synchronized(requestLock) { marylandTesting = false }
            }
        }
    }
    private var running = false
    private var pending = false
    private val pendingManual = mutableSetOf<String>()
    private val lastGates = mutableMapOf<String, String>()
    @Volatile private var app: Context? = null
    @Volatile private var driveStart = -1L
    @Volatile private var nextDriveCheck = 0L
    private class Runtime(var nextAttempt: Long = 0, var inspectedKey: String? = null,
        var inspectedParts: Long? = null, var reference: RoadDatabaseProbe.Verification? = null)
    private val runtimes = mutableMapOf<String, Runtime>()

    @Synchronized fun initialize(context: Context) {
        if (app != null) return
        app = context.applicationContext
        val manager = context.getSystemService(ConnectivityManager::class.java)
        runCatching {
            manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) refresh()
                }
            })
        }.onFailure { DiagnosticLog.event("ROAD_DATABASE_NETWORK_CALLBACK_ERROR", it.javaClass.simpleName) }
        refresh()
    }

    fun projectionStarted() { driveStart = -1L; nextDriveCheck = 0L }
    fun projectionEnded() { driveStart = -1L; nextDriveCheck = 0L }

    /** Called from the existing projected GPS stream; never requests another location or ECU PID. */
    fun observeDrive(location: Location) {
        if (!location.hasSpeed() || !location.speed.isFinite() || location.speed < 2f ||
            !location.hasAccuracy() || location.accuracy > 20f) return
        val now = SystemClock.elapsedRealtime()
        if (driveStart < 0) driveStart = now
        if (now < nextDriveCheck) return
        nextDriveCheck = now + DRIVE_CHECK_MS
        refresh()
    }

    private fun online(context: Context): Boolean {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        return runCatching {
            manager.getNetworkCapabilities(manager.activeNetwork)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
        }.getOrDefault(false)
    }

    fun refresh(manual: Boolean = false, state: String = "DE") {
        val context = app ?: return
        synchronized(requestLock) {
            pending = true
            if (manual && RoadDataStatus.current(state).indicator != RoadDataStatus.Indicator.ACTIVE)
                pendingManual.add(state)
            if (running) return
            running = true
        }
        worker.execute {
            while (true) {
                val force = synchronized(requestLock) {
                    if (!pending) {
                        running = false
                        return@execute
                    }
                    pending = false
                    pendingManual.toSet().also { pendingManual.clear() }
                }
                for ((source, normalize) in providers) {
                    val code = source.state
                    try { evaluate(context, code in force, source, normalize) }
                    catch (e: Exception) {
                        DiagnosticLog.event("ROAD_DATABASE_STORAGE_ERROR", "state=$code " + e.javaClass.simpleName + " " + e.message)
                        val old = RoadDataStatus.current(code)
                        RoadDataStatus.publish(old.copy(phase = "Storage unavailable", error = e.message))
                    }
                }
            }
        }
    }

    /** Log eligibility transitions, not each recurring GPS or network callback. */
    private fun gate(code: String, reason: String, detail: String = "") {
        val key = "$reason $detail"
        if (lastGates[code] == key) return
        lastGates[code] = key
        DiagnosticLog.event("ROAD_DATABASE_ELIGIBILITY", "state=$code reason=$key")
    }

    private fun statusFile(folder: File) = AtomicFile(File(folder, "Road-Database-Status.json"))

    private fun readMeta(folder: File, code: String): JSONObject = runCatching {
        statusFile(folder).openRead().use { input ->
            val bytes = input.readBytes()
            require(bytes.size <= 65536)
            JSONObject(String(bytes, Charsets.UTF_8)).optJSONObject(code) ?: JSONObject()
        }
    }.getOrDefault(JSONObject())

    private fun writeMeta(folder: File, code: String, meta: JSONObject) {
        val file = statusFile(folder)
        val root = runCatching {
            file.openRead().use { JSONObject(String(it.readBytes(), Charsets.UTF_8)) }
        }.getOrDefault(JSONObject())
        root.put("schema", 1).put(code, meta)
        val stream = file.startWrite()
        try {
            stream.write(root.toString(2).toByteArray(Charsets.UTF_8))
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    private fun saveMeta(folder: File, code: String, meta: JSONObject) {
        runCatching { writeMeta(folder, code, meta) }
            .onFailure { DiagnosticLog.event("ROAD_DATABASE_METADATA_ERROR", it.javaClass.simpleName + " " + it.message) }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val bytes = ByteArray(65536)
            while (true) {
                val n = input.read(bytes)
                if (n < 0) break
                digest.update(bytes, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private fun evaluate(context: Context, manual: Boolean, source: ArcGisRoadDownloader.Source,
        normalize: (String?) -> Int?) {
        val code = source.state
        val runtime = runtimes.getOrPut(code) { Runtime() }
        val old = RoadDataStatus.current(code)
        val direct = RoadDataStorage.hasAccess()
        val documents = PublicDocuments.hasFolderAccess(context)
        if (!direct || !documents) {
            gate(code, "permission_required", "documents=$documents direct=$direct")
            RoadDataStatus.publish(old.copy(phase = if (!documents) "Documents folder authorization required"
                else "All files access required", error = null, reference = null))
            return
        }
        val folder = RoadDataStorage.directory(context)
        val store = RoadDatabaseStore(context)
        val file = store.stateFile(code)
        val key = "${file.path}:${file.length()}:${file.lastModified()}"
        val meta = readMeta(folder, code)
        val newlyInspected = key != runtime.inspectedKey
        if (newlyInspected) {
            runtime.inspectedParts = runCatching { store.inspect(code) }
                .onFailure { DiagnosticLog.event("ROAD_DATABASE_INVALID", "state=$code error=${it.javaClass.simpleName}") }
                .getOrNull()
            runtime.inspectedKey = key
            runtime.reference = if (runtime.inspectedParts != null)
                RoadDatabaseProbe.verify(context, code, "existing_file", meta.optJSONObject("referenceLookup"), online(context)) else null
        }
        if (newlyInspected) {
            if (runtime.reference != null) {
                meta.put("referenceLookup", runtime.reference!!.toJson())
                saveMeta(folder, code, meta)
            } else if (meta.has("referenceLookup")) {
                meta.remove("referenceLookup")
                saveMeta(folder, code, meta)
            }
        }
        val valid = runtime.inspectedParts != null
        val now = System.currentTimeMillis()
        val monotonic = SystemClock.elapsedRealtime()
        val downloaded = meta.optLong("lastDownloaded", 0L).takeIf { it in 1..now }
            ?: file.lastModified().takeIf { valid && it in 1..now } ?: 0L
        val state = old.copy(phase = if (valid) "Ready" else "Not downloaded",
            bytes = if (valid) file.length() else 0L, parts = runtime.inspectedParts ?: 0L,
            availableBytes = RoadDataStorage.availableBytes(context),
            checked = meta.optLong("lastChecked"), downloaded = downloaded,
            changed = meta.optLong("lastChanged"), elapsedMs = meta.optLong("elapsedMs"),
            fetched = meta.optInt("records"), total = meta.optInt("records"),
            skipped = meta.optInt("skipped"), missingGeometry = meta.optInt("missingGeometry"),
            reference = if (valid) runtime.reference else null)
        if (!RoadDataSettings.enabled(context, code)) {
            gate(code, "disabled")
            RoadDataStatus.publish(state.copy(phase = "Disabled"))
            return
        }
        val routineDue = valid && RoadDataSettings.auto(context) &&
            now - downloaded >= RoadDataSettings.intervalDays(context) * DAY_MS &&
            driveStart >= 0 && monotonic - driveStart >= DRIVE_DELAY_MS
        val needed = manual || !valid || routineDue
        if (!needed) {
            gate(code, "valid_database", "routineDue=false")
            if (old.indicator != RoadDataStatus.Indicator.FAILURE || monotonic >= runtime.nextAttempt)
                RoadDataStatus.publish(state.copy(error = null))
            return
        }
        if (!online(context)) {
            gate(code, "waiting_for_validated_internet")
            RoadDataStatus.publish(state.copy(phase = if (valid) "Ready · waiting for internet" else "Waiting for internet"))
            return
        }
        if (!manual && monotonic < runtime.nextAttempt) {
            gate(code, "retry_cooldown")
            return
        }
        if (state.availableBytes < 1024L * 1024 * 1024) {
            gate(code, "insufficient_storage")
            RoadDataStatus.publish(state.copy(phase = "Insufficient storage (1 GB reserve)"))
            return
        }
        gate(code, "download_eligible", "documents=true direct=true internet=true")
        runtime.nextAttempt = monotonic + RETRY_MS
        val reason = if (manual) "manual" else if (!valid) "missing_or_invalid" else "routine"
        val started = SystemClock.elapsedRealtime()
        val id = "$code-$now"
        val previousSha = if (valid) runCatching { sha256(file) }.getOrNull() else null
        meta.put("lastChecked", now)
        saveMeta(folder, code, meta)
        RoadDataStatus.publish(state.copy(indicator = RoadDataStatus.Indicator.ACTIVE, indicatorUntil = 0L,
            phase = "Connecting", fetched = 0, total = 0, parts = 0, skipped = 0, missingGeometry = 0, checked = now, error = null))
        DiagnosticLog.event("ROAD_DATABASE_DOWNLOAD_START",
            "id=$id state=$code reason=$reason freeBytes=${state.availableBytes} host=${java.net.URL(source.queryUrl).host}")
        try {
            val result = ArcGisRoadDownloader(context).download(source, normalize,
                stillNeeded = { RoadDataSettings.enabled(context, code) &&
                    RoadDataStorage.hasAccess() && PublicDocuments.hasFolderAccess(context) },
                progress = { progress ->
                    val current = RoadDataStatus.current(code)
                    RoadDataStatus.publish(current.copy(fetched = progress.fetched, total = progress.total,
                        parts = progress.storedParts, skipped = progress.skipped,
                        missingGeometry = progress.missingGeometry, phase = "Downloading"))
                },
                transferComplete = {
                    val duration = SystemClock.elapsedRealtime() - started
                    DiagnosticLog.event("ROAD_DATABASE_TRANSFER_END", "id=$id state=$code elapsedMs=$duration")
                    RoadDataStatus.publish(RoadDataStatus.current(code).copy(phase = "Validating and indexing"))
                },
                phase = { phase -> RoadDataStatus.publish(RoadDataStatus.current(code).copy(phase = phase)) })
            val end = System.currentTimeMillis()
            val elapsed = SystemClock.elapsedRealtime() - started
            val hash = runCatching { sha256(file) }.getOrNull()
            RoadDataStatus.publish(RoadDataStatus.current(code).copy(phase = "Verifying reference road"))
            val reference = RoadDatabaseProbe.verify(context, code, "downloaded_file",
                meta.optJSONObject("referenceLookup"), online(context))
            val changed = if (hash != null && hash == previousSha)
                meta.optLong("lastChanged", downloaded).takeIf { it > 0 } ?: end else end
            meta.put("lastDownloaded", end).put("lastChanged", changed)
                .put("elapsedMs", elapsed).put("records", result.fetched)
                .put("parts", result.storedParts).put("skipped", result.skipped)
                .put("missingGeometry", result.missingGeometry)
                .put("bytes", file.length()).put("sha256", hash ?: JSONObject.NULL)
            if (reference != null) meta.put("referenceLookup", reference.toJson())
            else meta.remove("referenceLookup")
            saveMeta(folder, code, meta)
            runtime.inspectedKey = "${file.path}:${file.length()}:${file.lastModified()}"
            runtime.inspectedParts = result.storedParts
            runtime.reference = reference
            RoadDataStatus.publish(RoadDataStatus.current(code).copy(
                indicator = RoadDataStatus.Indicator.SUCCESS,
                indicatorUntil = SystemClock.elapsedRealtime() + 15_000L,
                phase = "Ready", bytes = file.length(), downloaded = end, changed = changed,
                reference = reference,
                elapsedMs = elapsed, availableBytes = runCatching { RoadDataStorage.availableBytes(context) }.getOrDefault(-1L)))
            DiagnosticLog.event("ROAD_DATABASE_DOWNLOAD_END",
                "id=$id state=$code ok=true elapsedMs=$elapsed records=${result.fetched} parts=${result.storedParts} skipped=${result.skipped} missingGeometry=${result.missingGeometry} dbBytes=${file.length()} sha256=${hash ?: "-"}")
        } catch (e: Exception) {
            val elapsed = SystemClock.elapsedRealtime() - started
            runtime.nextAttempt = SystemClock.elapsedRealtime() + RETRY_MS
            val progress = RoadDataStatus.current(code)
            RoadDataStatus.publish(state.copy(indicator = RoadDataStatus.Indicator.FAILURE,
                fetched = progress.fetched, total = progress.total, skipped = progress.skipped,
                missingGeometry = progress.missingGeometry,
                indicatorUntil = SystemClock.elapsedRealtime() + 15_000L,
                phase = if (valid) "Update failed · previous database retained" else "Download failed",
                checked = now, elapsedMs = elapsed, error = e.message ?: e.javaClass.simpleName))
            DiagnosticLog.event("ROAD_DATABASE_DOWNLOAD_END",
                "id=$id state=$code ok=false elapsedMs=$elapsed retained=$valid fetched=${progress.fetched} total=${progress.total} skipped=${progress.skipped} missingGeometry=${progress.missingGeometry} error=${e.javaClass.simpleName} detail=${e.message}")
        }
    }
}
