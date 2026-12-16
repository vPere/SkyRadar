package com.skyradar.wear.geo

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

const val EARTH_RADIUS_NM = 3440.065

data class LatLon(val lat: Double, val lon: Double)

/**
 * Great-circle range (NM) and initial true bearing (degrees, 0..360) from one point to another.
 * Written into [out] as [range, bearing] so the per-frame render loop allocates nothing.
 * Range + bearing from the scope centre is exactly what a PPI radar plots (azimuthal equidistant).
 */
fun rangeBearing(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, out: DoubleArray) {
    val p1 = Math.toRadians(fromLat)
    val p2 = Math.toRadians(toLat)
    val dp = p2 - p1
    val dl = Math.toRadians(toLon - fromLon)
    val sdp = sin(dp / 2)
    val sdl = sin(dl / 2)
    val a = sdp * sdp + cos(p1) * cos(p2) * sdl * sdl
    out[0] = 2 * EARTH_RADIUS_NM * asin(min(1.0, sqrt(a)))
    val y = sin(dl) * cos(p2)
    val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
    out[1] = (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
}

/**
 * Moves a position along a ground track for [seconds] at [groundSpeedKt].
 * Flat-earth step: accurate to well under a pixel for the < 1 minute we extrapolate.
 */
fun deadReckon(
    lat: Double,
    lon: Double,
    groundSpeedKt: Double,
    trackDeg: Double,
    seconds: Double,
    out: DoubleArray,
) {
    val distNm = groundSpeedKt * seconds / 3600.0
    val t = Math.toRadians(trackDeg)
    val cosLat = cos(Math.toRadians(lat)).coerceAtLeast(0.01)
    out[0] = lat + distNm * cos(t) / 60.0
    out[1] = lon + distNm * sin(t) / (60.0 * cosLat)
}
