package com.aatorque.prefs

/** Pure guard used before Queen may activate a system Package Installer button. */
internal object QueenAutoApprovePolicy {
    const val ARM_WINDOW_MS = 120_000L

    fun permits(
        nowMs: Long,
        armedUntilMs: Long,
        expectedInstaller: String?,
        eventPackage: String?,
        visibleText: Collection<String>
    ): Boolean {
        if (nowMs > armedUntilMs || expectedInstaller.isNullOrBlank() ||
            eventPackage != expectedInstaller
        ) return false
        val text = visibleText.joinToString(" ").lowercase()
        return text.contains("v-sport gauges") &&
            text.contains("update this app") &&
            visibleText.any { it.trim().equals("update", ignoreCase = true) } &&
            visibleText.any { it.trim().equals("cancel", ignoreCase = true) }
    }

    fun permitsCompletion(
        nowMs: Long, armedUntilMs: Long, expectedInstaller: String?, eventPackage: String?,
        visibleText: Collection<String>
    ): Boolean {
        if (nowMs > armedUntilMs || expectedInstaller.isNullOrBlank() || eventPackage != expectedInstaller) return false
        val labels = visibleText.map { it.trim().trimEnd('.').lowercase() }
        return "v-sport gauges" in labels && "app installed" in labels &&
            "done" in labels && "open" in labels && "update" !in labels && "cancel" !in labels
    }
}
