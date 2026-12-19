package org.zhebushigudu.lover.loverreset.mod.gui.cosmic

import kotlin.math.*

/** Port of the prototype's util.js: scalar easing, springs, seeded random, colour and noise helpers. */
internal object CM {
    const val PI = Math.PI.toFloat()
    const val TAU = (Math.PI * 2).toFloat()

    fun clamp(v: Float, a: Float, b: Float) = if (v < a) a else if (v > b) b else v
    fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    fun smooth(e0: Float, e1: Float, x: Float): Float {
        val t = clamp((x - e0) / (e1 - e0), 0f, 1f)
        return t * t * (3 - 2 * t)
    }

    fun easeInOut(t: Float) = if (t < 0.5f) 4 * t * t * t else 1 - (-2 * t + 2).pow(3) / 2
    fun easeOut(t: Float) = 1 - (1 - t).pow(3)
    fun easeIn(t: Float) = t * t * t
    fun easeOutBack(t: Float): Float {
        val c1 = 1.70158f
        val c3 = c1 + 1
        return 1 + c3 * (t - 1).pow(3) + c1 * (t - 1).pow(2)
    }

    /** Wraps an angle to (-PI, PI]. */
    fun wrap(a: Float): Float {
        var v = (a + PI) % TAU
        if (v < 0) v += TAU
        return v - PI
    }

    /** Frame-rate independent exponential approach. */
    fun damp(cur: Float, target: Float, lambda: Float, dt: Float) = cur + (target - cur) * (1 - exp(-lambda * dt))

    fun approach(cur: Float, target: Float, rate: Float) =
        if (cur < target) min(target, cur + rate) else max(target, cur - rate)

    fun len(x: Float, y: Float) = sqrt(x * x + y * y)

    // ---------- random ----------
    fun hashStr(str: String): Int {
        var h = -2128831035 // 2166136261
        for (c in str) {
            h = h xor c.code
            h *= 16777619
        }
        return h
    }

    /** mulberry32, bit-identical to the prototype so seeded layouts match. */
    class Rng(seed: Int) {
        private var a = seed

        fun next(): Float {
            a += 0x6d2b79f5
            var t = (a xor (a ushr 15)) * (1 or a)
            t = (t + ((t xor (t ushr 7)) * (61 or t))) xor t
            return ((t xor (t ushr 14)).toLong() and 0xffffffffL).toDouble().div(4294967296.0).toFloat()
        }

        operator fun invoke() = next()
    }

    fun gauss(r: Rng): Float {
        var u = 0f
        var v = 0f
        while (u == 0f) u = r()
        while (v == 0f) v = r()
        return (sqrt(-2 * ln(u.toDouble())) * cos(TAU * v.toDouble())).toFloat()
    }

    // ---------- colour (0..255 floats) ----------
    fun rgb(hex: Int) = floatArrayOf(((hex shr 16) and 255).toFloat(), ((hex shr 8) and 255).toFloat(), (hex and 255).toFloat())

    fun mix(a: FloatArray, b: FloatArray, t: Float) = floatArrayOf(lerp(a[0], b[0], t), lerp(a[1], b[1], t), lerp(a[2], b[2], t))

    fun hsv2rgb(h0: Float, s: Float, v: Float): FloatArray {
        val h = ((h0 % 360) + 360) % 360 / 60
        val i = floor(h).toInt()
        val f = h - i
        val p = v * (1 - s)
        val q = v * (1 - s * f)
        val t = v * (1 - s * (1 - f))
        val m = when (i % 6) {
            0 -> floatArrayOf(v, t, p)
            1 -> floatArrayOf(q, v, p)
            2 -> floatArrayOf(p, v, t)
            3 -> floatArrayOf(p, q, v)
            4 -> floatArrayOf(t, p, v)
            else -> floatArrayOf(v, p, q)
        }
        return floatArrayOf(m[0] * 255, m[1] * 255, m[2] * 255)
    }

    fun rgb2hsv(c: FloatArray): FloatArray {
        val r = c[0] / 255
        val g = c[1] / 255
        val b = c[2] / 255
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val d = mx - mn
        var h = 0f
        if (d > 1e-6f) {
            h = when (mx) {
                r -> ((g - b) / d) % 6
                g -> (b - r) / d + 2
                else -> (r - g) / d + 4
            }
            h *= 60
            if (h < 0) h += 360
        }
        return floatArrayOf(h, if (mx > 0) d / mx else 0f, mx)
    }

