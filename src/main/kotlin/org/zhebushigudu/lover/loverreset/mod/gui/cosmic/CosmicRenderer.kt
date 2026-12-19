package org.zhebushigudu.lover.loverreset.mod.gui.cosmic

import org.jetbrains.skia.*
import org.zhebushigudu.lover.loverreset.ui.compose.graphics.GpuSurface
import org.zhebushigudu.lover.loverreset.ui.compose.graphics.GpuWarmupScope
import kotlin.math.*

/**
 * GPU half of the star map (prototype post.js + app.js render). Per frame:
 *  1. the canvas scene (orbits, systems, overlays) into an 8-bit layer A,
 *  2. field stars, galaxy sprites, module stars and comet tails additively into the HDR layer P,
 *  3. the main pass composes background + A + P, lensed by the black hole (ray traced on medium+),
 *  4. bloom (dual filter pyramid), then tonemap/vignette/grain onto the screen with the open alpha.
 * Everything runs at a reduced scene resolution chosen by quality; the HUD is drawn on top in
 * full resolution. Until [CosmicGpu.ready] a plain canvas rendering stands in.
 */
internal class CosmicRenderer(private val S: CosmicState, private val W: CosmicWorld?) : AutoCloseable {
    private val layerA = GpuSurface(ColorType.RGBA_8888, ColorType.RGBA_8888)
    private val layerP = GpuSurface()
    private val mainT = GpuSurface()
    private val downs = Array(MAX_BLOOM) { GpuSurface() }
    private val ups = Array(MAX_BLOOM) { GpuSurface() }

    private val paint = Paint()
    private val addPaint = Paint().apply { blendMode = BlendMode.PLUS; isAntiAlias = false }
    /**
     * Point quads output light with zero alpha, so premultiplied src-over already adds them. PLUS
     * on a float target is a shader blend that reads the destination, which is undefined where
     * triangles of the same draw overlap (it punched dark blocks into the glow next to stars).
     */
    private val pointPaint = Paint().apply { blendMode = BlendMode.SRC_OVER; isAntiAlias = false }
    private val garbage = ArrayList<AutoCloseable>()
    private var black: Image? = null

    // vertex buffers for the point pass, grown on demand
    private var pos = FloatArray(0)
    private var tex = FloatArray(0)
    private var col = IntArray(0)
    private var idx = ShortArray(0)
    private var quads = 0

    fun render(canvas: Canvas, scene: CosmicScene, hud: CosmicHud) {
        if (!CosmicGpu.ready) {
            fallback(canvas, scene)
        } else {
            try {
                gpu(canvas, scene)
            } finally {
                garbage.forEach { it.close() }
                garbage.clear()
            }
        }
        canvas.save()
        canvas.scale(S.dpr, S.dpr)
        hud.draw(canvas)
        canvas.restore()
    }

    private fun fallback(canvas: Canvas, scene: CosmicScene) {
        canvas.save()
        canvas.scale(S.dpr, S.dpr)
        paint.reset()
        paint.alpha = (CM.smooth(0f, 0.6f, S.openAmt) * 255).roundToInt()
        canvas.saveLayer(Rect.makeWH(S.W, S.H), paint)
        scene.draw(canvas, false)
        canvas.restore()
        canvas.restore()
    }

    /** Scene pixels per logical pixel: a share of device resolution, capped in total pixels. */
    private fun sceneScale(): Float {
        val q = S.quality.ordinal
        val byDevice = S.dpr * SCENE_SCALE[q]
        val byBudget = sqrt(SCENE_PIXELS[q] / max(1f, S.W * S.H))
        return max(0.25f, min(byDevice, byBudget))
    }

    private fun <T : AutoCloseable> T.frame(): T = also { garbage += it }

