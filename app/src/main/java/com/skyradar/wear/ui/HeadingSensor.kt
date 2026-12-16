package com.skyradar.wear.ui

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Which way the top of the screen points, in degrees clockwise from magnetic north, from the
 * fused rotation-vector sensor. Lying flat it is the screen's top edge; held upright (a phone in
 * front of you) it is the direction the back of the device faces. Smoothed to stop jitter.
 * Registered only while [start]ed, so it costs nothing when the north marker is off.
 */
class HeadingSensor(context: Context) : SensorEventListener {

    private val sm = context.getSystemService(SensorManager::class.java)
    private val sensor: Sensor? = sm?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        ?: sm?.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)

    /** Magnetic heading of the screen's "up", or NaN when unknown. */
    @Volatile
    var magneticHeadingDeg: Float = Float.NaN
        private set

    private var displayRotation = Surface.ROTATION_0
    private val r = FloatArray(9)
    private val out = FloatArray(9)
    private var sx = 0f
    private var cx = 0f
    private var primed = false

    fun start(rotation: Int) {
        displayRotation = rotation
        primed = false
        val s = sensor ?: return
        sm?.registerListener(this, s, SensorManager.SENSOR_DELAY_UI)
    }

    fun stop() {
        sm?.unregisterListener(this)
        magneticHeadingDeg = Float.NaN
    }

    override fun onSensorChanged(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(r, event.values)
        // Re-express the device axes in screen terms when the phone is in landscape.
        val (ax, ay) = when (displayRotation) {
            Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
            Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
            Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
            else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
        }
        SensorManager.remapCoordinateSystem(r, ax, ay, out)
        // Columns of the matrix are the screen axes in (east, north, up) world coordinates.
        val east: Float
        val north: Float
        if (abs(out[7]) < 0.7f) {
            // Screen roughly flat: use its top edge.
            east = out[1]
            north = out[4]
        } else {
            // Screen upright: use the direction the back of the device faces.
            east = -out[2]
            north = -out[5]
        }
        val h = atan2(east, north)
        val s = sin(h)
        val c = cos(h)
        if (!primed) {
            sx = s
            cx = c
            primed = true
        } else {
            sx += (s - sx) * 0.2f
            cx += (c - cx) * 0.2f
        }
        magneticHeadingDeg = ((Math.toDegrees(atan2(sx, cx).toDouble()) + 360.0) % 360.0).toFloat()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
