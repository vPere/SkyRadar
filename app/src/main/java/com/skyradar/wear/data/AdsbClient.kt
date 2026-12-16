package com.skyradar.wear.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Live aircraft around a point, from the free community ADS-B networks.
 * Both speak the readsb "v2" JSON format and need no API key:
 *  - adsb.lol  (primary)   https://api.adsb.lol/v2/point/{lat}/{lon}/{nm}
 *  - adsb.fi   (fallback)  https://opendata.adsb.fi/api/v2/lat/{lat}/lon/{lon}/dist/{nm}
 * Whichever answered last is tried first next time.
 */
class AdsbClient {

    enum class Source(val label: String) {
        ADSB_LOL("ADSB.LOL"),
        ADSB_FI("ADSB.FI"),
    }

    class Result(val aircraft: List<Aircraft>, val source: Source)

    @Volatile
    private var preferred = Source.ADSB_LOL

    suspend fun fetch(lat: Double, lon: Double, radiusNm: Int): Result = withContext(Dispatchers.IO) {
        val order = if (preferred == Source.ADSB_LOL) {
            listOf(Source.ADSB_LOL, Source.ADSB_FI)
        } else {
            listOf(Source.ADSB_FI, Source.ADSB_LOL)
        }
        var lastError: Exception? = null
        for (source in order) {
            try {
                val body = httpGet(url(source, lat, lon, radiusNm.coerceIn(1, MAX_RADIUS_NM)))
                val aircraft = parse(body)
                preferred = source
                return@withContext Result(aircraft, source)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw lastError ?: IOException("no data source answered")
    }

    private fun url(source: Source, lat: Double, lon: Double, radiusNm: Int): String {
        val la = String.format(Locale.US, "%.4f", lat)
        val lo = String.format(Locale.US, "%.4f", lon)
        return when (source) {
            Source.ADSB_LOL -> "https://api.adsb.lol/v2/point/$la/$lo/$radiusNm"
            Source.ADSB_FI -> "https://opendata.adsb.fi/api/v2/lat/$la/lon/$lo/dist/$radiusNm"
        }
    }

    private fun httpGet(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8_000
        conn.readTimeout = 12_000
        conn.setRequestProperty("User-Agent", "SkyRadar-WearOS/1.0")
        conn.setRequestProperty("Accept", "application/json")
        try {
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        /** Both APIs cap the query radius at 250 NM. */
        const val MAX_RADIUS_NM = 250

        /** Positions older than this are dropped rather than plotted. */
        private const val MAX_POSITION_AGE_SEC = 60.0

        fun parse(body: String): List<Aircraft> {
            val root = JSONObject(body)
            // adsb.lol calls the list "ac", adsb.fi calls it "aircraft".
            val arr = root.optJSONArray("ac") ?: root.optJSONArray("aircraft") ?: return emptyList()
            val out = ArrayList<Aircraft>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val lat = num(o, "lat") ?: continue
                val lon = num(o, "lon") ?: continue
                val hex = str(o, "hex")?.removePrefix("~") ?: continue
                val posAge = num(o, "seen_pos") ?: num(o, "seen") ?: 0.0
                if (posAge > MAX_POSITION_AGE_SEC) continue

                // alt_baro is a number, or the string "ground".
                val altRaw = o.opt("alt_baro")
                val onGround = altRaw is String && altRaw.equals("ground", ignoreCase = true)
                val altitude = when {
                    onGround -> null
                    altRaw is Number -> altRaw.toInt()
                    else -> num(o, "alt_geom")?.toInt()
                }

                val squawk = str(o, "squawk")
                val emergencyField = str(o, "emergency")
                val emergency = squawk == "7500" || squawk == "7600" || squawk == "7700" ||
                    (emergencyField != null && emergencyField != "none")
                // dbFlags bit 0 marks military airframes; the field is absent when 0.
                val military = ((num(o, "dbFlags")?.toInt() ?: 0) and 1) != 0

                out += Aircraft(
                    hex = hex.lowercase(Locale.US),
                    flight = str(o, "flight"),
                    registration = str(o, "r"),
                    typeCode = str(o, "t"),
                    typeDesc = str(o, "desc"),
                    lat = lat,
                    lon = lon,
                    altitudeFt = altitude,
                    onGround = onGround,
                    groundSpeedKt = num(o, "gs"),
                    trackDeg = num(o, "track") ?: num(o, "true_heading") ?: num(o, "mag_heading"),
                    verticalRateFpm = (num(o, "baro_rate") ?: num(o, "geom_rate"))?.toInt(),
                    squawk = squawk,
                    military = military,
                    emergency = emergency,
                    positionAgeSec = posAge,
                    category = str(o, "category"),
                )
            }
            return out
        }

        private fun num(o: JSONObject, key: String): Double? {
            val v = o.opt(key)
            return if (v is Number) v.toDouble().takeIf { !it.isNaN() } else null
        }

        private fun str(o: JSONObject, key: String): String? {
            val v = o.opt(key)
            if (v == null || v == JSONObject.NULL) return null
            return v.toString().trim().ifEmpty { null }
        }
    }
}
