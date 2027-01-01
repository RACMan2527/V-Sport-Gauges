package com.aatorque.stats

import java.util.concurrent.ArrayBlockingQueue

/** One connection, FIFO publication. Bound memory and preserve accounting under overload. */
internal class OrderedPidWorker(capacity: Int = 16) : AutoCloseable {
    private val queue = ArrayBlockingQueue<() -> Unit>(capacity)
    private val stop: () -> Unit = {}
    @Volatile private var failure: Exception? = null
    private val worker = Thread({
        while (true) {
            val job = queue.take()
            if (job === stop) break
            if (failure == null) try { job() } catch (e: Exception) { failure = e }
        }
    }, "PID processing").apply { start() }

    // Single producer. If processing falls behind, never reorder or drop fuel intervals.
    fun submit(job: () -> Unit) {
        failure?.let { throw IllegalStateException("PID processing failed",it) }
        queue.put(job)
    }

    override fun close() {
        queue.put(stop)
        worker.join()
        failure?.let { throw IllegalStateException("PID processing failed",it) }
    }
}
