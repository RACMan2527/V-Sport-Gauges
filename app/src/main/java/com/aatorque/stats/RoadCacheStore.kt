package com.aatorque.stats

import android.content.Context
import android.util.AtomicFile
import java.io.*
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Bounded, versioned cache with private atomic journal and public recovery copy. All disk operations on the network worker. */
internal class RoadCacheStore(private val context: Context) {
    companion object {
        private const val VERSION = 1
    }
    private val file = AtomicFile(File(context.noBackupFilesDir,"road-cache.gz"))
    private val name = "road-cache.gz"
    private fun decode(stream: InputStream): List<OverpassRoadProvider.Area> =
        stream.use { source ->
            DataInputStream(BufferedInputStream(GZIPInputStream(source))).use { input ->
                require(input.readInt() == VERSION)
                val count = input.readInt().also { require(it in 0..RoadCachePolicy.MAX_AREAS) }
                var totalPoints = 0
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
                            require(it in 2..100000); totalPoints += it; require(totalPoints <= RoadCachePolicy.MAX_POINTS)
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
                areas
            }
        }

    fun load(): List<OverpassRoadProvider.Area> {
        val local = runCatching { decode(file.openRead()) }
            .onFailure { if (it !is FileNotFoundException) DiagnosticLog.event("SPEED_LIMIT_CACHE_READ_ERROR", "private=" + it.javaClass.simpleName) }
            .getOrDefault(emptyList())
        fun readPublic(folder: String): List<OverpassRoadProvider.Area>? =
            runCatching {
                PublicDocuments.readExisting(context, folder, name)?.let { decode(it.inputStream()) }
            }.onFailure { DiagnosticLog.event("SPEED_LIMIT_CACHE_READ_ERROR", "public=" + it.javaClass.simpleName) }
                .getOrNull()
        val authorized = PublicDocuments.hasFolderAccess(context)
        val current = if (authorized) readPublic(PublicDocuments.ROAD_DATA) else null
        val legacy = if (authorized && current == null) readPublic(PublicDocuments.ROOT) else null
        val merged = RoadCachePolicy.bounded((local + (current ?: legacy).orEmpty())
            .sortedByDescending { it.downloadedAt }
            .distinctBy { listOf(it.south, it.west, it.north, it.east) }.asReversed())
        // Copy the recovered cache forward, retaining the legacy file for rollback.
        if (legacy != null) save(merged)
        return merged
    }

    fun save(areas: List<OverpassRoadProvider.Area>) {
        var stream: FileOutputStream? = null
        try {
            val raw = file.startWrite()
            stream = raw
            val gzip = GZIPOutputStream(raw)
            val out = DataOutputStream(BufferedOutputStream(gzip))
            out.writeInt(VERSION)
            val kept = RoadCachePolicy.bounded(areas)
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
                PublicDocuments.write(context, PublicDocuments.ROAD_DATA, name, "application/gzip", bytes)
                DiagnosticLog.event("SPEED_LIMIT_CACHE_SAVED", "areas=${kept.size} bytes=${bytes.size} public=true")
            } else DiagnosticLog.event("SPEED_LIMIT_CACHE_SAVED", "areas=${kept.size} bytes=${bytes.size} public=false")
        } catch (e: Exception) {
            stream?.let { file.failWrite(it) }
            DiagnosticLog.event("SPEED_LIMIT_CACHE_WRITE_ERROR", e.javaClass.simpleName)
        }
    }
}