    fun toArgb(c: FloatArray, alpha: Float = 1f): Int {
        fun ch(v: Float) = clamp(v, 0f, 255f).roundToInt()
        return (ch(alpha * 255) shl 24) or (ch(c[0]) shl 16) or (ch(c[1]) shl 8) or ch(c[2])
    }

    fun hex(c: FloatArray) = "#%02X%02X%02X".format(clamp(c[0], 0f, 255f).roundToInt(), clamp(c[1], 0f, 255f).roundToInt(), clamp(c[2], 0f, 255f).roundToInt())

    // ---------- value noise ----------
    class Noise(seed: Int) {
        private val p = IntArray(512)
        private val v = FloatArray(256)

        init {
            val r = Rng(seed)
            for (i in 0 until 256) {
                p[i] = i
                v[i] = r()
            }
            for (i in 255 downTo 1) {
                val j = (r() * (i + 1)).toInt()
                val t = p[i]; p[i] = p[j]; p[j] = t
            }
            for (i in 0 until 256) p[i + 256] = p[i]
        }

        private fun fade(t: Float) = t * t * (3 - 2 * t)

        fun n2(x: Float, y: Float): Float {
            val xi = floor(x)
            val yi = floor(y)
            val xf = x - xi
            val yf = y - yi
            val xx = xi.toInt() and 255
            val yy = yi.toInt() and 255
            val a = v[p[p[xx] + yy]]
            val b = v[p[p[xx + 1] + yy]]
            val c = v[p[p[xx] + yy + 1]]
            val d = v[p[p[xx + 1] + yy + 1]]
            val u = fade(xf)
            val w = fade(yf)
            return lerp(lerp(a, b, u), lerp(c, d, u), w)
        }

        fun fbm(x: Float, y: Float, oct: Int): Float {
            var s = 0f
            var a = 0.5f
            var f = 1f
            var norm = 0f
            repeat(oct) {
                s += a * n2(x * f, y * f)
                norm += a
                a *= 0.5f
                f *= 2.03f
            }
            return s / norm
        }
    }
}

/** Critically damped 2D spring (implicit Euler, stable for any dt). */
internal class Spring2 {
    var x = 0f
    var y = 0f
    var vx = 0f
    var vy = 0f
    var fresh = false

    fun step(tx: Float, ty: Float, omega: Float, dt: Float) {
        val f = 1 + 2 * dt * omega
        val oo = omega * omega
        val hoo = dt * oo
        val hhoo = dt * hoo
        val inv = 1 / (f + hhoo)
        val nx = (f * x + dt * vx + hhoo * tx) * inv
        val nvx = (vx + hoo * (tx - x)) * inv
        val ny = (f * y + dt * vy + hhoo * ty) * inv
        val nvy = (vy + hoo * (ty - y)) * inv
        x = nx; vx = nvx; y = ny; vy = nvy
    }

    fun reset() {
        x = 0f; y = 0f; vx = 0f; vy = 0f
    }
}

/** 2x2 matrix [m00, m01, m10, m11], row major, applied as M * (x, y). */
internal class Mat2(val a: Float, val b: Float, val c: Float, val d: Float) {
    operator fun times(o: Mat2) = Mat2(a * o.a + b * o.c, a * o.b + b * o.d, c * o.a + d * o.c, c * o.b + d * o.d)
    fun scaled(k: Float) = Mat2(a * k, b * k, c * k, d * k)
    fun applyX(x: Float, y: Float) = a * x + b * y
    fun applyY(x: Float, y: Float) = c * x + d * y

    fun inverse(): Mat2 {
        val det = (a * d - b * c).let { if (it == 0f) 1e-9f else it }
        return Mat2(d / det, -b / det, -c / det, a / det)
    }

    companion object {
        val IDENTITY = Mat2(1f, 0f, 0f, 1f)
        fun rot(t: Float): Mat2 {
            val c = cos(t)
            val s = sin(t)
            return Mat2(c, -s, s, c)
        }

        fun scale(sx: Float, sy: Float) = Mat2(sx, 0f, 0f, sy)
        fun axisScale(t: Float, along: Float, perp: Float) = rot(t) * Mat2(along, 0f, 0f, perp) * rot(-t)
    }
}
