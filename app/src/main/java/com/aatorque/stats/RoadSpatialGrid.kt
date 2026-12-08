package com.aatorque.stats

import kotlin.math.floor

/** Conservative 0.01-degree grid. Index every cell touched by a road's bounding box;
 * exact bounds filtering follows the index lookup. No optional SQLite extensions.
 */
internal object RoadSpatialGrid {
    const val OVERFLOW = -1L
    private const val STRIDE = 36_001L
    private const val MAX_CELLS = 256
    private fun latitude(value: Double): Int = floor((value + 90.0) * 100.0).toInt()
    private fun longitude(value: Double): Int = floor((value + 180.0) * 100.0).toInt()

    /** Null means an unusually large rectangle: index it in the overflow bucket,
     * or decline a broad lookup. Includes edges so no intersecting road is lost.
     */
    fun cells(south: Double, west: Double, north: Double, east: Double): LongArray? {
        require(south in -90.0..90.0 && north in south..90.0 &&
            west in -180.0..180.0 && east in west..180.0)
        val y0 = latitude(south); val y1 = latitude(north)
        val x0 = longitude(west); val x1 = longitude(east)
        val count = (y1 - y0 + 1L) * (x1 - x0 + 1L)
        if (count > MAX_CELLS) return null
        val keys = LongArray(count.toInt())
        var i = 0
        for (y in y0..y1) for (x in x0..x1) keys[i++] = y * STRIDE + x
        return keys
    }
}
