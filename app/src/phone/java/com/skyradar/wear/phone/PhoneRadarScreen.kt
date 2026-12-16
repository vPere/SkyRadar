package com.skyradar.wear.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.skyradar.wear.RadarState
import com.skyradar.wear.RadarViewModel
import com.skyradar.wear.RouteInfo
import com.skyradar.wear.TrackSnapshot
import com.skyradar.wear.Units
import com.skyradar.wear.data.Aircraft
import com.skyradar.wear.data.Airport
import com.skyradar.wear.geo.rangeBearing
import com.skyradar.wear.ui.RadarScreen
import java.util.Locale

private val Green = Color(0xFF3CFF6E)
private val GreenDim = Color(0xB33CFF6E)
private val GreenFaint = Color(0x403CFF6E)
private val Amber = Color(0xFFFFB627)
private val Red = Color(0xFFFF4545)
private val Magenta = Color(0xFFE36BFF)
private val White = Color(0xFFE6FFEC)
private val PanelBg = Color(0xFF04140A)
private val Shape = RoundedCornerShape(8.dp)

private val Mono = TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)

private class Contact(val t: TrackSnapshot, val distNm: Double, val brg: Double)

/**
 * Phone layout: the scope on top (left in landscape) with its controls in the free corners
 * around the round scope (settings, range − / +). The rest of the screen is contacts: the
 * selected contact's details and the list of contacts in range, nearest first.
 */
@Composable
fun PhoneRadarScreen(vm: RadarViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .safeDrawingPadding()
    ) {
        if (maxWidth > maxHeight) {
            Row(Modifier.fillMaxSize()) {
                Scope(vm, state, Modifier.fillMaxHeight().aspectRatio(1f))
                ContactsPanel(vm, state, Modifier.weight(1f).fillMaxHeight())
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Scope(vm, state, Modifier.fillMaxWidth().aspectRatio(1f))
                ContactsPanel(vm, state, Modifier.weight(1f).fillMaxWidth())
            }
        }
    }
}

@Composable
private fun Scope(vm: RadarViewModel, state: RadarState, modifier: Modifier) {
    Box(modifier) {
        RadarScreen(
            vm,
            Modifier
                .fillMaxSize()
                // Pinch zooms the picture: spreading magnifies (smaller range).
                .pointerInput(Unit) {
                    var acc = 1f
                    detectTransformGestures { _, _, zoom, _ ->
                        acc *= zoom
                        if (acc > 1.25f) {
                            vm.zoom(-1)
                            acc = 1f
                        } else if (acc < 0.8f) {
                            vm.zoom(1)
                            acc = 1f
                        }
                    }
                },
            showDetails = false,
            menuOnLongPress = false,
        )
        // It's a range, not a zoom: + reaches further out, − pulls it in.
        CornerButton("−", Modifier.align(Alignment.BottomStart)) { vm.zoom(-1) }
        CornerButton("+", Modifier.align(Alignment.BottomEnd)) { vm.zoom(1) }
        CornerButton("SET", Modifier.align(Alignment.TopEnd), active = state.menuOpen) {
            if (state.menuOpen) vm.closeMenu() else vm.openMenu()
        }
    }
}

@Composable
private fun CornerButton(label: String, modifier: Modifier, active: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier
            .padding(10.dp)
            .size(48.dp)
            .background(if (active) Green else Color.Black, Shape)
            .border(1.dp, Green, Shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        T(label, color = if (active) Color.Black else Green, size = if (label.length > 1) 14.sp else 24.sp)
    }
}

