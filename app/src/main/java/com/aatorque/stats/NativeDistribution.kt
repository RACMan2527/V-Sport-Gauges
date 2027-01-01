package com.aatorque.stats

/** Only processed frames enter the shared feed and the gauge notification path. */
internal object NativeDistribution {
    fun deliver(plan: DashboardAssociations, result: ObdFrame, elapsed: Long, wall: Long,
                partial: Boolean, testing: Boolean) {
        val completed = NativeFeed.Frame(result,elapsed,wall)
        if (!partial) {
            NativeFeed.frame = completed
            AcquisitionStatus.preview = null
        }
        val old = NativeSource.batch
        if ((partial || testing) && old == null) return
        val updated = SourceBatch(plan,completed,old,partial || testing)
        NativeSource.batch = updated
        // Test support readings keep engine and trip monitoring alive without gauge pushes.
        if (!testing) PidDataManager.process.nativePublished(updated.changes(old))
    }
}
