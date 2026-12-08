package com.aatorque.stats

import android.content.Context
import android.os.SystemClock
import android.util.JsonReader
import android.util.JsonToken
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.SocketTimeoutException
import java.net.ConnectException
import java.net.SocketException
import java.net.UnknownHostException
import java.util.zip.GZIPInputStream
import kotlin.math.roundToInt

/** Common ArcGIS MapServer layer importer. Run on a dedicated background worker.
 * Only IDs, one small batch's bookkeeping and one feature's geometry are held in memory.
 * State adapters own field selection and interpretation; this class never guesses a limit.
 */
internal class ArcGisRoadDownloader(context: Context) {
    private val app = context.applicationContext
    private val store = RoadDatabaseStore(app)

    data class Source(
        val state: String,
        val queryUrl: String,
        val idField: String,
        val speedField: String,
        val directionField: String? = null,
        val where: String = "1=1",
        val batchSize: Int = 200,
        val maxMissingGeometryPercent: Int = 1,
        val updateField: String? = null
    ) {
        init {
            require(state in setOf("DE", "PA", "MD"))
            val url = URL(queryUrl)
            require(url.protocol == "https" && url.path.endsWith("/query") &&
                url.query == null && url.userInfo == null && url.ref == null)
            require(batchSize in 1..200)
            require(maxMissingGeometryPercent in 1..100)
            require(listOfNotNull(idField, speedField, directionField, updateField).all {
                it.matches(Regex("[A-Za-z_][A-Za-z0-9_]*"))
            })
            require(where.isNotBlank())
        }
    }

    data class Progress(val fetched: Int, val total: Int, val storedParts: Long, val skipped: Int, val missingGeometry: Int = 0)
    data class Result(val fetched: Int, val storedParts: Long, val skipped: Int, val missingGeometry: Int)

    companion object {
        private const val MAX_RECORDS = 1_000_000
        private const val MAX_RESPONSE_BYTES = 32L * 1024 * 1024
        private const val MAX_FEATURE_POINTS = 100_000
        private const val MIN_FREE_BYTES = 1024L * 1024 * 1024
        private const val COORD_SCALE = 1_000_000.0
        private const val GEOMETRY_RECHECK_BATCH_SIZE = 50
        private val REQUEST_RETRY_DELAYS_MS = longArrayOf(1000, 3000, 10000)
    }

