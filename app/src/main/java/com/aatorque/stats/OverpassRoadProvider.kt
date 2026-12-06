package com.aatorque.stats

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlin.math.cos

/** Blocking provider; call only on a dedicated network worker. */
internal class OverpassRoadProvider {
    data class Area(val south: Double, val west: Double, val north: Double, val east: Double,
                    val roads: List<SpeedLimitRoads.Road>) {
        fun contains(p: SpeedLimitRoads.Point, margin: Double = 0.0): Boolean {
            val dy=(north-south)*margin/2
            val dx=(east-west)*margin/2
            return p.lat in (south+dy)..(north-dy) && p.lon in (west+dx)..(east-dx)
        }
    }
    private val endpoints = listOf("https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter")
    fun fetch(p: SpeedLimitRoads.Point): Area {
        val dy=4828.032/111195.0
        val dx=dy/cos(Math.toRadians(p.lat)).coerceAtLeast(0.1)
        val s=p.lat-dy; val w=p.lon-dx; val n=p.lat+dy; val e=p.lon+dx
        val query="[out:json][timeout:15];way[\"highway\"~\"^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|living_street|service|road|motorway_link|trunk_link|primary_link|secondary_link|tertiary_link|track)$\"]($s,$w,$n,$e);out tags geom;"
        var failure: Exception? = null
        for (endpoint in endpoints) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            try {
                val c=URL(endpoint).openConnection() as HttpURLConnection
                try {
                    c.requestMethod="POST"
                    c.connectTimeout=15000
                    c.readTimeout=15000
                    c.doOutput=true
                    c.setRequestProperty("Content-Type","application/x-www-form-urlencoded; charset=UTF-8")
                    c.setRequestProperty("User-Agent","V-Sport Gauges Speed experimental (RACMan2527/V-Sport-Gauges)")
                    c.outputStream.use { it.write(("data="+URLEncoder.encode(query,"UTF-8")).toByteArray(Charsets.UTF_8)) }
                    if (c.responseCode != 200) error("Overpass HTTP "+c.responseCode)
                    val response=c.inputStream.bufferedReader().use { reader ->
                        val result=StringBuilder()
                        val buffer=CharArray(8192)
                        while (true) {
                            val count=reader.read(buffer)
                            if (count<0) break
                            if (result.length+count>16_000_000) error("Overpass response too large")
                            result.append(buffer,0,count)
                        }
                        result.toString()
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
                            tag("maxspeed:forward"),tag("maxspeed:backward"),conditional,oneWay))
                    }
                    return Area(s,w,n,e,roads)
                } finally { c.disconnect() }
            } catch (e: Exception) { failure=e }
        }
        throw failure ?: IllegalStateException("No Overpass endpoint")
    }
}
