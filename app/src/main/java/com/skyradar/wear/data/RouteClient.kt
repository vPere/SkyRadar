package com.skyradar.wear.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

data class Airport(
    val iata: String?,
    val icao: String?,
    val name: String?,
    val city: String?,
    val country: String?,
    val lat: Double? = null,
    val lon: Double? = null,
) {
    /** IATA code when there is one ("BGY"), else ICAO ("LIME"). */
    val code: String get() = iata ?: icao ?: "???"
}

data class FlightRoute(val airline: String?, val origin: Airport?, val destination: Airport?)

/**
 * Usual origin/destination for a callsign from adsbdb.com (free, no key, crowdsourced).
 * ADS-B itself carries no route, and the database is keyed by callsign alone, so it can be wrong
 * (callsigns reused for other routes, stale entries): check it with Units.routeFits.
 * Only the callsign is sent: no position or other data leaves the device for this lookup.
 */
class RouteClient {

    /** The route, or null if adsbdb doesn't know the callsign. Throws on network errors. */
    suspend fun lookup(callsign: String): FlightRoute? = withContext(Dispatchers.IO) {
        val cs = callsign.uppercase(Locale.US).filter { it in 'A'..'Z' || it in '0'..'9' }
        if (cs.length < 3) return@withContext null
        val conn = URL("https://api.adsbdb.com/v0/callsign/$cs").openConnection() as HttpURLConnection
        conn.connectTimeout = 8_000
        conn.readTimeout = 10_000
        conn.setRequestProperty("User-Agent", "SkyRadar-WearOS/1.0")
        conn.setRequestProperty("Accept", "application/json")
        try {
            when (val code = conn.responseCode) {
                HttpURLConnection.HTTP_OK -> parse(conn.inputStream.bufferedReader().use { it.readText() })
                HttpURLConnection.HTTP_NOT_FOUND -> null // "unknown callsign"
                else -> throw IOException("HTTP $code")
            }
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        fun parse(body: String): FlightRoute? {
            // Unknown callsigns come back as {"response":"unknown callsign"}.
            val response = JSONObject(body).opt("response") as? JSONObject ?: return null
            val fr = response.optJSONObject("flightroute") ?: return null
            val origin = fr.optJSONObject("origin")?.let(::airport)
            val destination = fr.optJSONObject("destination")?.let(::airport)
            if (origin == null && destination == null) return null
            return FlightRoute(
                airline = fr.optJSONObject("airline")?.let { str(it, "name") },
                origin = origin,
                destination = destination,
            )
        }

        private fun airport(o: JSONObject) = Airport(
            iata = str(o, "iata_code"),
            icao = str(o, "icao_code"),
            name = str(o, "name"),
            city = str(o, "municipality"),
            country = str(o, "country_iso_name"),
            lat = (o.opt("latitude") as? Number)?.toDouble(),
            lon = (o.opt("longitude") as? Number)?.toDouble(),
        )

        private fun str(o: JSONObject, key: String): String? {
            val v = o.opt(key)
            if (v == null || v == JSONObject.NULL) return null
            return v.toString().trim().ifEmpty { null }
        }
    }
}
