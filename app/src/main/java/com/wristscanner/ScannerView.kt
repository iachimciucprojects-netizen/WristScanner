package com.wristscanner

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The round detector face: a ring of segments that light up with the signal, from sage through
 * amber to red, a peak marker, ripples that leave the centre with every beep, and the change in
 * the field in the middle.
 */
class ScannerView(context: Context) : View(context) {
    // state set by the activity
    var level = 0f          // 0..1
    var peak = 0f           // 0..1, slowly falling
    var delta = 0f          // µT away from the zeroed background
    var field = 0f          // µT total
    var rangeName = ""
    var quietFor = 0L       // ms without a signal, for the hint
    var zeroedAt = 0L
    var noSensor = false
    var calibrated = true
    var beeper: Beeper? = null

    private val pale = Color.rgb(238, 235, 221)
    private val amber = Color.rgb(232, 165, 75)
    private val sage = Color.rgb(146, 156, 112)
    private val red = Color.rgb(226, 84, 60)
    private val dim = Color.rgb(44, 49, 34)

    private val seg = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    private val segments = 36

    init { setBackgroundColor(Color.BLACK) }

    private fun mix(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(a) + (Color.red(b) - Color.red(a)) * k).roundToInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * k).roundToInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * k).roundToInt(),
        )
    }

    /** sage → amber → red along the signal */
    private fun heat(t: Float) = if (t < 0.55f) mix(sage, amber, t / 0.55f) else mix(amber, red, (t - 0.55f) / 0.45f)

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w / 2; val cy = h / 2
        val r = min(w, h) / 2
        val now = SystemClock.uptimeMillis()

        // ripples: one leaves the centre on every beep
        val since = now - (beeper?.lastBeepAt ?: 0L)
        if (since < 700 && level > 0.02f) {
            val p = since / 700f
            ring.strokeWidth = r * (0.03f - 0.02f * p)
            ring.color = heat(level)
            ring.alpha = (200 * (1 - p) * (0.4f + 0.6f * level)).toInt()
            c.drawCircle(cx, cy, r * (0.30f + 0.42f * p), ring)
        }

        // the segment ring, starting at the top and filling clockwise
        val r1 = r * 0.80f; val r2 = r * 0.93f
        val lit = level * segments
        val peakSeg = (peak * segments).toInt().coerceAtMost(segments - 1)
        for (i in 0 until segments) {
            val a = Math.toRadians(-90.0 + 360.0 * (i + 0.5) / segments).toFloat()
            val on = (lit - i).coerceIn(0f, 1f)
            val col = heat(i / (segments - 1f))
            seg.strokeWidth = r * 0.045f
            seg.color = if (on > 0f) mix(dim, col, on) else dim
            if (on <= 0f && i == peakSeg && peak > 0.05f) { seg.color = col; seg.alpha = 150 }
            val x1 = cx + cos(a) * r1; val y1 = cy + sin(a) * r1
            val x2 = cx + cos(a) * r2; val y2 = cy + sin(a) * r2
            if (on > 0.5f && level > 0.6f) {
                glow.color = col
                glow.alpha = 90
                glow.maskFilter = BlurMaskFilter(r * 0.05f, BlurMaskFilter.Blur.NORMAL)
                c.drawCircle((x1 + x2) / 2, (y1 + y2) / 2, r * 0.06f, glow)
            }
            c.drawLine(x1, y1, x2, y2, seg)
            seg.alpha = 255
        }

        // centre glow follows the signal
        if (level > 0.05f) {
            glow.color = heat(level)
            glow.alpha = (110 * level).toInt()
            glow.maskFilter = BlurMaskFilter(r * 0.25f, BlurMaskFilter.Blur.NORMAL)
            c.drawCircle(cx, cy, r * 0.30f, glow)
        }

        if (noSensor) {
            text.typeface = Typeface.DEFAULT_BOLD
            text.textSize = r * 0.09f
            text.color = amber
            c.drawText("Нет магнитометра", cx, cy, text)
            return
        }

        // the word for the situation
        val word = when {
            now - zeroedAt < 1200 -> "НОЛЬ"
            level < 0.04f -> "ТИХО"
            level < 0.35f -> "ЕСТЬ СЛЕД"
            level < 0.75f -> "БЛИЖЕ"
            else -> "ЗДЕСЬ!"
        }
        text.typeface = Typeface.DEFAULT_BOLD
        text.textSize = r * 0.085f
        text.color = if (level < 0.04f) sage else heat(level)
        c.drawText(word, cx, cy - r * 0.30f, text)

        // change of the field, µT
        val d = abs(delta)
        val num = if (d < 10f) String.format("%.1f", d) else d.roundToInt().toString()
        text.textSize = r * 0.36f
        text.color = if (level > 0.04f) pale else sage
        c.drawText(num, cx, cy + r * 0.11f, text)
        text.typeface = Typeface.DEFAULT
        text.textSize = r * 0.08f
        text.color = sage
        c.drawText("мкТл", cx, cy + r * 0.24f, text)

        // range at the bottom, total field small under it
        text.typeface = Typeface.DEFAULT_BOLD
        text.textSize = r * 0.075f
        text.color = pale
        c.drawText(rangeName, cx, cy + r * 0.52f, text)
        text.typeface = Typeface.DEFAULT
        text.textSize = r * 0.06f
        text.color = sage
        c.drawText("поле ${field.roundToInt()}", cx, cy + r * 0.63f, text)

        // a gentle hint while nothing is found
        if (!calibrated) {
            // until the watch knows its own offset, turning the wrist would look like metal
            text.textSize = r * 0.062f
            text.color = amber
            c.drawText("Покрути кисть во все", cx, cy + r * 0.335f, text)
            c.drawText("стороны — калибровка", cx, cy + r * 0.405f, text)
        } else if (quietFor > 4000) {
            val k = ((quietFor - 4000) / 600f).coerceIn(0f, 1f)
            text.textSize = r * 0.062f
            text.color = amber
            text.alpha = (255 * k).toInt()
            c.drawText("Веди часами вдоль стены", cx, cy + r * 0.36f, text)
            text.alpha = 255
        }
        text.textSize = r * 0.058f
        text.color = sage
        text.alpha = 150
        c.drawText("тап — ноль", cx, cy - r * 0.48f, text)
        text.alpha = 255
    }
}
