package com.aatorque.stats

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.File
import java.io.Reader
import java.time.OffsetDateTime
import java.util.concurrent.Executors

/** CSV metadata only. No Torque calls, recording clock access, or UI-thread file I/O. */
internal object AplRecordingCsv {
    data class Summary(val durationMs: Long, val samples: Int, val lastSampleMs: Long)

    fun isRecording(name: String): Boolean =
        name.startsWith("APL-") && !name.startsWith("APL-TEST-") && name.endsWith(".csv")

    fun summarize(reader: Reader): Summary = reader.buffered().use { input ->
        val header = input.readLine()?.removePrefix("\uFEFF")?.split(',')
        require(header?.take(4) == listOf("local_time", "relative_ms", "session", "event_end_reason"))
        var first: Long? = null
        var previous: Long? = null
        var lastSample = 0L
        var count = 0
        input.lineSequence().filter { it.isNotBlank() }.forEach { line ->
            val fields = line.split(',', limit = 5)
            require(fields.size >= 4)
            val relative = fields[1].toLong()
            require(previous?.let { relative >= it } ?: true)
            if (first == null) first = relative
            previous = relative
            lastSample = OffsetDateTime.parse(fields[0]).toInstant().toEpochMilli()
            count++
        }
        require(count > 0)
        Summary(requireNotNull(previous) - requireNotNull(first), count, lastSample)
    }
}

/** The finalized CSVs are authoritative; JSON is a recoverable display cache.
 * A single worker serializes startup, menu-open and post-save reconciliations. */
internal object AplRecordingStatsStore {
    private const val NAME = "APL-Recording-Stats.json"
    data class Stats(val count: Int, val lastSaved: Long?, val durationMs: Long?, val samples: Int?)
    data class Snapshot(val stats: Stats?, val verified: Boolean)
    @Volatile private var current = Snapshot(null, false)
    private val io = Executors.newSingleThreadExecutor { task ->
        Thread(task, "V-Sport-APL-stats").apply { isDaemon = true }
    }
    private var loaded = false

    fun snapshot(): Snapshot = current
    fun initialize(context: Context) = refresh(context)

    fun refresh(context: Context) {
        val app = context.applicationContext
        io.execute {
            val journal = AtomicFile(File(app.filesDir, NAME))
            if (!loaded) {
                loaded = true
                val cached = runCatching { decode(journal.readFully()) }.getOrNull()
                if (cached != null) current = Snapshot(cached, false)
            }
            try {
                // Permission/provider failures are not evidence of an empty folder.
                check(PublicDocuments.hasFolderAccess(app))
                val files = PublicDocuments.listPerformanceRecordings(app)
                // Generated names sort by local trigger timestamp; modification time is
                // the save time, not the trigger time. Read only the newest CSV.
                val latest = files.maxByOrNull { it.name }
                val next = if (latest == null) Stats(0, null, null, null) else {
                    val summary = app.contentResolver.openInputStream(latest.uri)?.reader(Charsets.UTF_8)
                        ?.let(AplRecordingCsv::summarize) ?: error("Cannot read latest APL recording")
                    Stats(files.size, latest.modifiedMs.takeIf { it > 0 } ?: summary.lastSampleMs,
                        summary.durationMs, summary.samples)
                }
                val changed = current.stats != next || !current.verified
                current = Snapshot(next, true)
                if (changed) DiagnosticLog.event("APL_STATS_RECONCILED",
                    "count=${next.count} lastSaved=${next.lastSaved} durationMs=${next.durationMs} samples=${next.samples}")
                val bytes = encode(next)
                try {
                    if (!runCatching { journal.readFully().contentEquals(bytes) }.getOrDefault(false)) {
                        val stream = journal.startWrite()
                        try {
                            stream.write(bytes)
                            journal.finishWrite(stream)
                        } catch (e: Exception) {
                            journal.failWrite(stream)
                            throw e
                        }
                    }
                    check(PublicDocuments.hasFolderAccess(app))
                    val existing = PublicDocuments.readExisting(app, PublicDocuments.ROOT, NAME)
                    if (existing == null || !existing.contentEquals(bytes)) {
                        PublicDocuments.write(app, PublicDocuments.ROOT, NAME, "application/json", bytes)
                    }
                } catch (e: Exception) {
                    DiagnosticLog.event("APL_STATS_CACHE_FAILED", "reason=${e.javaClass.simpleName}")
                }
            } catch (e: Exception) {
                // Recover the public cache only if there is no private/in-memory result.
                val fallback = current.stats ?: runCatching {
                    PublicDocuments.readExisting(app, PublicDocuments.ROOT, NAME)?.let(::decode)
                }.getOrNull()
                current = Snapshot(fallback, false)
                DiagnosticLog.event("APL_STATS_RECONCILE_FAILED", "reason=${e.javaClass.simpleName}")
            }
        }
    }

    private fun encode(stats: Stats): ByteArray = JSONObject()
        .put("schema", 1).put("count", stats.count)
        .put("lastSaved", stats.lastSaved ?: JSONObject.NULL)
        .put("durationMs", stats.durationMs ?: JSONObject.NULL)
        .put("samples", stats.samples ?: JSONObject.NULL)
        .toString(2).toByteArray(Charsets.UTF_8)

    private fun decode(bytes: ByteArray): Stats {
        val json = JSONObject(String(bytes, Charsets.UTF_8))
        require(json.getInt("schema") == 1)
        val count = json.getInt("count")
        val saved = if (json.isNull("lastSaved")) null else json.getLong("lastSaved")
        val duration = if (json.isNull("durationMs")) null else json.getLong("durationMs")
        val samples = if (json.isNull("samples")) null else json.getInt("samples")
        require(count >= 0 && if (count == 0) saved == null && duration == null && samples == null
            else saved != null && saved > 0 && duration != null && duration >= 0 && samples != null && samples > 0)
        return Stats(count, saved, duration, samples)
    }
}
