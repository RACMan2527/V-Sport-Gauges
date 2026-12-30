package com.aatorque.stats

import android.app.Activity
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import com.aatorque.stats.TelemetrySource
import timber.log.Timber
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

typealias PidInfo = List<Pair<String, List<String>>>
class PidCatalogService: Service() {
    private val binder = LocalBinder()
    var wasStartAttempted = false
    var catalogSource: TelemetrySource? = null
    val onConnect = ArrayList<(TelemetrySource) -> Unit>()
    var pids: PidInfo? = null
    private var unavailableNativePids = emptySet<String>()
    private var nativePidList = false

    fun canSelectPid(id: String): Boolean {
        if (id.isEmpty() || VirtualPid.find(id) != null) return true
        return nativePidList && pids?.any { it.first == id } == true &&
            id !in unavailableNativePids
    }
    var connectCount = 0
    val conLock = ReentrantLock()

    override fun onCreate() {
        super.onCreate()
        synchronized(instances) { instances.add(this) }
        if (!wasStartAttempted) {
            wasStartAttempted = initializeCatalog()
        }
        connectCount++
    }

    override fun onDestroy() {
        super.onDestroy()
        connectCount--
        catalogSource = null
        synchronized(instances) { instances.remove(this) }
    }

    fun loadPidInformation(force: Boolean = false, onComplete: ((PidInfo) -> Unit)? = null) {
            val manager = SourceCatalog.process
            val catalog = manager.definitions ?: UniversalPidCatalog.parse(
                assets.open(UniversalPidCatalog.ASSET).bufferedReader().use { it.readText() })
            val candidates = manager.gmCandidates ?: runCatching {
                fun asset(path: String) = assets.open(path).bufferedReader().use { it.readText() }
                EscaladeCandidates.load(asset(EscaladeCandidates.DATA),asset(EscaladeCandidates.CASES))
            }.getOrNull()
            val entries = NativePidPicker.entries(catalog,candidates)
            unavailableNativePids = entries.filterNot { it.selectable }.map { it.id }.toSet()
            pids = NativePidPicker.selectableEntries(entries).map { it.id to it.metadata }
            nativePidList = true
            onComplete?.invoke(requireNotNull(pids))
            return
        }
    /**
     * Class used for the client Binder. Because we know this service always
     * runs in the same process as its clients, we don't need to deal with IPC.
     */
    inner class LocalBinder : Binder() {
        // Return this instance of LocalService so clients can call public methods.
        fun getService(): PidCatalogService = this@PidCatalogService
    }

    fun isAvailable(): Boolean {
        return catalogSource != null
    }

    fun addConnectCallback(func: (TelemetrySource) -> Unit): PidCatalogService {
        if (catalogSource == null) {
            conLock.withLock {
                onConnect.add(func)
            }
        } else {
            func(catalogSource!!)
        }
        return this
    }

    override fun onBind(intent: Intent): IBinder {
        return binder
    }


    fun initializeCatalog(): Boolean { catalogSource = NativeSource.client(); return true }
    companion object {
        private val instances = java.util.Collections.newSetFromMap(
            java.util.WeakHashMap<PidCatalogService, Boolean>()
        )
        fun releaseAllForQueenUpdate() = 0
        fun restoreAfterQueenCancel() = Unit
        fun runStartIntent(context: Context, conn: ServiceConnection): Boolean {
            Intent(context, PidCatalogService::class.java).also { intent ->
                return context.bindService(intent, conn, Context.BIND_AUTO_CREATE)
            }
        }
    }
}
