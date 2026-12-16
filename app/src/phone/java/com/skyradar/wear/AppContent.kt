package com.skyradar.wear

import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import com.skyradar.wear.phone.PhoneRadarScreen

/** Phone flavor: draw behind transparent bars, with light icons on the black scope. */
fun ComponentActivity.configureWindow() {
    enableEdgeToEdge(
        statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
    )
}

@Composable
fun AppContent(vm: RadarViewModel) {
    PhoneRadarScreen(vm)
}
