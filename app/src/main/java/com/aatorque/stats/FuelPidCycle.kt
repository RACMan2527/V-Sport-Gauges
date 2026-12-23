package com.aatorque.stats

import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Manager-owned two-second batch acquisition/accounting appointment.
 * No extra worker: replaces FuelTracker's previous scheduling executor. */
internal class FuelPidCycle(private val manager: PidDataManager) : AutoCloseable {
    private val worker = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "V-Sport-Fuel-PID").apply { isDaemon = true }
    }
    private var task: ScheduledFuture<*>? = null
    private var demand: PidDataManager.Subscription? = null
    private var generation = 0L

    @Synchronized fun running(): Boolean = task?.let { !it.isDone && !it.isCancelled } == true
    @Synchronized fun current(token: Long): Boolean = generation == token && running()

    @Synchronized fun start(sample: (Long) -> Unit) {
        if (running()) return
        demand?.close()
        demand = manager.subscribe("fuel", FuelPidAcquisition.ids)
        val token = ++generation
        try {
            task = worker.scheduleWithFixedDelay({
                if (!current(token) || !TorqueRecoveryGate.enter()) return@scheduleWithFixedDelay
                try { sample(token) }
                catch (e: Exception) { DiagnosticLog.event("FUEL_TRACKER_ERROR", e.javaClass.simpleName + " " + e.message) }
                finally { TorqueRecoveryGate.leave() }
            }, 0L, 2L, TimeUnit.SECONDS)
        } catch (e: Exception) {
            demand?.close()
            demand = null
            throw e
        }
    }

    @Synchronized fun stop() {
        generation++
        task?.cancel(false)
        task = null
        demand?.close()
        demand = null
        manager.fuel.clearProjection()
    }

    @Synchronized override fun close() {
        stop()
        worker.shutdown()
    }
}
