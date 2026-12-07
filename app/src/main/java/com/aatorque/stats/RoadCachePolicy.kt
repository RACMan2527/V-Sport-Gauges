package com.aatorque.stats

/** Age schedules a refresh; it never makes structurally valid road geometry unusable. */
internal object RoadCachePolicy {
    const val REFRESH_AGE = 24L * 60 * 60 * 1000
    const val MAX_AREAS = 24
    const val MAX_POINTS = 2_000_000

    fun isFresh(downloadedAt: Long, now: Long): Boolean =
        downloadedAt > 0L && downloadedAt <= now && now - downloadedAt < REFRESH_AGE

    fun validArea(area: OverpassRoadProvider.Area): Boolean =
        area.south in -90.0..90.0 && area.north in area.south..90.0 &&
            area.west in -180.0..180.0 && area.east in area.west..180.0 &&
            area.roads.isNotEmpty() && area.roads.size <= 100000 &&
            area.roads.all { road -> road.points.size in 2..100000 &&
                road.points.all { it.lat in -90.0..90.0 && it.lon in -180.0..180.0 } } &&
            area.roads.sumOf { it.points.size.toLong() } <= MAX_POINTS

    /** Newest areas first for capacity selection; return oldest first for FIFO. */
    fun bounded(areas: List<OverpassRoadProvider.Area>): List<OverpassRoadProvider.Area> {
        var points = 0L
        return areas.asReversed().filter { area ->
            val count = area.roads.sumOf { it.points.size.toLong() }
            val fits = area.roads.size <= 100000 && area.roads.all { it.points.size in 2..100000 } &&
                points + count <= MAX_POINTS
            if (fits) points += count
            fits
        }.take(MAX_AREAS).asReversed()
    }

    /** Call only on complete downloads. An invalid replacement cannot evict good coverage. */
    fun replace(areas: List<OverpassRoadProvider.Area>, replacement: OverpassRoadProvider.Area): List<OverpassRoadProvider.Area> {
        require(validArea(replacement)) { "Invalid or empty road coverage" }
        return bounded(areas.filterNot { old ->
            old.south >= replacement.south && old.north <= replacement.north &&
                old.west >= replacement.west && old.east <= replacement.east
        } + replacement)
    }
}
