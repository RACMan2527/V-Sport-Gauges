package com.aatorque.stats

import java.net.URLEncoder

/** Conservative GET query-string budget, below the common IIS 2048-byte default.
 * URL encoding produces ASCII, so character count is the encoded byte count.
 */
internal object ArcGisQueryLimits {
    const val MAX_QUERY_BYTES = 2000

    fun encode(parameters: Map<String, String>): String = parameters.entries.joinToString("&") {
        URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8")
    }

    fun geometryParameters(where: String, fields: String, ids: LongArray): Map<String, String> =
        mapOf("f" to "json", "where" to where, "objectIds" to ids.joinToString(","),
            "outFields" to fields, "returnGeometry" to "true", "outSR" to "4326",
            "returnZ" to "false", "returnM" to "false")
}
