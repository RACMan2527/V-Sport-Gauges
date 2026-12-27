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

    // Read-only during catalog qualification. Keep the existing providers authoritative.
    @Volatile var definitions: UniversalPidCatalog? = null
        private set

    @Volatile var gmCandidates: EscaladeCandidates? = null
        private set

    fun qualifyDefinitions(source: String, vectors: String) {
        gmCandidates = EscaladeCandidates.load(source,vectors)
    }

    @Volatile var nativePlan: DashboardAssociations? = null
        private set
    @Volatile var associations: DashboardAssociations? = null
        private set
    private var aliasRules = ""
    private var metadataNames: Map<String,String>? = null
    private var aliasStore: android.content.SharedPreferences? = null
    private var learned = emptyMap<String,String>()

    fun loadDefinitions(source: String, rules: String = "",
                        prefs: android.content.SharedPreferences? = null) {
        val candidate = UniversalPidCatalog.parse(source)
        synchronized(lock) {
            val restored = prefs?.getStringSet("confirmed", emptySet()).orEmpty()
                .mapNotNull { row ->
                    val target = row.substringAfter('|',"")
                    if (candidate.resolve(target) == null) null else row.substringBefore('|') to target
                }.toMap()
            aliasRules = rules
            aliasStore = prefs
            learned = restored
            definitions = candidate
            rebuildAssociations()
        }
    }

    // Reuse Torque's existing metadata fetch, including when it finishes before asset loading.
    fun associateMetadata(names: Map<String,String>) = synchronized(lock) {
        metadataNames = names.filterKeys { it.substringBefore(',').length == 6 }
        rebuildAssociations()
    }

    private fun rebuildAssociations() {
        val catalog = definitions ?: return
        metadataNames?.let { names ->
            val matches = DashboardAssociations.confirmedAliases(names,aliasRules)
            if (matches != learned) {
                learned = matches
                aliasStore?.edit()?.putStringSet("confirmed", matches.map { "${it.key}|${it.value}" }.toSet())?.apply()
            }
            metadataNames = null
        }
        associations = DashboardAssociations(catalog,gaugeDemand,learned,trackTrip=true)
        nativePlan = DashboardAssociations(catalog,gaugeDemand + CorePidInventory.ids +
            requirements.filterKeys { it.owner == "apl" }.values.flatten(),learned,trackTrip=true)
    }

    data class DemandSnapshot internal constructor(
        val revision: Long,
        val activePidIds: List<String>,
        val ownersByPid: Map<String, List<String>>
    ) {
        fun subscriberCount(pid: String): Int = ownersByPid[pid]?.size ?: 0
    }


    val data = PidDataStore()
    val health = PidHealthMonitor()
    val pollingEffectiveness = PollingEffectivenessMonitor()
    fun evidence(ids: Set<String>, now: Long, wall: Long, connection: Long): PidHealthEvidence {
        val session = data.activeSession()
        return PidHealthEvidence(session?.let { data.snapshot(it, ids) }.orEmpty(),
            data.learnedCustom(), now, wall, connection)
    }
    val fuel = FuelPidAcquisition(this)

    fun nativeTripFrame(trip: NativeTrip, frame: ObdFrame, elapsed: Long): ObdFrame =
        trip.observe(frame,elapsed,associations?.rate?.request)

    fun publishNativeTrip(ledger: NativeAccounting, elapsed: Long, finish: Boolean = false) {
        val snapshots = ledger.drain(finish)
        if (snapshots.isNotEmpty() || finish) FuelMonitor.nativeBatch(snapshots,elapsed,finish)
    }
    fun fuelCycle(): FuelPidCycle = FuelPidCycle(this)
    fun coreAplAcquisition(torque: TorqueService, checkpoint: () -> Unit): CoreAplPidAcquisition =
        CoreAplPidAcquisition(this, torque, checkpoint)

    /** Keep value/timestamp pairing in one acquisition interface. Existing caller guards
     * and instrumentation still surround the exact same three Torque transactions. */
    data class AssociatedRead(val before: LongArray, val values: DoubleArray, val after: LongArray)
    fun readAssociated(api: org.prowl.torque.remote.ITorqueService, ids: Array<String>, owner: String): AssociatedRead {
        val before = TorquePidSource.readUpdateTimes(api, ids)
        val values = AcquisitionDiagnostics.read(api, ids, owner)
        val after = TorquePidSource.readUpdateTimes(api, ids)
        return AssociatedRead(before, values, after)
    }

    private val gaugeReads = PidReadCoordinator<GaugePidObservation?>()
    @Volatile private var gaugeDemand: Set<String> = emptySet()
    fun activeGaugePids(): Set<String> = gaugeDemand
    private val gaugeAcquisition = GaugePidAcquisition(this, gaugeReads)

    private val gaugeScheduler = GaugePidScheduler<GaugePidTarget>(
        onError = { timber.log.Timber.w(it, "PID scheduler cycle failed") },
        poll = ::pollGauge
    )

    /** A regular manager producer already owns this PID, even for a repeated or
     * invalid source token. Do not ask Torque again solely because it has not changed. */
    fun regularPidOwned(session: Long, pid: String, now: Long, periodMs: Long): Boolean =
        pid in gaugeDemand && PidSampleCache.regularPolling(session, pid, now, periodMs)

    fun readSupplementalGroup(api: org.prowl.torque.remote.ITorqueService, session: Long,
                              ids: List<String>, periodMs: Long, manualPeriodMs: Long,
                              acquire: (List<String>, Long) -> Map<String, GaugePidObservation?>): Int {
        val connection = EngineState.connectionStartedAt()
        val recovery = TorqueRecoveryGate.generation
        return gaugeReads.tryGroup(ids, api.asBinder(), session, connection, recovery, periodMs,
            android.os.SystemClock::elapsedRealtime, eligible = { pid ->
                !TorqueRecoveryGate.paused && PidSampleCache.generation() == session &&
                    EngineState.connectionStartedAt() == connection && TorqueRecoveryGate.generation == recovery &&
                    !regularPidOwned(session, pid, android.os.SystemClock.elapsedRealtime(), manualPeriodMs)
            }, acquire = acquire)
    }

    fun setGaugePollingInterval(periodMs: Long) = gaugeScheduler.setPeriod(periodMs)
    fun gaugeWorkersIdle(): Boolean = gaugeScheduler.idle()

    /** A dashboard owner registers slots, never creates acquisition timers. */
    inner class GaugeOwner internal constructor(owner: String) : AutoCloseable {
        private val demandSubscription = subscribe("gauge:$owner")
        private var targets: List<GaugePidTarget> = emptyList()
        private var closed = false

        @Synchronized fun replace(next: List<GaugePidTarget>) {
            if (closed || targets == next) return
            targets.forEach { if (it !in next) it.retire() }
            targets = next.toList()
            demandSubscription.replacePids(targets.map { it.pid })
            gaugeScheduler.replace(this, targets.filterNot { IgnitionDiagnostics.retired(it.pid) }
                .map { GaugePidScheduler.Request(it.pid, it) })
        }

        fun hasTerminated(): Boolean = gaugeScheduler.hasTerminated(this)

        @Synchronized override fun close() {
            if (closed) return
            closed = true
            targets.forEach(GaugePidTarget::retire)
            targets = emptyList()
            gaugeScheduler.remove(this)
            demandSubscription.close()
        }
    }

    fun registerGaugeOwner(owner: String): GaugeOwner = GaugeOwner(owner)

    /** One manager task performs the IPC, validates/publishes and then distributes
     * the immutable observation. All consumers must still have the same live
     * Torque binder; an unbound or retired dashboard gets no stale delivery. */
    private fun pollGauge(pid: String, targets: List<GaugePidTarget>, periodMs: Long) {
        if (!TorqueRecoveryGate.enter()) return
        try {
            val started = android.os.SystemClock.elapsedRealtime()
            if (NativeFeed.active) {
                val frame = NativeFeed.fresh(started)
                val observation = frame?.let {
                    val plan = associations
                    val binding = plan?.bindings?.get(pid)
                    val at = binding?.sampledAt(it.sample)
                    val reading = when {
                        at != null && started - at !in 0L..2000L -> null
                        plan == null -> it.value(pid)
                        else -> binding?.read(it.sample)
                    }
                    val sessionAt = binding?.request?.let { request -> it.sample.sessionAt[request.command] }
                    val token = it.sourceToken(at ?: sessionAt)
                    GaugePidObservation(reading, PidValidator.Result(
                        if (reading == null) PidValidator.Quality.SUSPECT else PidValidator.Quality.VALID,
                        token, suspectReason = if (reading == null) "native_missing_or_expired" else null),
                        null, PidSampleCache.generation(), TorqueRecoveryGate.generation, it)
                }
                val delivery = GaugePidDelivery(frame != null, observation, periodMs, started, false)
                for (target in targets) if (target.active && NativeFeed.active)
                    runCatching { target.deliver(delivery) }
                        .onFailure { timber.log.Timber.w(it, "Native gauge delivery failed: %s", pid) }
                return
            }
            val first = targets.firstNotNullOfOrNull { target ->
                if (target.active) target.service.torqueService else null
            }
            // Usually both owners resolve to the same binder. A transient
            // stale binding must not prevent the other live owner from polling.
            val firstConnected = first != null && runCatching { first.isConnectedToECU }.getOrDefault(false)
            val source = if (firstConnected) first else targets.firstNotNullOfOrNull { target ->
                val alternate = if (target.active) target.service.torqueService else null
                alternate?.takeIf { it.asBinder() != first?.asBinder() &&
                    runCatching { it.isConnectedToECU }.getOrDefault(false) }
            }
            val connected = source != null
            val access = if (connected && source != null && pid in gaugeDemand)
                gaugeAcquisition.read(source, pid, "gauge_manager", periodMs) else null
            val observation = access?.value
            if (access?.acquired == false && observation != null)
                PidSampleCache.regularOwnerObserved(observation.generation, pid, started)
            val stillConnected = connected && source != null &&
                (observation != null || runCatching { source.isConnectedToECU }.getOrDefault(false))
            val binder = source?.asBinder()
            val acquired = access?.acquired == true && observation?.responseMs != null
            val delivery = GaugePidDelivery(stillConnected, observation, periodMs, started, acquired)
            var unavailable: GaugePidDelivery? = if (stillConnected) null else delivery
            for (target in targets) {
                if (!target.active) continue
                val current = target.service.torqueService
                runCatching {
                    target.deliver(if (stillConnected && binder != null && current?.asBinder() == binder)
                        delivery else unavailable ?: GaugePidDelivery(false, null, periodMs, started)
                            .also { unavailable = it })
                }.onFailure { timber.log.Timber.w(it, "Gauge PID delivery failed: %s", pid) }
            }
        } finally {
            TorqueRecoveryGate.leave()
        }
    }

    /** Passive lookup: no Binder calls and no new demand. */
    fun publishNative(frame: NativeFeed.Frame, now: Long = android.os.SystemClock.elapsedRealtime(),
                      epoch: Long = EngineState.connectionStartedAt()) {
        val session = data.activeSession() ?: return
        val plan = nativePlan ?: return
        if (epoch <= 0L || frame.token < epoch) return
        for ((id,binding) in plan.bindings) {
            if (!NativeFeed.active || frame !== NativeFeed.frame) return
            val value = binding.read(frame.sample) ?: continue
            val at = binding.sampledAt(frame.sample)
            val token = frame.sourceToken(at)
            if (token < epoch || at != null && now-at !in 0L..2000L) continue
            if (id in AplPidInventory.ids) {
                data.publishTracked(session,id,value,token,PidValidator.Quality.VALID,
                    now,frame.token,null,frame.elapsed)
            } else {
                data.publish(session,id,frame.elapsed,now,frame.token,PidDataStore.Outcome.VALID,value,token)
            }
        }
    }

    fun cachedSpecializedCore(request: SpecializedCoreRequest, periodMs: Long): SpecializedCoreReading? {
        if (TorqueRecoveryGate.paused) return null
        val generation = PidSampleCache.generation()
        val session = data.activeSession()?.takeIf { it.generation == generation } ?: return null
        val connection = EngineState.connectionStartedAt()
        val recovery = TorqueRecoveryGate.generation
        val wall = System.currentTimeMillis()
        val maxObservationAge = if (request == SpecializedCoreRequest.LIMIT_DELTA)
            SpecializedCorePidPolicy.MAX_SOURCE_AGE_MS else periodMs
        val cached = SpecializedCorePidPolicy.reusable(data.state(session, request.pid),
            android.os.SystemClock.elapsedRealtime(), wall, maxObservationAge, TorqueRecoveryGate.resumedAtMs)
            ?: return null
        if (request == SpecializedCoreRequest.LIMIT_DELTA &&
            !BackgroundCoreReadiness.current(cached.sourceToken, connection, wall)) return null
        val reading = SpecializedCoreReading(cached.value, cached.sourceToken, true,
            generation = generation, connectionEpoch = connection, recoveryEpoch = recovery)
        return reading.takeIf(::specializedReadingCurrent)
    }

    fun specializedReadingCurrent(reading: SpecializedCoreReading): Boolean =
        !TorqueRecoveryGate.paused && reading.generation == PidSampleCache.generation() &&
            reading.connectionEpoch == EngineState.connectionStartedAt() &&
            reading.recoveryEpoch == TorqueRecoveryGate.generation

    /**
     * Conditional RPM/speed consumer. Reuse the canonical current-session
     * observation first, then admit a read through the same per-PID coordinator
     * as the gauge scheduler. Existing consumer deadlines remain external.
     * Caller holds the recovery gate and has a live Torque binding.
     */
    fun readSpecializedCore(api: org.prowl.torque.remote.ITorqueService?,
                            request: SpecializedCoreRequest, periodMs: Long): SpecializedCoreReading? {
        if (api == null) return if (NativeFeed.active) cachedSpecializedCore(request,periodMs) else null
        val generation = PidSampleCache.generation()
        val session = data.activeSession()?.takeIf { it.generation == generation }
        val connection = EngineState.connectionStartedAt()
        val recovery = TorqueRecoveryGate.generation
        fun current(): Boolean = !TorqueRecoveryGate.paused &&
            generation == PidSampleCache.generation() && connection == EngineState.connectionStartedAt() &&
            recovery == TorqueRecoveryGate.generation
        if (!current() || !api.isConnectedToECU) return null
        cachedSpecializedCore(request, periodMs)?.let { if (current()) return it }
        // Register only actual conditional demand; passive cache consumers
        // do not churn the catalog or schedule a second periodic worker.
        val handle = subscribe(request.owner, listOf(request.pid))
        try {
            val access = gaugeAcquisition.read(api, request.pid, request.owner, periodMs,
                producer = request.producer, normalGauge = false)
            val observation = access.value ?: return null
            if (!current() || !api.isConnectedToECU ||
                observation.generation != generation || observation.recoveryEpoch != recovery) return null
            // If another core producer completed a newer accepted sample while
            // we were acquiring, deliver that shared observation rather than
            // the older transport result. Attribute IPC only to the actual read.
            cachedSpecializedCore(request, periodMs)?.let { cached ->
                if (current()) return cached.copy(responseMs = observation.responseMs.takeIf { access.acquired },
                    requestFailed = observation.quality.requestFailed)
            }
            val canonical = session?.let { data.currentReading(it, request.pid) }
            // Do not give a specialized consumer an observation rejected by
            // the canonical core store (e.g. conflicting same-token RPM).
            val accepted = observation.quality.quality != PidValidator.Quality.SUSPECT &&
                (session == null || (canonical != null && canonical.value == observation.value &&
                    canonical.sourceToken == observation.quality.updateTime))
            return SpecializedCoreReading(observation.value, observation.quality.updateTime, accepted,
                observation.responseMs.takeIf { access.acquired }, observation.quality.requestFailed,
                generation, connection, recovery)
        } finally { handle.close() }
    }

    /** Share RPM/fuel-level reads with the gauge scheduler. A slow-moving level
     * is valid even when its source token repeats; refill logic tracks distinct tokens. */
    fun readFuelScalar(api: org.prowl.torque.remote.ITorqueService, pid: String,
                       periodMs: Long): GaugePidObservation? {
        require(pid == CorePidInventory.RPM || pid == FuelPidAcquisition.LEVEL)
        val generation = PidSampleCache.generation()
        val session = data.activeSession()?.takeIf { it.generation == generation }
        val connection = EngineState.connectionStartedAt()
        val recovery = TorqueRecoveryGate.generation
        fun current() = !TorqueRecoveryGate.paused && generation == PidSampleCache.generation() &&
            connection == EngineState.connectionStartedAt() && recovery == TorqueRecoveryGate.generation
        if (!current() || !api.isConnectedToECU) return null
        val maximum = if (pid == CorePidInventory.RPM) 7000.0 else 100.0
        val now = android.os.SystemClock.elapsedRealtime()
        val state = session?.let { data.state(it, pid) }
        val cached = state?.currentReading?.takeIf {
            now - state.lastObservedAtMs in 0L..periodMs &&
                state.lastObservedAtMs > TorqueRecoveryGate.resumedAtMs && it.value in 0.0..maximum
        }
        if (cached != null && current()) return GaugePidObservation(cached.value,
            PidValidator.Result(PidValidator.Quality.VALID, cached.sourceToken), null, generation, recovery)
        val observation = gaugeAcquisition.read(api, pid, "fuel", periodMs,
            producer = "fuel", normalGauge = false).value ?: return null
        if (!current() || !api.isConnectedToECU || observation.generation != generation ||
            observation.recoveryEpoch != recovery) return null
        val canonical = session?.let { data.state(it, pid) }
        val accepted = canonical?.lastUsable
        if (session != null && observation.quality.quality != PidValidator.Quality.SUSPECT &&
            (canonical?.outcome != PidDataStore.Outcome.VALID || accepted?.value != observation.value ||
                accepted?.sourceToken != observation.quality.updateTime)) return observation.copy(
            quality = PidValidator.Result(PidValidator.Quality.SUSPECT, observation.quality.updateTime,
                suspectReason = "canonical_rejected"))
        return observation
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
        return ids.filterNotTo(LinkedHashSet(), IgnitionDiagnostics::retired)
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
            rebuildAssociations()
            gaugeReads.retain(ids + AplPidInventory.ids + FuelPidAcquisition.LEVEL)
        } else rebuildAssociations()
        demand = DemandSnapshot(
            revision = demand.revision + 1L,
            activePidIds = Collections.unmodifiableList(ArrayList(owners.keys)),
            ownersByPid = Collections.unmodifiableMap(owners)
        )
    }
}
