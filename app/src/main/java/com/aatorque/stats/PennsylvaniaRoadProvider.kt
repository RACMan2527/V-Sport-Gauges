package com.aatorque.stats

/** PennDOT roadway administration layer; preserve side indicator without inferring direction. */
internal object PennsylvaniaRoadProvider {
    val source = ArcGisRoadDownloader.Source(
        state = "PA",
        queryUrl = "https://gis.penndot.pa.gov/gis/rest/services/opendata/roadwayadmin/MapServer/0/query",
        idField = "OBJECTID", speedField = "SPEED_LIMIT", directionField = "SIDE_IND",
        where = "SPEED_LIMIT >= 1 AND SPEED_LIMIT <= 120",
        // Observed 2,350 confirmed geometry omissions in 234,967 records (3.23.16).
        // Allow up to 2% confirmed omissions; never invent geometry or relax ID checks.
        maxMissingGeometryPercent = 2, updateField = "RECORD_UPDATE"
    )

    fun normalizeSpeed(raw: String?): Int? {
        val value = raw?.trim()?.toDoubleOrNull() ?: return null
        if (!value.isFinite() || value !in 1.0..120.0 || value != value.toInt().toDouble()) return null
        return value.toInt()
    }
}