    /** Null from normalizeSpeed means an explicitly unposted/invalid limit, not a default speed.
     * Direction remains a raw provider value until its state adapter interprets it.
     */
    fun download(source: Source, normalizeSpeed: (String?) -> Int?,
                 stillNeeded: () -> Boolean = { true },
                 progress: (Progress) -> Unit = {},
                 transferComplete: () -> Unit = {},
                 phase: (String) -> Unit = {}): Result {
        checkActive(stillNeeded)
        check(RoadDataStorage.availableBytes(app) >= MIN_FREE_BYTES) { "Insufficient road database storage" }
        val ids = snapshot(source, stillNeeded, phase, finalCheck = false)
        phase("Downloading")
        val missingGeometryLimit = ids.size.toLong() * source.maxMissingGeometryPercent / 100L
        var fetched = 0
        var skipped = 0
        var missingGeometry = 0
        var geometryRechecks = 0
        var geometryRecheckRequests = 0
        var geometryRecovered = 0
        var lastProgressLog = SystemClock.elapsedRealtime()
        progress(Progress(0, ids.size, 0, 0))
        val parts = store.replace(source.state) { writer ->
            fun consume(feature: Feature, mph: Int) {
                require(mph in 1..120)
                feature.paths.forEachIndexed { part, path ->
                    writer.insert(RoadDatabaseStore.Segment(feature.id, part, mph,
                        feature.direction, path.bounds, path.bytes, feature.updated))
                }
            }
            while (fetched < ids.size) {
                checkActive(stillNeeded)
                check(RoadDataStorage.availableBytes(app) >= MIN_FREE_BYTES) { "Insufficient road database storage" }
                val end = minOf(fetched + source.batchSize, ids.size)
                val batch = ids.copyOfRange(fetched, end)
                val missing = ArrayList<Feature>()
                readBatch(source, batch, stillNeeded) { feature ->
                    val mph = normalizeSpeed(feature.speed)
                    if (mph == null) skipped++
                    else if (feature.paths.isEmpty()) missing.add(feature)
                    else consume(feature, mph)
                }
                // Re-request only missing geometries in smaller groups, independently of
                // the original batch. readBatch checks every ID, duplicate, count and CRS.
                // Keep at most one original batch of empty features in memory.
                for (group in missing.chunked(minOf(source.batchSize, GEOMETRY_RECHECK_BATCH_SIZE))) {
                    val originals = group.associateBy { it.id }
                    val retryIds = originals.keys.sorted().toLongArray()
                    check(retryIds.size == group.size) { "Duplicate missing geometry ID" }
                    geometryRechecks += retryIds.size
                    geometryRecheckRequests++
                    readBatch(source, retryIds, stillNeeded) { feature ->
                        val original = originals.getValue(feature.id)
                        val mph = normalizeSpeed(feature.speed)
                        check(feature.speed == original.speed && feature.direction == original.direction && feature.updated == original.updated) {
                            "ArcGIS attributes changed during geometry retry: id=${feature.id}"
                        }
                        check(mph != null) { "Posted speed changed during geometry retry" }
                        if (feature.paths.isEmpty()) {
                            missingGeometry++
                            skipped++
                            DiagnosticLog.event("ROAD_DATABASE_GEOMETRY_MISSING",
                                "state=${source.state} objectId=${feature.id} mph=$mph direction=${feature.direction ?: "-"} confirmed=true recheck=batch")
                        } else {
                            consume(feature, mph)
                            geometryRecovered++
                            DiagnosticLog.event("ROAD_DATABASE_GEOMETRY_RECOVERED",
                                "state=${source.state} objectId=${feature.id}")
                        }
                    }
                }
                fetched = end
                progress(Progress(fetched, ids.size, writer.count, skipped, missingGeometry))
                // Publish exact completed-batch accounting before enforcing the provider's
                // confirmed geometry-omission ceiling. Missing IDs and malformed responses
                // are still rejected independently by readBatch.
                check(missingGeometry.toLong() <= missingGeometryLimit) {
                    "Too many records without road geometry: $missingGeometry/${ids.size} (limit ${source.maxMissingGeometryPercent}%)"
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastProgressLog >= 30_000L || fetched == ids.size) {
                    lastProgressLog = now
                    DiagnosticLog.event("ROAD_DATABASE_DOWNLOAD_PROGRESS",
                        "state=${source.state} fetched=$fetched total=${ids.size} parts=${writer.count} skipped=$skipped missingGeometry=$missingGeometry rechecked=$geometryRechecks recheckRequests=$geometryRecheckRequests recovered=$geometryRecovered")
                }
            }
            // Detect additions/deletions during transfer; this does not guarantee a transactional
            // snapshot of edits to existing IDs on servers without historicMoment support.
            check(geometryRechecks == missingGeometry + geometryRecovered) { "Incomplete geometry recheck accounting" }
            check(ids.contentEquals(snapshot(source, stillNeeded, phase, finalCheck = true))) { "ArcGIS object IDs changed during download" }
            checkActive(stillNeeded)
            transferComplete()
        }
        DiagnosticLog.event("ROAD_DATABASE_DOWNLOAD", "state=${source.state} records=$fetched parts=$parts skipped=$skipped missingGeometry=$missingGeometry rechecked=$geometryRechecks recheckRequests=$geometryRecheckRequests recovered=$geometryRecovered")
        return Result(fetched, parts, skipped, missingGeometry)
    }

    data class SourceTest(val count: Int, val records: Int, val parts: Int,
        val missingGeometry: Int, val match: SpeedLimitRoads.Match?)