    private fun gpu(canvas: Canvas, scene: CosmicScene) {
        val pr = sceneScale()
        val w = max(1, (S.W * pr).roundToInt())
        val h = max(1, (S.H * pr).roundToInt())
        val real = S.real
        val q = S.quality

        // 1. canvas scene
        val a = layerA.ensure(w, h) ?: return fallback(canvas, scene)
        a.canvas.clear(0)
        a.canvas.save()
        a.canvas.scale(pr, pr)
        scene.draw(a.canvas, true)
        a.canvas.restore()
        val imgA = a.makeImageSnapshot().frame()

        // 2. particles
        val p = layerP.ensure(w, h) ?: return fallback(canvas, scene)
        p.canvas.clear(0)
        particles(p.canvas, pr, real)
        val imgP = p.makeImageSnapshot().frame()

        // 3. main
        val m = mainT.ensure(w, h) ?: return fallback(canvas, scene)
        val mb = CosmicGpu.main.builder
        mb.child("uA", imgA.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR, null).frame())
        mb.child("uP", imgP.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR, null).frame())
        mainUniforms(mb, pr, w, h, real, q)
        drawPass(m, w, h, mb)
        val imgMain = m.makeImageSnapshot().frame()

        // 4. bloom
        val levels = BLOOM_LEVELS[q.ordinal]
        var bloom: Image? = null
        if (levels > 0) bloom = bloom(imgMain, w, h, levels, CM.lerp(0.75f, 0.72f, S.realMix))

        // 5. final onto the screen
        val dw = S.W * S.dpr
        val dh = S.H * S.dpr
        val fb = CosmicGpu.final.builder
        fb.child("uMain", imgMain.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR, null).frame())
        fb.child("uBloom", (bloom ?: imgMain).makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR, null).frame())
        fb.uniform("uRes", dw, dh)
        fb.uniform("uMainSize", w.toFloat(), h.toFloat())
        fb.uniform("uBloomSize", (bloom?.width ?: w).toFloat(), (bloom?.height ?: h).toFloat())
        fb.uniform("uBloomI", CM.lerp(0.45f, 0.7f, S.realMix))
        fb.uniform("uHasBloom", if (bloom != null) 1f else 0f)
        fb.uniform("uReal", S.realMix)
        fb.uniform("uGrain", if (q == CosmicQuality.High || q == CosmicQuality.Ultra) 1f else 0f)
        fb.uniform("uCA", if (q == CosmicQuality.Ultra) 1f else 0f)
        fb.uniform("uAlpha", CM.smooth(0f, 0.3f, S.openAmt))
        fb.uniform("uTime", S.time % 1000f)
        fb.uniform("uBHr", S.bhRs * S.dpr)
        fb.uniform("uBHc", S.bhX / S.W, S.bhY / S.H)
        val fin = fb.makeShader(null).frame()
        paint.reset()
        paint.shader = fin
        canvas.drawRect(Rect.makeWH(dw, dh), paint)
        paint.shader = null
    }

    private fun drawPass(target: Surface, w: Int, h: Int, builder: RuntimeShaderBuilder) {
        val shader = builder.makeShader(null).frame()
        paint.reset()
        paint.blendMode = BlendMode.SRC
        paint.shader = shader
        target.canvas.drawRect(Rect.makeWH(w.toFloat(), h.toFloat()), paint)
        paint.shader = null
    }

    private fun bloom(src: Image, w: Int, h: Int, levels: Int, threshold: Float): Image? {
        var bw = w
        var bh = h
        val downImg = arrayOfNulls<Image>(levels)
        var prev = src
        for (i in 0 until levels) {
            bw = max(1, bw / 2)
            bh = max(1, bh / 2)
            val t = downs[i].ensure(bw, bh) ?: return null
            val shader = if (i == 0) CosmicGpu.prefilter else CosmicGpu.down
            val b = shader.builder
            b.child("uTex", prev.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR, null).frame())
            b.uniform("uScale", prev.width.toFloat() / bw, prev.height.toFloat() / bh)
            if (i == 0) b.uniform("uThr", threshold)
            drawPass(t, bw, bh, b)
            prev = t.makeImageSnapshot().frame()
            downImg[i] = prev
        }
        var cur = prev
        for (i in levels - 2 downTo 0) {
            val base = downImg[i]!!
            val t = ups[i].ensure(base.width, base.height) ?: return null
            val b = CosmicGpu.up.builder
            b.child("uTex", cur.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR, null).frame())
            b.child("uBase", base.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR, null).frame())
            b.uniform("uScale", cur.width.toFloat() / base.width, cur.height.toFloat() / base.height)
            drawPass(t, base.width, base.height, b)
            cur = t.makeImageSnapshot().frame()
        }
        return cur
    }

    private fun blackImage(): Image = black ?: run {
        val bmp = Bitmap().apply { allocN32Pixels(2, 2); erase(0) }
        Image.makeFromBitmap(bmp).also { bmp.close(); black = it }
    }

    private fun mainUniforms(b: RuntimeShaderBuilder, pr: Float, w: Int, h: Int, real: Boolean, q: CosmicQuality) {
        val W0 = S.W
        val H0 = S.H
        b.uniform("uRes", w.toFloat(), h.toFloat())
        b.uniform("uBH", S.bhX * pr, h - S.bhY * pr, S.bhRs * pr)
        b.uniform("uTime", S.time % 1000f)
        b.uniform("uContent", CM.easeInOut(CM.smooth(0.12f, 1f, S.openAmt)))
        b.uniform("uHunger", S.hunger)
        b.uniform("uSearch", S.searchAmt)
        b.uniform("uReal", S.realMix)
        b.uniform("uLensK", S.lensK)
        b.uniform("uPartK", 1f / CosmicShaders.PART_SCALE)
        val rt = q.ordinal - 1
        b.uniform("uRT", if (rt >= 0) 1f else 0f)
        b.uniform("uRTSteps", if (rt >= 0) RT_STEPS[rt] else 0f)
        b.uniform("uRTRad", if (rt >= 0) RT_RADIUS[rt] else 0f)
        b.uniform("uRTStep", if (rt >= 0) RT_STEP[rt] else 0.1f)

        // parallax star tiles: pattern space = (P/pr - C)/sc + H
        val look = S.look
        val tiles = CosmicSprites.tiles(look, q)
        val motionOn = S.motion != CosmicMotion.Minimal
        for (i in 0 until 3) {
            val img = tiles?.getOrNull(i)
            val f = TILE_PAR[i]
            val sc = CM.clamp(exp(S.parZoom * f * 0.18f), 1f, 1.45f)
            val cx = W0 / 2 + if (motionOn) S.parX * f else 0f
            val cy = H0 / 2 + if (motionOn) S.parY * f else 0f
            b.child("uT$i", (img ?: blackImage()).makeShader(FilterTileMode.REPEAT, FilterTileMode.REPEAT, SamplingMode.LINEAR, null).frame())
            b.uniform("uTile$i", 1f / (pr * sc), -cx / sc + W0 / 2, -cy / sc + H0 / 2, if (img == null) 0f else if (real) 1f else 0.8f)
        }
        val neb = if (real && q != CosmicQuality.Low) CosmicSprites.nebula() else null
        if (neb != null) {
            val sc = max(W0, H0) * 1.7f / neb.width * min(1.5f, exp(S.parZoom * 0.04f))
            val nw = neb.width * sc
            val nh = neb.height * sc
            b.child("uNeb", neb.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR, null).frame())
            b.uniform("uNebRect", (W0 / 2 - nw / 2 + S.parX * 0.05f) * pr, (H0 / 2 - nh / 2 + S.parY * 0.05f) * pr, nw * pr, nh * pr)
            b.uniform("uNebSize", neb.width.toFloat(), neb.height.toFloat())
            b.uniform("uNebA", 0.8f)
        } else {
            b.child("uNeb", blackImage().makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR, null).frame())
            b.uniform("uNebRect", 0f, 0f, 1f, 1f)
            b.uniform("uNebSize", 2f, 2f)
            b.uniform("uNebA", 0f)
        }
        val cx = S.toScreenX(0f)
        val cy = S.toScreenY(0f)
        val z = S.cam.zoom
        val fade = 1 - CM.smooth(2.5f, 9f, z / S.zoomL1)
        val rx = 1250 * z
        val R = max(W0, H0) * 1.25f
        if (real) b.uniform("uBase", 1 / 255f, 2 / 255f, 6 / 255f) else b.uniform("uBase", 2 / 255f, 6 / 255f, 15 / 255f)
        if (real) b.uniform("uGlow", 0f, 0f, 1f, 0f) else b.uniform("uGlow", S.bhX * pr, S.bhY * pr, R * pr, 0.55f)
        b.uniform("uGlowCol", 18 / 255f, 52 / 255f, 96 / 255f)
        if (real) b.uniform("uHaze", cx * pr, cy * pr, rx * pr, 0.42f * fade) else b.uniform("uHaze", 0f, 0f, 1f, 0f)
        b.uniform("uHazeCol", 120 / 255f, 70 / 255f, 150 / 255f)
        if (real) b.uniform("uCore", cx * pr, cy * pr, rx * 0.45f * pr, 0.16f * fade) else b.uniform("uCore", 0f, 0f, 1f, 0f)
        b.uniform("uCoreCol", 1f, 170 / 255f, 110 / 255f)
        b.uniform("uPY", K.PY)
        val gx = if (S.gridX.isNaN()) S.bhX else S.gridX
        val gy = if (S.gridY.isNaN()) S.bhY else S.gridY
        b.uniform("uGrid", gx * pr, gy * pr, 120 * S.gridScale * pr, CM.lerp(K.PY, 1f, S.l1Amt))
        b.uniform("uGrid2", (S.T * 0.004f) % CM.TAU, if (real) 0f else 1f, 0f, 0f)
    }

    // ================================================================ particle layer
    private fun particles(c: Canvas, pr: Float, real: Boolean) {
        val world = W ?: return
        // field stars
        quads = 0
        field(world, pr, real)
        flushPoints(c, holo = !real)
        galaxies(c, world, pr, real)
        quads = 0
        stars(world, pr, real)
        flushPoints(c, holo = !real)
    }

    private fun ensureQuads(n: Int) {
        if (pos.size >= n * 8) return
        var cap = max(256, pos.size / 8)
        while (cap < n) cap *= 2
        cap = min(cap, MAX_QUADS)
        pos = pos.copyOf(cap * 8)
        tex = tex.copyOf(cap * 8)
        col = col.copyOf(cap * 4)
        idx = ShortArray(cap * 6).also { ix ->
            for (i in 0 until cap) {
                val v = (i * 4).toShort()
                val o = i * 6
                ix[o] = v; ix[o + 1] = (v + 1).toShort(); ix[o + 2] = (v + 2).toShort()
                ix[o + 3] = (v + 2).toShort(); ix[o + 4] = (v + 1).toShort(); ix[o + 5] = (v + 3).toShort()
            }
        }
    }

    /**
     * One point quad: [half] px around (x, y), local u spans ±[ext]; [cellX]/[cellY] carry the
     * per-point parameters (see CosmicShaders.POINTS).
     */
    private fun quad(x: Float, y: Float, half: Float, ext: Float, cellX: Int, cellY: Int, color: Int) {
        if (quads >= MAX_QUADS) return
        ensureQuads(quads + 1)
        val o = quads * 8
        val bx = 64f * cellX
        val by = 64f * cellY
        pos[o] = x - half; pos[o + 1] = y - half
        pos[o + 2] = x + half; pos[o + 3] = y - half
        pos[o + 4] = x - half; pos[o + 5] = y + half
        pos[o + 6] = x + half; pos[o + 7] = y + half
        tex[o] = bx - ext; tex[o + 1] = by - ext
        tex[o + 2] = bx + ext; tex[o + 3] = by - ext
        tex[o + 4] = bx - ext; tex[o + 5] = by + ext
        tex[o + 6] = bx + ext; tex[o + 7] = by + ext
        val ci = quads * 4
        col[ci] = color; col[ci + 1] = color; col[ci + 2] = color; col[ci + 3] = color
        quads++
    }

    private fun flushPoints(c: Canvas, holo: Boolean) {
        if (quads == 0) return
        val n = quads
        val b = CosmicGpu.points.builder
        b.uniform("uHolo", if (holo) 1f else 0f)
        b.uniform("uGain", CosmicShaders.PART_SCALE)
        val shader = b.makeShader(null).frame()
        pointPaint.shader = shader
        val positions = if (pos.size == n * 8) pos else pos.copyOf(n * 8)
        val texs = if (tex.size == n * 8) tex else tex.copyOf(n * 8)
        val cols = if (col.size == n * 4) col else col.copyOf(n * 4)
        val ix = if (idx.size == n * 6) idx else idx.copyOf(n * 6)
        c.drawVertices(VertexMode.TRIANGLES, positions, cols, texs, ix, BlendMode.MODULATE, pointPaint)
        pointPaint.shader = null
        quads = 0
    }

    private fun argb(r: Float, g: Float, b: Float): Int {
        fun ch(v: Float) = (v.coerceIn(0f, 1f) * 255 + 0.5f).toInt()
        return (0xff shl 24) or (ch(r) shl 16) or (ch(g) shl 8) or ch(b)
    }

    private fun field(world: CosmicWorld, pr: Float, real: Boolean) {
        val z = S.cam.zoom
        val fade = 1 - CM.smooth(2.5f, 9f, z / S.zoomL1)
        if (fade < 0.01f) return
        val n = min(FIELD_N[S.quality.ordinal], world.field.size / 5)
        val ox = S.toScreenX(0f) * pr
        val oy = S.toScreenY(0f) * pr
        val rot = K.OMEGA * S.T
        val cols = if (real) FIELD_REAL else FIELD_HOLO
        val sizeK = min(1.6f, sqrt(z / S.zoomL0))
        val f = world.field
        val wpx = S.W * pr
        val hpx = S.H * pr
        val cellY = 2 // kind 2, layer 0
        for (i in 0 until n) {
            val o = i * 5
            val ang = f[o + 1] + rot
            val sa = sin(ang)
            val x = ox + cos(ang) * f[o] * z * pr
            val y = oy + sa * K.PY * f[o] * z * pr
            val size = (0.7f + f[o + 4] * 1.1f) * (1 + 0.25f * sa) * sizeK * pr
            val half = max(size * 1.8f, 1.6f) / 2
            if (x < -half || y < -half || x > wpx + half || y > hpx + half) continue
            val cc = cols[f[o + 3].toInt().coerceIn(0, 2)]
            val k = (if (f[o + 2] > 0.6f) 0.95f else 0.5f) * fade * min(1f, size * size / 2)
            quad(x, y, half, 1f, 0, cellY, argb(cc[0] * k, cc[1] * k, cc[2] * k))
        }
    }

    private fun stars(world: CosmicWorld, pr: Float, real: Boolean) {
        val holo = !real
        val sysMod = world.sys?.m
        for (m in world.mods) {
            if (m === sysMod) continue
            val a = world.starAlpha(m)
            if (a < 0.01f) continue
            if (m.tx < -60 || m.ty < -60 || m.tx > S.W + 60 || m.ty > S.H + 60) continue
            val lin = m.gal.cat.lin
            for (k in 0 until m.tailCount) {
                val t = 1 - k.toFloat() / m.tailCount
                val size = max(0.8f, m.size * 0.75f * t) * pr
                val al = a * t * 0.8f
                quad(m.tail[k * 2] * pr, m.tail[k * 2 + 1] * pr, min(size * 2.2f, STAR_HALF_MAX), min(2.2f, STAR_HALF_MAX / size), 0, 1, argb(lin[0] * al, lin[1] * al, lin[2] * al))
            }
            val size = m.size * pr
            // the quad must cover the whole falloff (the shader fades its last fifth); only a
            // huge star gives up the faint rim, by shrinking the local extent with the quad
            val half = min(size * (if (holo) 2.6f else 9f), STAR_HALF_MAX)
            val ext = half / max(size, 1e-3f)
            val sizeQ = (size / 0.375f).roundToInt().coerceIn(0, 31)
            val glowQ = (m.glow * 31).roundToInt().coerceIn(0, 31)
            val hoverQ = (m.hover * 15).roundToInt().coerceIn(0, 15)
            val flashQ = (m.flash * 15).roundToInt().coerceIn(0, 15)
            val cellX = glowQ * 32 + sizeQ
            val base = (hoverQ * 16 + flashQ) * 2
            val x = m.tx * pr
            val y = m.ty * pr
            quad(x, y, half, ext, cellX, (base + 0) * 4, argb(lin[0] * a, lin[1] * a, lin[2] * a))
            quad(x, y, half, ext, cellX, (base + 1) * 4, argb(a, a, a))
        }
    }

    private fun galaxies(c: Canvas, world: CosmicWorld, pr: Float, real: Boolean) {
        val z = S.cam.zoom
        val deepKeep = CM.lerp(1f, if (real) 0.5f else 0f, CM.smooth(2.5f, 8f, z / S.zoomL1))
        if (deepKeep < 0.01f) return
        for (g in world.gals) {
            val rad = K.GAL_R * z * 1.4f
            if (g.tx + rad < 0 || g.ty + rad < 0 || g.tx - rad > S.W || g.ty - rad > S.H) continue
            val focusDim = CM.lerp(1f, if (real) 0.55f else 0.75f, CM.clamp(g.focus, 0f, 1f))
            val alpha = CM.clamp(g.dim * (0.9f + 0.25f * g.hover) * deepKeep * focusDim, 0f, 1.2f)
            if (alpha < 0.01f) continue
            val spr = CosmicSprites.galaxy(g.cat, S.look, S.quality)
            val m = g.m
            val cs = cos(g.spin)
            val sn = sin(g.spin)
            val ma = m.a * cs + m.b * sn
            val mb = -m.a * sn + m.b * cs
            val mc = m.c * cs + m.d * sn
            val md = -m.c * sn + m.d * cs
            c.save()
            if (spr != null) {
                val half = spr.image.width / 2f
                val sc = K.GAL_R / spr.radius * z * pr * half
                c.concat(Matrix33(ma * sc, mb * sc, g.tx * pr, mc * sc, md * sc, g.ty * pr, 0f, 0f, 1f))
                addPaint.color = 0xffffffff.toInt()
                addPaint.alpha = (alpha * CosmicShaders.PART_SCALE * 255).roundToInt().coerceIn(0, 255)
                c.drawImageRect(spr.image, Rect.makeWH(spr.image.width.toFloat(), spr.image.height.toFloat()), UNIT, CosmicSprites.MIPMAP, addPaint, false)
            } else {
                // sprite still being painted: a tinted soft glow keeps the galaxy visible
                val sc = K.GAL_R * z * pr
                c.concat(Matrix33(ma * sc, mb * sc, g.tx * pr, mc * sc, md * sc, g.ty * pr, 0f, 0f, 1f))
                addPaint.color = CM.toArgb(g.cat.rgb, 0.5f * alpha * CosmicShaders.PART_SCALE * 4)
                c.drawImageRect(CosmicGlow.image, CosmicGlow.SRC, GLOW_RECT, SamplingMode.LINEAR, addPaint, false)
            }
            c.restore()
        }
        addPaint.color = 0xffffffff.toInt()
    }

    override fun close() {
        layerA.close(); layerP.close(); mainT.close()
        downs.forEach { it.close() }
        ups.forEach { it.close() }
        black?.close(); black = null
        paint.close(); addPaint.close(); pointPaint.close()
    }

    companion object {
        private const val MAX_BLOOM = 6
        private const val MAX_QUADS = 8000 // 32000 vertices: short indices
        private const val STAR_HALF_MAX = 384f
        private val SCENE_SCALE = floatArrayOf(0.5f, 0.7f, 0.85f, 1f)
        private val SCENE_PIXELS = floatArrayOf(0.6e6f, 1.2e6f, 2.1e6f, 8.3e6f)
        private val BLOOM_LEVELS = intArrayOf(0, 4, 5, 6)
        private val RT_STEPS = floatArrayOf(110f, 170f, 340f)
        private val RT_RADIUS = floatArrayOf(4.5f, 5.5f, 7f)
        private val RT_STEP = floatArrayOf(0.1f, 0.07f, 0.035f)
        private val TILE_PAR = floatArrayOf(0.12f, 0.28f, 0.5f)
        private val FIELD_N = intArrayOf(500, 1200, 2400, 4000)
        private val FIELD_REAL = arrayOf(floatArrayOf(1f, 222 / 255f, 190 / 255f), floatArrayOf(190 / 255f, 205 / 255f, 1f), floatArrayOf(1f, 170 / 255f, 205 / 255f))
        private val FIELD_HOLO = arrayOf(floatArrayOf(120 / 255f, 210 / 255f, 1f), floatArrayOf(170 / 255f, 235 / 255f, 1f), floatArrayOf(90 / 255f, 160 / 255f, 230 / 255f))
        private val UNIT = Rect.makeLTRB(-1f, -1f, 1f, 1f)
        private val GLOW_RECT = Rect.makeLTRB(-1.2f, -1.2f, 1.2f, 1.2f)

        /**
         * Runs the whole GPU pipeline once on tiny targets with the same surface types, samplers
         * and blend modes as a real frame, so the driver programs for every pass exist before the
         * GUI is opened (runtime effects alone would still compile per pipeline variant).
         */
        fun warm(scope: GpuWarmupScope) {
            val state = CosmicState().apply {
                W = 48f; H = 32f; dpr = 1f; openAmt = 1f; bhX = 24f; bhY = 16f; bhRs = 4f
                quality = CosmicQuality.Ultra
            }
            val target = scope.scratch() ?: return
            CosmicRenderer(state, null).use { r ->
                r.warmFrame(target.canvas, state, real = true)
                state.look = CosmicLook.Holographic
                r.warmFrame(target.canvas, state, real = false)
            }
            target.flushAndSubmit()
        }
    }

    private fun warmFrame(canvas: Canvas, st: CosmicState, real: Boolean) {
        try {
            val pr = 1f
            val w = st.W.toInt()
            val h = st.H.toInt()
            val a = layerA.ensure(w, h) ?: return
            a.canvas.clear(0)
            a.canvas.drawCircle(4f, 4f, 2f, paint.apply { reset(); isAntiAlias = true; color = -1 })
            val imgA = a.makeImageSnapshot().frame()
            val p = layerP.ensure(w, h) ?: return
            p.canvas.clear(0)
            quads = 0
            quad(10f, 10f, 4f, 1f, 0, 2, -1)
            quad(20f, 10f, 4f, 9f, 31 * 32 + 8, 0, -1)
            flushPoints(p.canvas, holo = !real)
            val dummy = Bitmap().apply { allocN32Pixels(8, 8); erase(-1) }
            val sprite = Image.makeFromBitmap(dummy).frame()
            dummy.close()
            addPaint.alpha = 64
            p.canvas.drawImageRect(sprite, Rect.makeWH(8f, 8f), Rect.makeXYWH(2f, 2f, 12f, 12f), CosmicSprites.MIPMAP, addPaint, false)
            p.canvas.drawImageRect(CosmicGlow.image, CosmicGlow.SRC, Rect.makeXYWH(2f, 2f, 12f, 12f), SamplingMode.LINEAR, addPaint, false)
            val imgP = p.makeImageSnapshot().frame()
            val m = mainT.ensure(w, h) ?: return
            val mb = CosmicGpu.main.builder
            mb.child("uA", imgA.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR, null).frame())
            mb.child("uP", imgP.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR, null).frame())
            mainUniforms(mb, pr, w, h, real, st.quality)
            for (i in 0 until 3) mb.child("uT$i", sprite.makeShader(FilterTileMode.REPEAT, FilterTileMode.REPEAT, SamplingMode.LINEAR, null).frame())
            mb.child("uNeb", sprite.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR, null).frame())
            drawPass(m, w, h, mb)
            val imgMain = m.makeImageSnapshot().frame()
            val bloom = bloom(imgMain, w, h, 2, 0.7f)
            val fb = CosmicGpu.final.builder
            fb.child("uMain", imgMain.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR, null).frame())
            fb.child("uBloom", (bloom ?: imgMain).makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.LINEAR, null).frame())
            fb.uniform("uRes", 16f, 16f)
            fb.uniform("uMainSize", w.toFloat(), h.toFloat())
            fb.uniform("uBloomSize", (bloom?.width ?: w).toFloat(), (bloom?.height ?: h).toFloat())
            fb.uniform("uHasBloom", 1f)
            fb.uniform("uAlpha", 1f)
            paint.reset()
            paint.shader = fb.makeShader(null).frame()
            canvas.drawRect(Rect.makeWH(16f, 16f), paint)
            paint.shader = null
        } finally {
            garbage.forEach { it.close() }
            garbage.clear()
        }
    }
}
