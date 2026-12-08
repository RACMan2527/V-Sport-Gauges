package com.aatorque.stats

/** Maryland OneSpatial public road speed layer; raw cardinality retained without
 * inferring travel restrictions. No per-record update date is configured.
 */
internal object MarylandRoadProvider {
    val source = ArcGisRoadDownloader.Source(
        state = "MD",
        queryUrl = "https://gisportalapps.sha.maryland.gov/arcgis/rest/services/1Spatial/OneSpatial_Maryland_MDOTSHA/FeatureServer/0/query",
        idField = "OBJECTID", speedField = "SPEEDLIMIT", directionField = "CARDINALITY",
        where = "SPEEDLIMIT >= 1 AND SPEEDLIMIT <= 120"
    )
    fun normalizeSpeed(raw: String?): Int? =
        raw?.trim()?.toIntOrNull()?.takeIf { it in 1..120 }
}