    /** Bounded read-only preflight. No archive, no settings changes, no live GPS injection. */
    fun testSource(source: Source, point: SpeedLimitRoads.Point,
                   normalizeSpeed: (String?) -> Int?, stillNeeded: () -> Boolean = { true }): SourceTest {
        val count = query(source, mapOf("f" to "json", "where" to source.where,
            "returnCountOnly" to "true"), stillNeeded) { reader ->
            var count = -1
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "count" -> count = reader.nextInt()
                    "error" -> throw IOException("ArcGIS preflight count query returned an error")
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            require(count in 1..MAX_RECORDS) { "Invalid preflight count: $count" }
            count
        }
        DiagnosticLog.event("ROAD_DATABASE_SOURCE_TEST_COUNT", "state=${source.state} count=$count")
        val spatial = mapOf("geometry" to "${point.lon},${point.lat}",
            "geometryType" to "esriGeometryPoint", "inSR" to "4326",
            "spatialRel" to "esriSpatialRelIntersects", "distance" to "25",
            "units" to "esriSRUnit_Meter")
        val ids = query(source, mapOf("f" to "json", "where" to source.where,
            "returnIdsOnly" to "true") + spatial, stillNeeded) { reader ->
            val ids = ArrayList<Long>()
            var seen = false
            var fieldMatches = false
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "error" -> throw IOException("ArcGIS preflight spatial query returned an error")
                    "objectIdFieldName" -> fieldMatches = reader.nextString().equals(source.idField, true)
                    "exceededTransferLimit" -> check(!reader.nextBoolean()) { "Truncated preflight IDs" }
                    "objectIds" -> {
                        check(!seen) { "Duplicate preflight ID array" }
                        seen = true
                        reader.beginArray()
                        while (reader.hasNext()) {
                            check(ids.size < 64) { "Too many preflight candidates" }
                            ids.add(reader.nextLong().also { require(it >= 0) })
                        }
                        reader.endArray()
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            check(seen && fieldMatches && ids.distinct().size == ids.size) { "Invalid preflight IDs" }
            ids.sorted().toLongArray()
        }
        val roads = ArrayList<SpeedLimitRoads.Road>()
        var missing = 0
        var bytes = 0L
        if (ids.isNotEmpty()) readBatch(source, ids, stillNeeded) { feature ->
            val mph = normalizeSpeed(feature.speed)
            if (feature.paths.isEmpty()) missing++
            feature.paths.forEachIndexed { part, path ->
                bytes += path.bytes.size
                check(bytes <= 4L * 1024 * 1024 && roads.size < 512) { "Preflight geometry bound exceeded" }
                val id = (feature.id shl 32) or (part.toLong() and 0xffffffffL)
                roads.add(SpeedLimitRoads.Road(id, RoadGeometry.decode(path.bytes),
                    mph?.let { "$it mph" }, null, null, false, null))
            }
            DiagnosticLog.event("ROAD_DATABASE_SOURCE_TEST_RECORD",
                "state=${source.state} recordId=${feature.id} mph=${mph ?: "-"} direction=${feature.direction ?: "-"} parts=${feature.paths.size}")
        }
        return SourceTest(count, ids.size, roads.size, missing,
            SpeedLimitRoads.match(point, 5.0, null, roads))
    }

    private fun readBatch(source: Source, batch: LongArray, stillNeeded: () -> Boolean,
                          consume: (Feature) -> Unit) {
        val fields = listOfNotNull(source.idField, source.speedField, source.directionField, source.updateField)
            .distinct().joinToString(",")
        val parameters = ArcGisQueryLimits.geometryParameters(source.where, fields, batch)
        val queryBytes = ArcGisQueryLimits.encode(parameters).length // encoded ASCII bytes
        fun split(reason: String) {
            check(batch.size > 1) { "Cannot split ArcGIS single-record request: id=${batch.first()}" }
            val mid = batch.size / 2
            DiagnosticLog.event("ROAD_DATABASE_REQUEST_SPLIT",
                "state=${source.state} reason=$reason queryBytes=$queryBytes ids=${batch.size} first=${batch.first()} last=${batch.last()}")
            readBatch(source, batch.copyOfRange(0, mid), stillNeeded, consume)
            readBatch(source, batch.copyOfRange(mid, batch.size), stillNeeded, consume)
        }
        // Preserve large batches when possible, but bound the actual encoded query length.
        // Seven-digit object IDs can exceed web-server query-string limits at 200 IDs.
        if (queryBytes > ArcGisQueryLimits.MAX_QUERY_BYTES) {
            split("query_length")
            return
        }
        val seen = HashSet<Long>(batch.size)
        try {
        query(source, parameters, stillNeeded) { reader ->
            var featuresSeen = false
            var wgs84 = false
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "error" -> throw IOException("ArcGIS feature query returned an error")
                    "exceededTransferLimit" -> check(!reader.nextBoolean()) { "ArcGIS truncated a batch" }
                    "geometryType" -> check(reader.nextString() == "esriGeometryPolyline")
                    "spatialReference" -> wgs84 = readSpatialReference(reader)
                    "features" -> {
                        check(!featuresSeen) { "Duplicate features array" }
                        featuresSeen = true
                        reader.beginArray()
                        while (reader.hasNext()) {
                            checkActive(stillNeeded)
                            val feature = readFeature(reader, source)
                            check(batch.binarySearch(feature.id) >= 0 && seen.add(feature.id)) {
                                "Unexpected or duplicate ArcGIS object ID"
                            }
                            consume(feature)
                        }
                        reader.endArray()
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            check(featuresSeen && wgs84 && seen.size == batch.size) { "Incomplete or non-WGS84 ArcGIS batch" }
        }
        } catch (e: ArcGisHttpException) {
            // This typed exception comes only from HTTP status handling before body parsing.
            // No staging writes can have occurred for the rejected request.
            if (e.status in setOf(404, 414) && batch.size > 1 && seen.isEmpty()) {
                split("http_${e.status}")
            } else throw e
        }
    }

    private fun snapshot(source: Source, stillNeeded: () -> Boolean,
                         phase: (String) -> Unit, finalCheck: Boolean): LongArray {
        val stage = if (finalCheck) "final" else "initial"
        phase(if (finalCheck) "Verifying record count" else "Retrieving record count")
        val countStarted = SystemClock.elapsedRealtime()
        val count = query(source, mapOf("f" to "json", "where" to source.where,
            "returnCountOnly" to "true"), stillNeeded) { reader ->
            var count = -1
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "count" -> count = reader.nextInt()
                    "error" -> throw IOException("ArcGIS count query returned an error")
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            require(count in 1..MAX_RECORDS) { "Invalid or unsupported ArcGIS record count" }
            count
        }
        DiagnosticLog.event("ROAD_DATABASE_SNAPSHOT_PHASE",
            "state=${source.state} stage=$stage phase=count count=$count elapsedMs=${SystemClock.elapsedRealtime()-countStarted}")
        phase(if (finalCheck) "Verifying road IDs" else "Retrieving road IDs")
        val idsStarted = SystemClock.elapsedRealtime()
        val ids = LongArray(count)
        query(source, mapOf("f" to "json", "where" to source.where,
            "returnIdsOnly" to "true"), stillNeeded) { reader ->
            var index = 0
            var fieldMatches = false
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "error" -> throw IOException("ArcGIS ID query returned an error")
                    "objectIdFieldName" -> fieldMatches = reader.nextString().equals(source.idField, true)
                    "exceededTransferLimit" -> check(!reader.nextBoolean())
                    "objectIds" -> {
                        reader.beginArray()
                        while (reader.hasNext()) {
                            checkActive(stillNeeded)
                            check(index < count) { "ArcGIS ID count changed" }
                            ids[index++] = reader.nextLong().also { require(it >= 0) }
                        }
                        reader.endArray()
                    }
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
            check(fieldMatches && index == count) { "ArcGIS ID field or count mismatch" }
        }
        ids.sort()
        for (i in 1 until ids.size) check(ids[i] > ids[i - 1]) { "Duplicate ArcGIS object ID" }
        DiagnosticLog.event("ROAD_DATABASE_SNAPSHOT_PHASE",
            "state=${source.state} stage=$stage phase=ids count=${ids.size} elapsedMs=${SystemClock.elapsedRealtime()-idsStarted}")
        return ids
    }

    private data class EncodedPath(val bounds: RoadDatabaseStore.Bounds, val bytes: ByteArray)
    private data class Feature(val id: Long, val speed: String?, val direction: String?, val paths: List<EncodedPath>, val updated: String?)

    private fun readFeature(reader: JsonReader, source: Source): Feature {
        var id: Long? = null
        var speed: String? = null
        var speedSeen = false
        var direction: String? = null
        var directionSeen = source.directionField == null
        var updated: String? = null
        var updateSeen = source.updateField == null
        var paths = emptyList<EncodedPath>()
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "attributes" -> {
                    reader.beginObject()
                    while (reader.hasNext()) {
                        val name = reader.nextName()
                        when {
                            name.equals(source.idField, true) -> id = reader.nextLong()
                            name.equals(source.speedField, true) -> {
                                speedSeen = true
                                speed = readScalar(reader)
                            }
                            source.directionField != null && name.equals(source.directionField, true) -> {
                                directionSeen = true
                                direction = readScalar(reader)
                            }
                            source.updateField != null && name.equals(source.updateField, true) -> {
                                updateSeen = true
                                updated = readScalar(reader)
                            }
                            else -> reader.skipValue()
                        }
                    }
                    reader.endObject()
                }
                "geometry" -> paths = readGeometry(reader)
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        check(speedSeen && directionSeen && updateSeen) { "Missing ArcGIS attribute" }
        return Feature(requireNotNull(id), speed, direction, paths, updated)
    }

    private fun readScalar(reader: JsonReader): String? = when (reader.peek()) {
        JsonToken.NULL -> { reader.nextNull(); null }
        JsonToken.NUMBER, JsonToken.STRING -> reader.nextString().also { require(it.length <= 256) }
        else -> throw IOException("Unexpected ArcGIS attribute type")
    }

    private fun readSpatialReference(reader: JsonReader): Boolean {
        var wkid = 0
        var latest = 0
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "wkid" -> wkid = reader.nextInt()
                "latestWkid" -> latest = reader.nextInt()
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return wkid == 4326 || latest == 4326
    }

    private fun readGeometry(reader: JsonReader): List<EncodedPath> {
        if (reader.peek() == JsonToken.NULL) {
            reader.nextNull()
            return emptyList()
        }
        val paths = ArrayList<EncodedPath>()
        var totalPoints = 0
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "paths" -> {
                    reader.beginArray()
                    while (reader.hasNext()) {
                        var south = 90.0
                        var north = -90.0
                        var west = 180.0
                        var east = -180.0
                        var points = 0
                        val bytes = ByteArrayOutputStream()
                        DataOutputStream(bytes).use { out ->
                            reader.beginArray()
                            while (reader.hasNext()) {
                                reader.beginArray()
                                val lon = reader.nextDouble()
                                val lat = reader.nextDouble()
                                check(!reader.hasNext()) { "Unexpected coordinate dimension" }
                                reader.endArray()
                                require(lat in -90.0..90.0 && lon in -180.0..180.0)
                                check(++totalPoints <= MAX_FEATURE_POINTS) { "ArcGIS geometry exceeds memory bound" }
                                points++
                                val x = (lon * COORD_SCALE).roundToInt()
                                val y = (lat * COORD_SCALE).roundToInt()
                                out.writeInt(x)
                                out.writeInt(y)
                                val qLon = x / COORD_SCALE
                                val qLat = y / COORD_SCALE
                                south = minOf(south, qLat); north = maxOf(north, qLat)
                                west = minOf(west, qLon); east = maxOf(east, qLon)
                            }
                            reader.endArray()
                        }
                        check(points >= 2) { "Invalid ArcGIS polyline" }
                        paths.add(EncodedPath(RoadDatabaseStore.Bounds(south, west, north, east), bytes.toByteArray()))
                    }
                    reader.endArray()
                }
                "curvePaths" -> throw IOException("Unsupported ArcGIS curve geometry")
                "spatialReference" -> check(readSpatialReference(reader))
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return paths
    }

    private fun checkActive(stillNeeded: () -> Boolean) {
        if (Thread.currentThread().isInterrupted || !stillNeeded()) throw InterruptedException("Road download canceled")
    }

    private fun <T> query(source: Source, parameters: Map<String, String>, stillNeeded: () -> Boolean,
                          parse: (JsonReader) -> T): T {
        checkActive(stillNeeded)
        val args = ArcGisQueryLimits.encode(parameters)
        val requestUrl = URL(source.queryUrl + "?" + args)
        // Retry only before parsing starts: batch parsing inserts into the staging database.
        // Retrying a partly consumed body without rolling back its writes would duplicate records.
        val connection = openResponse(source, requestUrl, parameters, stillNeeded)
        try {
            connection.inputStream.use { raw ->
                val decoded = when (connection.getHeaderField("Content-Encoding")?.trim()?.lowercase()) {
                    "gzip" -> GZIPInputStream(raw)
                    null, "", "identity" -> raw
                    else -> throw IOException("Unsupported ArcGIS content encoding")
                }
                val bounded = object : FilterInputStream(decoded) {
                    private var consumed = 0L
                    private fun account(n: Int): Int {
                        if (n > 0) {
                            consumed += n
                            if (consumed > MAX_RESPONSE_BYTES) throw IOException("ArcGIS response exceeds limit")
                        }
                        return n
                    }
                    override fun read(): Int {
                        checkActive(stillNeeded)
                        val value = super.read()
                        if (value >= 0) account(1)
                        return value
                    }
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        checkActive(stillNeeded)
                        return account(super.read(b, off, len))
                    }
                }
                JsonReader(bounded.reader(Charsets.UTF_8)).use { reader ->
                    val result = parse(reader)
                    check(reader.peek() == JsonToken.END_DOCUMENT) { "Trailing ArcGIS response data" }
                    return result
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    private class ArcGisHttpException(val status: Int, request: String) :
        IOException("ArcGIS HTTP $status ($request)")

    private fun openResponse(source: Source, url: URL, parameters: Map<String, String>,
                             stillNeeded: () -> Boolean): HttpURLConnection {
        val ids = parameters["objectIds"]?.split(",")
        val request = when {
            parameters.containsKey("returnCountOnly") -> "count"
            parameters.containsKey("returnIdsOnly") -> "ids"
            else -> "geometry ids=${ids?.size ?: 0} first=${ids?.firstOrNull() ?: "-"} last=${ids?.lastOrNull() ?: "-"} queryBytes=${url.query?.length ?: 0}"
        }
        for (attempt in 0..REQUEST_RETRY_DELAYS_MS.size) {
            checkActive(stillNeeded)
            val connection = url.openConnection() as HttpURLConnection
            var keep = false
            var reason = ""
            var retryAfterMs = 0L
            try {
                connection.requestMethod = "GET"
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 15_000
                connection.readTimeout = 30_000
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("Accept-Encoding", "gzip")
                connection.setRequestProperty("User-Agent", "V-Sport Gauges (RACMan2527/V-Sport-Gauges)")
                val status = connection.responseCode
                if (status == 200) {
                    if (attempt > 0) DiagnosticLog.event("ROAD_DATABASE_REQUEST_RECOVERED",
                        "state=${source.state} request=$request attempts=${attempt+1}")
                    keep = true
                    return connection
                }
                reason = "HTTP_$status"
                if (status !in setOf(404,408,429,500,502,503,504) || attempt == REQUEST_RETRY_DELAYS_MS.size)
                    throw ArcGisHttpException(status, request)
                if (status == 429 || status == 503) {
                    retryAfterMs = (connection.getHeaderField("Retry-After")?.toLongOrNull() ?: 0L)
                        .coerceIn(0L, 120L) * 1000L
                }
            } catch (e: IOException) {
                // Certificate errors and permanent HTTP errors are never bypassed or retried here.
                if (e !is SocketTimeoutException && e !is ConnectException &&
                    e !is SocketException && e !is UnknownHostException) throw e
                if (attempt == REQUEST_RETRY_DELAYS_MS.size) throw e
                reason = e.javaClass.simpleName
            } finally {
                if (!keep) connection.disconnect()
            }
            val delay = maxOf(REQUEST_RETRY_DELAYS_MS[attempt], retryAfterMs)
            DiagnosticLog.event("ROAD_DATABASE_REQUEST_RETRY",
                "state=${source.state} request=$request reason=$reason attempt=${attempt+1} delayMs=$delay")
            val deadline = SystemClock.elapsedRealtime() + delay
            while (SystemClock.elapsedRealtime() < deadline) {
                checkActive(stillNeeded)
                Thread.sleep((deadline-SystemClock.elapsedRealtime()).coerceIn(1L, 250L))
            }
        }
        throw IOException("ArcGIS retry limit exceeded ($request)")
    }

}
