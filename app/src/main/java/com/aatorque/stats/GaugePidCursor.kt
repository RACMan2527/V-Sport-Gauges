package com.aatorque.stats

/** Consumer-local update identity, not a separate source data store.
 * Two gauges can independently process the same new source token. */
internal class GaugePidCursor {
    private var generation: Long? = null
    private var previousToken = 0L

    @Synchronized fun consume(result: PidValidator.Result, session: Long?): PidValidator.Result {
        if (generation != session) {
            previousToken = 0L
            generation = session
        }
        if (result.quality == PidValidator.Quality.SUSPECT) return result
        val quality = if (previousToken == result.updateTime) PidValidator.Quality.STALE
            else PidValidator.Quality.VALID
        previousToken = result.updateTime
        return if (result.quality == quality) result else result.copy(quality = quality)
    }
}
