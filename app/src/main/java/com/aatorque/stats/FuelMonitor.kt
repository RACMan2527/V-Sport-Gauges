package com.aatorque.stats

import android.content.Context

/** Exactly one fuel sampler and file writer per app process. */
object FuelMonitor {
    private var tracker: FuelTracker? = null
    private var nativeOpen = false
    private val writer = java.util.concurrent.Executors.newSingleThreadExecutor()

    @Synchronized internal fun beginNative(context: Context) {
        if (tracker == null) tracker = FuelTracker(context.applicationContext,null)
        nativeOpen = true
    }

    internal fun nativeBatch(parts: List<NativeAccounting.Delta>, elapsed: Long, finish: Boolean) {
        val offset = System.currentTimeMillis()-elapsed
        val job = writer.submit {
            try {
                val current = synchronized(this) { tracker }
                current?.nativeBatch(parts,offset,elapsed,finish)
            } catch (e: Exception) {
                DiagnosticLog.event("NATIVE_FUEL_SAVE_ERROR",e.javaClass.simpleName)
            }
        }
        if (finish) {
            job.get()
            synchronized(this) {
                nativeOpen = false
                updateSourcesOrClose()
            }
        }
    }
    @Volatile private var suspended = false
    private var witnessedDisconnect = false
    fun workerPermitted(): Boolean = !suspended
    @Synchronized fun connectionChanged(connected: Boolean) {
        if (!connected) witnessedDisconnect = true
        if (suspended == !connected) return
        suspended = !connected
        if (connected) {
            tracker?.let {
                witnessedDisconnect = false
                it.start()
            }
        } else tracker?.suspendDisconnected()
    }
    @Synchronized fun active(): Boolean = tracker != null
    @Synchronized fun ensureWorkerRunning() {
        if (suspended) return
        val current = tracker ?: return
        if (!current.workerRunning()) {
            DiagnosticLog.event("BACKGROUND_WORKER_RESTART", "op=fuel_monitor reason=worker_terminated")
            current.start()
        }
    }

    @Synchronized fun rollingValue(id: String): Double? {
        if (!NativeFeed.active) return tracker?.rollingValue(id)
        val recent = NativeFeed.fresh(android.os.SystemClock.elapsedRealtime())
            ?.sample?.trip?.get(NativeTrip.rollingId) ?: return null
        if (id == VirtualPid.ROLLING_MPG) return recent
        return tracker?.rollingDifference(recent)
    }
    @Synchronized fun dailyValue(id: String): Double? = tracker?.dailyValue(id)
    @Synchronized fun trip3Value(id: String): Double? = tracker?.trip3Value(id)
    @Synchronized fun tankValue(id: String): Double? = tracker?.tankValue(id)
    @Synchronized fun resetTrip3() { tracker?.resetTrip3() }
    private var dashboardSource: TorqueService? = null
    private var backgroundSource: TorqueService? = null

    @Synchronized fun dashboardOpen(context: Context, source: TorqueService): FuelTracker {
        dashboardSource = source
        return ensure(context)
    }

    @Synchronized fun dashboardClosed() {
        dashboardSource = null
        updateSourcesOrClose()
    }

    @Synchronized fun backgroundOpen(context: Context, source: TorqueService) {
        backgroundSource = source
        ensure(context)
    }

    @Synchronized fun backgroundClosed() {
        backgroundSource = null
        updateSourcesOrClose()
    }

    private fun updateSourcesOrClose() {
        if (nativeOpen || backgroundSource != null || dashboardSource != null) {
            tracker?.setTorqueSources(backgroundSource, dashboardSource)
        } else {
            tracker?.close()
            tracker = null
        }
    }

    private fun ensure(context: Context): FuelTracker {
        val active = tracker ?: FuelTracker(context.applicationContext,
            checkNotNull(backgroundSource ?: dashboardSource)).also {
            tracker = it
            it.setTorqueSources(backgroundSource, dashboardSource)
            if (witnessedDisconnect) it.armRemoteStartAfterDisconnect()
            if (!suspended) {
                witnessedDisconnect = false
                it.start()
            }
        }
        active.setTorqueSources(backgroundSource, dashboardSource)
        return active
    }
}
