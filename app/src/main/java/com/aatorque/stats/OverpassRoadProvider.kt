package com.aatorque.stats

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.cos

/** Blocking provider; call only on a dedicated network worker. */
internal class OverpassRoadProvider {
    data class Area(val south: Double, val west: Double, val north: Double, val east: Double,
                    val roads: List<SpeedLimitRoads.Road>, val downloadedAt: Long = System.currentTimeMillis()) {
        fun contains(p: SpeedLimitRoads.Point, margin: Double = 0.0): Boolean {
            val dy=(north-south)*margin/2
            val dx=(east-west)*margin/2
            return p.lat in (south+dy)..(north-dy) && p.lon in (west+dx)..(east-dx)
        }
    }
    class ThrottledException : java.io.IOException("Overpass rate limited or unavailable")
    private val primary = "https://overpass.private.coffee/api/interpreter"
    private val northAmerica = "https://ovp.dresel.systems/api-na/interpreter"
    private var lastSuccessfulEndpoint: String? = null
    // Keep only a short diagnostic fragment; strip markup and control characters.
    private fun responseExcerpt(body: String): String = body.take(2048)
        .replace(Regex("<[^>]*>"), " ")
        .replace(Regex("[\\p{Cntrl}\\s]+"), " ")
        .replace(Regex("-?\\d{1,3}\\.\\d{4,}"), "[coordinate]")
        .trim().take(240)
    fun fetch(p: SpeedLimitRoads.Point, queryId: String, radiusMetres: Double = 3218.688,
              stillNeeded: () -> Boolean): Area {
        require(radiusMetres in 100.0..3218.688)
        val dy=radiusMetres/111195.0
        val dx=dy/cos(Math.toRadians(p.lat)).coerceAtLeast(0.1)
        val s=p.lat-dy; val w=p.lon-dx; val n=p.lat+dy; val e=p.lon+dx
        val query="[out:json][timeout:15];way[\"highway\"~\"^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|living_street|service|road|motorway_link|trunk_link|primary_link|secondary_link|tertiary_link|track)$\"]($s,$w,$n,$e);out tags geom;"
        // Regional fallback is deliberately limited to the contiguous United States and Canada.
        val available = if (s >= 24.0 && n <= 70.0 && w >= -141.0 && e <= -52.0)
            listOf(primary, northAmerica) else listOf(primary)
        val endpoints = available.sortedBy { if (it == lastSuccessfulEndpoint) 0 else 1 }
        var failure: Exception? = null
        for (endpoint in endpoints) {
            if (Thread.currentThread().isInterrupted || !stillNeeded()) throw InterruptedException("Speed-limit query no longer needed")
            val started = android.os.SystemClock.elapsedRealtime()
            val server = URL(endpoint).host
            var responseBytes = 0L
            DiagnosticLog.event("SPEED_LIMIT_QUERY_ATTEMPT", "id=$queryId server=$server method=POST radiusMetres=$radiusMetres")
            try {
                // Form-encoded POST avoids long URL filtering by intermediary networks.
                val body = ("data=" + URLEncoder.encode(query, "UTF-8")).toByteArray(Charsets.UTF_8)
                val c=URL(endpoint).openConnection() as HttpURLConnection
                try {
                    c.requestMethod="POST"
                    c.doOutput=true
                    c.setFixedLengthStreamingMode(body.size)
                    c.setRequestProperty("Content-Type","application/x-www-form-urlencoded; charset=UTF-8")
                    c.instanceFollowRedirects=false
                    c.connectTimeout=15000
                    c.readTimeout=15000
                    c.setRequestProperty("Accept","application/json")
                    c.setRequestProperty("User-Agent","V-Sport Gauges (RACMan2527/V-Sport-Gauges)")
                    c.outputStream.use { it.write(body) }
                    val status = c.responseCode
                    if (status == 429 || status == 503) {
                        DiagnosticLog.event("SPEED_LIMIT_QUERY_THROTTLE", "id=$queryId server=$server status=$status retryAfter=${c.getHeaderField("Retry-After") ?: "-"}")
                        throw ThrottledException()
                    }
                    if (status != 200) {
                        val excerpt = runCatching { c.errorStream?.bufferedReader()?.use { reader ->
                            val chars = CharArray(512)
                            val count = reader.read(chars)
                            if (count > 0) responseExcerpt(String(chars, 0, count)) else "-"
                        } }.getOrNull() ?: "-"
                        DiagnosticLog.event("SPEED_LIMIT_HTTP_ERROR", "id=$queryId server=$server status=$status contentType=${c.contentType ?: "-"} excerpt=$excerpt")
                        error("Overpass HTTP "+status)
                    }
                    val response=c.inputStream.bufferedReader().use { reader ->
                        val result=StringBuilder()
                        val buffer=CharArray(8192)
                        while (true) {
                            if (!stillNeeded()) throw InterruptedException("Speed-limit query no longer needed")
                            val count=reader.read(buffer)
                            if (count<0) break
                            if (result.length+count>16_000_000) error("Overpass response too large")
                            result.append(buffer,0,count)
                        }
                        result.toString()
                    }
                    responseBytes = response.toByteArray(Charsets.UTF_8).size.toLong()
                    if (!response.trimStart().startsWith("{")) {
                        val kind = if (response.trimStart().startsWith("<")) "xml_or_html" else "other"
                        DiagnosticLog.event("SPEED_LIMIT_HTTP_ERROR", "id=$queryId server=$server status=$status contentType=${c.contentType ?: "-"} excerpt=${responseExcerpt(response)}")
                        error("Unexpected Overpass response format=$kind contentType=${c.contentType ?: "-"}")
                    }
                    val json=JSONObject(response)
                    if (json.optString("remark").isNotBlank()) error("Incomplete Overpass response")
                    val elements=json.getJSONArray("elements")
                    val roads=ArrayList<SpeedLimitRoads.Road>()
                    for (i in 0 until elements.length()) {
                        val item=elements.getJSONObject(i)
                        val tags=item.optJSONObject("tags") ?: continue
                        val geom=item.optJSONArray("geometry") ?: continue
                        val points=ArrayList<SpeedLimitRoads.Point>()
                        for (j in 0 until geom.length()) {
                            val node=geom.getJSONObject(j)
                            points.add(SpeedLimitRoads.Point(node.getDouble("lat"),node.getDouble("lon")))
                        }
                        if (points.size<2) continue
                        fun tag(key:String)=tags.optString(key).takeIf { it.isNotBlank() }
                        val conditional=tags.keys().asSequence().any { it.startsWith("maxspeed") && (it.contains("conditional") || it.contains("variable")) }
                        val oneWay=tag("oneway") ?: if (tag("highway")=="motorway" || tag("junction")=="roundabout") "yes" else null
                        roads.add(SpeedLimitRoads.Road(item.getLong("id"),points,tag("maxspeed"),
                            tag("maxspeed:forward"),tag("maxspeed:backward"),conditional,oneWay, tag("layer")?.toIntOrNull() ?: 0, tag("bridge")?.let { it != "no" } == true, tag("tunnel")?.let { it != "no" } == true))
                    }
                    val area = Area(s,w,n,e,roads)
                    require(RoadCachePolicy.validArea(area)) { "Invalid or empty road coverage" }
                    val tagged = roads.count { it.limit != null || it.forward != null || it.backward != null }
                    val usable = roads.count { !it.conditional && listOf(it.limit,it.forward,it.backward).any { tag -> SpeedLimitRoads.parseLimit(tag) != null } }
                    DiagnosticLog.event("SPEED_LIMIT_QUERY_RESULT", "id=$queryId server=$server ok=true elapsedMs=${android.os.SystemClock.elapsedRealtime()-started} bytes=$responseBytes roads=${roads.size} tagged=$tagged usable=$usable points=${roads.sumOf { it.points.size }}")
                    lastSuccessfulEndpoint = endpoint
                    return area
                } finally { c.disconnect() }
            } catch (e: Exception) {
                DiagnosticLog.event("SPEED_LIMIT_QUERY_RESULT", "id=$queryId server=$server ok=false elapsedMs=${android.os.SystemClock.elapsedRealtime()-started} bytes=$responseBytes error=${e.javaClass.simpleName} detail=${e.message ?: "-"}")
                // Do not evade explicit throttling by immediately querying another server.
                if (e is ThrottledException || e is InterruptedException) throw e
                failure=e
            }
        }
        throw failure ?: IllegalStateException("No Overpass endpoint")
    }
}
