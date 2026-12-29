package com.aatorque.stats

import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process-owned fixed-delay scheduler. One job per exact PID, regardless of
 * its consumer count. Independent PIDs can run concurrently, as before.
 * Only demand/setting mutations take the topology lock; no IPC under that lock.
 */
internal class GaugePidScheduler<T>(
    initialPeriodMs: Long = 200L,
    private val maxWorkers: Int = 14,
    private val onError: (Exception) -> Unit = {},
    private val poll: (String, List<T>, Long) -> Unit
) : AutoCloseable {
    data class Request<T>(val pid: String, val target: T)
    private class Job<T>(val pid: String) {
        @Volatile var targets: List<T> = emptyList()
        val running = AtomicBoolean(false)
        val dirty = AtomicBoolean(false)
        var future: ScheduledFuture<*>? = null
    }

    private val lock = Any()
    private val owners = LinkedHashMap<Any, List<Request<T>>>()
    private val jobs = LinkedHashMap<String, Job<T>>()
    private val executor = ScheduledThreadPoolExecutor(1).apply {
        removeOnCancelPolicy = true
        setKeepAliveTime(30, TimeUnit.SECONDS)
        allowCoreThreadTimeOut(true)
    }
    private var periodMs = initialPeriodMs
    private var closed = false

    init {
        require(initialPeriodMs > 0 && maxWorkers > 0)
    }

    fun replace(owner: Any, requests: List<Request<T>>): Unit = synchronized(lock) {
        check(!closed)
        if (owners[owner] == requests) return@synchronized
        if (requests.isEmpty()) owners.remove(owner) else owners[owner] = requests.toList()
        reconcile()
    }

    fun remove(owner: Any): Unit = synchronized(lock) {
        if (owners.remove(owner) != null) reconcile()
    }

    fun setPeriod(value: Long): Unit = synchronized(lock) {
        require(value > 0)
        if (closed || periodMs == value) return@synchronized
        periodMs = value
        // Retain job identity and in-flight guard when the manual setting changes.
        jobs.values.forEach { job ->
            job.future?.cancel(false)
            job.future = null
        }
        reconcile()
    }

    fun activePids(): Set<String> = synchronized(lock) {
        jobs.values.filter { it.targets.isNotEmpty() }.mapTo(linkedSetOf()) { it.pid }
    }

    fun hasTerminated(owner: Any): Boolean = synchronized(lock) {
        owners[owner].orEmpty().any { request ->
            val future = jobs[request.pid]?.future
            future == null || future.isDone || future.isCancelled
        }
    }

    fun idle(): Boolean = executor.activeCount == 0

    // Wake the existing per-PID delivery worker. At most one pending wake
    // per PID, with a final recheck when a sample arrives during delivery.
    @Volatile var pushActive: () -> Boolean = { false }
    fun publish(ids: Set<String>) = synchronized(lock) {
        if (closed) return@synchronized
        for (pid in ids) {
            val job = jobs[pid] ?: continue
            job.dirty.set(true)
            wake(job)
        }
    }
    private fun wake(job: Job<T>) {
        if (closed || !job.running.compareAndSet(false,true)) return
        executor.execute {
            try {
                while (job.dirty.getAndSet(false) && pushActive()) {
                    val recipients = job.targets
                    if (recipients.isNotEmpty()) poll(job.pid,recipients,1L)
                }
            } catch (e: Exception) { onError(e) }
            finally {
                job.running.set(false)
                synchronized(lock) {
                    if (job.dirty.get() && jobs[job.pid] === job) wake(job)
                }
            }
        }
    }

    private fun reconcile() {
        val grouped = LinkedHashMap<String, MutableList<T>>()
        owners.values.forEach { requests ->
            requests.forEach { grouped.getOrPut(it.pid) { ArrayList() }.add(it.target) }
        }
        // Foreground and background previously had seven workers each. Never
        // serialize distinct PIDs, or create more workers than actual demand.
        executor.corePoolSize = grouped.size.coerceIn(1, maxWorkers)
        val iterator = jobs.iterator()
        while (iterator.hasNext()) {
            val (pid, job) = iterator.next()
            if (pid !in grouped) {
                job.targets = emptyList()
                job.future?.cancel(false)
                job.future = null
                if (!job.running.get()) iterator.remove()
            }
        }
        grouped.entries.forEachIndexed { index, (pid, targets) ->
            val job = jobs.getOrPut(pid) { Job(pid) }
            job.targets = targets.toList()
            if (job.future == null) {
                val period = periodMs
                val offset = period * index / grouped.size
                job.future = executor.scheduleWithFixedDelay({
                    if (!pushActive() && job.running.compareAndSet(false, true)) {
                        try {
                            val recipients = job.targets
                            if (recipients.isNotEmpty()) poll(pid, recipients, period)
                        } catch (e: Exception) {
                            runCatching { onError(e) }
                        } finally {
                            job.running.set(false)
                            if (job.dirty.get()) synchronized(lock) { wake(job) }
                            // A removed PID may have been in flight during cancellation.
                            // Retain its guard until it finishes; retire only if still idle.
                            if (job.targets.isEmpty()) synchronized(lock) {
                                if (job.targets.isEmpty() && !job.running.get() && jobs[pid] === job)
                                    jobs.remove(pid)
                            }
                        }
                    }
                }, offset, period, TimeUnit.MILLISECONDS)
            }
        }
    }

    override fun close() = synchronized(lock) {
        if (closed) return@synchronized
        closed = true
        owners.clear()
        jobs.values.forEach { it.targets = emptyList(); it.future?.cancel(false) }
        jobs.clear()
        executor.shutdown()
    }
}
