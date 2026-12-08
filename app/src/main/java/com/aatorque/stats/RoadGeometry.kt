package com.aatorque.stats

import java.io.ByteArrayInputStream
import java.io.DataInputStream

/** Shared compact road geometry format: signed big-endian longitude/latitude in microdegrees. */
internal object RoadGeometry {
    fun decode(bytes: ByteArray): List<SpeedLimitRoads.Point> {
        require(bytes.size in 16..800_000 && bytes.size % 8 == 0)
        return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            List(bytes.size / 8) {
                val lon = input.readInt() / 1_000_000.0
                val lat = input.readInt() / 1_000_000.0
                require(lat in -90.0..90.0 && lon in -180.0..180.0)
                SpeedLimitRoads.Point(lat, lon)
            }
        }
    }
}
