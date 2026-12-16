package com.skyradar.wear.data

/** One ADS-B / MLAT contact as reported by the feed. */
data class Aircraft(
    val hex: String,
    val flight: String?,
    val registration: String?,
    val typeCode: String?,
    val typeDesc: String?,
    val lat: Double,
    val lon: Double,
    val altitudeFt: Int?,
    val onGround: Boolean,
    val groundSpeedKt: Double?,
    val trackDeg: Double?,
    val verticalRateFpm: Int?,
    val squawk: String?,
    val military: Boolean,
    val emergency: Boolean,
    /** How old the position already was when the feed answered (readsb `seen_pos`). */
    val positionAgeSec: Double,
    /** ADS-B emitter category, e.g. A3 (large aircraft), C0-C7 (surface vehicles, obstacles). */
    val category: String? = null,
) {
    /** What the scope prints next to the blip: callsign, else registration, else ICAO hex. */
    val callsign: String get() = flight ?: registration ?: hex.uppercase()

    /**
     * Not an aircraft: airport tower / site-monitor beacons and surface emitters. Detected by a
     * surface/obstacle emitter category (C*), the fixed test-transponder squawk 7777, the aircraft
     * database's ground-station type codes ("TWR", "GND"), or a callsign/registration like "TWR",
     * "...TOWER" or "7777X...".
     */
    val isGroundStation: Boolean
        get() {
            if (category?.startsWith("C") == true) return true
            if (squawk == "7777") return true
            val type = typeCode?.uppercase()
            if (type == "TWR" || type == "GND") return true
            for (id in arrayOf(flight, registration)) {
                val s = id?.uppercase() ?: continue
                if ("TWR" in s || "TOWER" in s || s.startsWith("7777")) return true
            }
            return false
        }
}
