package com.aatorque.stats

/** Picker inventory only. Building it never subscribes to a PID, changes the
 * connection or sends a request. Existing saved IDs and calculation rules stay intact. */
internal object NativePidPicker {
    /**
     * Formats a Native selector row from the already-published global frame.
     * This is a passive lookup: it never subscribes, polls, or starts the adapter.
     */
    fun selectorLabel(id: String, metadata: List<String>): String {
        val base = metadata.firstOrNull().orEmpty()
        val now = android.os.SystemClock.elapsedRealtime()
        if (NativeFeed.fresh(now) == null) return base
        val value = NativeSource.batch?.values(arrayOf(id))?.firstOrNull()
            ?.takeIf { it.isFinite() } ?: return base
        val number = if (value == value.toLong().toDouble()) value.toLong().toString()
            else String.format(java.util.Locale.US, "%.1f", value)
        val unit = metadata.getOrNull(2)?.trim().orEmpty()
        return if (unit.isEmpty()) "$base · $number" else "$base · $number $unit"
    }
    data class Entry(val id: String, val label: String, val unit: String,
                     val min: Double?, val max: Double?, val selectable: Boolean) {
        val metadata: List<String> get() = listOf(
            if (selectable) label else "$label — unavailable in Native",
            label,unit,max?.toString().orEmpty(),min?.toString().orEmpty(),"1"
        )
    }

    private val researchLabels = mapOf(
        "engine.oil_life" to "GM Engine Oil Life",
        "fuel.volume_rate" to "GM Fuel Volume Rate",
        "fuel.mass_rate" to "GM Fuel Mass Rate",
        "vehicle.odometer" to "GM Odometer",
        "transmission.filtered_temperature" to "GM Filtered Transmission Temperature",
        "engine.desired_oil_pressure" to "GM Desired Oil Pressure"
    )

    fun selectableEntries(entries: List<Entry>): List<Entry> = entries.filter { it.selectable }

    fun entries(catalog: UniversalPidCatalog, gm: EscaladeCandidates?): List<Entry> {
        val candidates = gm?.entries.orEmpty()
        // Existing automatic acquisition definitions and the dedicated gear
        // reader are selectable. Other routed research remains unavailable.
        val auto = candidates.filter { it.origin == "Torque" && it.route == null }
            .associateBy { it.signal }
        val signals = catalog.signals.filter { it.kind != UniversalPidCatalog.Kind.LOCAL }
        val plan = DashboardAssociations(catalog,signals.map { it.id }.toSet())
        val entries = mutableListOf<Entry>()
        for (signal in signals) {
            val legacy = DashboardAssociations.installedGmAliases.entries
                .firstOrNull { it.value == signal.id }?.key
            val id = signal.alias.ifEmpty { legacy ?: signal.id }
            val binding = plan.bindings.getValue(signal.id)
            val gmReader = auto[signal.id]
            val gearReader = signal.id == "transmission.gear" && candidates.any {
                it.signal == signal.id && it.origin == "Torque" && it.route == null &&
                    it.request == "22199A"
            }
            val available = binding.available || binding.state == DashboardAssociations.State.TRIP ||
                (signal.id in plan.gmDemand && gmReader != null) || gearReader
            entries += Entry(id,signal.label,signal.unit,if (gearReader) 0.0 else signal.min ?: gmReader?.min,
                if (gearReader) 10.0 else signal.max ?: gmReader?.max,available)
            // Preserve the installed GM oil temperature ID as a separate
            // choice for dashboards/records which use it. It shares the
            // same existing binding, not a new acquisition.
            if (legacy != null && legacy != id) {
                entries += Entry(legacy,"GM Engine Oil Temperature",gmReader?.unit ?: signal.unit,
                    gmReader?.min ?: signal.min,gmReader?.max ?: signal.max,available)
            }
        }
        val known = signals.map { it.id }.toSet()
        for ((id,variants) in candidates.groupBy { it.signal }) {
            if (id in known) continue
            val sample = variants.first()
            // Canonical research keys cannot become stored gauge selections:
            // the picker rejects them before changing any preference.
            val label = researchLabels[id] ?: id
            entries += Entry(id,label,sample.unit,sample.min,sample.max,false)
        }
        return entries.distinctBy { it.id }.sortedBy { it.label }
    }
}
