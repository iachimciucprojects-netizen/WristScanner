package com.wristscanner

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.tanh

/**
 * The detector voice: short beeps that come faster and higher as the signal grows, turning into a
 * steady tone right on top of the target. Runs on its own thread and streams float PCM to an
 * AudioTrack; the UI thread only sets [level].
 */
class Beeper(private val onBeep: (strength: Float) -> Unit) {
    /** 0..1 signal strength. */
    @Volatile var level = 0f
    @Volatile var muted = false

    /** uptimeMillis of the last beep, for the ripples on the face. */
    @Volatile var lastBeepAt = 0L
        private set

    private val rate = 48000
    @Volatile private var running = false
    private var thread: Thread? = null

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "beeper").apply { priority = Thread.MAX_PRIORITY; start() }
    }

    fun stop() {
        running = false
        thread?.join(500)
        thread = null
    }

    private fun loop() {
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(rate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(min * 2)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track.play()

        val block = FloatArray(256)
        val twoPi = 2 * PI
        var phase = 0.0
        var lv = 0.0
        val lvK = 1 - exp(-1.0 / (rate * 0.05))
        var sinceBeep = rate.toLong()       // samples since the current beep started
        var beepLen = 0                     // samples
        var beepFreq = 900.0
        var env = 0.0
        var tone = 0.0                      // 0..1 mix of the steady tone

        while (running) {
            val target = if (muted) 0.0 else level.toDouble()
            for (i in block.indices) {
                lv += (target - lv) * lvK
                // beep interval: about 1 s at the edge of the range, 55 ms close to the target
                val k = lv.coerceIn(0.0, 1.0)
                val interval = (rate * (1.0 - 0.945 * k.pow(0.6))).toLong()
                val toneTarget = ((k - 0.88) / 0.08).coerceIn(0.0, 1.0)
                tone += (toneTarget - tone) * 0.0008
                if (k > 0.04 && sinceBeep >= interval) {
                    sinceBeep = 0
                    beepLen = (rate * (0.045 - 0.015 * k)).toInt()
                    beepFreq = 620.0 + 1180.0 * k
                    lastBeepAt = SystemClock.uptimeMillis()
                    onBeep(k.toFloat())
                }
                // short attack, exponential-ish decay
                val a = if (sinceBeep < beepLen) {
                    val x = sinceBeep.toDouble() / beepLen
                    (x * 25).coerceAtMost(1.0) * (1 - x).pow(1.5)
                } else 0.0
                env = a
                sinceBeep++
                val freq = beepFreq * (1 - tone) + (620.0 + 1180.0 * k) * tone
                phase += twoPi * freq / rate
                if (phase > twoPi) phase -= twoPi
                val s = sin(phase) + 0.3 * sin(2 * phase) + 0.12 * sin(3 * phase)
                val amp = (env * (1 - tone) + tone * 0.7) * (0.35 + 0.65 * k)
                block[i] = (tanh(s * amp * 1.4) * 0.9).toFloat()
            }
            track.write(block, 0, block.size, AudioTrack.WRITE_BLOCKING)
        }
        track.pause()
        track.flush()
        track.release()
    }
}
