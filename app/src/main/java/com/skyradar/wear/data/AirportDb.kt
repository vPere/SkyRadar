package com.skyradar.wear.data

import android.content.res.AssetManager

/**
 * Airports drawn on the scope, from the bundled assets/airports.csv: OurAirports (public domain)
 * large and medium airports with scheduled service and an IATA code. Large airports come first.
 */
class AirportDb(
    val code: Array<String>,
    val lat: DoubleArray,
    val lon: DoubleArray,
    val large: BooleanArray,
) {
    val size: Int get() = code.size

    companion object {
        fun load(assets: AssetManager): AirportDb {
            val codes = ArrayList<String>(3400)
            val lats = ArrayList<Double>(3400)
            val lons = ArrayList<Double>(3400)
            val larges = ArrayList<Boolean>(3400)
            assets.open("airports.csv").bufferedReader().useLines { lines ->
                for (l in lines) {
                    if (l.isBlank() || l.startsWith("#")) continue
                    val p = l.split(',')
                    if (p.size < 4) continue
                    val la = p[1].toDoubleOrNull() ?: continue
                    val lo = p[2].toDoubleOrNull() ?: continue
                    codes += p[0]
                    lats += la
                    lons += lo
                    larges += p[3] == "L"
                }
            }
            return AirportDb(
                codes.toTypedArray(),
                lats.toDoubleArray(),
                lons.toDoubleArray(),
                larges.toBooleanArray(),
            )
        }
    }
}
