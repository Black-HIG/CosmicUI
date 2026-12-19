package org.zhebushigudu.lover.loverreset.mod.gui.cosmic

import net.minecraft.client.MinecraftClient
import org.jetbrains.skia.*
import org.zhebushigudu.lover.loverreset.LoverReset
import org.zhebushigudu.lover.loverreset.mod.Category
import org.zhebushigudu.lover.loverreset.ui.compose.graphics.GpuWarmup
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.*

/**
 * Pre-rendered images of the star map (prototype sprites.js): galaxy discs, three parallax star
 * tiles and the nebula. They are painted with CPU Skia on a background thread, then a GPU warmup
 * task uploads each one (with mipmaps) so the first frame that uses them does not hitch.
 * Only the set for the current look and quality is kept.
 */
internal object CosmicSprites {
    class Galaxy(val image: Image, val radius: Float)

    private val ready = ConcurrentHashMap<String, Any>()
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "LoverReset cosmic sprites").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }

    @Volatile private var wanted = ""

    private class Q(val size: Int, val n: Int)

    private fun q(quality: CosmicQuality) = when (quality) {
        CosmicQuality.Low -> Q(512, 900)
        CosmicQuality.Medium -> Q(768, 1800)
        CosmicQuality.High -> Q(1024, 3200)
        CosmicQuality.Ultra -> Q(2048, 6500)
    }

    private fun suffix(look: CosmicLook, quality: CosmicQuality) = "${look.name}:${quality.name}"

    /** Ask for the sprite set of [look]/[quality]; cheap when it is already there or queued. */
    fun request(look: CosmicLook, quality: CosmicQuality) {
        val key = suffix(look, quality)
        if (wanted == key) return
        wanted = key
        // drop the sets of other looks/qualities (the nebula is shared)
        ready.keys.removeIf { it != "nebula" && !it.endsWith(key) }
        val jobs = buildList {
            add("nebula")
            add("tiles:$key")
            Category.entries.map(CosmicCategory::of).distinctBy { it.id }.forEach { add("gal:${it.id}:$key") }
        }
        for (job in jobs) {
            if (ready.containsKey(job) || !pending.add(job)) continue
            worker.execute {
                try {
                    if (!job.endsWith(wanted) && job != "nebula") return@execute
                    val made: Any = when {
                        job == "nebula" -> paintNebula()
                        job.startsWith("tiles:") -> starTiles(look == CosmicLook.Realistic, quality)
                        else -> {
                            val id = job.split(':')[1]
                            val cat = Category.entries.map(CosmicCategory::of).first { it.id == id }
                            if (look == CosmicLook.Realistic) galaxyReal(cat, q(quality)) else galaxyHolo(cat, q(quality))
                        }
                    }
                    MinecraftClient.getInstance().execute { publish(job, made) }
                } catch (failure: Throwable) {
                    LoverReset.LOGGER.warn("Cosmic GUI sprite {} could not be rendered", job, failure)
                } finally {
                    pending.remove(job)
                }
            }
        }
    }

    /** Render thread: queue the GPU upload, then expose the sprite. */
    private fun publish(job: String, made: Any) {
        if (job != "nebula" && !job.endsWith(wanted)) return
        val images = when (made) {
            is Image -> listOf(made)
            is Galaxy -> listOf(made.image)
            is List<*> -> made.filterIsInstance<Image>()
            else -> emptyList()
        }
        GpuWarmup.task("cosmic:$job") {
            val target = scratch() ?: return@task
            Paint().use { paint ->
                for (img in images) {
                    target.canvas.drawImageRect(img, Rect.makeWH(img.width.toFloat(), img.height.toFloat()), Rect.makeWH(16f, 16f), MIPMAP, paint, false)
                }
            }
            target.flushAndSubmit()
            ready[job] = made
        }
    }

    val MIPMAP: SamplingMode = FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR)

    fun galaxy(cat: CosmicCategory, look: CosmicLook, quality: CosmicQuality): Galaxy? =
        ready["gal:${cat.id}:${suffix(look, quality)}"] as? Galaxy

    @Suppress("UNCHECKED_CAST")
    fun tiles(look: CosmicLook, quality: CosmicQuality): List<Image>? = ready["tiles:${suffix(look, quality)}"] as? List<Image>

    fun nebula(): Image? = ready["nebula"] as? Image

    fun isReady(look: CosmicLook, quality: CosmicQuality): Boolean {
        val key = suffix(look, quality)
        return ready.containsKey("tiles:$key") && ready.containsKey("nebula")
    }

    // ------------------------------------------------------------------ painting helpers
    private fun rgba(c: FloatArray, a: Float) = CM.toArgb(c, a)

    /** Prototype `glow(rgb)`: the shared alpha-only glow image, tinted by the paint colour. */
    private fun glowDot(canvas: Canvas, paint: Paint, rgb: FloatArray, x: Float, y: Float, size: Float, alpha: Float) {
        val h = size / 2
        paint.color = rgba(rgb, alpha)
        canvas.drawImageRect(CosmicGlow.image, CosmicGlow.SRC, Rect.makeLTRB(x - h, y - h, x + h, y + h), SamplingMode.LINEAR, paint, false)
    }

    private fun raster(size: Int): Surface = Surface.makeRaster(ImageInfo.makeN32Premul(size, size))

    // ------------------------------------------------------------------ galaxies
    private fun galaxyReal(cat: CosmicCategory, q: Q): Galaxy {
        val S = q.size
        val k = S / 1024f
        val R = S * 0.46f
        val cx = S / 2f
        val surface = raster(S)
        val g = surface.canvas
        val r = CM.Rng(CM.hashStr(cat.id + "real"))
        val col = cat.rgb
        val blueWhite = floatArrayOf(185f, 210f, 255f)
        val warm = floatArrayOf(255f, 226f, 190f)
        val pink = floatArrayOf(255f, 110f, 165f)
        val tint = CM.mix(col, WHITE, 0.35f)
        val elliptical = cat.form == "elliptical"
        val lenticular = cat.form == "lenticular"
        val add = Paint().apply { isAntiAlias = true; blendMode = BlendMode.PLUS }

        add.shader = Shader.makeRadialGradient(
            cx, cx, R,
            intArrayOf(
                rgba(warm, if (elliptical) 0.4f else 0.3f),
                rgba(CM.mix(warm, col, 0.4f), if (elliptical) 0.32f else 0.22f),
                rgba(col, if (elliptical) 0.1f else 0.07f),
                rgba(col, 0f),
            ),
            floatArrayOf(0f, if (elliptical) 0.25f else 0.12f, 0.5f, 1f),
        )
        g.drawCircle(cx, cx, R, add)
        add.shader = null

        fun put(rgb: FloatArray, x: Float, y: Float, s: Float, a: Float) = glowDot(g, add, rgb, cx + x, cx + y, s, a)

        val N = q.n
        if (elliptical || lenticular) {
            repeat(N) {
                val rr = abs(CM.gauss(r)) * R * (if (lenticular) 0.32f else 0.36f)
                if (rr > R) return@repeat
                val a = r() * CM.TAU
                val x = cos(a) * rr
                val y = sin(a) * rr * (if (lenticular) 0.85f else 1f)
                val pick = r()
                put(if (pick < 0.6f) warm else if (pick < 0.85f) tint else blueWhite, x, y, (3 + r() * 6) * k, 0.12f + r() * 0.45f)
            }
        }
        if (!elliptical) {
            val A = cat.arms
            val armN = (if (lenticular) N * 0.35f else N * 0.68f).toInt()
            for (i in 0 until armN) {
                val ak = i % A
                val t = r().pow(0.85f)
                var rr = R * (0.07f + 0.9f * t)
                val a = CosmicCategory.armAngle(cat, ak, rr, R) + CM.gauss(r) * 0.26f * (1.15f - t * 0.6f)
                rr *= 1 + CM.gauss(r) * 0.05f
                if (rr > R) continue
                val pick = r()
                val img = if (pick < 0.45f) blueWhite else if (pick < 0.8f) tint else warm
                put(img, cos(a) * rr, sin(a) * rr, (3 + r() * 7) * k, (0.18f + r() * 0.55f) * (1.1f - t * 0.5f))
            }
            // broad soft glow along the arms
            val armCol = CM.mix(tint, floatArrayOf(190f, 210f, 255f), 0.3f)
            val stroke = Paint().apply { isAntiAlias = true; mode = PaintMode.STROKE; strokeCap = PaintStrokeCap.ROUND; strokeJoin = PaintStrokeJoin.ROUND; blendMode = BlendMode.PLUS }
            for (ak in 0 until A) {
                for ((w, al) in listOf(0.16f to 0.05f, 0.08f to 0.07f, 0.035f to 0.08f)) {
                    stroke.color = rgba(armCol, al * (if (lenticular) 0.5f else 1f))
                    stroke.strokeWidth = R * w
                    val path = Path()
                    for (i in 0..60) {
                        val t = i / 60f
                        val rr = R * (0.1f + 0.82f * t)
                        val a = CosmicCategory.armAngle(cat, ak, rr, R)
                        val x = cx + cos(a) * rr
                        val y = cx + sin(a) * rr
                        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                    }
                    g.drawPath(path, stroke)
                    path.close()
                }
            }
            // HII regions
            for (i in 0 until (N * 0.025f).toInt()) {
                val ak = i % A
                val t = 0.25f + r() * 0.7f
                val rr = R * (0.07f + 0.9f * t)
                val a = CosmicCategory.armAngle(cat, ak, rr, R) + CM.gauss(r) * 0.12f
                put(pink, cos(a) * rr, sin(a) * rr, (6 + r() * 10) * k, 0.3f + r() * 0.35f)
            }
            // background disk population
            for (i in 0 until (N * 0.3f).toInt()) {
                val rr = min(R, -ln(1 - r() * 0.98f) * R * 0.28f)
                val a = r() * CM.TAU
                put(if (r() < 0.5f) warm else tint, cos(a) * rr, sin(a) * rr, (2.5f + r() * 4) * k, 0.12f + r() * 0.3f)
            }
            if (cat.form == "barred") {
                for (i in 0 until (N * 0.12f).toInt()) {
                    val x = (r() * 2 - 1) * R * 0.3f
                    val y = CM.gauss(r) * R * 0.035f
                    put(warm, x, y, (3 + r() * 6) * k, 0.2f + r() * 0.4f)
                }
            }
            // dust lanes along the inner edge of the arms (source-over darkening)
            val dust = Paint().apply { isAntiAlias = true }
            for (i in 0 until (N * 0.22f).toInt()) {
                val ak = i % A
                val t = 0.12f + r() * 0.75f
                val rr = R * (0.07f + 0.9f * t)
                val a = CosmicCategory.armAngle(cat, ak, rr, R) - 0.2f + CM.gauss(r) * 0.06f
                dust.color = rgba(floatArrayOf(10f, 5f, 12f), 0.05f + r() * 0.07f)
                val s = (5 + r() * 9) * k
                g.drawCircle(cx + cos(a) * rr, cx + sin(a) * rr, s, dust)
            }
        }
        // bright core
        add.shader = Shader.makeRadialGradient(
            cx, cx, R * (if (elliptical) 0.3f else 0.2f),
            intArrayOf(0xF2FFF8EB.toInt(), rgba(warm, 0.55f), rgba(warm, 0f)),
            floatArrayOf(0f, 0.25f, 1f),
        )
        g.drawCircle(cx, cx, R * 0.3f, add)
        return Galaxy(surface.makeImageSnapshot().also { surface.close() }, R)
    }

    private fun galaxyHolo(cat: CosmicCategory, q: Q): Galaxy {
        val S = q.size
        val k = S / 1024f
        val R = S * 0.46f
        val cx = S / 2f
        val surface = raster(S)
        val g = surface.canvas
        val r = CM.Rng(CM.hashStr(cat.id + "holo"))
        val col = cat.rgb
        g.translate(cx, cx)
        val fill = Paint().apply { isAntiAlias = true; blendMode = BlendMode.PLUS }
        val stroke = Paint().apply { isAntiAlias = true; mode = PaintMode.STROKE; blendMode = BlendMode.PLUS }

        fill.shader = Shader.makeRadialGradient(0f, 0f, R, intArrayOf(rgba(col, 0.22f), rgba(col, 0.05f), rgba(col, 0f)), floatArrayOf(0f, 0.5f, 1f))
        g.drawCircle(0f, 0f, R, fill)
        fill.shader = null

        stroke.color = rgba(col, 0.55f); stroke.strokeWidth = 2 * k
        g.drawCircle(0f, 0f, R, stroke)
        stroke.color = rgba(col, 0.18f)
        stroke.pathEffect = PathEffect.makeDash(floatArrayOf(6 * k, 10 * k), 0f)
        g.drawCircle(0f, 0f, R * 0.62f, stroke)
        g.drawCircle(0f, 0f, R * 0.3f, stroke)
        stroke.pathEffect = null
        stroke.color = rgba(col, 0.5f)
        for (i in 0 until 72) {
            val a = i / 72f * CM.TAU
            val l = if (i % 6 == 0) 16 else 7
            g.drawLine(cos(a) * R, sin(a) * R, cos(a) * (R - l * k), sin(a) * (R - l * k), stroke)
        }

        val elliptical = cat.form == "elliptical"
        if (!elliptical) {
            for (ak in 0 until cat.arms) {
                for (pass in 0 until 3) {
                    val off = (pass - 1) * 0.07f
                    stroke.color = rgba(CM.mix(col, WHITE, if (pass == 1) 0.3f else 0f), if (pass == 1) 0.75f else 0.22f)
                    stroke.strokeWidth = (if (pass == 1) 2.6f else 1.2f) * k
                    val path = Path()
                    for (i in 0..80) {
                        val t = i / 80f
                        val rr = R * (0.08f + 0.86f * t)
                        val a = CosmicCategory.armAngle(cat, ak, rr, R) + off
                        if (i == 0) path.moveTo(cos(a) * rr, sin(a) * rr) else path.lineTo(cos(a) * rr, sin(a) * rr)
                    }
                    g.drawPath(path, stroke)
                    path.close()
                }
            }
            if (cat.form == "barred") {
                stroke.color = rgba(col, 0.7f); stroke.strokeWidth = 2.6f * k
                g.drawLine(-R * 0.3f, 0f, R * 0.3f, 0f, stroke)
            }
        } else {
            for (i in 1..4) {
                stroke.color = rgba(col, 0.5f - i * 0.08f); stroke.strokeWidth = 1.6f * k
                g.save()
                g.rotate(0.3f * 180f / CM.PI)
                g.drawOval(Rect.makeLTRB(-R * 0.2f * i, -R * 0.17f * i, R * 0.2f * i, R * 0.17f * i), stroke)
                g.restore()
            }
        }
        // particles: crisp squares
        val sq = Paint().apply { blendMode = BlendMode.PLUS }
        for (i in 0 until (q.n * 0.35f).toInt()) {
            val x: Float
            val y: Float
            if (elliptical) {
                val rr = abs(CM.gauss(r)) * R * 0.35f
                val a = r() * CM.TAU
                x = cos(a) * rr; y = sin(a) * rr
            } else {
                val ak = i % cat.arms
                val t = r().pow(0.9f)
                val rr = R * (0.08f + 0.88f * t)
                val a = CosmicCategory.armAngle(cat, ak, rr, R) + CM.gauss(r) * 0.2f
                x = cos(a) * rr; y = sin(a) * rr
            }
            if (x * x + y * y > R * R) continue
            sq.color = rgba(CM.mix(col, WHITE, r() * 0.6f), 0.25f + r() * 0.55f)
            val s = (1.4f + r() * 2.2f) * k
            g.drawRect(Rect.makeXYWH(x - s / 2, y - s / 2, s, s), sq)
        }
        // core crosshair
        stroke.color = rgba(WHITE, 0.75f); stroke.strokeWidth = 2 * k
        g.drawCircle(0f, 0f, 12 * k, stroke)
        g.drawLine(-28 * k, 0f, -17 * k, 0f, stroke); g.drawLine(28 * k, 0f, 17 * k, 0f, stroke)
        g.drawLine(0f, -28 * k, 0f, -17 * k, stroke); g.drawLine(0f, 28 * k, 0f, 17 * k, stroke)
        fill.color = rgba(WHITE, 0.9f)
        g.drawCircle(0f, 0f, 4 * k, fill)
        return Galaxy(surface.makeImageSnapshot().also { surface.close() }, R)
    }

    // ------------------------------------------------------------------ star tiles
    private class TileDef(val n: Int, val s0: Float, val s1: Float, val a0: Float, val a1: Float, val glow: Boolean = false)

    private fun starTiles(real: Boolean, quality: CosmicQuality): List<Image> {
        val S = 1024
        val r = CM.Rng(4242 + if (real) 1 else 2)
        val mult = when (quality) {
            CosmicQuality.Low -> 0.5f
            CosmicQuality.Medium -> 0.75f
            CosmicQuality.High -> 1f
            CosmicQuality.Ultra -> 1.3f
        }
        val defs = if (real) listOf(TileDef(900, 0.5f, 1.1f, 0.2f, 0.7f), TileDef(260, 0.9f, 1.7f, 0.35f, 0.85f), TileDef(55, 1.4f, 2.4f, 0.6f, 1f, true))
        else listOf(TileDef(420, 0.7f, 1.2f, 0.12f, 0.4f), TileDef(120, 1f, 1.6f, 0.25f, 0.55f), TileDef(30, 1.4f, 2.2f, 0.4f, 0.8f))
        return defs.map { d ->
            val surface = raster(S)
            val g = surface.canvas
            val dot = Paint().apply { isAntiAlias = true }
            val add = Paint().apply { isAntiAlias = true }
            val n = (d.n * mult).roundToInt()
            repeat(n) {
                val x = r() * S
                val y = r() * S
                val s = CM.lerp(d.s0, d.s1, r())
                val a = CM.lerp(d.a0, d.a1, r())
                val tint = if (real) CM.mix(WHITE, if (r() < 0.5f) floatArrayOf(170f, 195f, 255f) else floatArrayOf(255f, 210f, 170f), r() * 0.6f)
                else CM.mix(floatArrayOf(170f, 230f, 255f), WHITE, r())
                if (d.glow && real) {
                    // drawn wrapped so the tile repeats seamlessly
                    for (ox in intArrayOf(0, -S, S)) for (oy in intArrayOf(0, -S, S)) {
                        if (abs(x + ox - S / 2) < S / 2 + 12 && abs(y + oy - S / 2) < S / 2 + 12) glowDot(g, add, tint, x + ox, y + oy, s * 10, a * 0.6f)
                    }
                }
                dot.color = rgba(tint, a)
                g.drawCircle(x, y, s * 0.5f, dot)
            }
            if (real && d.glow) {
                // distant galaxies: tiny tilted smudges
                val smudge = Paint().apply { isAntiAlias = true }
                for (i in 0 until (26 * mult).toInt()) {
                    val x = 30 + r() * (S - 60)
                    val y = 30 + r() * (S - 60)
                    val len = 4 + r() * 9
                    val tilt = 0.2f + r() * 0.6f
                    val ang = r() * CM.PI
                    val tint = if (r() < 0.5f) floatArrayOf(255f, 225f, 190f) else floatArrayOf(190f, 210f, 255f)
                    g.save()
                    g.translate(x, y); g.rotate(ang * 180f / CM.PI); g.scale(1f, tilt)
                    smudge.shader = Shader.makeRadialGradient(0f, 0f, len, intArrayOf(rgba(tint, 0.55f), rgba(tint, 0.18f), rgba(tint, 0f)), floatArrayOf(0f, 0.3f, 1f))
                    smudge.alpha = ((0.5f + r() * 0.5f) * 255).roundToInt()
                    g.drawCircle(0f, 0f, len, smudge)
                    g.restore()
                }
            }
            surface.makeImageSnapshot().also { surface.close() }
        }
    }

    // ------------------------------------------------------------------ nebula
    private fun paintNebula(): Image {
        val S = 320
        val nz = CM.Noise(777)
        val c1 = floatArrayOf(16f, 26f, 60f)
        val c2 = floatArrayOf(52f, 24f, 70f)
        val c3 = floatArrayOf(12f, 52f, 66f)
        val c4 = floatArrayOf(90f, 44f, 36f)
        val px = ByteArray(S * S * 4)
        for (y in 0 until S) for (x in 0 until S) {
            val u = x.toFloat() / S * 3.2f
            val v = y.toFloat() / S * 3.2f
            val wx = nz.fbm(u + 3.1f, v + 1.7f, 4)
            val wy = nz.fbm(u - 5.2f, v + 8.3f, 4)
            val f = nz.fbm(u + wx * 1.8f, v + wy * 1.8f, 5)
            val f2 = nz.fbm(u * 1.7f + 11, v * 1.7f - 4, 4)
            var a = CM.smooth(0.42f, 0.78f, f)
            var col = CM.mix(c1, c2, CM.smooth(0.3f, 0.7f, f2))
            col = CM.mix(col, c3, CM.smooth(0.55f, 0.8f, wx))
            col = CM.mix(col, c4, CM.smooth(0.62f, 0.85f, wy) * 0.6f)
            val ex = min(x, S - x) / (S * 0.18f)
            val ey = min(y, S - y) / (S * 0.18f)
            a *= CM.clamp(min(ex, ey), 0f, 1f)
            val alpha = a * 120f / 255f
            val i = (y * S + x) * 4
            // premultiplied RGBA
            px[i] = (col[0] * alpha).roundToInt().toByte()
            px[i + 1] = (col[1] * alpha).roundToInt().toByte()
            px[i + 2] = (col[2] * alpha).roundToInt().toByte()
            px[i + 3] = (alpha * 255).roundToInt().toByte()
        }
        return Image.makeRaster(ImageInfo(S, S, ColorType.RGBA_8888, ColorAlphaType.PREMUL), px, S * 4)
    }

    private val WHITE = floatArrayOf(255f, 255f, 255f)
}
