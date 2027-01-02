package com.aatorque.stats

/**
 * App-owned metrics. These identifiers are never sent to Torque or the ECU.
 * Values come from shared services and timestamped Native samples.
 */
object VirtualPid {
    const val PREFIX = "vs_"
    const val AFR = "VS_AFR_CALCULATED"
    const val BOOST = "VS_BOOST"
    // Retain historical identifiers for saved configurations and peak records only.
    fun retired(selection: String) = selection == PREFIX + AFR || selection == PREFIX + BOOST
    fun nativeOnly(id: String) = id == AFR || id == BOOST
    const val ROLLING_MPG = "VS_ROLLING_MPG"
    const val TRIP3_MPG_DELTA = "VS_TRIP3_MPG_DELTA"
    fun isRollingFuel(id: String) = id == ROLLING_MPG || id == TRIP3_MPG_DELTA
    const val FUEL_FLOW_AVG = "VS_FUEL_FLOW_AVG"
    const val FUEL_FLOW_DELTA = "VS_FUEL_FLOW_DELTA"
    fun isFuelComparison(id: String) = id == FUEL_FLOW_AVG || id == FUEL_FLOW_DELTA
    const val SPEED_LIMIT_DELTA = "VS_SPEED_LIMIT_DELTA"
    fun isSpeedLimitDelta(selection: String) = selection == PREFIX + SPEED_LIMIT_DELTA
    data class Definition(val id: String, val name: String, val unit: String, val maximum: Int, val minimum: Int = 0)
    val definitions = listOf(
        Definition("VS_DAILY_DISTANCE", "Daily Distance", "km", 1000),
        Definition("VS_DAILY_TIME", "Daily Drive Time", "s", 86400),
        Definition("VS_DAILY_MPG", "Daily MPG", "MPG", 100),
        Definition("VS_DAILY_GALLONS", "Daily Fuel Used", "gal", 100),
        Definition("VS_TRIP3_DISTANCE", "Trip 3 Distance", "km", 1000000),
        Definition("VS_TRIP3_TIME", "Trip 3 Drive Time", "s", 100000000),
        Definition("VS_TRIP3_MPG", "Trip 3 MPG", "MPG", 100),
        Definition("VS_TRIP3_GALLONS", "Trip 3 Fuel Used", "gal", 100000),
        Definition("VS_DAILY_AVG_SPEED", "Daily Average Speed", "mph", 120),
        Definition("VS_TRIP3_AVG_SPEED", "Trip 3 Average Speed", "mph", 120),
        Definition("VS_TANK_AVG_SPEED", "Tank Average Speed", "mph", 120),
        Definition(ROLLING_MPG, "Rolling MPG (60s)", "MPG", 40),
        Definition(TRIP3_MPG_DELTA, "Trip 3 Efficiency Delta", "MPG", 15, -15),
        Definition(FUEL_FLOW_AVG, "Fuel Flow Average", "L/h", 303),
        Definition(FUEL_FLOW_DELTA, "Fuel Flow Delta", "L/h", 19, -19),
        Definition(SPEED_LIMIT_DELTA, "Speed Limit Delta", "mph", 30, -70)
    ) + TireLincPids.definitions + LevelMatePids.definitions
    fun find(selection: String): Definition? =
        definitions.firstOrNull { selection == PREFIX + it.id }
}
