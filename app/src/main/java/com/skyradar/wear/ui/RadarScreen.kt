package com.skyradar.wear.ui

import android.hardware.GeomagneticField
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.Surface
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.skyradar.wear.RadarViewModel
import kotlinx.coroutines.awaitCancellation
import kotlin.math.abs

/** Crown/bezel travel (px) per range step. */
private const val ROTARY_STEP_PX = 48f

/** All scope text: 70% of Wear OS body text (16 sp), so it follows the system font scale. */
const val SCOPE_TEXT_SP = 11.2f

/**
 * The radar scope. [showDetails]: tapping a contact opens a full-screen data page on the scope
 * (watch); when false the host shows details elsewhere (phone) and taps just select.
 */
@Composable
fun RadarScreen(
    vm: RadarViewModel,
    modifier: Modifier = Modifier.fillMaxSize(),
    showDetails: Boolean = true,
    textSp: Float = SCOPE_TEXT_SP,
    /** Watch: long-press opens settings. Phone: settings have their own button instead. */
    menuOnLongPress: Boolean = true,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val painter = remember { RadarPainter() }
    val hits = remember { HitList() }
    val focusRequester = remember { FocusRequester() }
    val rotaryAccum = remember { FloatArray(1) }
    val view = LocalView.current
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val textPx = with(LocalDensity.current) { textSp.sp.toPx() }

    // Frame clock: reading it in the draw block redraws every vsync without recomposing.
    var frameMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) withFrameMillis { frameMs = it }
    }
    // Back closes the settings menu or the data page instead of leaving the app.
    BackHandler(enabled = state.menuOpen) { vm.closeMenu() }
    BackHandler(enabled = showDetails && !state.menuOpen && state.selectedHex != null) { vm.select(null) }

    // Crown events only reach the focused node. Take focus again on every resume, so the crown
    // keeps working after the permission dialog or after the watch wakes the app.
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            focusRequester.requestFocus()
        }
    }

    // North marker: the compass runs only while the setting is on and the app is in front.
    val heading = remember { HeadingSensor(context) }
    LaunchedEffect(state.showNorth, lifecycleOwner) {
        if (!state.showNorth) {
            heading.stop()
            return@LaunchedEffect
        }
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            heading.start(view.display?.rotation ?: Surface.ROTATION_0)
            try {
                awaitCancellation()
            } finally {
                heading.stop()
            }
        }
    }
    // The scope is true-north-up; the compass gives magnetic north. Correct by the local declination.
    val declination = remember(state.center) {
        state.center?.let {
            GeomagneticField(it.lat.toFloat(), it.lon.toFloat(), 0f, System.currentTimeMillis()).declination
        } ?: 0f
    }

    Canvas(
        modifier = modifier
            .onRotaryScrollEvent { e ->
                if (vm.state.value.menuOpen) return@onRotaryScrollEvent true
                val delta = e.verticalScrollPixels
                // Turning back the other way starts a fresh step.
                if (delta * rotaryAccum[0] < 0f) rotaryAccum[0] = 0f
                rotaryAccum[0] += delta
                if (abs(rotaryAccum[0]) >= ROTARY_STEP_PX) {
                    // Clockwise (positive) zooms in.
                    if (vm.zoom(if (rotaryAccum[0] > 0) -1 else 1)) {
                        view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                    rotaryAccum[0] = 0f
                }
                true
            }
            .focusRequester(focusRequester)
            .focusable()
            .pointerInput(showDetails, menuOnLongPress) {
                val touchRadius = 26.dp.toPx()
                // pointerInput is not restarted on recomposition, so read live state from the flow.
                detectTapGestures(
                    onTap = { p ->
                        val s = vm.state.value
                        when {
                            s.menuOpen -> when (painter.menuHit(p.x, p.y)) {
                                RadarPainter.MENU_ALTITUDE -> vm.toggleAltitudeUnits()
                                RadarPainter.MENU_SPEED -> vm.toggleSpeedUnits()
                                RadarPainter.MENU_DISTANCE -> vm.toggleDistanceUnits()
                                RadarPainter.MENU_LABELS -> vm.toggleLabels()
                                RadarPainter.MENU_NORTH -> vm.toggleNorth()
                                else -> vm.closeMenu()
                            }
                            // The data page covers the scope: any tap closes it.
                            showDetails && s.selectedHex != null -> vm.select(null)
                            painter.rangeHitRect.contains(p.x, p.y) -> vm.cycleRange()
                            else -> vm.select(hits.nearest(p.x, p.y, touchRadius))
                        }
                    },
                    onLongPress = if (menuOnLongPress) {
                        {
                            if (!vm.state.value.menuOpen) {
                                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                vm.openMenu()
                            }
                        }
                    } else {
                        null
                    },
                )
            },
    ) {
        val frame = frameMs
        // Where real north is on screen: clockwise degrees from the top (NaN = marker off / no data).
        val magnetic = heading.magneticHeadingDeg
        val northOnScreen = if (state.showNorth && !magnetic.isNaN()) {
            ((360f - (magnetic + declination)) % 360f + 360f) % 360f
        } else {
            Float.NaN
        }
        drawIntoCanvas { canvas ->
            painter.draw(
                c = canvas.nativeCanvas,
                w = size.width,
                h = size.height,
                s = state,
                now = SystemClock.elapsedRealtime(),
                frameMs = frame,
                wallNow = System.currentTimeMillis(),
                hits = hits,
                textPx = textPx,
                showDetails = showDetails,
                showHoldHint = menuOnLongPress,
                northOnScreenDeg = northOnScreen,
            )
        }
    }
}
