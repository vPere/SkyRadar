package com.skyradar.wear

import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import com.skyradar.wear.ui.RadarScreen

/** Watch flavor: the round scope fills the screen; the crown zooms. */
fun ComponentActivity.configureWindow() = Unit

@Composable
fun AppContent(vm: RadarViewModel) {
    RadarScreen(vm)
}
