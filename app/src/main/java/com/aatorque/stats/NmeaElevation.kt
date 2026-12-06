package com.aatorque.stats

/** GGA orthometric altitude, as supplied by the existing GNSS receiver. */
object NmeaElevation {
    data class Fix(val mslMetres: Double, val geoidMetres: Double?)
    @JvmStatic fun isGga(message: String): Boolean = message.startsWith("$") && message.length > 6 &&
        message.substring(3,6) == "GGA" && message[6] == ','
    @JvmStatic fun parse(message: String): Fix? {
        val line = message.trim()
        if (!isGga(line)) return null
        val star = line.indexOf('*')
        if (star < 0 || star + 3 != line.length) return null
        val expected = line.substring(star+1).toIntOrNull(16) ?: return null
        var checksum = 0
        for (i in 1 until star) checksum = checksum xor line[i].code
        if (checksum != expected) return null
        val f = line.substring(0,star).split(',')
        if (f.size < 13 || f[6].toIntOrNull() !in listOf(1,2,4,5) || f[10] != "M") return null
        val altitude = f[9].toDoubleOrNull()?.takeIf { it.isFinite() } ?: return null
        val separation = if (f[12] == "M") f[11].toDoubleOrNull()?.takeIf { it.isFinite() } else null
        return Fix(altitude, separation)
    }
}
