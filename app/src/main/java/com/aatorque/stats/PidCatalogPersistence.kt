package com.aatorque.stats

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Checkpoint-only I/O. One instance/worker per process, no periodic timer.
 * The initial on-disk baseline is kept separate from cumulative process deltas
 * so repeated checkpoints never double-count and concurrent samples are not lost. */
internal class PidCatalogPersistence(
    private val source: () -> Map<String, PidDataCatalog.Summary>,
    private val storage: Storage,
    private val worker: Executor,
    private val onFailure: (Exception) -> Unit = {}
) {
    interface Storage {
        fun read(): ByteArray?
        fun write(bytes: ByteArray)
    }

    private val pending = AtomicBoolean(false)
    private var baseline: Map<String, PidDataCatalog.Summary>? = null // worker only
    private var saved: Map<String, PidDataCatalog.Summary>? = null // worker only
    @Volatile private var history: Map<String, PidDataCatalog.Summary> = emptyMap()

    fun snapshot(): Map<String, PidDataCatalog.Summary> = history

    /** Called by application lifecycle/diagnostic checkpoint, never by the sample path. */
    fun requestCheckpoint(): Boolean {
        if (!pending.compareAndSet(false, true)) return false
        try {
            worker.execute {
                try {
                    val initial = baseline ?: (storage.read()?.let(PidCatalogCodec::decode)
                        ?: emptyMap()).also { baseline = it; saved = it }
                    val merged = PidDataCatalog.merge(initial, source())
                    history = merged
                    if (merged != saved) {
                        storage.write(PidCatalogCodec.encode(merged))
                        saved = merged
                    }
                } catch (e: Exception) {
                    onFailure(e)
                } finally {
                    pending.set(false)
                }
            }
            return true
        } catch (e: Exception) {
            pending.set(false)
            onFailure(e)
            return false
        }
    }

    companion object {
        fun forApplication(context: Context, data: PidDataStore): PidCatalogPersistence {
            val app = context.applicationContext
            val storage = object : Storage {
                // Resolve the file only on the worker.
                private val file by lazy { AtomicFile(File(app.filesDir, "pid-catalog-v1.bin")) }
                override fun read(): ByteArray? = try {
                    file.readFully()
                } catch (e: FileNotFoundException) {
                    if (file.baseFile.exists()) throw e
                    null
                }
                override fun write(bytes: ByteArray) {
                    val stream = file.startWrite()
                    try {
                        stream.write(bytes)
                        file.finishWrite(stream)
                    } catch (e: Exception) {
                        file.failWrite(stream)
                        throw e
                    }
                }
            }
            val io = Executors.newSingleThreadExecutor { task ->
                Thread(task, "V-Sport-PID-catalog").apply { isDaemon = true }
            }
            return PidCatalogPersistence(data::catalogSnapshot, storage, io) {
                DiagnosticLog.event("PID_CATALOG_CHECKPOINT_FAILED", "reason=${it.javaClass.simpleName}")
            }
        }
    }
}
