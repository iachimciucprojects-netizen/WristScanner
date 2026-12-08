package com.wristscanner

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Finds the watch's own magnetic offset (hard iron) from the raw magnetometer while the wrist turns.
 *
 * In clean surroundings the raw readings from every orientation lie on a sphere: its centre is the
 * offset of the watch's own steel and electronics, its radius is the Earth's field at this spot.
 * Near metal the points stop lying on one sphere, and the fit is rejected.
 *
 * Orientation diversity is judged by gravity, which a magnet can't disturb.
 */
class Calibrator {
    class Fit(val cx: Float, val cy: Float, val cz: Float, val radius: Float, val rms: Float)

    private val max = 120
    private val pts = ArrayList<FloatArray>()     // raw x, y, z, then gravity unit x, y, z
    private var lastG: FloatArray? = null

    /** Feed a raw sample with the current gravity direction (unit). Returns a fit when a new one is accepted. */
    fun add(x: Float, y: Float, z: Float, gx: Float, gy: Float, gz: Float): Fit? {
        val lg = lastG
        // a new point only after the watch has turned by about 8° since the last one
        if (lg != null && lg[0] * gx + lg[1] * gy + lg[2] * gz > 0.99f) return null
        lastG = floatArrayOf(gx, gy, gz)
        pts.add(floatArrayOf(x, y, z, gx, gy, gz))
        if (pts.size > max) pts.removeAt(0)
        if (pts.size < 24 || spread() < 0.7f) return null
        return fit()
    }

    fun clear() { pts.clear(); lastG = null }

    /** How widely the gravity directions are spread: 0 for one pose, about 1.4 for opposite poses. */
    private fun spread(): Float {
        var mx = 0f; var my = 0f; var mz = 0f
        for (p in pts) { mx += p[3]; my += p[4]; mz += p[5] }
        val n = pts.size
        mx /= n; my /= n; mz /= n
        var s = 0f
        for (p in pts) { val dx = p[3] - mx; val dy = p[4] - my; val dz = p[5] - mz; s += dx * dx + dy * dy + dz * dz }
        return sqrt(s / n) * 2
    }

    /** Linear least squares: x²+y²+z² = 2·cx·x + 2·cy·y + 2·cz·z + k, with k = r² − |c|². */
    private fun fit(): Fit? {
        // centre the data first to keep the numbers small (the offset can be hundreds of µT)
        var ox = 0.0; var oy = 0.0; var oz = 0.0
        for (p in pts) { ox += p[0]; oy += p[1]; oz += p[2] }
        val n = pts.size
        ox /= n; oy /= n; oz /= n
        val a = Array(4) { DoubleArray(4) }
        val b = DoubleArray(4)
        for (p in pts) {
            val x = p[0] - ox; val y = p[1] - oy; val z = p[2] - oz
            val row = doubleArrayOf(2 * x, 2 * y, 2 * z, 1.0)
            val rhs = x * x + y * y + z * z
            for (i in 0..3) { b[i] += row[i] * rhs; for (j in 0..3) a[i][j] += row[i] * row[j] }
        }
        val s = solve(a, b) ?: return null
        val r2 = s[3] + s[0] * s[0] + s[1] * s[1] + s[2] * s[2]
        if (r2 <= 0) return null
        val r = sqrt(r2)
        var e = 0.0
        for (p in pts) {
            val dx = p[0] - ox - s[0]; val dy = p[1] - oy - s[1]; val dz = p[2] - oz - s[2]
            val d = sqrt(dx * dx + dy * dy + dz * dz) - r
            e += d * d
        }
        val rms = sqrt(e / n)
        // the Earth's field is 25–65 µT; indoors a little either side
        if (r < 18 || r > 85 || rms > maxOf(2.0, 0.045 * r)) return null
        return Fit((s[0] + ox).toFloat(), (s[1] + oy).toFloat(), (s[2] + oz).toFloat(), r.toFloat(), rms.toFloat())
    }

    private fun solve(m: Array<DoubleArray>, v: DoubleArray): DoubleArray? {
        val n = v.size
        val a = Array(n) { i -> DoubleArray(n + 1) { j -> if (j < n) m[i][j] else v[i] } }
        for (c in 0 until n) {
            var p = c
            for (r in c + 1 until n) if (abs(a[r][c]) > abs(a[p][c])) p = r
            if (abs(a[p][c]) < 1e-9) return null
            val t = a[c]; a[c] = a[p]; a[p] = t
            for (r in 0 until n) if (r != c) {
                val f = a[r][c] / a[c][c]
                for (k in c..n) a[r][k] -= f * a[c][k]
            }
        }
        return DoubleArray(n) { a[it][n] / a[it][it] }
    }
}
