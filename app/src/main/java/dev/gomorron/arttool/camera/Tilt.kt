package dev.gomorron.arttool.camera

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.hypot
import kotlin.math.sqrt

/** How far the phone is from parallel to a flat table, or to a wall when it is held upright. */
data class Tilt(val x: Float, val y: Float, val degrees: Float, val wall: Boolean)

private class Gravity(context: Context, val onChange: (FloatArray) -> Unit) : SensorEventListener {
    private val manager = context.getSystemService(SensorManager::class.java)
    private val sensor = manager?.run { getDefaultSensor(Sensor.TYPE_GRAVITY) ?: getDefaultSensor(Sensor.TYPE_ACCELEROMETER) }
    private var smooth: FloatArray? = null

    fun start() { sensor?.let { manager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) } }
    fun stop() { manager?.unregisterListener(this) }
    override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
    override fun onSensorChanged(e: SensorEvent) {
        val s = smooth ?: e.values.copyOf(3).also { smooth = it }
        for (i in 0..2) s[i] += (e.values[i] - s[i]) * 0.2f
        onChange(s)
    }
}

/** Null on phones without the sensor. */
@Composable
fun rememberTilt(): State<Tilt?> {
    val context = LocalContext.current
    val state = remember { mutableStateOf<Tilt?>(null) }
    DisposableEffect(Unit) {
        val g = Gravity(context) { v ->
            val n = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
            if (n > 1f) {
                val wall = abs(v[2]) < n * 0.7f
                val off = if (wall) asin((abs(v[2]) / n).coerceIn(0f, 1f)) else asin((hypot(v[0], v[1]) / n).coerceIn(0f, 1f))
                // Rounded so the screen only redraws for changes someone can see.
                fun r(a: Float) = (a * 100).toInt() / 100f
                state.value = Tilt(if (wall) 0f else r(v[0] / n), if (wall) r(v[2] / n) else r(-v[1] / n), (off * 180 / PI).toFloat().let { (it * 2).toInt() / 2f }, wall)
            }
        }
        g.start()
        onDispose { g.stop() }
    }
    return state
}

/** Calls [onBump] once when the phone settles at a different angle than it had. */
@Composable
fun BumpWatcher(enabled: Boolean, onBump: () -> Unit) {
    val context = LocalContext.current
    val latest = rememberUpdatedState(onBump)
    DisposableEffect(enabled) {
        if (!enabled) return@DisposableEffect onDispose { }
        var base: FloatArray? = null
        var since = 0L
        val started = SystemClock.elapsedRealtime()
        val g = Gravity(context) { v ->
            val now = SystemClock.elapsedRealtime()
            val b = base
            if (b == null) {
                if (now - started > 1500) base = v.copyOf()
            } else {
                fun len(a: FloatArray) = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])
                val cos = (v[0] * b[0] + v[1] * b[1] + v[2] * b[2]) / (len(v) * len(b)).coerceAtLeast(0.01f)
                val moved = acos(cos.coerceIn(-1f, 1f)) * 180 / PI
                if (moved < 1.2) since = 0L
                else if (since == 0L) since = now
                else if (now - since > 600) { base = v.copyOf(); since = 0L; latest.value() }
            }
        }
        g.start()
        onDispose { g.stop() }
    }
}
