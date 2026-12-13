package com.aatorque.stats

/** Navigation matches the on-screen control geometry. No changes to dashboard rotary ownership. */
internal object AplPlaybackNavigation {
    enum class Direction { LEFT, RIGHT, UP, DOWN }
    const val SCRUB = 4
    // 0 play/pause, 1 playback rate, 2 back, 3 restart, 4 scrub, 5 end, 6 PID title.
    fun move(focus: Int, direction: Direction): Int = when (direction) {
        Direction.LEFT -> when (focus) { 1 -> 0; 2 -> 1; 4 -> 3; 5 -> 4; else -> focus }
        Direction.RIGHT -> when (focus) { 0 -> 1; 1 -> 2; 3 -> 4; 4 -> 5; else -> focus }
        Direction.UP -> when (focus) { 3 -> 0; 4 -> 1; 5 -> 2; 0, 1, 2 -> 6; else -> focus }
        Direction.DOWN -> when (focus) { 6 -> 0; 0 -> 3; 1 -> 4; 2 -> 5; else -> SCRUB }
    }
    fun moveOption(index: Int, direction: Direction): Int = when (direction) {
        Direction.LEFT -> if (index % 3 > 0) index - 1 else index
        Direction.RIGHT -> if (index % 3 < 2 && index < 12) index + 1 else index
        Direction.UP -> (index - 3).takeIf { it >= 0 } ?: index
        Direction.DOWN -> (index + 3).coerceAtMost(12)
    }
    fun scrub(position: Long, direction: Int, run: AplPlayback.Run): Long {
        val index = (run.indexAt(position).toLong() - direction.toLong())
            .coerceIn(0L, run.rows.lastIndex.toLong()).toInt()
        return run.rows[index].relativeMs - run.firstMs
    }
}
