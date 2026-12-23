package com.aatorque.stats

/** Time limits do not depend on recording density. Old 5 Hz CSVs remain readable. */
internal object AplRecordingTiming {
    const val PERIOD_MS = 100L
    const val MIN_TICK_SPACING_MS = 75L
    const val MAX_GAP_MS = 400L
    const val BUFFER_ROWS = 100
    const val MIN_BUFFER_SPAN_MS = 9500L
    const val MAX_ROWS = 1320
    fun qualifiedPercent(rows: Int): Double = (100.0 * rows / BUFFER_ROWS).coerceIn(0.0, 100.0)
    fun bufferReady(count: Int, spanMs: Long): Boolean = count == BUFFER_ROWS && spanMs >= MIN_BUFFER_SPAN_MS
}
