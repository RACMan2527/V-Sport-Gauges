package com.aatorque.stats

/** DelDOT production speed-limit layer. Direction is preserved raw for later matching. */
internal object DelawareRoadProvider {
    val source = ArcGisRoadDownloader.Source(
        state = "DE",
        queryUrl = "https://enterprise.firstmap.delaware.gov/arcgis/rest/services/Transportation/DE_Roadways_Main/MapServer/15/query",
        idField = "OBJECTID", speedField = "SPEED_LIMIT", directionField = "DIR_FLAG", updateField = "UPDT"
    )

    fun normalizeSpeed(raw: String?): Int? =
        raw?.trim()?.toIntOrNull()?.takeIf { it in 1..120 }
}
