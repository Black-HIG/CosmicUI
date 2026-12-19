package org.zhebushigudu.lover.loverreset.mod.gui.cosmic

import org.jetbrains.skia.*
import kotlin.math.*

/** Shared soft glow sprite (prototype `Sprites.glow`): an alpha-only image tinted by the paint colour. */
internal object CosmicGlow {
    const val SIZE = 128
    val SRC: Rect = Rect.makeWH(SIZE.toFloat(), SIZE.toFloat())

    val image: Image by lazy {
        val px = ByteArray(SIZE * SIZE)
        val h = SIZE / 2f
        for (y in 0 until SIZE) for (x in 0 until SIZE) {
            val d = CM.len(x + 0.5f - h, y + 0.5f - h) / h
            // radial stops of the prototype: 1 @0, .55 @.18, .14 @.45, 0 @1
            val a = when {
                d < 0.18f -> CM.lerp(1f, 0.55f, d / 0.18f)
                d < 0.45f -> CM.lerp(0.55f, 0.14f, (d - 0.18f) / 0.27f)
                d < 1f -> CM.lerp(0.14f, 0f, (d - 0.45f) / 0.55f)
                else -> 0f
            }
            px[y * SIZE + x] = (a * 255 + 0.5f).toInt().coerceIn(0, 255).toByte()
        }
        Image.makeRaster(ImageInfo(SIZE, SIZE, ColorType.ALPHA_8, ColorAlphaType.PREMUL), px, SIZE)
    }
}

/**
 * Canvas half of the star map scene (prototype draw.js `D.scene`), drawn in true screen coordinates
 * (the result is lensed afterwards). With [draw]`(gpu = true)` the background, field, galaxies, stars and
 * tails come from the GPU and only the foreground lives here; `gpu = false` adds a cheap stand-in for them.
 */
internal class CosmicScene(val S: CosmicState, val W: CosmicWorld) : AutoCloseable {
    private val fill = Paint().apply { isAntiAlias = true; mode = PaintMode.FILL }
    private val stroke = Paint().apply {
        isAntiAlias = true; mode = PaintMode.STROKE; strokeWidth = 1f; strokeCap = PaintStrokeCap.ROUND
    }
    /** Stroke paint that always carries a dash effect (never reset to null). */
    private val dash = Paint().apply {
        isAntiAlias = true; mode = PaintMode.STROKE; strokeWidth = 1f; strokeCap = PaintStrokeCap.BUTT
    }
    private val dots = Paint().apply {
        isAntiAlias = true; mode = PaintMode.STROKE; strokeCap = PaintStrokeCap.SQUARE
    }
    private val glowPaint = Paint().apply { isAntiAlias = true; blendMode = BlendMode.PLUS }
    /** Fill paint that always carries a shader (never reset to null). */
    private val shaded = Paint().apply { isAntiAlias = true; mode = PaintMode.FILL }
    private val shadedStroke = Paint().apply { isAntiAlias = true; mode = PaintMode.STROKE }
    private val path = Path()

    private val dash2x4 = PathEffect.makeDash(floatArrayOf(2f, 4f), 0f)
    private val dash3x3 = PathEffect.makeDash(floatArrayOf(3f, 3f), 0f)
    private val dash4x6 = PathEffect.makeDash(floatArrayOf(4f, 6f), 0f)
    private val dash5x5 = PathEffect.makeDash(floatArrayOf(5f, 5f), 0f)

    private val hueShader: Shader = Shader.makeSweepGradient(
        0f, 0f,
        IntArray(13) { CM.toArgb(CM.hsv2rgb(it * 30f, 0.85f, 1f)) },
        FloatArray(13) { it / 12f },
    )
    private val holeShader: Shader = Shader.makeTwoPointConicalGradient(
        Point(0f, 0f), 0.9f, Point(0f, 0f), 3.2f,
        intArrayOf(0xe6ffc88c.toInt(), 0x73ff8c3c, 0x00781e0a),
        floatArrayOf(0f, 0.15f, 1f),
    )

