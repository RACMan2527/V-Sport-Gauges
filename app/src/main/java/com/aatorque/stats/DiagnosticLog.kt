package com.aatorque.stats

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.time.ZonedDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Append-only diagnostics in the selected Documents folder's Logs subfolder. No disk I/O on PID polling threads.
 * Android 10+ uses the authorized folder or MediaStore before authorization.
 */
object DiagnosticLog {
    private const val PREFIX = "V-Sport-Gauges-"
    private const val KEEP_DAYS = 8
    private const val MAX_PENDING = 512
    private const val MAX_BATCH_RECORDS = 512
    private const val FLUSH_SECONDS = 30L
    private data class BufferedRecord(val day: String, val line: String)
    // All batch access and file I/O are confined to the serial log worker.
    private val batch = ArrayList<BufferedRecord>()
    private var scheduledFlush: java.util.concurrent.ScheduledFuture<*>? = null
    private val dropped = java.util.concurrent.atomic.AtomicLong()
    private val pending = AtomicInteger()
    private val eventSequence = java.util.concurrent.atomic.AtomicLong()
    private val worker = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "V-Sport-Diagnostic-Log").apply { isDaemon = true }
    }
    private val timestamp = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX")
    private val filenameStamp = DateTimeFormatter.ofPattern("yyyyMMdd")
    @Volatile private var app: Context? = null
    private var currentUri: Uri? = null
    private var currentLogPath: String? = null
    private var currentAuthorized = false
    private var currentFile: File? = null
    private var currentDay: String? = null

    fun initialize(context: Context) {
        app = context.applicationContext
        event("APP_START", "version=${BuildConfig.VERSION_NAME}")
        recordBattery(context, "app_start")
    }

    fun recordBattery(context: Context, source: String) {
        try {
            val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val status = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val plugged = battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) ?: -1
            val percent = if (level >= 0 && scale > 0) (level * 100.0 / scale) else null
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            event("BATTERY_STATUS",
                "source=$source percent=${percent ?: "unavailable"} charging=$charging plugged=$plugged")
        } catch (e: Exception) {
            event("BATTERY_READ_ERROR", "source=$source error=${e.javaClass.simpleName}")
        }
    }

    // Aggregate rapidly changing record values without blocking gauge polling.
    private data class RecordAggregate(val kind: String, val pid: String, val first: Double?, var last: Double, var count: Int, var lastMs: Long, var label: String?, var context: String?)
    private val aggregates = mutableMapOf<String, RecordAggregate>()
    private const val AGGREGATE_MS = 10_000L

    @Synchronized
    fun recordChange(kind: String, pid: String, old: Double?, new: Double, label: String? = null, context: String? = null) {
        val now = android.os.SystemClock.elapsedRealtime()
        val key = "$kind|$pid"
        val existing = aggregates[key]
        if (existing != null && now - existing.lastMs < AGGREGATE_MS) {
            existing.last = new
            existing.count++
            if (label != null) existing.label = label
            if (context != null) existing.context = context
            return
        }
        if (existing != null) emitRecord(existing)
        aggregates[key] = RecordAggregate(kind, pid, old, new, 1, now, label, context)
    }

    private fun emitRecord(record: RecordAggregate) {
        event(record.kind, "gauge=${record.label ?: "unknown"} pid=${record.pid} old=${record.first} new=${record.last} changes=${record.count} aggregated=${record.count > 1} ${record.context ?: ""}")
    }

    @Synchronized
    fun flushRecords() {
        aggregates.values.forEach(::emitRecord)
        aggregates.clear()
    }

    // Records are emitted when the aggregation window expires, even without
    // another reading. This worker never performs PID requests.
    private val aggregateFlushWorker = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "V-Sport-Record-Flush").apply { isDaemon = true }
    }
    init {
        aggregateFlushWorker.scheduleWithFixedDelay({
            synchronized(this) {
                val now = android.os.SystemClock.elapsedRealtime()
                if (now >= nextMinFlushMs) {
                    flushMinRejects()
                    flushSuspects()
                    nextMinFlushMs = now + MIN_SUMMARY_MS
                }
                val expired = aggregates.filterValues { now - it.lastMs >= AGGREGATE_MS }
                expired.forEach { (key, value) ->
                    emitRecord(value)
                    aggregates.remove(key)
                }
            }
        }, 1000L, 1000L, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    // Engine-off MIN rejections are frequent. Persist the first occurrence and
    // interval counts independently of Android Auto shutdown callbacks.
    private data class MinRejectAggregate(var count: Int, var firstMs: Long, var lastMs: Long)
    private val minRejects = mutableMapOf<String, MinRejectAggregate>()
    private const val MIN_SUMMARY_MS = 5_000L
    private var nextMinFlushMs = android.os.SystemClock.elapsedRealtime() + MIN_SUMMARY_MS

    @Synchronized
    fun repeatedMinReject(pid: String, reason: String, detail: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        val key = "$pid|$reason"
        val existing = minRejects[key]
        if (existing == null) {
            minRejects[key] = MinRejectAggregate(0, now, now)
            event("MIN_REJECT", "$detail reason=$reason")
        } else {
            existing.count++
            existing.lastMs = now
        }
    }

    @Synchronized
    private fun flushMinRejects() {
        val now = android.os.SystemClock.elapsedRealtime()
        minRejects.forEach { (key, item) ->
            if (item.count > 0) {
                event("MIN_REJECT_SUMMARY", "key=$key repeated=${item.count} durationMs=${now - item.firstMs}")
                item.count = 0
                item.firstMs = now
            }
        }
    }

    // First occurrence is recorded immediately; repeats are coalesced.
    private data class SuspectAggregate(var count: Long, var firstMs: Long, var lastMs: Long, var detail: String)
    private val suspectAggregates = mutableMapOf<String, SuspectAggregate>()
    private const val SUSPECT_SUMMARY_MS = 60_000L

    @Synchronized
    fun repeatedSuspect(pid: String, reason: String, detail: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        val key = "$pid|$reason"
        val existing = suspectAggregates[key]
        if (existing == null) {
            suspectAggregates[key] = SuspectAggregate(0, now, now, detail)
            event("PID_SUSPECT", "$detail reason=$reason")
        } else {
            existing.count++
            existing.lastMs = now
            existing.detail = detail
        }
    }

    @Synchronized
    private fun flushSuspects(force: Boolean = false) {
        val now = android.os.SystemClock.elapsedRealtime()
        suspectAggregates.forEach { (key, item) ->
            if (item.count > 0L && (force || now - item.firstMs >= SUSPECT_SUMMARY_MS)) {
                event("PID_SUSPECT_SUMMARY",
                    "key=$key repeated=${item.count} durationMs=${item.lastMs - item.firstMs} last=${item.detail}")
                item.count = 0L
                item.firstMs = now
            }
        }
    }

    fun endSession() {
        flushRecords()
        flushMinRejects()
        flushSuspects(true)
        event("APP_STOP")
    }

    @Synchronized
    fun event(kind: String, detail: String = "") {
        val context = app ?: return
        if (pending.incrementAndGet() > MAX_PENDING) {
            pending.decrementAndGet()
            dropped.incrementAndGet()
            return
        }
        val eventId = eventSequence.incrementAndGet()
        val eventTime = ZonedDateTime.now(ZoneId.systemDefault())
        val day = eventTime.format(filenameStamp)
        val line = "${eventTime.format(timestamp)} seq=$eventId " +
            kind.replace(Regex("[^A-Za-z0-9_]"), "_") + " " +
            detail.replace('\n', ' ').replace('\r', ' ').take(1200) + "\n"
        worker.execute {
            try {
                batch.add(BufferedRecord(day, line))
                val urgent = kind == "APP_START" || kind == "APP_STOP" ||
                    kind.startsWith("QUEEN_") ||
                    kind == "BACKGROUND_MONITOR_STOP" ||
                    (kind == "BACKGROUND_CONNECTION" && detail.contains("new=ECU_DISCONNECTED")) ||
                    kind.contains("FATAL", ignoreCase = true) ||
                    kind.endsWith("_ERROR") || kind.endsWith("_FAILED") ||
                    kind.endsWith("_FAILURE")
                if (urgent || batch.size >= MAX_BATCH_RECORDS) flushBatch(context)
                else scheduleFlush(context)
            } catch (e: Exception) {
                currentUri = null
                Log.w("V-Sport-Diagnostic-Log", "Log write failed: ${e.message}")
            } finally {
                pending.decrementAndGet()
            }
        }
    }

    private fun scheduleFlush(context: Context) {
        if (scheduledFlush != null) return
        scheduledFlush = worker.schedule({
            scheduledFlush = null
            flushBatch(context)
        }, FLUSH_SECONDS, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun flushBatch(context: Context) {
        scheduledFlush?.cancel(false)
        scheduledFlush = null
        // Preserve day boundaries, timestamps and event order, including midnight.
        while (batch.isNotEmpty()) {
            val day = batch.first().day
            val count = batch.takeWhile { it.day == day }.size
            val payload = buildString {
                for (i in 0 until count) append(batch[i].line)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
                    writeMediaStore(context, payload, day)
                else writeLegacy(context, payload, day)
                batch.subList(0, count).clear()
                val lost = dropped.getAndSet(0)
                if (lost > 0) Log.w("V-Sport-Diagnostic-Log", "Dropped $lost queued records")
            } catch (e: Exception) {
                currentUri = null
                Log.w("V-Sport-Diagnostic-Log", "Batch write failed: ${e.message}")
                // Keep a bounded backlog for a later retry. A partially successful
                // append may produce duplicates; original sequence IDs are preserved.
                if (batch.size > MAX_BATCH_RECORDS * 2) {
                    val excess = batch.size - MAX_BATCH_RECORDS * 2
                    batch.subList(0, excess).clear()
                    dropped.addAndGet(excess.toLong())
                }
                scheduleFlush(context)
                return
            }
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun writeMediaStore(context: Context, line: String, day: String) {
        val resolver = context.contentResolver
        val bytes = line.toByteArray(Charsets.UTF_8)
        val logPath = PublicDocuments.rememberedRoot(context) + "Logs/"
        val authorized = PublicDocuments.hasFolderAccess(context)
        if (currentLogPath != logPath || currentAuthorized != authorized) {
            currentAuthorized = authorized
            currentLogPath = logPath
            currentUri = null
            currentDay = null
        }
        if (currentDay != day || currentUri == null) {
            val prefs = context.getSharedPreferences("diagnostic_log_identity", Context.MODE_PRIVATE)
            val key = "${BuildConfig.VERSION_CODE}|$logPath|$day"
            val savedName = prefs.getString("$key.name", null)
            val savedUri = prefs.getString("$key.uri", null)?.let(Uri::parse)
            val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            fun mediaFile(name: String): Uri? = resolver.query(collection,
                arrayOf(MediaStore.Files.FileColumns._ID),
                "${MediaStore.Files.FileColumns.RELATIVE_PATH}=? AND ${MediaStore.Files.FileColumns.DISPLAY_NAME}=?",
                arrayOf(logPath, name), null)?.use { cursor ->
                if (cursor.moveToFirst()) android.content.ContentUris.withAppendedId(collection, cursor.getLong(0))
                else null
            }
            fun createMediaFile(name: String): Uri? = resolver.insert(collection, ContentValues().apply {
                put(MediaStore.Files.FileColumns.DISPLAY_NAME, name)
                put(MediaStore.Files.FileColumns.MIME_TYPE, "text/plain")
                put(MediaStore.Files.FileColumns.RELATIVE_PATH, logPath)
            })
            val uri: Uri = (if (savedName != null) {
                // Never search for the base name after a numbered file was created.
                if (authorized) PublicDocuments.logDocument(context, savedName, false)
                    ?: PublicDocuments.logDocument(context, savedName, true)
                else mediaFile(savedName)
                    ?: savedUri?.takeIf { candidate ->
                        resolver.query(candidate, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                            null, null, null)?.use { it.moveToFirst() && it.getString(0) == savedName } == true
                    }
                    ?: error("Active log requires Documents folder authorization")
            } else if (authorized) {
                var part = 0
                while (PublicDocuments.logDocument(context, newName(day, part), false) != null) part++
                PublicDocuments.logDocument(context, newName(day, part), true)
            } else {
                // Before the first grant, MediaStore allocates the actual unique name.
                // A revoked grant must not create a new file in a different folder.
                check(logPath == PublicDocuments.LOGS) { "Documents folder authorization required" }
                createMediaFile(newName(day, 0))
            }) ?: error("Unable to resolve Documents log")
            val actualName = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
                ?: error("Unable to identify Documents log")
            val edit = prefs.edit().putString("$key.name", actualName)
            if (!authorized) edit.putString("$key.uri", uri.toString())
            check(edit.commit())
            currentUri = uri
            currentDay = day
            if (savedName == null || authorized) {
                runCatching {
                    if (authorized) PublicDocuments.trimLogs(context, KEEP_DAYS)
                    else trimMediaStore(context, logPath)
                }
            }
        }
        resolver.openOutputStream(currentUri!!, "wa")?.use {
            it.write(bytes)
            it.flush()
        } ?: throw IllegalStateException("Unable to append Documents log")
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun trimMediaStore(context: Context, logPath: String) {
        val resolver = context.contentResolver
        val collection = MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val entries = mutableListOf<Pair<String, Uri>>()
        resolver.query(collection,
            arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.DISPLAY_NAME),
            "${MediaStore.Files.FileColumns.RELATIVE_PATH}=? AND ${MediaStore.Files.FileColumns.DISPLAY_NAME} LIKE ?",
            arrayOf(logPath, "$PREFIX%"), null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(1)
                if (name.startsWith(PREFIX) && (name.endsWith(".log") || name.endsWith(".txt")) &&
                    name.removePrefix(PREFIX).take(8).let { it.length == 8 && it.all(Char::isDigit) }) {
                    entries.add(name to android.content.ContentUris.withAppendedId(collection, cursor.getLong(0)))
                }
            }
        }
        val days = entries.map { it.first.removePrefix(PREFIX).take(8) }.distinct().sorted().takeLast(KEEP_DAYS).toSet()
        entries.filter { it.first.removePrefix(PREFIX).take(8) !in days }.forEach { (_, uri) ->
            try { resolver.delete(uri, null, null) } catch (_: Exception) { }
        }
    }

    @Suppress("DEPRECATION")
    private fun writeLegacy(context: Context, line: String, day: String) {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "V-Sport Gauges/Logs")
        if (!dir.exists() && !dir.mkdirs()) throw IllegalStateException("Documents unavailable")
        if (currentDay != day || currentFile == null) {
            currentDay = day
            val prefs = context.getSharedPreferences("diagnostic_log_identity", Context.MODE_PRIVATE)
            val key = "${BuildConfig.VERSION_CODE}|legacy|$day.name"
            var name = prefs.getString(key, null)
            if (name == null) {
                var part = 0
                while (File(dir, newName(day, part)).exists()) part++
                name = newName(day, part)
                check(prefs.edit().putString(key, name).commit())
            }
            currentFile = File(dir, name!!)
            val logs = dir.listFiles()?.filter { it.name.startsWith(PREFIX) && (it.name.endsWith(".log") || it.name.endsWith(".txt")) &&
                    it.name.removePrefix(PREFIX).take(8).let { day -> day.length == 8 && day.all(Char::isDigit) } }.orEmpty()
            val days = (logs.map { it.name.removePrefix(PREFIX).take(8) } + day).distinct().sorted().takeLast(KEEP_DAYS).toSet()
            logs.filter { it.name.removePrefix(PREFIX).take(8) !in days }.forEach { it.delete() }
        }
        currentFile!!.appendText(line)
    }

    private fun newName(day: String, part: Int): String =
        "$PREFIX$day${if (part == 0) "" else " ($part)"}.txt"
}
