package com.skyradar.wear

import android.app.Application
import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.skyradar.wear.data.AdsbClient
import com.skyradar.wear.data.Aircraft
import com.skyradar.wear.data.AirportDb
import com.skyradar.wear.data.FlightRoute
import com.skyradar.wear.data.RouteClient
import com.skyradar.wear.geo.LatLon
import com.skyradar.wear.geo.rangeBearing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.ceil
import kotlin.math.min

/** Selectable scope ranges. Both scales have the same number of steps. */
val RANGE_STEPS_NM = intArrayOf(5, 10, 20, 40, 80, 160, 250)
val RANGE_STEPS_KM = intArrayOf(10, 20, 40, 80, 160, 300, 400)
const val DEFAULT_RANGE_INDEX = 3

enum class Link { STANDBY, LIVE, LOST }

/** Route lookup state for one callsign. */
sealed interface RouteInfo {
    data object Loading : RouteInfo
    data object Unknown : RouteInfo
    /** Network error: not cached, retried on the next selection. */
    data object Failed : RouteInfo
    data class Found(val route: FlightRoute) : RouteInfo
}

/** Immutable view of one track handed to the renderer. Times are SystemClock.elapsedRealtime(). */
class TrackSnapshot(
    val ac: Aircraft,
    val fetchedAt: Long,
    val firstSeen: Long,
    val history: List<LatLon>,
    val altLabelFt: String,
    val altLabelM: String,
)

data class RadarState(
    val center: LatLon? = null,
    val rangeIndex: Int = DEFAULT_RANGE_INDEX,
    val tracks: List<TrackSnapshot> = emptyList(),
    val link: Link = Link.STANDBY,
    val source: String? = null,
    val selectedHex: String? = null,
    val showLabels: Boolean = true,
    val altMeters: Boolean = false,
    val speedKmh: Boolean = false,
    val distKm: Boolean = true,
    /** Show a white marker on the bezel pointing to real north (from the device compass). */
    val showNorth: Boolean = false,
    val menuOpen: Boolean = false,
    val locationDenied: Boolean = false,
    val routes: Map<String, RouteInfo> = emptyMap(),
    val airports: AirportDb? = null,
) {
    /** The range as shown, in [rangeUnit]. */
    val rangeValue: Int get() = if (distKm) RANGE_STEPS_KM[rangeIndex] else RANGE_STEPS_NM[rangeIndex]
    val rangeUnit: String get() = if (distKm) "KM" else "NM"

    /** The range in nautical miles: all geometry and API queries work in NM. */
    val rangeNm: Double get() = if (distKm) rangeValue / Units.NM_TO_KM else rangeValue.toDouble()

    /** Changes whenever the scope's scale changes (step or unit). */
    val rangeKey: Int get() = rangeIndex * 2 + if (distKm) 1 else 0

    val selected: TrackSnapshot? get() = selectedHex?.let { h -> tracks.firstOrNull { it.ac.hex == h } }

    fun routeFor(a: Aircraft): RouteInfo? = a.flight?.let { routes[it] }
}

class RadarViewModel(app: Application) : AndroidViewModel(app) {

    private class MutableTrack(var ac: Aircraft, var fetchedAt: Long, val firstSeen: Long) {
        val history = ArrayDeque<LatLon>()
        var lastHistoryAt = firstSeen
    }

    private val prefs = app.getSharedPreferences("radar", Context.MODE_PRIVATE)
    private val client = AdsbClient()
    private val routeClient = RouteClient()
    private val tracks = HashMap<String, MutableTrack>()
    private val refreshNow = Channel<Unit>(Channel.CONFLATED)
    private val scratch = DoubleArray(2)