@Composable
private fun ContactsPanel(vm: RadarViewModel, state: RadarState, modifier: Modifier) {
    val contacts = remember(state.tracks, state.center, state.rangeKey) { nearby(state) }
    val selected = state.selected
    LazyColumn(
        modifier.padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (selected != null) {
            item(key = "details") { DetailsCard(vm, state, selected) }
        }
        item(key = "header") {
            Row(Modifier.padding(top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                T("CONTACTS ${contacts.size}", Modifier.weight(1f), color = GreenDim, size = 13.sp)
                T("TAP FOR DETAILS", color = GreenFaint, size = 11.sp)
            }
        }
        items(contacts, key = { it.t.ac.hex }) { c ->
            val isSel = c.t.ac.hex == state.selectedHex
            ContactRow(c, state, isSel) { vm.select(if (isSel) null else c.t.ac.hex) }
        }
    }
}

@Composable
private fun DetailsCard(vm: RadarViewModel, state: RadarState, t: TrackSnapshot) {
    val a = t.ac
    val accent = colorFor(a)
    val dist = DoubleArray(2)
    state.center?.let { rangeBearing(it.lat, it.lon, a.lat, a.lon, dist) }
    Column(
        Modifier
            .padding(top = 8.dp)
            .fillMaxWidth()
            .background(PanelBg, Shape)
            .border(1.dp, accent, Shape)
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            T(a.callsign, Modifier.weight(1f), color = White, size = 20.sp)
            T(if (a.isGroundStation) "STN" else a.typeCode ?: "", color = accent, size = 16.sp)
        }
        if (a.isGroundStation) {
            T("GROUND STATION — NOT AN AIRCRAFT", color = accent)
            if (state.center != null) T(Units.distance(dist[0], state.distKm) + " BRG " + Units.degrees(dist[1]))
        } else {
            val route = state.routeFor(a)
            when (route) {
                is RouteInfo.Found -> {
                    // The route database only knows the callsign: flag routes that don't fit the position.
                    val fits = Units.routeFits(route.route, a)
                    AirportLine("FROM", route.route.origin, if (fits) accent else Amber)
                    AirportLine("TO  ", route.route.destination, if (fits) accent else Amber)
                    if (!fits) T("UNVERIFIED: ROUTE DOESN'T MATCH POSITION", color = Amber, size = 12.sp)
                }
                RouteInfo.Loading -> T("ROUTE …", color = GreenDim)
                RouteInfo.Failed -> T("ROUTE UNAVAILABLE (NETWORK)", color = Amber)
                RouteInfo.Unknown, null -> T("ROUTE UNKNOWN", color = GreenDim)
            }
            val airline = (route as? RouteInfo.Found)?.route?.airline
            val ident = listOfNotNull(airline ?: a.typeDesc, a.registration).joinToString(" · ")
            if (ident.isNotEmpty()) T(ident.uppercase(Locale.US), color = GreenDim)

            Row {
                T(
                    ("ALT " + Units.altitude(a, state.altMeters) + " " +
                        Units.verticalRate(a.verticalRateFpm, state.altMeters)).trim(),
                    Modifier.weight(1f),
                )
                T("GS " + Units.speed(a.groundSpeedKt, state.speedKmh))
            }
            Row {
                T("TRK " + (a.trackDeg?.let { Units.degrees(it) } ?: "---"), Modifier.weight(1f))
                if (state.center != null) T(Units.distance(dist[0], state.distKm) + " BRG " + Units.degrees(dist[1]))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            val flags = buildString {
                append("SQK ").append(a.squawk ?: "----")
                if (a.military) append("  MIL")
                if (a.emergency) append("  EMRG")
            }
            T(flags, Modifier.weight(1f), color = if (a.emergency) Amber else if (a.military) Red else GreenDim)
            T(
                "RELEASE",
                Modifier
                    .border(1.dp, GreenDim, Shape)
                    .clickable { vm.select(null) }
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                size = 12.sp,
            )
        }
    }
}

@Composable
private fun AirportLine(label: String, ap: Airport?, accent: Color) {
    Row {
        T(label, color = GreenDim)
        T(" " + (ap?.code ?: "???"), color = accent)
        val where = listOfNotNull(ap?.name, ap?.country).joinToString(", ")
        T("  $where", Modifier.weight(1f), color = White, size = 13.sp)
    }
}

@Composable
private fun ContactRow(c: Contact, state: RadarState, selected: Boolean, onClick: () -> Unit) {
    val a = c.t.ac
    val station = a.isGroundStation
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (selected) GreenFaint else Color.Transparent, RoundedCornerShape(4.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        T(a.callsign, Modifier.weight(1.35f), color = if (selected) White else colorFor(a), size = 13.sp)
        T(
            if (station) "STN" else a.typeCode ?: "",
            Modifier.weight(0.75f),
            color = if (station) Magenta else GreenDim,
            size = 13.sp,
        )
        T(if (station) "" else Units.altitude(a, state.altMeters), Modifier.weight(1.15f), size = 13.sp)
        T(if (station) "" else Units.speed(a.groundSpeedKt, state.speedKmh), Modifier.weight(1.15f), size = 13.sp)
        T(Units.distance(c.distNm, state.distKm), Modifier.weight(1.1f), size = 13.sp, align = TextAlign.End)
    }
}

@Composable
private fun T(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Green,
    size: TextUnit = 14.sp,
    align: TextAlign = TextAlign.Start,
    maxLines: Int = 1,
) {
    BasicText(
        text = text,
        modifier = modifier,
        style = Mono.copy(color = color, fontSize = size, textAlign = align),
        overflow = TextOverflow.Ellipsis,
        maxLines = maxLines,
    )
}

private fun colorFor(a: Aircraft): Color = when {
    a.isGroundStation -> Magenta
    a.emergency -> Amber
    a.military -> Red // hostile
    else -> Green
}

/** Contacts inside the current range, nearest first (from their last reported positions). */
private fun nearby(s: RadarState): List<Contact> {
    val c = s.center ?: return emptyList()
    val out = DoubleArray(2)
    return s.tracks.mapNotNull { t ->
        rangeBearing(c.lat, c.lon, t.ac.lat, t.ac.lon, out)
        if (out[0] > s.rangeNm) null else Contact(t, out[0], out[1])
    }.sortedBy { it.distNm }
}
