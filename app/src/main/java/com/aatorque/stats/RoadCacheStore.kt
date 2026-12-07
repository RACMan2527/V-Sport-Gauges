package com.aatorque.stats

import android.content.Context
import android.util.AtomicFile
import java.io.*
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Bounded, versioned cache with private atomic journal and public recovery copy. All disk operations on the network worker. */
internal class RoadCacheStore(private val context: Context) {
    companion object {
        const val REFRESH_AGE = 24L * 60 * 60 * 1000
        const val MAX_AGE = 7L * REFRESH_AGE
        private const val VERSION = 1
        private const val MAX_POINTS = 2_000_000
    }
    private val file = AtomicFile(File(context.noBackupFilesDir,"road-cache.gz"))
    private val name = "road-cache.gz"
    private fun decode(stream: InputStream): List<OverpassRoadProvider.Area> =
        stream.use { source ->
            DataInputStream(BufferedInputStream(GZIPInputStream(source))).use { input ->
                require(input.readInt() == VERSION)
                val count = input.readInt().also { require(it in 0..24) }
                var totalPoints = 0
                val now = System.currentTimeMillis()
                val areas = List(count) {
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
                }
                require(input.read() == -1) // verify gzip trailer
                areas.filter { now-it.downloadedAt in 0L..MAX_AGE }
            }
        }

    fun load(): List<OverpassRoadProvider.Area> {
        val local = runCatching { decode(file.openRead()) }
            .onFailure { if (it !is FileNotFoundException) DiagnosticLog.event("SPEED_LIMIT_CACHE_READ_ERROR", "private=" + it.javaClass.simpleName) }
            .getOrDefault(emptyList())
        val public = if (PublicDocuments.hasFolderAccess(context)) runCatching {
            PublicDocuments.readExisting(context, PublicDocuments.ROOT, name)?.let { decode(it.inputStream()) }.orEmpty()
        }.onFailure { DiagnosticLog.event("SPEED_LIMIT_CACHE_READ_ERROR", "public=" + it.javaClass.simpleName) }.getOrDefault(emptyList()) else emptyList()
        return bounded((local + public).sortedByDescending { it.downloadedAt }
            .distinctBy { listOf(it.south, it.west, it.north, it.east) }.asReversed())
    }

    private fun bounded(areas: List<OverpassRoadProvider.Area>): List<OverpassRoadProvider.Area> {
        var points = 0L
        val now = System.currentTimeMillis()
        return areas.asReversed().filter { area ->
            val count = area.roads.sumOf { it.points.size.toLong() }
            val valid = now - area.downloadedAt in 0L..MAX_AGE && area.roads.size <= 100000 &&
                area.roads.all { it.points.size in 2..100000 } && points + count <= MAX_POINTS
            if (valid) points += count
            valid
        }.take(24).asReversed()
    }
    fun save(areas: List<OverpassRoadProvider.Area>) {
        var stream: FileOutputStream? = null
        try {
            val raw = file.startWrite()
            stream = raw
            val gzip = GZIPOutputStream(raw)
            val out = DataOutputStream(BufferedOutputStream(gzip))
            out.writeInt(VERSION)
            val kept = bounded(areas)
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
            stream = null
            val bytes = file.openRead().use { it.readBytes() }
            decode(bytes.inputStream()) // validate complete archive before publishing
            if (PublicDocuments.hasFolderAccess(context)) {
                PublicDocuments.write(context, PublicDocuments.ROOT, name, "application/gzip", bytes)
                DiagnosticLog.event("SPEED_LIMIT_CACHE_SAVED", "areas=${kept.size} bytes=${bytes.size} public=true")
            } else DiagnosticLog.event("SPEED_LIMIT_CACHE_SAVED", "areas=${kept.size} bytes=${bytes.size} public=false")
        } catch (e: Exception) {
            stream?.let { file.failWrite(it) }
            DiagnosticLog.event("SPEED_LIMIT_CACHE_WRITE_ERROR", e.javaClass.simpleName)
        }
    }
}
