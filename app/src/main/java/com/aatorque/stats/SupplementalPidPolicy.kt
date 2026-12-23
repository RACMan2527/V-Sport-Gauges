package com.aatorque.stats

/** The user sets the acquisition interval; restricted engine-state monitoring
 * retains its existing two-second cadence. Source token age is consumer evidence,
 * never a scheduling input. */
internal object SupplementalPidPolicy {
    fun period(restricted: Boolean, userPeriodMs: Long): Long =
        if (restricted) 2_000L else userPeriodMs

    fun due(now: Long, lastAttempt: Long?, periodMs: Long, regularOwner: Boolean): Boolean =
        !regularOwner && (lastAttempt == null || now - lastAttempt >= periodMs)
}
