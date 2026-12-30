package com.aatorque.stats

import android.os.Binder
import android.os.IBinder
import com.aatorque.stats.TelemetrySource

/** The adapter owns request planning. The application only sees its existing service contract. */
internal class SourceCatalog(private val manager: PidDataManager) {
    @Volatile var definitions: UniversalPidCatalog? = null
        private set
    @Volatile var gmCandidates: EscaladeCandidates? = null
        private set
    private var aliases = emptyMap<String,String>()
    private var names = emptyMap<String,String>()
    private var rules = ""
    // Warm physical dependencies without creating gauge owners or statistics.
    private var configured = emptySet<String>()
    @Synchronized fun configureDashboards(ids: Set<String>) {
        if (configured == ids) return
        configured = ids.toSet()
        revision = -1L
    }
    private var revision = -1L
    private var current: DashboardAssociations? = null
    private var slots: DashboardAssociations? = null
    @Synchronized fun loadDefinitions(source: String, rules: String = "", prefs: android.content.SharedPreferences? = null) {
        val catalog = UniversalPidCatalog.parse(source)
        this.rules = rules
        aliases = prefs?.getStringSet("confirmed",emptySet()).orEmpty().associate {
            it.substringBefore('|') to it.substringAfter('|')
        }
        definitions = catalog
        if (names.isNotEmpty()) aliases = DashboardAssociations.confirmedAliases(names,rules)
        revision = -1L
    }
    @Synchronized fun associateMetadata(metadata: Map<String,String>) {
        names = metadata
        aliases = DashboardAssociations.confirmedAliases(metadata,rules)
        revision = -1L
    }
    fun qualifyDefinitions(data: String, cases: String) {
        gmCandidates = EscaladeCandidates.load(data,cases)
    }
    @Synchronized private fun refresh() {
        val catalog = definitions ?: return
        val demand = manager.demandSnapshot()
        if (revision == demand.revision) return
        val gauges = manager.activeGaugePids()
        // A second subscriber for an already active input must not invalidate an in-flight publish.
        if (revision < 0 || slots?.bindings?.keys != gauges)
            slots = DashboardAssociations(catalog,gauges,aliases,trackTrip=true)
        val ids = demand.activePidIds.toSet() + gauges + configured + CorePidInventory.ids +
            TripSnapshot.ids.toList() + setOf("1f,0","2f,0")
        if (revision < 0 || current?.bindings?.keys != ids)
            current = DashboardAssociations(catalog,ids,aliases,trackTrip=true)
        revision = demand.revision
    }
    val nativePlan get() = synchronized(this) { refresh(); current }
    val associations get() = synchronized(this) { refresh(); slots }
    companion object { val process by lazy { SourceCatalog(PidDataManager.process) } }
}

/** A single value batch and its timestamps must describe the same completed ECU round. */
internal class SourceBatch(plan: DashboardAssociations, frame: NativeFeed.Frame, previous: SourceBatch? = null, partial: Boolean = previous != null) {
    private data class Reading(val value: Double, val token: Long, val elapsed: Long?)
    private val absent = Reading(Double.NaN,0L,null)
    private val readings: Map<String,Reading> = plan.bindings.mapValues { (id,binding) ->
        val signal = binding.signal?.id
        val sample = frame.sample
        val value = binding.read(sample)
        val at = when (signal) {
            "trip.fuel","trip.mpg" -> sample.fuelRate?.at
            "fuel.flow" -> sample.fuelRate?.calculatedAt
            else -> binding.sampledAt(sample) ?: binding.request?.let { sample.sessionAt[it.command] }
        }
        val old = previous?.readings?.get(id)
        if (partial && (at == null || value == null)) return@mapValues old ?: absent
        if (value == null) return@mapValues absent
        // Re-project newly acquired samples only. A cached value must retain its
        // original token even when the phone's wall clock adjusts between frames.
        val token = if (at != null && old != null && old.elapsed == at) old.token else frame.sourceToken(at)
        Reading(value,token,at)
    }
    fun freshForGauge(id: String, now: Long): Boolean {
        val reading = readings[id] ?: return false
        val at = reading.elapsed ?: return false
        return reading.value.isFinite() && now-at in 0L..2000L
    }
    fun hasSample(id: String) = (readings[id]?.token ?: 0L) != 0L
    fun changes(old: SourceBatch?) = readings.filter { (id,reading) -> old?.readings?.get(id)?.token != reading.token }.keys
    fun values(ids: Array<out String>) = DoubleArray(ids.size) { readings[ids[it]]?.value ?: Double.NaN }
    fun times(ids: Array<out String>) = LongArray(ids.size) { readings[ids[it]]?.token ?: 0L }
}

internal class NativeSource(private val epoch: Long) : TelemetrySource {
    private val binder = Binder()
    private val paired = ThreadLocal<Pair<List<String>,SourceBatch>>()
    private val catalog get() = SourceCatalog.process
    private val active get() = NativeFeed.active && epoch == NativeFeed.epoch
    override fun asBinder(): IBinder = binder
    override fun isConnectedToECU(): Boolean {
        if (!active) return false
        if (batch == null) NativeConnection.ensureReading()
        return batch != null
    }
    override fun getPIDValuesAsDouble(ids: Array<out String>): DoubleArray {
        paired.remove()
        val snapshot = batch?.takeIf { active } ?: return DoubleArray(ids.size) { Double.NaN }
        paired.set(ids.toList() to snapshot)
        return snapshot.values(ids)
    }
    override fun getPIDUpdateTime(ids: Array<out String>): LongArray {
        val previous = paired.get()
        paired.remove()
        if (!active || batch == null) return LongArray(ids.size)
        return (previous?.takeIf { it.first == ids.toList() }?.second ?: batch)?.times(ids) ?: LongArray(ids.size)
    }
    private val inventory by lazy {
        NativePidPicker.entries(requireNotNull(catalog.definitions),catalog.gmCandidates)
            .filter { it.selectable }.associateBy { it.id }
    }
    private fun entries() = if (catalog.definitions == null || catalog.gmCandidates == null) emptyMap() else inventory
    override fun listAllPIDs() = entries().keys.toTypedArray()
    override fun listActivePIDs() = catalog.nativePlan?.bindings?.keys.orEmpty().toTypedArray()
    override fun getPIDInformation(ids: Array<out String>): Array<String> {
        val map = entries()
        return Array(ids.size) { i ->
            when (val id = ids[i]) {
                "ff1271,0" -> "Trip Fuel Used,Fuel,L,1000000,0,1"
                "ff125d,0" -> "Fuel Flow,Flow,L/h,302.83294272,0,1"
                "ff1204,0" -> "Trip Distance,Distance,km,1000000,0,1"
                else -> map[id]?.metadata?.joinToString(",").orEmpty()
            }
        }
    }
    override fun getProtocolNumber() = if (active) protocol else 0
    override fun getDataErrorCount() = errors
    override fun getPIDReadSpeed() = rate
    companion object {
        @Volatile var batch: SourceBatch? = null
        @Volatile var protocol = 0
        @Volatile var errors = 0
        @Volatile var rate = 0.0
        @Volatile var reads: Double? = null
        @Volatile var meanResponseMs: Double? = null
        @Volatile var batchCycleMs: Long? = null
        @Volatile var pollingHealth: PollingEffectivenessMonitor.AcquisitionCounters? = null
        private var instance: NativeSource? = null
        @Synchronized fun client(): NativeSource = instance?.takeIf { it.active }
            ?: NativeSource(NativeFeed.epoch).also { instance = it }
    }
}
