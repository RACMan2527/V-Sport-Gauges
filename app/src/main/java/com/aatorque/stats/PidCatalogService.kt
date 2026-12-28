package com.aatorque.stats

import android.app.Activity
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import org.prowl.torque.remote.ITorqueService
import timber.log.Timber
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

typealias PidInfo = List<Pair<String, List<String>>>
class PidCatalogService: Service() {
    private val binder = LocalBinder()
    var wasStartAttempted = false
    private var torqueBound = false
    private var recoveryDeferred = false
    private fun releaseTorqueBinding() {
        if (!torqueBound) return
        torqueBound = false
        torqueService = null
        runCatching { unbindService(torqueConnection) }
    }
    var torqueService: ITorqueService? = null
    val onConnect = ArrayList<(ITorqueService) -> Unit>()
    var pids: PidInfo? = null
    private var unavailableNativePids = emptySet<String>()
    private var nativePidList = false

    fun canSelectPid(id: String): Boolean {
        if (id.isEmpty() || VirtualPid.find(id) != null) return true
        if (TorqueAccess.allowed) return !nativePidList
        return nativePidList && pids?.any { it.first == id } == true &&
            id !in unavailableNativePids
    }
    var connectCount = 0
    val conLock = ReentrantLock()

    override fun onCreate() {
        super.onCreate()
        synchronized(instances) { instances.add(this) }
        if (!wasStartAttempted) {
            wasStartAttempted = startTorque()
        }
        connectCount++
    }

    override fun onDestroy() {
        super.onDestroy()
        recoveryDeferred = false
        connectCount--
        if (connectCount == 0) releaseTorqueBinding()
        synchronized(instances) { instances.remove(this) }
    }

    class ListPids(val ts: ITorqueService, val onComplete: (PidInfo) -> Unit,
                   val onDeferred: () -> Unit = {}): Runnable {
        override fun run() {
            if (!TorqueRecoveryGate.enter()) { onDeferred(); return }
            try {
            val pids = PidSource.availablePidIds(ts)
            val pidAttributes = PidSource.readMetadata(ts, pids).map { it.split(",") }

            onComplete(
                pids.zip(pidAttributes).sortedBy { it.second[0] }
            )
            } finally { TorqueRecoveryGate.leave() }
        }

    }

    fun loadPidInformation(force: Boolean = false, onComplete: ((PidInfo) -> Unit)? = null) {
        if (!TorqueAccess.allowed) {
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
        if (pids != null && !force && !nativePidList) {
            onComplete?.invoke(pids!!)
            return
        }
        addConnectCallback {
            val bg = ListPids(it, onComplete = complete@{ newPids ->
                if (!TorqueAccess.allowed) return@complete
                this.pids = newPids
                nativePidList = false
                unavailableNativePids = emptySet()
                onComplete?.invoke(newPids)
            }, onDeferred = {
                android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                    if (connectCount > 0) loadPidInformation(force, onComplete)
                }, 1_000L)
            })
            Thread(bg).start()
        }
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
        return torqueService != null
    }

    fun addConnectCallback(func: (ITorqueService) -> Unit): PidCatalogService {
        if (torqueService == null) {
            conLock.withLock {
                onConnect.add(func)
            }
        } else {
            func(torqueService!!)
        }
        return this
    }

    override fun onBind(intent: Intent): IBinder {
        return binder
    }


    private val torqueConnection: ServiceConnection = object : ServiceConnection {
        /**
         * What to do when we get connected to Torque.
         *
         * @param arg0
         * @param service
         */
        override fun onServiceConnected(arg0: ComponentName, service: IBinder) {
            if (!torqueBound) return
            val svc = TorqueAccess.client(service) ?: return
            conLock.withLock {
                for (funt in onConnect) {
                    funt(svc)
                }
                onConnect.clear()
            }
            torqueService = svc
        }

        /**
         * What to do when we get disconnected from Torque.
         *
         * @param name
         */
        override fun onServiceDisconnected(name: ComponentName) {
            torqueService = null
        }
    }

    fun startTorque(): Boolean {
        val intent = Intent()
        intent.setClassName("org.prowl.torque", "org.prowl.torque.remote.TorqueService")
        if (QueenUpdateShutdown.isPreparing()) return false
        if (!TorqueAccess.allowed || restarting) { recoveryDeferred = true; return false }
        if (torqueBound) return true
        val torqueBind = TorqueAccess.bind { bindService(intent, torqueConnection, Activity.BIND_AUTO_CREATE) }
        torqueBound = torqueBind
        Timber.i(
            if (torqueBind) "Connected to torque service!" else "Unable to connect to Torque plugin service"
        )
        return torqueBind
    }

    companion object {
        private val instances = java.util.Collections.newSetFromMap(
            java.util.WeakHashMap<PidCatalogService, Boolean>()
        )
        private var restarting = false
        fun suspendForRecovery() {
            restarting = true
            synchronized(instances) { instances.toList() }.filter { it.torqueBound }.forEach {
                it.releaseTorqueBinding()
                it.recoveryDeferred = true
            }
        }
        fun resumeAfterRecovery() {
            restarting = false
            synchronized(instances) { instances.toList() }.filter { it.recoveryDeferred }.forEach {
                it.recoveryDeferred = false
                runCatching { it.startTorque() }.onFailure { error ->
                    DiagnosticLog.event("PID_RECOVERY_WRAPPER_BIND_ERROR", error.javaClass.simpleName)
                }
            }
        }
        fun releaseAllForQueenUpdate(): Int {
            val active = synchronized(instances) { instances.toList().filter { it.torqueBound } }
            active.forEach { it.releaseTorqueBinding() }
            return active.size
        }
        fun restoreAfterQueenCancel() {
            synchronized(instances) { instances.toList() }.forEach {
                if (!it.torqueBound) it.startTorque()
            }
        }
        fun runStartIntent(context: Context, conn: ServiceConnection): Boolean {
            Intent(context, PidCatalogService::class.java).also { intent ->
                return context.bindService(intent, conn, Context.BIND_AUTO_CREATE)
            }
        }
    }
}
