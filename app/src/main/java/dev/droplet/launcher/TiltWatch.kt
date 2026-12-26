package dev.droplet.launcher

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.PowerManager
import android.provider.Settings

/** Tells the light how the phone is held, while the home screen is in front and only then. */
class TiltWatch(private val context: Context, private val ui: Handler, private val onTilt: (x: Float, y: Float) -> Unit) : SensorEventListener {
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val sensor = sensors?.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val tilt = Tilt()
    private var running = false
    private var last = 0L

    /** Some phones have no such sensor. */
    val works: Boolean get() = sensor != null

    /** Starts, unless the phone is saving its battery or its owner turned animations off. */
    fun start() {
        if (running || sensor == null || !movesAllowed(context)) return
        if (context.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true) return
        tilt.forget()
        last = 0L
        running = try {
            sensors.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI, ui)
        } catch (e: RuntimeException) {
            // The light then simply stays where it is.
            false
        }
    }

    fun stop() {
        if (!running) return
        running = false
        sensors?.unregisterListener(this)
        onTilt(0f, 0f)
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!running) return
        val ms = if (last == 0L) 0f else (event.timestamp - last) / 1e6f
        last = event.timestamp
        val g = SensorManager.GRAVITY_EARTH
        // The light stays above you, so it moves across the screen the other way than the phone.
        if (tilt.read(event.values[0] / g, -event.values[1] / g, ms)) onTilt(tilt.shownX, tilt.shownY)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    companion object {
        /** False if animations are turned off in the phone's settings. */
        fun movesAllowed(context: Context) =
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }
}
