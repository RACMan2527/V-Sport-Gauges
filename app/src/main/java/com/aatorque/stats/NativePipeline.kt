package com.aatorque.stats

import android.os.SystemClock

/** One connection owns publication until its ordered queue drains. */
internal class NativePipeline private constructor(
    private val trip: NativeTrip,
    private val cancelled: () -> Boolean
) {
    // Connections are serialized. A reconnect retains totals but starts a new interval.
    companion object {
        private var session: Pair<Long,NativeTrip>? = null
        fun open(epoch: Long, cancelled: () -> Boolean): NativePipeline {
            val counters = session?.takeIf { it.first == epoch }?.second
                ?: NativeTrip(reportGap = { DiagnosticLog.event("NATIVE_FUEL_GAP",it) })
                    .also { session = epoch to it }
            return NativePipeline(counters,cancelled)
        }
    }

    private val processor = PidProcessing()
    private val worker = OrderedPidWorker()
    private val averages = NativeFuelAverages.process
    @Volatile var gaps = trip.gapCount
        private set

    init {
        trip.gap()
        averages.breakCoverage()
    }

    fun preview(inputs: FuelInputs, rpm: Double?) = worker.submit {
        if (!cancelled()) processor.preview(inputs,rpm)
    }

    fun publish(plan: DashboardAssociations, raw: PhysicalFrame, partial: Boolean,
                testing: Boolean = false, parked: Boolean = false) {
        val elapsed = SystemClock.elapsedRealtime()
        val wall = System.currentTimeMillis()
        worker.submit {
            if (cancelled()) return@submit
            val frame = processor.process(raw)
            val result = when {
                partial -> frame
                parked -> {
                    trip.parked(elapsed)
                    averages.breakCoverage()
                    frame
                }
                else -> {
                    val counted = trip.observe(frame,elapsed,plan.rate?.request)
                    if (PidProcessing.running(counted.rpm))
                        averages.observe(counted.ecuFuelRate,counted.mafFuelRate,elapsed)
                    else averages.breakCoverage()
                    counted
                }
            }
            gaps = trip.gapCount
            if (cancelled() || plan !== SourceCatalog.process.nativePlan) return@submit
            NativeDistribution.deliver(plan,result,elapsed,wall,partial,testing)
        }
    }

    fun logTrip() = worker.submit {
        DiagnosticLog.event("NATIVE_TRIP",trip.summary)
    }

    fun finish(at: Long, expectedOff: Boolean, reason: String) {
        try {
            worker.close()
        } finally {
            averages.breakCoverage()
            if (expectedOff) trip.gap() else trip.acquisitionGap(at,"connection_ended:$reason")
        }
    }
}
