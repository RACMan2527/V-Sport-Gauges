package com.aatorque.stats

import android.content.Context
import android.util.AtomicFile
import java.io.*
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Private, bounded, versioned cache. All disk operations on the network worker. */
internal class RoadCacheStore(context: Context) {
    companion object {
        const val REFRESH_AGE = 24L * 60 * 60 * 1000
        const val MAX_AGE = 7L * REFRESH_AGE
        private const val VERSION = 1
        private const val MAX_POINTS = 2_000_000
    }
    private val file = AtomicFile(File(context.noBackupFilesDir,"road-cache.gz"))
    fun load(): List<OverpassRoadProvider.Area> {
        if (!file.baseFile.exists()) return emptyList()
        return runCatching {
            DataInputStream(BufferedInputStream(GZIPInputStream(file.openRead()))).use { input ->
                require(input.readInt() == VERSION)
                val count = input.readInt().also { require(it in 0..24) }
                var totalPoints = 0
                val now = System.currentTimeMillis()
                List(count) {
                    val age = input.readLong()
                    val s = input.readDouble(); val w = input.readDouble()
                    val n = input.readDouble(); val e = input.readDouble()
                    require(s in -90.0..90.0 && n in s..90.0 && w in -180.0..180.0 && e in w..180.0)
                    val roads = List(input.readInt().also { require(it in 0..100000) }) {
                        val id = input.readLong()
                        fun tag(): String? = input.readUTF().ifEmpty { null }
                        val limit = tag(); val forward = tag(); val backward = tag()
                        val conditional = input.readBoolean(); val oneWay = tag()
                        val layer = input.readInt(); val bridge = input.readBoolean(); val tunnel = input.readBoolean()
                        val points = List(input.readInt().also {
                            require(it in 2..100000); totalPoints += it; require(totalPoints <= MAX_POINTS)
                        }) {
                            val lat = input.readDouble(); val lon = input.readDouble()
                            require(lat in -90.0..90.0 && lon in -180.0..180.0)
                            SpeedLimitRoads.Point(lat,lon)
                        }
                        SpeedLimitRoads.Road(id,points,limit,forward,backward,conditional,oneWay,layer,bridge,tunnel)
                    }
                    OverpassRoadProvider.Area(s,w,n,e,roads,age)
                }.filter { now-it.downloadedAt in 0L..MAX_AGE }
            }
        }.onFailure { DiagnosticLog.event("SPEED_LIMIT_CACHE_READ_ERROR", it.javaClass.simpleName) }.getOrDefault(emptyList())
    }
    fun save(areas: List<OverpassRoadProvider.Area>) {
        var stream: FileOutputStream? = null
        try {
            val raw = file.startWrite()
            stream = raw
            val gzip = GZIPOutputStream(raw)
            val out = DataOutputStream(BufferedOutputStream(gzip))
            out.writeInt(VERSION)
            val kept = areas.takeLast(24).filter { System.currentTimeMillis()-it.downloadedAt in 0L..MAX_AGE }
            out.writeInt(kept.size)
            for (area in kept) {
                out.writeLong(area.downloadedAt)
                out.writeDouble(area.south); out.writeDouble(area.west); out.writeDouble(area.north); out.writeDouble(area.east)
                out.writeInt(area.roads.size)
                for (road in area.roads) {
                    out.writeLong(road.id)
                    out.writeUTF(road.limit.orEmpty()); out.writeUTF(road.forward.orEmpty()); out.writeUTF(road.backward.orEmpty())
                    out.writeBoolean(road.conditional); out.writeUTF(road.oneWay.orEmpty())
                    out.writeInt(road.layer); out.writeBoolean(road.bridge); out.writeBoolean(road.tunnel)
                    out.writeInt(road.points.size)
                    for (point in road.points) { out.writeDouble(point.lat); out.writeDouble(point.lon) }
                }
            }
            out.flush(); gzip.finish(); file.finishWrite(raw)
            DiagnosticLog.event("SPEED_LIMIT_CACHE_SAVED", "areas=${kept.size}")
        } catch (e: Exception) {
            stream?.let { file.failWrite(it) }
            DiagnosticLog.event("SPEED_LIMIT_CACHE_WRITE_ERROR", e.javaClass.simpleName)
        }
    }
}
