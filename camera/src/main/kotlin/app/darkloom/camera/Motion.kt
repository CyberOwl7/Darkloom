package app.darkloom.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Follows how the phone is held, from its own motion sensors. Nothing of it is stored. */
internal class Motion(context: Context) : SensorEventListener {
    private val sensors = context.getSystemService(SensorManager::class.java)
    /** Android's mix of gyroscope and gravity: quick, and free of the compass, which magnets in a case disturb. */
    private val turning = sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private val gravity = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val gyroscope = sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    /** Null until the sensors have spoken, and on a phone without them. Changes about 50 times a second. */
    var tilt by mutableStateOf<Tilt?>(null)
        private set
    val shake = Shake()

    private var rotation = 0
    private var up: Vec3? = null
    private val now = FloatArray(9)
    private var hasTurn = false
    private var origin: FloatArray? = null

    /** [rotation] is how Android turned the screen (Surface.ROTATION_*). */
    fun start(rotation: Int) {
        this.rotation = rotation
        for (sensor in listOf(turning ?: gravity, gyroscope)) {
            if (sensor != null) sensors.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        sensors.unregisterListener(this)
        tilt = null
        up = null
        hasTurn = false
        origin = null
        shake.reset()
    }

    /** From now on [moved] compares with how the phone is held at this moment. */
    fun holdHere() {
        origin = if (hasTurn) now.clone() else null
    }

    /** How the phone turned since [holdHere], as a rotation vector in radians. */
    fun moved(): Vec3 {
        val from = origin ?: return Vec3(0f, 0f, 0f)
        // Small turns, so the half difference across the diagonal is the vector itself.
        fun at(row: Int, column: Int) = (0..2).sumOf { (from[3 * it + row] * now[3 * it + column]).toDouble() }.toFloat()
        return Vec3(at(2, 1) - at(1, 2), at(0, 2) - at(2, 0), at(1, 0) - at(0, 1)).times(0.5f).onScreen(rotation)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val values = event.values
        when (event.sensor.type) {
            Sensor.TYPE_GYROSCOPE -> shake.update(Vec3(values[0], values[1], values[2]), event.timestamp)
            Sensor.TYPE_GAME_ROTATION_VECTOR -> {
                SensorManager.getRotationMatrixFromVector(now, values)
                hasTurn = true
                follow(Vec3(now[6], now[7], now[8]), 0.35f)
            }
            // Without a gyroscope every movement of the hand is in it too.
            else -> follow(Vec3(values[0], values[1], values[2]), 0.12f)
        }
    }

    private fun follow(newest: Vec3, share: Float) {
        val before = up
        val next = if (before == null) newest else before + (newest - before) * share
        up = next
        tilt = Tilt.of(next.onScreen(rotation))
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
}
