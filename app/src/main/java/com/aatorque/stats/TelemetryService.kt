package com.aatorque.stats

import android.content.Context
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

class TelemetryService {
    @Volatile var sourceApi: TelemetrySource? = null
    val onConnect = ArrayList<(TelemetrySource) -> Unit>()
    val conLock = ReentrantLock()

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
        if (!TelemetryReadGate.enter()) return false
        try {
            val service = sourceApi ?: return false
            func(service)
            return true
        } finally { TelemetryReadGate.leave() }
    }

    @Suppress("UNUSED_PARAMETER")
    fun onDestroy(context: Context) {
        sourceApi = null
    }
    fun startTelemetry(context: Context): Boolean {
        if (QueenUpdateShutdown.isPreparing()) return false
        if (NativeFeed.active) {
            val local = NativeSource.client()
            if (sourceApi !== local) {
                sourceApi = local
                NativeConnection.attach(context)
                conLock.withLock {
                    onConnect.toList().forEach { it(local) }
                    onConnect.clear()
                }
            }
            return true
        }
        return false
    }

}