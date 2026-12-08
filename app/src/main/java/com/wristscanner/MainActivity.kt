package com.wristscanner

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.InputDevice
import android.view.MotionEvent
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * WristScanner: the watch's magnetometer as a metal and magnet detector.
 *
 * - Move the watch slowly along a wall, a table or a bag: beeps get faster and higher near steel
 *   and magnets, and the watch taps your wrist with every beep.
 * - Tap: zero on the current spot. Crown: sensitivity.
 *
 * The strength of the field doesn't depend on how the watch is turned, so the detector measures
 * how far the field's strength moves away from the background it zeroed on.
 */
class MainActivity : Activity(), SensorEventListener {

    class Range(val name: String, val fullScale: Float)

    private val ranges = listOf(
        Range("Тонко", 15f),        // a screw behind drywall
        Range("Обычно", 60f),       // nails, tools, a fridge door
        Range("Грубо", 300f),       // magnets
    )

    private lateinit var view: ScannerView
    private lateinit var sensors: SensorManager
    private lateinit var vibrator: Vibrator
    private val beeper = Beeper { strength -> buzz(strength) }

    private var rangeIndex = 1
    private var crownAcc = 0f
    private var running = false

    // field
    private var uncalibrated = false
    private var bias = FloatArray(3)
    private var biasFrozen = false
    private val calibrator = Calibrator()
    private var calibrated = false        // bias comes from our own sphere fit, not the chip
    private val grav = floatArrayOf(0f, 0f, 1f)
    private var lastSave = 0L
    private var mag = 0f
    private var baseline = 0f
    private var samples = 0
    private var zeroAt = 12               // zero on the 12th sample, once the sensor has settled
    private var peak = 0f
    private var lastSignal = SystemClock.uptimeMillis()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        view = ScannerView(this)
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        setContentView(view)
        sensors = getSystemService(SensorManager::class.java)
        vibrator = getSystemService(VibratorManager::class.java).defaultVibrator
        rangeIndex = getPreferences(MODE_PRIVATE).getInt("range", 1).coerceIn(0, ranges.lastIndex)
        view.rangeName = ranges[rangeIndex].name
        view.beeper = beeper
        val pr = getPreferences(MODE_PRIVATE)
        if (pr.contains("bx")) {
            bias = floatArrayOf(pr.getFloat("bx", 0f), pr.getFloat("by", 0f), pr.getFloat("bz", 0f))
            calibrated = true
        }
        // Remote control over adb for testing and screen recordings. Only the shell (which holds
        // DUMP) can send it, e.g. adb shell am broadcast -a com.wristscanner.REMOTE --ef delta 25
        // Send --ez release true to hand control back to the sensor, --ez zero true to zero.
        registerReceiver(remote, IntentFilter("com.wristscanner.REMOTE"), "android.permission.DUMP", null, RECEIVER_EXPORTED)
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(remote)
    }

    @Volatile private var remoteHold = false

    private val remote = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.getBooleanExtra("zero", false)) { zero(); return }
            if (i.getBooleanExtra("release", false)) { remoteHold = false; return }
            remoteHold = true
            show(i.getFloatExtra("delta", 0f), i.getFloatExtra("field", baseline + i.getFloatExtra("delta", 0f)))
        }
    }

    override fun onResume() {
        super.onResume()
        view.requestFocus()
        val un = sensors.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED)
        val cal = sensors.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
        uncalibrated = un != null
        (un ?: cal)?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        (sensors.getDefaultSensor(Sensor.TYPE_GRAVITY) ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER))
            ?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
        calibrator.clear()
        view.calibrated = calibrated
        view.noSensor = un == null && cal == null
        samples = 0
        zeroAt = 12
        biasFrozen = calibrated
        beeper.level = 0f
        beeper.start()
        running = true
        view.postOnAnimation(frame)
    }

    override fun onPause() {
        super.onPause()
        running = false
        sensors.unregisterListener(this)
        beeper.level = 0f
        beeper.stop()
        val ed = getPreferences(MODE_PRIVATE).edit().putInt("range", rangeIndex)
        if (calibrated) ed.putFloat("bx", bias[0]).putFloat("by", bias[1]).putFloat("bz", bias[2])
        ed.apply()
    }

    private val frame = object : Runnable {
        override fun run() {
            if (!running) return
            view.quietFor = SystemClock.uptimeMillis() - lastSignal
            view.invalidate()
            view.postOnAnimation(this)
        }
    }

    // ------------------------------------------------------------------ the field

    override fun onSensorChanged(e: SensorEvent) {
        val v = e.values
        if (e.sensor.type == Sensor.TYPE_GRAVITY || e.sensor.type == Sensor.TYPE_ACCELEROMETER) {
            val g = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).coerceAtLeast(0.1f)
            for (i in 0..2) grav[i] += (v[i] / g - grav[i]) * 0.3f
            return
        }
        var x = v[0]; var y = v[1]; var z = v[2]
        // Our own offset from turning the wrist (see Calibrator). Until there is one, the chip's
        // estimate, taken once and kept: the chip keeps learning, and near a magnet it would learn
        // the magnet away.
        calibrator.add(x, y, z, grav[0], grav[1], grav[2])?.let { f ->
            bias = floatArrayOf(f.cx, f.cy, f.cz)
            biasFrozen = true
            baseline = f.radius   // the clean-air background is the radius of the sphere
            calibrated = true
            view.calibrated = true
            val now = SystemClock.uptimeMillis()
            if (now - lastSave > 2000) {   // keep it even if the app is killed, not only on pause
                lastSave = now
                getPreferences(MODE_PRIVATE).edit().putFloat("bx", f.cx).putFloat("by", f.cy).putFloat("bz", f.cz).apply()
            }
            Log.d("WristScanner", "fit r=%.1f rms=%.2f c=%.1f,%.1f,%.1f".format(f.radius, f.rms, f.cx, f.cy, f.cz))
        }
        if (uncalibrated && !biasFrozen) { bias = floatArrayOf(v[3], v[4], v[5]); biasFrozen = true }
        if (uncalibrated || calibrated) { x -= bias[0]; y -= bias[1]; z -= bias[2] }
        val m = sqrt(x * x + y * y + z * z)
        mag = if (samples == 0) m else mag + (m - mag) * 0.2f
        samples++
        if (samples == zeroAt) { baseline = mag; peak = 0f }
        if (samples < zeroAt || remoteHold) return

        val range = ranges[rangeIndex]
        val delta = mag - baseline
        // Let the background follow slow drift (temperature, walking to another room) while
        // nothing is found; a real target moves it far faster than this.
        if (abs(delta) < range.fullScale * 0.06f) baseline += delta * 0.003f
        show(delta, mag)
    }

    private fun show(delta: Float, field: Float) {
        val range = ranges[rangeIndex]
        // The sensor's noise and what is left of the calibration error when the wrist turns stay
        // under about 2.5 µT; only what rises above that counts.
        val d = (abs(delta) - 2.5f).coerceAtLeast(0f)
        // logarithmic: the first few µT already move the needle, the top still has room
        val k = range.fullScale / 15f
        val gated = (ln(1 + d / k) / ln(1 + range.fullScale / k)).coerceIn(0f, 1f)
        beeper.level = gated
        if (gated > 0.04f) lastSignal = SystemClock.uptimeMillis()
        peak = maxOf(peak * 0.995f, gated)
        view.level = gated
        view.peak = peak
        view.delta = delta
        view.field = field
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun zero() {
        if (uncalibrated && !calibrated) biasFrozen = false   // pick up the chip's latest estimate too
        zeroAt = samples + 6
        peak = 0f
        view.zeroedAt = SystemClock.uptimeMillis()
        vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK))
    }

    // ------------------------------------------------------------------ haptics

    private var lastBuzz = 0L

    /** Called from the audio thread on every beep. */
    private fun buzz(strength: Float) {
        val now = SystemClock.uptimeMillis()
        if (now - lastBuzz < 90) return
        lastBuzz = now
        vibrator.vibrate(
            VibrationEffect.createPredefined(if (strength > 0.6f) VibrationEffect.EFFECT_CLICK else VibrationEffect.EFFECT_TICK)
        )
    }

    // ------------------------------------------------------------------ crown and touch

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_SCROLL && event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            crownAcc += -event.getAxisValue(MotionEvent.AXIS_SCROLL)
            val step = 0.22f
            var next = rangeIndex
            while (crownAcc >= step) { next++; crownAcc -= step }
            while (crownAcc <= -step) { next--; crownAcc += step }
            next = next.coerceIn(0, ranges.lastIndex)
            if (next != rangeIndex) {
                rangeIndex = next
                view.rangeName = ranges[rangeIndex].name
                peak = 0f
                vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
            }
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    private var downAt = 0L
    private var downX = 0f
    private var downY = 0f

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downAt = SystemClock.uptimeMillis(); downX = e.x; downY = e.y }
            MotionEvent.ACTION_UP -> {
                val short = SystemClock.uptimeMillis() - downAt < 400
                val still = abs(e.x - downX) < 30 && abs(e.y - downY) < 30
                if (short && still) zero()
            }
        }
        return true
    }
}
