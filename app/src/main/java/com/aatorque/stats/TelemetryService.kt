package com.aatorque.stats

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.DeadObjectException
import android.os.IBinder
import android.os.Build
import androidx.core.content.ContextCompat
import com.aatorque.stats.TelemetrySource
import timber.log.Timber
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class TelemetryService(private val quietReconnectLogs: Boolean = false,
                    private val unexpectedDisconnect: (() -> Unit)? = null) {
    companion object {
        private val clients = java.util.Collections.newSetFromMap(
            java.util.WeakHashMap<TelemetryService, Boolean>()
        )
        /** Snapshot active clients before releasing their bindings. */
        fun releaseForQueenUpdate(): List<TelemetryService> {
            val bound = synchronized(clients) { clients.toList().filter { it.hasBound } }
            bound.forEach { it.onDestroy(it.appContext ?: return@forEach) }
            return bound
        }
        fun restoreAfterQueenCancel(bound: List<TelemetryService>) {
            bound.forEach { it.appContext?.let { context -> it.startTelemetry(context) } }
        }
        @Volatile private var restarting = false
        internal fun recovering() = restarting
        internal fun boundProcesses(): List<IBinder> = synchronized(clients) {
            clients.toList().mapNotNull { it.sourceApi?.asBinder() }.distinct()
        }
        fun suspendForRecovery() {
            restarting = true
            synchronized(clients) { clients.toList() }.filter { it.hasBound }.forEach {
                it.onDestroy(it.appContext ?: return@forEach)
                it.recoveryDeferred = true
            }
        }
        fun resumeAfterRecovery() {
            restarting = false
            synchronized(clients) { clients.toList() }.filter { it.recoveryDeferred }.forEach {
                it.recoveryDeferred = false
                it.appContext?.let { context ->
                    runCatching { it.startTelemetry(context) }.onFailure { error ->
                        DiagnosticLog.event("PID_RECOVERY_BIND_ERROR", error.javaClass.simpleName)
                    }
                }
            }
        }
        const val ACTION_SIMULATION_SETTING_CHANGED = "com.aatorque.stats.SIMULATION_SETTING_CHANGED"
    }
    @Volatile var sourceApi: TelemetrySource? = null
    val onConnect = ArrayList<(TelemetrySource) -> Unit>()
    val conLock = ReentrantLock()
    var hasBound = false
    private var connectStartedMs = 0L
    private fun elapsedMs() = android.os.SystemClock.elapsedRealtime() - connectStartedMs
    private var appContext: Context? = null
    private var recoveryDeferred = false

    fun addConnectCallback(func: (TelemetrySource) -> Unit): TelemetryService {
        if (sourceApi == null) {
            conLock.withLock {
                onConnect.add(func)
            }
        } else {
            func(sourceApi!!)
        }
        return this
    }

    fun runIfConnected(func: (TelemetrySource) -> Unit): Boolean {
        if (!TorqueRecoveryGate.enter()) return false
        try {
            val service = sourceApi ?: return false
            func(service)
            return true
        } finally { TorqueRecoveryGate.leave() }
    }

    fun refreshMetadataAfterRecovery() {
        sourceApi?.let { PidValidator.loadMetadataAsync(it) }
    }

    @Suppress("UNUSED_PARAMETER")
    fun onDestroy(context: Context) {
        hasBound = false
        sourceApi = null
        recoveryDeferred = false
    }
    fun startTelemetry(context: Context): Boolean {
        if (QueenUpdateShutdown.isPreparing()) return false
        appContext = context.applicationContext
        synchronized(clients) { clients.add(this) }
        if (NativeFeed.active && !restarting) {
            val local = NativeSource.client()
            if (sourceApi !== local) {
                sourceApi = local
                hasBound = true
                recoveryDeferred = false
                NativeConnection.attach(context)
                conLock.withLock {
                    onConnect.toList().forEach { it(local) }
                    onConnect.clear()
                }
            }
            return true
        }
        recoveryDeferred = true
        return false
    }

}