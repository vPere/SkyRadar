package com.skyradar.wear

import com.skyradar.wear.data.Aircraft
import com.skyradar.wear.data.FlightRoute
import com.skyradar.wear.geo.rangeBearing
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/** Unit conversion and formatting shared by the watch scope and the phone screen. */
object Units {
    const val NM_TO_KM = 1.852
    const val KT_TO_KMH = 1.852
    const val FPM_TO_MPS = 0.00508

    fun feetToMeters(ft: Int): Double = ft * 0.3048

    private fun metersRounded(ft: Int): Int = (feetToMeters(ft) / 10.0).roundToInt() * 10

    /** "37000FT", "11280M", "GND" or "---". */
    fun altitude(a: Aircraft, meters: Boolean): String {
        val ft = a.altitudeFt
        return when {
            a.onGround -> "GND"
            ft == null -> "---"
            meters -> "${metersRounded(ft)}M"
            else -> "${ft}FT"
        }
    }

    /** "↑1280FPM" / "↓6.5M/S", or "" when roughly level. */
    fun verticalRate(vr: Int?, meters: Boolean): String {
        if (vr == null || abs(vr) <= 100) return ""
        val arrow = if (vr > 0) "↑" else "↓"
        return if (meters) {
            String.format(Locale.US, "%s%.1fM/S", arrow, abs(vr) * FPM_TO_MPS)
        } else {
            "$arrow${abs(vr)}FPM"
        }
    }

    /** "493KT" / "913KM/H" / "---". */
    fun speed(gsKt: Double?, kmh: Boolean): String = when {
        gsKt == null -> "---"
        kmh -> String.format(Locale.US, "%.0fKM/H", gsKt * KT_TO_KMH)
        else -> String.format(Locale.US, "%.0fKT", gsKt)
    }

    /** "24.3NM" / "45.0KM". */
    fun distance(nm: Double, km: Boolean): String =
        if (km) String.format(Locale.US, "%.1fKM", nm * NM_TO_KM) else String.format(Locale.US, "%.1fNM", nm)

    fun degrees(deg: Double): String = String.format(Locale.US, "%03.0f", deg)

    /**
     * Data-block altitude plus a climb/descent arrow. Feet: ATC style in hundreds ("350↑" = FL350).
     * Metres: rounded to 10 m ("10670↑").
     */
    fun altLabel(a: Aircraft, meters: Boolean): String {
        if (a.onGround) return "GND"
        val alt = a.altitudeFt ?: return "---"
        val vr = a.verticalRateFpm ?: 0
        val arrow = when {
            vr > 300 -> "↑"
            vr < -300 -> "↓"
            else -> ""
        }
        return if (meters) "${metersRounded(alt)}$arrow" else String.format(Locale.US, "%03d", (alt + 50) / 100) + arrow
    }

    /**
     * Whether a database route is consistent with where the aircraft actually is. The route source
     * only knows the callsign, so this catches reused callsigns and stale entries:
     *  - on the ground, it must be at (within 15 NM of) the origin or destination;
     *  - below 10,000 ft it is climbing out or approaching, so within 80 NM of one of them;
     *  - it must be roughly on the way: no more than 20% + 100 NM detour off the direct route;
     *  - cruising (> FL200) far from the destination, its track can't point away from it.
     * Returns true when the airports' positions are unknown (nothing to check against).
     */
    fun routeFits(route: FlightRoute, a: Aircraft): Boolean {
        val oLat = route.origin?.lat
        val oLon = route.origin?.lon
        val dLat = route.destination?.lat
        val dLon = route.destination?.lon
        if (oLat == null || oLon == null || dLat == null || dLon == null) return true
        val tmp = DoubleArray(2)
        rangeBearing(a.lat, a.lon, oLat, oLon, tmp)
        val toOrigin = tmp[0]
        rangeBearing(a.lat, a.lon, dLat, dLon, tmp)
        val toDest = tmp[0]
        val bearingToDest = tmp[1]
        rangeBearing(oLat, oLon, dLat, dLon, tmp)
        val direct = tmp[0]
        val nearest = min(toOrigin, toDest)

        if (a.onGround) return nearest < 15.0
        val alt = a.altitudeFt
        if (alt != null && alt < 10_000 && nearest > 80.0) return false
        if (toOrigin + toDest > direct * 1.2 + 100.0) return false
        val trk = a.trackDeg
        if (trk != null && alt != null && alt > 20_000 && toDest > 150.0) {
            var diff = abs(trk - bearingToDest) % 360.0
            if (diff > 180.0) diff = 360.0 - diff
            if (diff > 100.0) return false
        }
        return true
    }

    /** One-line route for the watch panel: "BGY MILAN → SVQ SEVILLA", shortened to "BGY → SVQ" if needed. */
    fun routeLine(info: RouteInfo?, maxChars: Int): String = when (info) {
        is RouteInfo.Found -> {
            val o = info.route.origin
            val d = info.route.destination
            val full = listOf(
                o?.code ?: "???", o?.city.orEmpty(), "→", d?.code ?: "???", d?.city.orEmpty(),
            ).filter { it.isNotBlank() }.joinToString(" ").uppercase(Locale.US)
            if (full.length <= maxChars) full else "${o?.code ?: "???"} → ${d?.code ?: "???"}"
        }
        RouteInfo.Loading -> "ROUTE ..."
        RouteInfo.Failed -> "ROUTE --"
        RouteInfo.Unknown, null -> "ROUTE N/A"
    }
}
