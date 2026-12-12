package com.aatorque.stats

/** Same two-second source freshness bound as standard core PIDs.
 * A cached value (including zero speed) is usable only in the current ECU session.
 */
internal object BackgroundCoreReadiness {
    fun current(token: Long, connectionEpoch: Long, wall: Long): Boolean =
        connectionEpoch > 0L && token >= 1_000_000_000_000L &&
            token >= connectionEpoch && token <= wall && wall - token <= 2000L
}
