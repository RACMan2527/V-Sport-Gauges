package com.aatorque.stats

/** PennDOT roadway administration layer; preserve side indicator without inferring direction. */
internal object PennsylvaniaRoadProvider {
    val source = ArcGisRoadDownloader.Source(
        state = "PA",
        queryUrl = "https://gis.penndot.gov/arcgis/rest/services/opendata/roadwayadmin/MapServer/0/query",
        idField = "OBJECTID", speedField = "SPEED_LIMIT", directionField = "SIDE_IND",
        where = "SPEED_LIMIT >= 1 AND SPEED_LIMIT <= 120"
    )

    fun normalizeSpeed(raw: String?): Int? {
        val value = raw?.trim()?.toDoubleOrNull() ?: return null
        if (!value.isFinite() || value !in 1.0..120.0 || value != value.toInt().toDouble()) return null
        return value.toInt()
    }
}