    private val _state = MutableStateFlow(
        RadarState(
            center = loadSavedCenter(),
            rangeIndex = prefs.getInt(KEY_RANGE, DEFAULT_RANGE_INDEX).coerceIn(0, RANGE_STEPS_NM.lastIndex),
            showLabels = prefs.getBoolean(KEY_LABELS, true),
            altMeters = prefs.getBoolean(KEY_ALT_METERS, false),
            speedKmh = prefs.getBoolean(KEY_SPEED_KMH, false),
            distKm = prefs.getBoolean(KEY_DIST_KM, true),
            showNorth = prefs.getBoolean(KEY_NORTH, false),
        )
    )
    val state: StateFlow<RadarState> = _state.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val db = runCatching { AirportDb.load(getApplication<Application>().assets) }.getOrNull()
            if (db != null) _state.update { it.copy(airports = db) }
        }
    }

    fun onLocation(lat: Double, lon: Double) {
        val old = _state.value.center
        if (old != null) {
            rangeBearing(old.lat, old.lon, lat, lon, scratch)
            if (scratch[0] < 0.25) return // ignore GPS jitter
        }
        _state.update { it.copy(center = LatLon(lat, lon), locationDenied = false) }
        prefs.edit()
            .putString(KEY_LAT, lat.toString())
            .putString(KEY_LON, lon.toString())
            .apply()
        refreshNow.trySend(Unit)
    }

    fun onLocationDenied() {
        _state.update { it.copy(locationDenied = true) }
    }

    /** Positive = zoom out (larger range). Returns false at either end of the scale. */
    fun zoom(delta: Int): Boolean {
        val cur = _state.value.rangeIndex
        val next = (cur + delta).coerceIn(0, RANGE_STEPS_NM.lastIndex)
        setRange(next)
        return next != cur
    }

    /** Tap on the range readout: step outwards, wrapping back to the smallest range. */
    fun cycleRange() {
        setRange((_state.value.rangeIndex + 1) % RANGE_STEPS_NM.size)
    }

    private fun setRange(index: Int) {
        val cur = _state.value.rangeIndex
        if (index == cur) return
        _state.update { it.copy(rangeIndex = index) }
        prefs.edit().putInt(KEY_RANGE, index).apply()
        // A wider scope needs a wider query; a narrower one already has the data.
        if (index > cur) refreshNow.trySend(Unit)
    }

    fun toggleLabels() {
        val next = !_state.value.showLabels
        _state.update { it.copy(showLabels = next) }
        prefs.edit().putBoolean(KEY_LABELS, next).apply()
    }

    fun toggleAltitudeUnits() {
        val next = !_state.value.altMeters
        _state.update { it.copy(altMeters = next) }
        prefs.edit().putBoolean(KEY_ALT_METERS, next).apply()
    }

    fun toggleSpeedUnits() {
        val next = !_state.value.speedKmh
        _state.update { it.copy(speedKmh = next) }
        prefs.edit().putBoolean(KEY_SPEED_KMH, next).apply()
    }

    fun toggleDistanceUnits() {
        val before = _state.value.rangeNm
        val next = !_state.value.distKm
        _state.update { it.copy(distKm = next) }
        prefs.edit().putBoolean(KEY_DIST_KM, next).apply()
        if (_state.value.rangeNm > before) refreshNow.trySend(Unit)
    }

    fun toggleNorth() {
        val next = !_state.value.showNorth
        _state.update { it.copy(showNorth = next) }
        prefs.edit().putBoolean(KEY_NORTH, next).apply()
    }

    fun openMenu() {
        _state.update { it.copy(menuOpen = true) }
    }

    fun closeMenu() {
        _state.update { it.copy(menuOpen = false) }
    }

    fun select(hex: String?) {
        _state.update { it.copy(selectedHex = hex) }
        // Ground stations have no flight route to look up.
        _state.value.selected?.ac?.takeIf { !it.isGroundStation }?.flight?.let(::requestRoute)
    }

    /** Looks up origin/destination once per callsign; failures are retried on the next selection. */
    private fun requestRoute(flight: String) {
        val existing = _state.value.routes[flight]
        if (existing != null && existing != RouteInfo.Failed) return
        _state.update { it.copy(routes = it.routes + (flight to RouteInfo.Loading)) }
        viewModelScope.launch {
            val info = try {
                routeClient.lookup(flight)?.let { RouteInfo.Found(it) } ?: RouteInfo.Unknown
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                RouteInfo.Failed
            }
            _state.update { it.copy(routes = it.routes + (flight to info)) }
        }
    }

    /** Polls the feed until cancelled. Run it only while the screen is visible. */
    suspend fun pollLoop() {
        while (true) {
            val s = _state.value
            val center = s.center
            if (center == null) {
                withTimeoutOrNull(2_000) { refreshNow.receive() }
                continue
            }
            val radius = min(AdsbClient.MAX_RADIUS_NM, ceil(s.rangeNm * 1.3).toInt())
            try {
                val result = client.fetch(center.lat, center.lon, radius)
                // Tower / site-monitor beacons aren't aircraft: leave them out entirely.
                val aircraft = result.aircraft.filterNot { it.isGroundStation }
                val snapshot = merge(aircraft, SystemClock.elapsedRealtime())
                _state.update { st ->
                    st.copy(
                        tracks = snapshot,
                        link = Link.LIVE,
                        source = result.source.label,
                        selectedHex = st.selectedHex?.takeIf { hex -> snapshot.any { it.ac.hex == hex } },
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update { it.copy(link = Link.LOST) }
            }
            val interval = if (s.rangeNm >= 150) 10_000L else 5_000L
            withTimeoutOrNull(interval) { refreshNow.receive() }
        }
    }

    private fun merge(list: List<Aircraft>, now: Long): List<TrackSnapshot> {
        val seen = HashSet<String>(list.size * 2)
        for (a in list) {
            seen += a.hex
            val t = tracks[a.hex]
            if (t == null) {
                tracks[a.hex] = MutableTrack(a, now, now)
                continue
            }
            // Leave a history dot behind every ~12 s, like the trail on an ATC scope.
            if (now - t.lastHistoryAt >= HISTORY_INTERVAL_MS) {
                rangeBearing(t.ac.lat, t.ac.lon, a.lat, a.lon, scratch)
                if (scratch[0] > 0.05) {
                    t.history.addLast(LatLon(t.ac.lat, t.ac.lon))
                    while (t.history.size > HISTORY_MAX) t.history.removeFirst()
                }
                t.lastHistoryAt = now
            }
            t.ac = a
            t.fetchedAt = now
        }
        // Contacts missing from the reply coast for a while before they're dropped.
        tracks.values.removeAll { it.ac.hex !in seen && now - it.fetchedAt > DROP_AFTER_MS }
        return tracks.values.map { t ->
            TrackSnapshot(
                t.ac, t.fetchedAt, t.firstSeen, t.history.toList(),
                Units.altLabel(t.ac, meters = false), Units.altLabel(t.ac, meters = true),
            )
        }
    }

    private fun loadSavedCenter(): LatLon? {
        val lat = prefs.getString(KEY_LAT, null)?.toDoubleOrNull() ?: return null
        val lon = prefs.getString(KEY_LON, null)?.toDoubleOrNull() ?: return null
        return LatLon(lat, lon)
    }

    companion object {
        private const val KEY_LAT = "lat"
        private const val KEY_LON = "lon"
        private const val KEY_RANGE = "range"
        private const val KEY_LABELS = "labels"
        private const val KEY_ALT_METERS = "alt_m"
        private const val KEY_SPEED_KMH = "spd_kmh"
        private const val KEY_DIST_KM = "dist_km"
        private const val KEY_NORTH = "north"
        private const val HISTORY_INTERVAL_MS = 12_000L
        private const val HISTORY_MAX = 6
        private const val DROP_AFTER_MS = 30_000L
    }
}
