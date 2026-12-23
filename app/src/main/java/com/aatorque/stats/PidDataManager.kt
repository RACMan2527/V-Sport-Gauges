package com.aatorque.stats

import java.util.Collections

/**
 * Application-wide PID demand and data owner. Torque Pro owns ECU collection.
 * Consumers independently register their requirements; the manager provides
 * a single union, shared gauge acquisition and one session data store.
 *
 * No acquisition worker or disk I/O is started by construction.
 * Mutations occur on subscription lifecycle changes only; polling can read
 * the immutable published snapshot without locking or allocating.
 */
internal class PidDataManager {
    companion object {
        val process: PidDataManager by lazy { PidDataManager() }
    }

    data class DemandSnapshot internal constructor(
        val revision: Long,
        val activePidIds: List<String>,
        val ownersByPid: Map<String, List<String>>
    ) {
        fun subscriberCount(pid: String): Int = ownersByPid[pid]?.size ?: 0
    }

    val data = PidDataStore()

    /** Keep value/timestamp pairing in one acquisition interface. Existing caller guards
     * and instrumentation still surround the exact same three Torque transactions. */
    data class AssociatedRead(val before: LongArray, val values: DoubleArray, val after: LongArray)
    fun readAssociated(api: org.prowl.torque.remote.ITorqueService, ids: Array<String>, owner: String): AssociatedRead {
        val before = TorquePidSource.readUpdateTimes(api, ids)
        val values = AcquisitionDiagnostics.read(api, ids, owner)
        val after = TorquePidSource.readUpdateTimes(api, ids)
        return AssociatedRead(before, values, after)
    }

    private val gaugeReads = GaugePidReadCoordinator<GaugePidObservation?>()
    @Volatile private var gaugeDemand: Set<String> = emptySet()
    fun activeGaugePids(): Set<String> = gaugeDemand
    private val gaugeAcquisition = GaugePidAcquisition(this, gaugeReads)

    fun readGauge(api: org.prowl.torque.remote.ITorqueService, pid: String,
                  owner: String, periodMs: Long): GaugePidReadCoordinator.Access<GaugePidObservation?>? {
        if (pid !in gaugeDemand) return null
        return gaugeAcquisition.read(api, pid, owner, periodMs)
    }

    fun runtimeReader(): RuntimePidReader = RuntimePidReader(this)
    @Volatile private var catalogPersistence: PidCatalogPersistence? = null

    /** Explicit checkpoint API. No caller is added until the production migration. */
    @Synchronized fun checkpointCatalog(context: android.content.Context): Boolean {
        val persistence = catalogPersistence ?: PidCatalogPersistence.forApplication(context, data)
            .also { catalogPersistence = it }
        return persistence.requestCheckpoint()
    }

    fun historicalCatalog(): Map<String, PidDataCatalog.Summary> =
        catalogPersistence?.snapshot() ?: emptyMap()

    private val lock = Any()
    private val requirements = LinkedHashMap<Subscription, Set<String>>()
    @Volatile private var demand = DemandSnapshot(0L, emptyList(), emptyMap())

    /** Stable until effective demand changes; safe on the polling hot path. */
    fun demandSnapshot(): DemandSnapshot = demand

    /**
     * A handle belongs to one consumer instance, not merely its display name.
     * Two foreground instances can therefore coexist without releasing one
     * another's requests. Closing is idempotent.
     */
    inner class Subscription internal constructor(val owner: String) : AutoCloseable {
        /** Replace the entire set atomically. A closed handle cannot reactivate. */
        fun replacePids(ids: Collection<String>): Boolean =
            this@PidDataManager.replace(this, ids)

        override fun close() {
            this@PidDataManager.release(this)
        }
    }

    fun subscribe(owner: String, ids: Collection<String> = emptyList()): Subscription {
        require(owner.isNotBlank()) { "A PID consumer must have an owner name" }
        val requested = distinctIds(ids)
        return synchronized(lock) {
            Subscription(owner).also {
                requirements[it] = requested
                if (requested.isNotEmpty()) publishDemand(owner.startsWith("gauge:"))
            }
        }
    }

    private fun distinctIds(ids: Collection<String>): Set<String> {
        // Preserve the exact Torque identifier, including custom/header suffix.
        require(ids.none { it.isBlank() }) { "PID identifiers must not be blank" }
        return LinkedHashSet(ids)
    }

    private fun replace(subscription: Subscription, ids: Collection<String>): Boolean =
        synchronized(lock) {
            val previous = requirements[subscription] ?: return@synchronized false
            val requested = distinctIds(ids)
            if (previous != requested) {
                requirements[subscription] = requested
                publishDemand(subscription.owner.startsWith("gauge:"))
            }
            true
        }

    private fun release(subscription: Subscription) = synchronized(lock) {
        val previous = requirements.remove(subscription) ?: return@synchronized
        if (previous.isNotEmpty()) publishDemand(subscription.owner.startsWith("gauge:"))
    }

    /** Called only under lock and only for a demand/lifecycle mutation. */
    private fun publishDemand(gaugeChanged: Boolean) {
        val grouped = LinkedHashMap<String, MutableList<String>>()
        requirements.forEach { (subscription, ids) ->
            ids.forEach { pid -> grouped.getOrPut(pid) { ArrayList() }.add(subscription.owner) }
        }
        val owners = LinkedHashMap<String, List<String>>(grouped.size)
        grouped.forEach { (pid, names) -> owners[pid] = Collections.unmodifiableList(names) }
        if (demand.ownersByPid == owners) return
        if (gaugeChanged) {
            val ids = Collections.unmodifiableSet(owners.filterValues { names -> names.any { it.startsWith("gauge:") } }.keys)
            gaugeDemand = ids
            gaugeReads.retain(ids)
        }
        demand = DemandSnapshot(
            revision = demand.revision + 1L,
            activePidIds = Collections.unmodifiableList(ArrayList(owners.keys)),
            ownersByPid = Collections.unmodifiableMap(owners)
        )
    }
}
