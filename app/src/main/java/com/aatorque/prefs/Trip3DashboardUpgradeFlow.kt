package com.aatorque.prefs

import com.aatorque.datastore.UserPreference

/** Persistent transaction stages for the one-time layout change and export.
 * The caller serializes invocations and verifies the exported bytes. */
internal object Trip3DashboardUpgradeFlow {
    enum class Result { ALREADY_DONE, NO_MATCH, EXPORTED }

    suspend fun run(
        stage: () -> String,
        saveStage: (String) -> Unit,
        update: suspend ((UserPreference) -> UserPreference) -> Unit,
        export: suspend () -> Unit
    ): Result {
        if (stage() == "done") return Result.ALREADY_DONE
        if (stage() != "export") {
            var matched = false
            update { current ->
                val fixed = Trip3DashboardLayout.corrected(current)
                if (fixed == null) current
                else {
                    // Persist intent before DataStore commits the change.
                    saveStage("pending")
                    matched = true
                    fixed
                }
            }
            // A fresh install may not have restored the owner's dashboard yet.
            if (!matched) return Result.NO_MATCH
            saveStage("export")
        }
        // A failed export is retried without applying the layout again.
        export()
        saveStage("done")
        return Result.EXPORTED
    }
}
