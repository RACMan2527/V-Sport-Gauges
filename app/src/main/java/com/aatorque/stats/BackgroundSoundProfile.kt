package com.aatorque.stats

import kotlin.math.sin

/** Local status feedback, independent of media and call audio. */
internal object BackgroundSoundProfile {
    enum class Channel { SYSTEM, NOTIFICATION }

    fun channel(notificationVolume: Int, notificationMuted: Boolean,
                systemVolume: Int, systemMuted: Boolean): Channel? {
        // Retain the original notification-volume opt-out. Prefer a normal
        // system sonification stream rather than a notification event that
        // Android Auto may silence. Never override either stream's mute.
        if (notificationVolume <= 0) return null
        if (systemVolume > 0 && !systemMuted) return Channel.SYSTEM
        if (!notificationMuted) return Channel.NOTIFICATION
        return null
    }

    const val SAMPLE_RATE = 16_000
    private const val NOTE_MS = 260
    private const val GAP_MS = 100
    private const val RAMP_MS = 10

    fun pcm(healthy: Boolean): ShortArray {
        // Preserve ascending/descending patterns, with frequencies and level
        // better suited to a small phone speaker in a vehicle cabin.
        val notes = if (healthy) intArrayOf(1320, 1760) else intArrayOf(1760, 1100)
        val noteFrames = SAMPLE_RATE * NOTE_MS / 1000
        val intervalFrames = SAMPLE_RATE * (NOTE_MS + GAP_MS) / 1000
        val rampFrames = SAMPLE_RATE * RAMP_MS / 1000
        return ShortArray(notes.size * intervalFrames).apply {
            for ((index, frequency) in notes.withIndex()) {
                for (n in 0 until noteFrames) {
                    val envelope = minOf(1.0, n.toDouble() / rampFrames,
                        (noteFrames - 1 - n).toDouble() / rampFrames)
                    this[index * intervalFrames + n] =
                        (sin(2 * Math.PI * frequency * n / SAMPLE_RATE) * 28000 * envelope).toInt().toShort()
                }
            }
        }
    }
}