    /** Sphere / star body gradients in unit space, keyed by colour; bounded, closes evicted shaders. */
    private val shaders = object : LinkedHashMap<Long, Shader>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Shader>?): Boolean {
            if (size <= 96) return false
            eldest?.value?.close()
            return true
        }
    }

    // scratch colours and points (no allocation in the per-object loops)
    private val c0 = FloatArray(3)
    private val c1 = FloatArray(3)
    private val c2 = FloatArray(3)
    private val pt = FloatArray(2)
    private val baseBuf = FloatArray(3)
    private val ptBuckets = HashMap<Int, FloatArray>()
    private var galOrder = IntArray(0)

    fun draw(c: Canvas, gpu: Boolean) {
        val real = S.realMix >= 0.5f
        if (!gpu) {
            background(c, real)
            fieldDots(c, real)
        }
        orbitGuides(c, real)
        if (!gpu) galaxyBlobs(c, real)
        tethers(c, real)
        stars(c, real, gpu)
        system(c, real)
        dragOverlays(c)
        if (!gpu) fallbackHole(c)
    }

    // ================================================================ helpers
    private fun mixTo(out: FloatArray, a: FloatArray, b: FloatArray, t: Float): FloatArray {
        out[0] = a[0] + (b[0] - a[0]) * t
        out[1] = a[1] + (b[1] - a[1]) * t
        out[2] = a[2] + (b[2] - a[2]) * t
        return out
    }

    private fun rgba(c: FloatArray, a: Float) = CM.toArgb(c, a)
    private fun rgba(r: Int, g: Int, b: Int, a: Float) =
        ((a.coerceIn(0f, 1f) * 255 + 0.5f).toInt() shl 24) or (r shl 16) or (g shl 8) or b

    private fun deg(rad: Float) = rad * (180f / CM.PI)

    private fun offscreen(x: Float, y: Float, r: Float) = x + r < 0 || y + r < 0 || x - r > S.W || y - r > S.H

    private fun glow(c: Canvas, x: Float, y: Float, hs: Float, color: Int) {
        if (color ushr 24 == 0 || hs <= 0.1f || offscreen(x, y, hs)) return
        glowPaint.color = color
        c.drawImageRect(CosmicGlow.image, CosmicGlow.SRC, Rect.makeLTRB(x - hs, y - hs, x + hs, y + hs), SamplingMode.LINEAR, glowPaint, false)
    }

    private fun circleStroke(c: Canvas, x: Float, y: Float, r: Float, color: Int, width: Float = 1f) {
        if (color ushr 24 == 0 || r <= 0f) return
        stroke.color = color
        stroke.strokeWidth = width
        c.drawCircle(x, y, r, stroke)
    }

    private fun circleFill(c: Canvas, x: Float, y: Float, r: Float, color: Int) {
        if (color ushr 24 == 0 || r <= 0f) return
        fill.color = color
        c.drawCircle(x, y, r, fill)
    }

    /** Arc from [a0] to [a1] (radians, clockwise on screen) like canvas `arc`. */
    private fun arc(c: Canvas, x: Float, y: Float, r: Float, a0: Float, a1: Float, p: Paint) {
        if (r <= 0f || a1 <= a0) return
        c.drawArc(x - r, y - r, x + r, y + r, deg(a0), deg(a1 - a0), false, p)
    }

    private fun ellipseStroke(c: Canvas, cx: Float, cy: Float, rx: Float, ry: Float, p: Paint) {
        if (rx <= 0f || ry <= 0f) return
        c.drawArc(cx - rx, cy - ry, cx + rx, cy + ry, 0f, 360f, false, p)
    }

    private fun perimeter(rx: Float, ry: Float) = CM.PI * (3 * (rx + ry) - sqrt((3 * rx + ry) * (rx + 3 * ry)))

    /** Point buffer of at least [n] points, rounded to a power of two; unused slots are parked off screen. */
    private fun points(n: Int): FloatArray {
        var cap = 64
        while (cap < n) cap = cap shl 1
        return ptBuckets.getOrPut(cap) { FloatArray(cap * 2) }
    }

    private fun flushPoints(c: Canvas, buf: FloatArray, used: Int, size: Float, color: Int) {
        if (used == 0) return
        var i = used * 2
        while (i < buf.size) { buf[i] = -1e4f; buf[i + 1] = -1e4f; i += 2 }
        dots.color = color
        dots.strokeWidth = size
        c.drawPoints(buf, dots)
    }

    /** Dotted ellipse built from small squares, only the on-screen part. */
    private fun dotEllipse(c: Canvas, cx: Float, cy: Float, rx: Float, ry: Float, spacing: Float, size: Float, color: Int) {
        if (color ushr 24 == 0) return
        if (cx + rx < -20 || cx - rx > S.W + 20 || cy + ry < -20 || cy - ry > S.H + 20) return
        val n = min(DOT_CAP, max(16, (perimeter(rx, ry) / spacing).toInt()))
        val buf = points(n)
        var k = 0
        for (i in 0 until n) {
            val a = i.toFloat() / n * CM.TAU
            val x = cx + cos(a) * rx
            val y = cy + sin(a) * ry
            if (x < -10 || y < -10 || x > S.W + 10 || y > S.H + 10) continue
            buf[k * 2] = x; buf[k * 2 + 1] = y; k++
        }
        flushPoints(c, buf, k, size, color)
    }

    /** Dashed ellipse as one path of short segments (cheaper than a dash effect on huge ellipses). */
    private fun dashEllipse(c: Canvas, cx: Float, cy: Float, rx: Float, ry: Float, dashLen: Float, gap: Float, offset: Float, p: Paint) {
        if (cx + rx < -20 || cx - rx > S.W + 20 || cy + ry < -20 || cy - ry > S.H + 20) return
        val per = perimeter(rx, ry)
        val period = dashLen + gap
        val n = min(DASH_CAP, max(8, (per / period).toInt()))
        val da = CM.TAU / n * (dashLen / period)
        val off = (offset / per * CM.TAU) % (CM.TAU / n)
        path.reset()
        for (i in 0 until n) {
            val a0 = i.toFloat() / n * CM.TAU + off
            val a1 = a0 + da
            val x0 = cx + cos(a0) * rx; val y0 = cy + sin(a0) * ry
            val x1 = cx + cos(a1) * rx; val y1 = cy + sin(a1) * ry
            if ((x0 < -10 && x1 < -10) || (y0 < -10 && y1 < -10) || (x0 > S.W + 10 && x1 > S.W + 10) || (y0 > S.H + 10 && y1 > S.H + 10)) continue
            path.moveTo(x0, y0); path.lineTo(x1, y1)
        }
        c.drawPath(path, p)
    }

    private fun shader(key: Long, make: () -> Shader): Shader = shaders[key] ?: make().also { shaders[key] = it }

    // ================================================================ fallback background
    private fun background(c: Canvas, real: Boolean) {
        fill.color = if (real) 0xff010206.toInt() else 0xff02060f.toInt()
        c.drawRect(Rect.makeWH(S.W, S.H), fill)
    }

    /** A thinned plane field: a quarter of the quality budget, three colour batches. */
    private fun fieldDots(c: Canvas, real: Boolean) {
        val z = S.cam.zoom
        val fade = 1 - CM.smooth(2.5f, 9f, z / S.zoomL1)
        if (fade < 0.01f) return
        val n = FIELD_N[S.quality.ordinal] / 4
        val ox = S.toScreenX(0f)
        val oy = S.toScreenY(0f)
        val rot = K.OMEGA * S.T
        val cols = if (real) FIELD_REAL else FIELD_HOLO
        val f = W.field
        val sz = 1.3f * min(1.6f, sqrt(z / S.zoomL0))
        val buf = points(n)
        for (ci in 0 until 3) {
            var k = 0
            for (i in 0 until n) {
                val o = i * 5
                if (f[o + 3].toInt() != ci) continue
                val a = f[o + 1] + rot
                val x = ox + cos(a) * f[o] * z
                val y = oy + sin(a) * f[o] * K.PY * z
                if (x < -4 || y < -4 || x > S.W + 4 || y > S.H + 4) continue
                buf[k * 2] = x; buf[k * 2 + 1] = y; k++
            }
            flushPoints(c, buf, k, sz, rgba(cols[ci], 0.75f * fade))
        }
    }

    /** Galaxies as tinted soft blobs following their disk matrix. */
    private fun galaxyBlobs(c: Canvas, real: Boolean) {
        val gals = W.gals
        if (galOrder.size != gals.size) galOrder = IntArray(gals.size) { it }
        val ord = galOrder
        for (i in 1 until ord.size) {
            val v = ord[i]
            var j = i - 1
            while (j >= 0 && gals[ord[j]].depth > gals[v].depth) { ord[j + 1] = ord[j]; j-- }
            ord[j + 1] = v
        }
        val z = S.cam.zoom
        val keep = CM.lerp(1f, if (real) 0.5f else 0f, CM.smooth(2.5f, 8f, z / S.zoomL1))
        if (keep < 0.01f) return
        val sc = K.GAL_R * z
        for (idx in ord) {
            val g = gals[idx]
            if (offscreen(g.tx, g.ty, sc * 1.3f)) continue
            val alpha = CM.clamp(g.dim * (0.9f + 0.25f * g.hover) * keep, 0f, 1f)
            if (alpha < 0.01f) continue
            val m = g.m
            val cs = cos(g.spin)
            val sn = sin(g.spin)
            // M * rot(spin), scaled to the disk radius
            val a = (m.a * cs + m.b * sn) * sc
            val b = (-m.a * sn + m.b * cs) * sc
            val cc = (m.c * cs + m.d * sn) * sc
            val d = (-m.c * sn + m.d * cs) * sc
            c.save()
            c.concat(Matrix33(a, b, g.tx, cc, d, g.ty, 0f, 0f, 1f))
            val rgb = g.cat.rgb
            glowPaint.color = rgba(mixTo(c0, rgb, WHITE, 0.15f), (if (real) 0.5f else 0.38f) * alpha)
            c.drawImageRect(CosmicGlow.image, CosmicGlow.SRC, UNIT_GLOW, SamplingMode.LINEAR, glowPaint, false)
            glowPaint.color = rgba(mixTo(c0, rgb, WHITE, 0.6f), 0.55f * alpha)
            c.drawImageRect(CosmicGlow.image, CosmicGlow.SRC, CORE_GLOW, SamplingMode.LINEAR, glowPaint, false)
            if (!real) {
                stroke.color = rgba(rgb, 0.3f * alpha)
                stroke.strokeWidth = 1f / sc
                c.drawCircle(0f, 0f, 1f, stroke)
                c.drawCircle(0f, 0f, 0.55f, stroke)
            }
            c.restore()
        }
        stroke.strokeWidth = 1f
    }

    private fun fallbackHole(c: Canvas) {
        val rs = S.bhRs
        if (rs < 1) return
        c.save()
        c.translate(S.bhX, S.bhY)
        c.scale(rs, rs)
        c.rotate(deg(-0.13f))
        shaded.shader = holeShader
        shaded.color = -0x1 // opaque white: paint alpha 1 over the shader
        c.drawOval(HOLE_DISK, shaded)
        c.restore()
        circleFill(c, S.bhX, S.bhY, rs, -0x1000000)
        circleStroke(c, S.bhX, S.bhY, rs * 1.03f, rgba(255, 220, 180, 0.9f), 1.5f)
    }

    // ================================================================ orbits, tethers, stars
    private fun orbitGuides(c: Canvas, real: Boolean) {
        val a = S.l0Amt * (1 - S.searchAmt)
        if (a < 0.01f) return
        val ox = S.toScreenX(0f)
        val oy = S.toScreenY(0f)
        for (g in W.gals) {
            val r = CM.len(g.px, g.py) * S.cam.zoom
            if (real) {
                stroke.color = rgba(mixTo(c0, g.cat.rgb, WHITE, 0.5f), (0.03f + 0.1f * g.hover) * a)
                stroke.strokeWidth = 1f
                ellipseStroke(c, ox, oy, r, r * K.PY, stroke)
            } else {
                dotEllipse(c, ox, oy, r, r * K.PY, 9f, 1.3f, rgba(g.cat.rgb, (0.3f + 0.35f * g.hover) * a))
            }
        }
    }

    private fun tethers(c: Canvas, real: Boolean) {
        val base = S.l0Amt * (1 - S.searchAmt)
        if (base < 0.01f) return
        for (m in W.mods) {
            if (m.favAmt < 0.03f || m.sT > 0.05f) continue
            val g = m.gal
            val a = base * m.favAmt * (0.22f + 0.3f * m.hover)
            val mx = (m.tx + g.tx) / 2
            val my = (m.ty + g.ty) / 2
            val cx = mx + (S.bhX - mx) * 0.22f
            val cy = my + (S.bhY - my) * 0.22f
            if (real) {
                stroke.color = rgba(g.cat.rgb, a)
                stroke.strokeWidth = 1f
                path.reset()
                path.moveTo(g.tx, g.ty)
                path.quadTo(cx, cy, m.tx, m.ty)
                c.drawPath(path, stroke)
            } else {
                val n = min(DOT_CAP, max(6, (CM.len(m.tx - g.tx, m.ty - g.ty) / 7).toInt()))
                val buf = points(n)
                var k = 0
                for (i in 1 until n) {
                    val t = i.toFloat() / n
                    val it = 1 - t
                    buf[k * 2] = it * it * g.tx + 2 * it * t * cx + t * t * m.tx
                    buf[k * 2 + 1] = it * it * g.ty + 2 * it * t * cy + t * t * m.ty
                    k++
                }
                flushPoints(c, buf, k, 1.2f, rgba(g.cat.rgb, a * 1.6f))
            }
        }
    }

    private fun stars(c: Canvas, real: Boolean, gpu: Boolean) {
        val sysMod = W.sys?.m
        for (m in W.mods) {
            if (m === sysMod) continue
            val a = W.starAlpha(m)
            if (a < 0.01f || offscreen(m.tx, m.ty, 40f)) continue
            val fav = m.fav && m.favAmt > 0.5f
            if (gpu) {
                // stars and tails are on the GPU: thin favourite markers and ignition flashes only
                if (fav) favMarker(c, m.tx, m.ty, m.size, mixTo(c0, m.gal.cat.rgb, WHITE, 0.4f), a, 2f, 3f)
                if (m.flash > 0) drawFlash(c, m.tx, m.ty, m.size, m.gal.cat.rgb, m.flash, a)
            } else {
                drawStar(c, m, real, a, fav)
            }
        }
    }

    private fun favMarker(c: Canvas, x: Float, y: Float, s: Float, light: FloatArray, a: Float, pad0: Float, pad1: Float) {
        stroke.color = rgba(light, 0.6f * a)
        stroke.strokeWidth = 1f
        val r0 = s * 2.1f + pad0
        val r1 = s * 2.9f + pad1
        path.reset()
        for (i in 0 until 4) {
            val an = i * CM.PI / 2 + CM.PI / 4
            path.moveTo(x + cos(an) * r0, y + sin(an) * r0)
            path.lineTo(x + cos(an) * r1, y + sin(an) * r1)
        }
        c.drawPath(path, stroke)
    }

    private fun drawStar(c: Canvas, m: CModule, real: Boolean, a: Float, fav: Boolean) {
        val x = m.tx
        val y = m.ty
        val s = m.size
        val rgb = m.gal.cat.rgb
        val glow = m.glow
        val light = mixTo(c1, rgb, WHITE, 0.4f)
        if (real) {
            if (glow > 0.01f) {
                val hs = s * (2.4f + min(s, 7f) * 0.5f + 2 * m.hover)
                glow(c, x, y, hs, rgba(light, a * glow * 0.85f))
            }
            val core = mixTo(c0, EMBER, mixTo(c2, light, WHITE, 0.6f), glow)
            circleFill(c, x, y, max(1.3f, s * (0.45f + 0.23f * glow)), rgba(core, a * (0.8f + 0.2f * glow)))
            if (glow < 0.5f) circleStroke(c, x, y, s * 1.1f + 1.5f, rgba(mixTo(c0, EMBER, light, 0.4f), 0.45f * a * (1 - glow)))
            if (glow > 0.3f && s > 3) {
                val L = s * 4.5f * glow
                stroke.color = rgba(light, 0.35f * a * glow)
                stroke.strokeWidth = 0.8f
                c.drawLine(x - L, y, x + L, y, stroke)
                c.drawLine(x, y - L, x, y + L, stroke)
            }
        } else {
            if (glow > 0.05f) {
                circleFill(c, x, y, s * 0.72f, rgba(light, (0.25f + 0.75f * glow) * a))
                circleStroke(c, x, y, s * 1.45f, rgba(rgb, 0.8f * glow * a))
            }
            if (glow < 0.95f) circleStroke(c, x, y, s * 0.72f, rgba(150, 170, 195, 0.7f * (1 - glow) * a))
        }
        if (fav) favMarker(c, x, y, s, light, a, 0f, 0f)
        if (m.hover > 0.02f) circleStroke(c, x, y, s * 2 + 4, rgba(WHITE, 0.55f * m.hover * a))
        if (m.flash > 0) drawFlash(c, x, y, s, rgb, m.flash, a)
    }

    /** Ignition: the star swells in brightness and settles; nothing expands outwards. */
    private fun drawFlash(c: Canvas, x: Float, y: Float, s: Float, rgb: FloatArray, flash: Float, a: Float) {
        glow(c, x, y, s * (3.2f + 1.2f * flash), rgba(mixTo(c2, rgb, WHITE, 0.6f), flash * flash * 0.8f * a))
    }

    private fun activeHalo(c: Canvas, x: Float, y: Float, r: Float, base: FloatArray, act: Float, a: Float) {
        val k = CM.easeOut(min(1f, act * 1.6f)) // holds while editing, then fades
        glow(c, x, y, r * 2.6f, rgba(mixTo(c2, base, WHITE, 0.35f), 0.45f * k * a))
        circleStroke(c, x, y, r + 4, rgba(mixTo(c2, base, WHITE, 0.6f), 0.55f * k * a), 1.2f)
    }

    // ================================================================ star system
    /** Prototype planetColor, written into [out]. */
    private fun planetColor(out: FloatArray, s: CSetting, cat: FloatArray): FloatArray = when (s.type) {
        SType.Bool -> if (s.bool) mixTo(out, cat, WHITE, 0.15f) else OFF_GREY.copyInto(out)
        SType.Number -> mixTo(out, NUMBER_BASE, cat, 0.25f)
        SType.Enum -> mixTo(out, ENUM_BASE, cat, 0.15f)
        SType.Color -> (s.col ?: s.colorRgb).copyInto(out)
        SType.Key -> mixTo(out, KEY_BASE, cat, 0.15f)
        else -> NEUTRAL.copyInto(out)
    }

    private fun system(c: Canvas, real: Boolean) {
        val sys = W.sys ?: return
        val a = sys.vis
        if (a < 0.005f) return
        val m = sys.m
        val cat = m.gal.cat.rgb
        val z = S.cam.zoom
        val cx = sys.tcx
        val cy = sys.tcy

        // orbits + number tracks
        for (pl in sys.planets) {
            val s = pl.s
            val R = (if (s.orbitR.isNaN()) pl.P.orbitR else s.orbitR) * z
            val focusDim = (if (S.level == 3 && S.focusSet !== s) 0.45f else 1f) * pl.appear
            if (real) circleStroke(c, cx, cy, R, rgba(WHITE, (0.06f + 0.08f * s.hover) * a * focusDim))
            else dotEllipse(c, cx, cy, R, R, 8f, 1.3f, rgba(cat, (0.35f + 0.35f * s.hover) * a * focusDim))
            if (s.type == SType.Number) {
                val a0 = pl.P.ac - K.SPAN
                val a1 = pl.P.ac + K.SPAN
                stroke.strokeWidth = if (real) 3f else 2f
                stroke.color = rgba(WHITE, 0.12f * a * focusDim)
                arc(c, cx, cy, R, a0, a1, stroke)
                val cur = if (s.ang.isNaN()) pl.P.angle else s.ang
                val av = a0 + CM.clamp(CM.wrap(cur - pl.P.ac) + K.SPAN, 0f, 2 * K.SPAN)
                stroke.color = rgba(mixTo(c0, cat, WHITE, 0.3f), (0.55f + 0.3f * s.hover) * a * focusDim)
                arc(c, cx, cy, R, a0, av, stroke)
                // end ticks (and holo minor ticks)
                stroke.strokeWidth = 1f
                stroke.color = rgba(WHITE, 0.4f * a * focusDim)
                path.reset()
                tick(cx, cy, a0, R, 6f)
                tick(cx, cy, a1, R, 6f)
                if (!real) for (i in 1 until 10) tick(cx, cy, a0 + (a1 - a0) * i / 10, R, 3f)
                c.drawPath(path, stroke)
            }
        }

        drawSysStar(c, cx, cy, sys.starPx, cat, m.glow, m.flash, real, a, m.hover)

        for (pl in sys.planets) {
            val s = pl.s
            val focusDim = (if (S.level == 3 && S.focusSet !== s) 0.5f else 1f) * pl.appear
            drawPlanet(c, pl, sys, real, a * focusDim, cx, cy)
            // a group too full for moons wears its contents as a ring of dust (and is opened, not focused)
            if (pl.inner > 0) dust(c, pl, cat, real, a * focusDim * (0.75f + 0.25f * s.hover), max(pl.px + 8, pl.px * 1.9f))
            for (mo in pl.moons) {
                if (mo.form < 0.02f) continue
                drawMoon(c, mo, sys, real, a * focusDim * mo.form, cx, cy)
            }
        }
    }

    private fun tick(cx: Float, cy: Float, an: Float, R: Float, h: Float) {
        path.moveTo(cx + cos(an) * (R - h), cy + sin(an) * (R - h))
        path.lineTo(cx + cos(an) * (R + h), cy + sin(an) * (R + h))
    }

    private fun dust(c: Canvas, pl: Planet, cat: FloatArray, real: Boolean, da: Float, RR: Float) {
        if (da < 0.005f) return
        val s = pl.s
        val dustCol = mixTo(c1, cat, WHITE, 0.45f)
        val tilt = 0.42f
        val rot = -0.3f
        // faint continuous band so the ring reads as a shape, not as noise
        c.save()
        c.translate(pl.tx, pl.ty)
        c.rotate(deg(rot))
        c.scale(1f, tilt)
        circleStroke(c, 0f, 0f, RR, rgba(dustCol, (if (real) 0.1f else 0.14f) * da), max(5f, RR * 0.22f))
        if (real) circleStroke(c, 0f, 0f, RR, rgba(dustCol, 0.22f * da))
        else {
            dash.pathEffect = dash2x4
            dash.strokeWidth = 1f
            dash.color = rgba(dustCol, 0.35f * da)
            c.drawCircle(0f, 0f, RR, dash)
        }
        c.restore()
        // grains, brighter on the near side
        if (offscreen(pl.tx, pl.ty, RR * 1.3f)) return
        val r = CM.Rng(CM.hashStr(s.module.id + "/" + s.name))
        val cr = cos(rot)
        val sr = sin(rot)
        dots.blendMode = BlendMode.PLUS
        for (i in 0 until GRAINS) {
            val an = r() * CM.TAU + S.T * 0.12f * (0.6f + r() * 0.8f)
            val rr = RR * (0.82f + r() * 0.36f)
            val lx0 = cos(an) * rr
            val ly0 = sin(an) * rr * tilt
            val x = pl.tx + lx0 * cr - ly0 * sr
            val y = pl.ty + lx0 * sr + ly0 * cr
            val near = 0.55f + 0.45f * sin(an)
            val sz = 0.9f + r() * 1.6f
            dots.color = rgba(dustCol, (0.35f + 0.5f * r()) * near * da)
            dots.strokeWidth = sz
            c.drawPoint(x, y, dots)
        }
        dots.blendMode = BlendMode.SRC_OVER
    }

    private fun drawSysStar(c: Canvas, x: Float, y: Float, r: Float, cat: FloatArray, glow: Float, flash: Float, real: Boolean, a: Float, hover: Float) {
        val hot = mixTo(c1, cat, WHITE, 0.55f)
        if (real) {
            val cor = r * (3.2f + 1.2f * glow + 0.3f * hover)
            glow(c, x, y, cor, rgba(mixTo(c0, hot, if (glow > 0.5f) WHITE else EMBER, 0.2f), a * (0.25f + 0.75f * glow)))
            val gq = (glow * 32).roundToInt()
            val key = (1L shl 40) or (gq.toLong() shl 24) or (CM.toArgb(cat).toLong() and 0xffffff)
            val gl = gq / 32f
            val sh = shader(key) {
                val lit = CM.mix(floatArrayOf(110f, 40f, 28f), WHITE, gl)
                val edge = CM.mix(floatArrayOf(60f, 18f, 12f), CM.mix(cat, WHITE, 0.55f), gl)
                Shader.makeTwoPointConicalGradient(
                    Point(-0.15f, -0.15f), 0f, Point(0f, 0f), 1f,
                    intArrayOf(CM.toArgb(lit), CM.toArgb(CM.mix(lit, edge, 0.6f)), CM.toArgb(edge)),
                    floatArrayOf(0f, 0.7f, 1f),
                )
            }
            if (!offscreen(x, y, r)) {
                c.save()
                c.translate(x, y)
                c.scale(r, r)
                shaded.shader = sh
                shaded.color = rgba(WHITE, a)
                c.drawCircle(0f, 0f, 0.85f + 0.15f * glow, shaded)
                c.restore()
            }
        } else {
            circleFill(c, x, y, r, rgba(cat, (0.12f + 0.3f * glow) * a))
            circleStroke(c, x, y, r, rgba(mixTo(c0, cat, WHITE, 0.4f), (0.5f + 0.5f * glow) * a), 1.5f)
            c.save()
            c.rotate(deg(S.T * 0.3f), x, y)
            dash.pathEffect = dash4x6
            dash.strokeWidth = 1f
            dash.color = rgba(cat, 0.45f * (0.3f + glow) * a)
            c.drawCircle(x, y, r * 1.35f, dash)
            c.restore()
            circleFill(c, x, y, r * 0.18f, rgba(WHITE, (0.4f + 0.6f * glow) * a))
        }
        if (hover > 0.02f) circleStroke(c, x, y, r * 1.18f + 6, rgba(WHITE, 0.4f * hover * a))
        if (flash > 0) drawFlash(c, x, y, r * 0.8f, cat, flash, a)
    }

    private fun sphere(c: Canvas, x: Float, y: Float, r: Float, base: FloatArray, lx: Float, ly: Float, a: Float, real: Boolean, night: Boolean) {
        if (r <= 0f || offscreen(x, y, r + 2)) return
        if (real) {
            val key = (2L shl 40) or (if (night) 1L shl 32 else 0L) or (CM.toArgb(base).toLong() and 0xffffff)
            val sh = shader(key) {
                Shader.makeTwoPointConicalGradient(
                    Point(0.5f, 0f), 0.05f, Point(0f, 0f), 1.05f,
                    intArrayOf(
                        CM.toArgb(CM.mix(base, WHITE, 0.45f)),
                        CM.toArgb(base),
                        CM.toArgb(CM.mix(base, BLACK, if (night) 0.92f else 0.82f)),
                    ),
                    floatArrayOf(0f, 0.45f, 1f),
                )
            }
            c.save()
            c.translate(x, y)
            c.rotate(deg(atan2(ly, lx)))
            c.scale(r, r)
            shaded.shader = sh
            shaded.color = rgba(WHITE, a)
            c.drawCircle(0f, 0f, 1f, shaded)
            c.restore()
        } else {
            circleFill(c, x, y, r, rgba(base, (if (night) 0.12f else 0.45f) * a))
            val col = rgba(mixTo(c2, base, WHITE, 0.35f), (if (night) 0.55f else 0.95f) * a)
            if (night) {
                dash.pathEffect = dash3x3
                dash.strokeWidth = 1.3f
                dash.color = col
                c.drawCircle(x, y, r, dash)
            } else circleStroke(c, x, y, r, col, 1.3f)
        }
    }

    private fun drawPlanet(c: Canvas, pl: Planet, sys: StarSystem, real: Boolean, a: Float, cx: Float, cy: Float) {
        val s = pl.s
        val x = pl.tx
        val y = pl.ty
        val r = pl.px
        if (a < 0.005f || offscreen(x, y, r * 3 + 40)) return
        val cat = sys.m.gal.cat.rgb
        val base = planetColor(baseBuf, s, cat)
        var lx = cx - x
        var ly = cy - y
        val ll = CM.len(lx, ly).let { if (it == 0f) 1f else it }
        lx /= ll; ly /= ll
        val night = s.type == SType.Bool && !s.bool
        val listening = s.type == SType.Key && s.bind?.isListening == true

        if (s.type == SType.Bool && s.form > 0.02f) {
            // atmosphere glow when on
            glow(c, x, y, r * 2.6f, rgba(mixTo(c0, cat, WHITE, 0.3f), (if (real) 0.5f else 0.35f) * s.form * a))
        }
        if (s.type == SType.Key) keyRing(c, x, y, r, base, listening, a, back = true)
        sphere(c, x, y, r, base, lx, ly, a, real, night)
        if (real && night) {
            // thin lit rim facing the star
            stroke.color = rgba(190, 200, 220, 0.45f * a)
            stroke.strokeWidth = 1f
            val la = atan2(ly, lx)
            arc(c, x, y, r, la - 1.1f, la + 1.1f, stroke)
        }
        if (s.type == SType.Key) keyRing(c, x, y, r, base, listening, a, back = false)
        if (s.type == SType.Enum) {
            val n = s.options.size
            if (n > 0) {
                val R = r + max(4f, r * 0.3f)
                val gap = 0.16f
                stroke.strokeWidth = max(2f, r * 0.16f)
                stroke.color = rgba(WHITE, 0.16f * a)
                for (i in 0 until n) {
                    val a0 = -CM.PI / 2 + i.toFloat() / n * CM.TAU + gap / 2
                    arc(c, x, y, R, a0, a0 + CM.TAU / n - gap, stroke)
                }
                val segPos = if (s.seg.isNaN()) s.enumIndex.toFloat() else s.seg
                val h0 = -CM.PI / 2 + segPos / n * CM.TAU + gap / 2
                stroke.color = rgba(mixTo(c0, base, WHITE, 0.5f), a)
                arc(c, x, y, R, h0, h0 + CM.TAU / n - gap, stroke)
            }
        }
        val hueShown = s.type == SType.Color && S.level == 3 && S.focusSet === s
        if (hueShown) hueRing(c, pl, a)
        if (s.type == SType.Color && real) glow(c, x, y, r * 2.2f, rgba(base, 0.3f * a))
        if (!hueShown && (s.hover > 0.02f || s.focus > 0.02f)) {
            val col = rgba(WHITE, max(0.5f * s.hover, 0.7f * s.focus) * a)
            val rr = r + 9 + 4 * s.focus
            if (s.focus > 0.02f) {
                c.save()
                c.rotate(deg(S.T * 0.5f), x, y)
                dash.pathEffect = dash5x5
                dash.strokeWidth = 1f
                dash.color = col
                c.drawCircle(x, y, rr, dash)
                c.restore()
            } else circleStroke(c, x, y, rr, col)
        }
        if (s.active > 0) activeHalo(c, x, y, r, base, s.active, a)
    }

    /** Half of the tilted key ring: the back half before the sphere, the front half after it. */
    private fun keyRing(c: Canvas, x: Float, y: Float, r: Float, base: FloatArray, listening: Boolean, a: Float, back: Boolean) {
        val pulse = if (listening) 0.5f + 0.5f * sin(S.time * 10) else 0.55f
        stroke.color = rgba(mixTo(c0, base, WHITE, 0.3f), pulse * a)
        stroke.strokeWidth = max(1.5f, r * 0.18f)
        c.save()
        c.rotate(deg(-0.35f), x, y)
        c.drawArc(x - r * 2, y - r * 0.62f, x + r * 2, y + r * 0.62f, if (back) 180f else 0f, 180f, false, stroke)
        c.restore()
    }

    private fun hueRing(c: Canvas, pl: Planet, a: Float) {
        val s = pl.s
        val x = pl.tx
        val y = pl.ty
        val R = W.hueRingR(pl)
        c.save()
        c.translate(x, y)
        c.rotate(-90f)
        shadedStroke.shader = hueShader
        shadedStroke.strokeWidth = 7f
        shadedStroke.color = rgba(WHITE, 0.9f * a)
        c.drawCircle(0f, 0f, R, shadedStroke)
        c.restore()
        val value = s.colorRgb
        val hsv = CM.rgb2hsv(value)
        val an = hsv[0] / 360 * CM.TAU - CM.PI / 2
        val kx = x + cos(an) * R
        val ky = y + sin(an) * R
        circleFill(c, kx, ky, 7.5f, rgba(value, a))
        circleStroke(c, kx, ky, 7.5f, rgba(WHITE, 0.95f * a), 2f)
    }

    private fun drawMoon(c: Canvas, mo: Moon, sys: StarSystem, real: Boolean, a: Float, cx: Float, cy: Float) {
        val s = mo.s
        val cat = sys.m.gal.cat.rgb
        val r = sys.mPx * (0.5f + 0.5f * mo.form) * (1 + 0.2f * s.hover) * W.pop(s)
        if (a < 0.005f || offscreen(mo.tx, mo.ty, r * 3 + 30)) return
        val base = planetColor(baseBuf, s, cat)
        var lx = cx - mo.tx
        var ly = cy - mo.ty
        val ll = CM.len(lx, ly).let { if (it == 0f) 1f else it }
        lx /= ll; ly /= ll
        if (s.type == SType.Bool && s.bool) glow(c, mo.tx, mo.ty, r * 2.4f, rgba(mixTo(c0, cat, WHITE, 0.3f), 0.35f * a))
        sphere(c, mo.tx, mo.ty, r, base, lx, ly, a, real, s.type == SType.Bool && !s.bool)
        if (s.type == SType.Enum) {
            val n = s.options.size
            if (n > 0) {
                stroke.strokeWidth = 1.5f
                stroke.color = rgba(WHITE, 0.15f * a)
                for (i in 0 until n) {
                    val a0 = -CM.PI / 2 + i.toFloat() / n * CM.TAU + 0.12f
                    arc(c, mo.tx, mo.ty, r + 3.5f, a0, a0 + CM.TAU / n - 0.24f, stroke)
                }
                val segPos = if (s.seg.isNaN()) s.enumIndex.toFloat() else s.seg
                val h0 = -CM.PI / 2 + segPos / n * CM.TAU + 0.12f
                stroke.color = rgba(WHITE, 0.9f * a)
                arc(c, mo.tx, mo.ty, r + 3.5f, h0, h0 + CM.TAU / n - 0.24f, stroke)
            }
        }
        val mt = W.moonTrack(mo, sys)
        if (mt != null) {
            val span = (s.max - s.min).let { if (it == 0.0) 1.0 else it }
            val f = CM.clamp(((s.number - s.min) / span).toFloat(), 0f, 1f)
            val R = mt[0]
            val a0 = mt[1] - mt[2]
            val a1 = mt[1] + mt[2]
            val av = a0 + (a1 - a0) * f
            stroke.strokeWidth = 3.5f
            stroke.color = rgba(WHITE, 0.16f * a)
            arc(c, mo.tx, mo.ty, R, a0, a1, stroke)
            stroke.color = rgba(mixTo(c0, cat, WHITE, 0.35f), (0.75f + 0.25f * s.hover) * a)
            arc(c, mo.tx, mo.ty, R, a0, av, stroke)
            circleFill(c, mo.tx + cos(av) * R, mo.ty + sin(av) * R, 3.2f + 1.2f * s.hover, rgba(WHITE, a))
        } else if (s.hover > 0.02f) {
            circleStroke(c, mo.tx, mo.ty, r + 6, rgba(WHITE, 0.6f * s.hover * a))
        }
        if (s.active > 0) activeHalo(c, mo.tx, mo.ty, r, base, s.active, a)
    }

    // ================================================================ drag overlays
    private fun dragOverlays(c: Canvas) {
        val d = S.drag ?: return
        if (!d.active) return
        val z = S.cam.zoom
        val ox = S.toScreenX(0f)
        val oy = S.toScreenY(0f)
        stroke.strokeWidth = 1f
        when (d) {
            is DragState.GalaxyDrag -> {
                val g = d.g
                val r = CM.len(g.dragX, g.dragY)
                // Roche limit
                val near = CM.smooth(K.R_MIN * 1.6f, K.R_MIN, r)
                stroke.color = rgba(255, 90, 70, 0.18f + 0.6f * near)
                stroke.strokeWidth = 1 + near
                dashEllipse(c, ox, oy, K.R_MIN * z, K.R_MIN * z * K.PY, 6f, 6f, 0f, stroke)
                stroke.color = rgba(160, 190, 255, 0.15f)
                stroke.strokeWidth = 1f
                ellipseStroke(c, ox, oy, K.R_MAX * z, K.R_MAX * z * K.PY, stroke)
                // predicted orbit
                val rr = CM.len(g.px, g.py) * z
                val col = mixTo(c0, g.cat.rgb, WHITE, 0.3f)
                stroke.color = rgba(col, 0.75f)
                dashEllipse(c, ox, oy, rr, rr * K.PY, 10f, 8f, S.time * 20, stroke)
                // direction of orbital motion
                val ga = atan2(g.py, g.px) + 0.18f
                val ax = ox + cos(ga) * rr
                val ay = oy + sin(ga) * rr * K.PY
                val ta = atan2(cos(ga) * K.PY, -sin(ga))
                path.reset()
                path.moveTo(ax + cos(ta) * 8, ay + sin(ta) * 8)
                path.lineTo(ax + cos(ta + 2.5f) * 6, ay + sin(ta + 2.5f) * 6)
                path.lineTo(ax + cos(ta - 2.5f) * 6, ay + sin(ta - 2.5f) * 6)
                path.closePath()
                fill.color = rgba(col, 0.85f)
                c.drawPath(path, fill)
                // Hill spheres
                val hr = K.HILL * z
                for (o in W.gals) {
                    val dd = CM.len(o.px - g.px, o.py - g.py)
                    val clash = o !== g && dd < K.HILL * 2.05f
                    stroke.color = if (clash) rgba(255, 140, 90, 0.55f) else rgba(o.cat.rgb, if (o === g) 0.4f else 0.14f)
                    if (o === g) ellipseStroke(c, o.tx, o.ty, hr, hr * K.PY, stroke)
                    else dashEllipse(c, o.tx, o.ty, hr, hr * K.PY, 3f, 5f, 0f, stroke)
                }
            }
            is DragState.FavDrag -> {
                val g = d.m.gal
                for (L in K.LAG_NAMES) {
                    W.lagPoint(g, L, pt)
                    val x = S.toScreenX(pt[0])
                    val y = S.toScreenY(pt[1])
                    val on = d.nearest == L
                    stroke.color = if (on) rgba(WHITE, 0.9f) else rgba(g.cat.rgb, 0.5f)
                    stroke.strokeWidth = if (on) 1.6f else 1f
                    c.drawCircle(x, y, if (on) 16f else 11f, stroke)
                    path.reset()
                    path.moveTo(x - 20, y); path.lineTo(x - 13, y)
                    path.moveTo(x + 20, y); path.lineTo(x + 13, y)
                    path.moveTo(x, y - 20); path.lineTo(x, y - 13)
                    path.moveTo(x, y + 20); path.lineTo(x, y + 13)
                    c.drawPath(path, stroke)
                }
                stroke.strokeWidth = 1f
            }
            is DragState.StarDrag -> {
                val g = d.m.gal
                val M = g.m
                // star orbit limits in the galaxy disk (the dash scales with the disk, like the prototype)
                c.save()
                c.concat(Matrix33(M.a * z, M.b * z, g.tx, M.c * z, M.d * z, g.ty, 0f, 0f, 1f))
                val effect = PathEffect.makeDash(floatArrayOf(6 / z, 6 / z), 0f)
                dash.pathEffect = effect
                dash.strokeWidth = 1 / z
                dash.color = rgba(g.cat.rgb, 0.45f)
                c.drawCircle(0f, 0f, K.STAR_MAX, dash)
                c.drawCircle(0f, 0f, K.STAR_MIN, dash)
                c.restore()
                dash.pathEffect = dash5x5
                effect.close()
                for (o in g.mods) {
                    if (o.favAmt > 0.5f) continue
                    circleStroke(c, o.tx, o.ty, K.STAR_GAP / 2 * z, rgba(WHITE, if (o === d.m) 0.4f else 0.1f))
                }
            }
            else -> {}
        }
        stroke.strokeWidth = 1f
    }

    override fun close() {
        shaders.values.forEach { it.close() }
        shaders.clear()
        hueShader.close()
        holeShader.close()
        dash2x4.close(); dash3x3.close(); dash4x6.close(); dash5x5.close()
        fill.close(); stroke.close(); dash.close(); dots.close(); glowPaint.close(); shaded.close(); shadedStroke.close()
        path.close()
    }

    private companion object {
        const val DOT_CAP = 1200
        const val DASH_CAP = 600
        const val GRAINS = 120

        val WHITE = floatArrayOf(255f, 255f, 255f)
        val BLACK = floatArrayOf(0f, 0f, 0f)
        val EMBER = floatArrayOf(150f, 92f, 76f)
        val OFF_GREY = floatArrayOf(58f, 64f, 78f)
        val NUMBER_BASE = floatArrayOf(110f, 150f, 205f)
        val ENUM_BASE = floatArrayOf(205f, 160f, 115f)
        val KEY_BASE = floatArrayOf(160f, 150f, 205f)
        val NEUTRAL = floatArrayOf(150f, 150f, 150f)

        val FIELD_N = intArrayOf(500, 1200, 2400, 4000) // CosmicQuality order: Low, Medium, High, Ultra
        val FIELD_REAL = arrayOf(floatArrayOf(255f, 222f, 190f), floatArrayOf(190f, 205f, 255f), floatArrayOf(255f, 170f, 205f))
        val FIELD_HOLO = arrayOf(floatArrayOf(120f, 210f, 255f), floatArrayOf(170f, 235f, 255f), floatArrayOf(90f, 160f, 230f))

        val UNIT_GLOW: Rect = Rect.makeLTRB(-1.2f, -1.2f, 1.2f, 1.2f)
        val CORE_GLOW: Rect = Rect.makeLTRB(-0.32f, -0.32f, 0.32f, 0.32f)
        val HOLE_DISK: Rect = Rect.makeLTRB(-3.3f, -0.9f, 3.3f, 0.9f)
    }
}
