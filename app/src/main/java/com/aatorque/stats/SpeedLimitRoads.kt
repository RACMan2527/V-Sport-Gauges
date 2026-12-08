package com.aatorque.stats

import kotlin.math.*

/** Geometry and explicitly tagged limits only; no road-class speed assumptions. */
internal object SpeedLimitRoads {
    data class Point(val lat: Double, val lon: Double)
    data class Road(val id: Long, val points: List<Point>, val limit: String?,
        val forward: String?, val backward: String?, val conditional: Boolean, val oneWay: String?, val layer: Int = 0, val bridge: Boolean = false, val tunnel: Boolean = false)
    data class Match(val id: Long, val mph: Double?, val snapped: Point? = null, val heading: Double? = null)
    private const val METRES = 111195.0
    fun distance(a: Point, b: Point): Double =
        hypot((a.lat-b.lat)*METRES, (a.lon-b.lon)*METRES*cos(Math.toRadians((a.lat+b.lat)/2)))
    fun parseLimit(raw: String?): Double? {
        val m = Regex("^([0-9]+(?:\\.[0-9]+)?)\\s*(mph|km/h|kmh|kph)?$", RegexOption.IGNORE_CASE)
            .matchEntire(raw?.trim() ?: return null) ?: return null
        val v = m.groupValues[1].toDoubleOrNull() ?: return null
        val mph = if (m.groupValues[2].equals("mph", true)) v else v / 1.609344
        return mph.takeIf { it.isFinite() && it > 0 && it <= 120 }
    }
    fun match(point: Point, accuracy: Double, bearing: Double?, roads: List<Road>, previousId: Long? = null): Match? {
        if (!accuracy.isFinite() || accuracy > 20 || accuracy < 0) return null
        data class Candidate(val id: Long, val distance: Double, val score: Double, val mph: Double?, val snapped: Point, val heading: Double)
        val candidates = mutableListOf<Candidate>()
        val previous = roads.firstOrNull { it.id == previousId }
        val lonScale = METRES * cos(Math.toRadians(point.lat))
        for (road in roads) {
            var best: Candidate? = null
            for ((a,b) in road.points.zipWithNext()) {
                val ax=(a.lon-point.lon)*lonScale; val ay=(a.lat-point.lat)*METRES
                val dx=(b.lon-a.lon)*lonScale; val dy=(b.lat-a.lat)*METRES
                val len=dx*dx+dy*dy
                if (len < 0.01) continue
                val t=(-(ax*dx+ay*dy)/len).coerceIn(0.0,1.0)
                val d=hypot(ax+t*dx,ay+t*dy)
                if (d > max(12.0, accuracy+5.0)) continue
                val heading=(Math.toDegrees(atan2(dx,dy))+360)%360
                val angle=bearing?.let { abs((it-heading+540)%360-180) }
                val forward=angle?.let { it<=90 }
                if (angle != null && min(angle,180-angle)>45) continue
                if (forward == false && road.oneWay in listOf("yes","1","true")) continue
                if (forward == true && road.oneWay == "-1") continue
                val limit=if (road.conditional) null else when(forward) {
                    true -> parseLimit(road.forward ?: road.limit)
                    false -> parseLimit(road.backward ?: road.limit)
                    null -> {
                        val f=parseLimit(road.forward ?: road.limit)
                        val back=parseLimit(road.backward ?: road.limit)
                        if (f==back) f else null
                    }
                }
                // Prefer continuity only when geometry and heading independently qualify.
                val connected = previous != null && (road.id == previous.id ||
                    listOf(road.points.first(),road.points.last()).any { end ->
                        distance(end,previous.points.first()) < 2.0 || distance(end,previous.points.last()) < 2.0
                    })
                val layerConflict = previous != null && !connected &&
                    (road.layer != previous.layer || road.bridge != previous.bridge || road.tunnel != previous.tunnel)
                val score=d+(angle?.let { min(it,180-it)/5 } ?: 0.0) -
                    (if (connected) 3.0 else 0.0) + (if (layerConflict) 3.0 else 0.0)
                val c=Candidate(road.id,d,score,limit, Point(point.lat+(ay+t*dy)/METRES,
                    point.lon+(ax+t*dx)/lonScale), heading)
                if (best==null || c.score<best.score) best=c
            }
            best?.let { candidates.add(it) }
        }
        val sorted=candidates.sortedBy { it.score }
        val first=sorted.firstOrNull() ?: return null
        // Nearby alternatives with different or unknown limits make the result unsafe.
        if (sorted.drop(1).any { it.score-first.score < max(5.0,accuracy/2) && it.mph!=first.mph }) return null
        return Match(first.id,first.mph,first.snapped,first.heading)
    }
}
