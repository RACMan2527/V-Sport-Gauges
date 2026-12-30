package com.aatorque.stats

/** A package replacement, including reinstall of the same version, is identified
 * by Android's installed package timestamp, not merely by an app launch. */
internal object QueenPostInstallPolicy {
    const val INSTALL_WINDOW_MS = 15 * 60_000L
    fun verified(target: String?, previous: Long, installed: String?, updated: Long,
                 requestedAt: Long? = null): Boolean =
        !target.isNullOrBlank() && target == installed && previous > 0L && updated > previous &&
            (requestedAt == null || (requestedAt > 0L && updated >= requestedAt &&
                updated - requestedAt <= INSTALL_WINDOW_MS))

    fun verifiedQuick(stage: String?, target: String?, previous: Long, installed: String?,
                      updated: Long, verifiedUpdate: Long): Boolean =
        (stage == "launch_requested" || stage == "launched" ||
            (stage == "verified" && verifiedUpdate == updated)) &&
            verified(target, previous, installed, updated)

    fun unclaimed(updated: Long, claimed: Long): Boolean = updated > 0L && updated > claimed
}