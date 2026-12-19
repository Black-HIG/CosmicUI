package org.zhebushigudu.lover.loverreset.mod.gui.cosmic

import org.zhebushigudu.lover.loverreset.mod.Category
import org.zhebushigudu.lover.loverreset.mod.modules.Module
import kotlin.math.*

/** World model (port of world.js): galaxies = categories, stars = modules, planets = settings. */
internal class CosmicWorld(val S: CosmicState, modules: List<Module>) {
    val gals = ArrayList<Galaxy>()
    val mods = ArrayList<CModule>()
    val byId = HashMap<String, CModule>()
    val galById = HashMap<String, Galaxy>()
    var results: List<SearchResult> = emptyList()
    var totalMatches = 0
    val hits = ArrayList<Hit>()
    var sys: StarSystem? = null
    private var sysEnterNode: Any? = null
    private var sysEnterT = 0f

    init {
        for (category in Category.entries) {
            if (category == Category.Hud) continue
            val members = modules.filter { it.category == category }
            if (members.isEmpty()) continue
            val cat = CosmicCategory.of(category)
            val r = CM.Rng(CM.hashStr(cat.id.lowercase() + "g"))
            val g = Galaxy(cat).apply {
                spin0 = r() * CM.TAU
                tiltBase = 0.56f + r() * 0.16f
                axis = r() * CM.PI
            }
            gals += g
            galById[cat.id] = g
            for (module in members) {
                val m = CModule(module, g)
                m.glow = if (module.isOn) 1f else 0f
                g.mods += m
                mods += m
                byId[m.id] = m
            }
        }
        defaultLayout(true)
    }

    // ------------------------------------------------------------ field stars
    /** Faint stars filling the universe plane: (radius, angle, brightness, colour index, size seed). */
    val field: FloatArray = run {
        val r = CM.Rng(9001)
        val out = FloatArray(FIELD_TOTAL * 5)
        for (i in 0 until FIELD_TOTAL) {
            val rad: Float
            val a: Float
            if (i % 2 == 0) {
                val t = r().pow(0.7f)
                rad = 160 + t * 1000
                a = (if (i % 4 == 0) 0f else CM.PI) + 1.6f * ln(rad / 160) + CM.gauss(r) * 0.45f
            } else {
                rad = 140 + -ln(1 - r() * 0.985f) * 380
                a = r() * CM.TAU
            }
            val o = i * 5
            out[o] = rad; out[o + 1] = a; out[o + 2] = 0.25f + r() * 0.75f; out[o + 3] = (r() * 3).toInt().toFloat(); out[o + 4] = r()
        }
        out
    }

    // ------------------------------------------------------------------ layout
    fun defaultLayout(instant: Boolean) {
        val n = gals.size
        gals.forEachIndexed { i, g ->
            g.orbit.r = if (i % 2 == 1) 618f else 500f
            g.orbit.ph = -CM.PI / 2 + i * CM.TAU / n
        }
        for (g in gals) layoutStars(g)
        for (m in mods) m.lag = "L1"
        if (instant) for (g in gals) g.off.reset()
    }

    private fun layoutStars(g: Galaxy) {
        val n = g.mods.size
        val arms = g.cat.arms
        g.mods.forEachIndexed { j, m ->
            val r: Float
            val a: Float
            if (arms > 0) {
                val k = j % arms
                val per = ceil(n.toFloat() / arms)
                val t = (j / arms + 0.6f) / per
                r = 26 + t * (K.GAL_R * 0.84f - 26)
                a = CosmicCategory.armAngle(g.cat, k, r, K.GAL_R)
            } else {
                r = 24 + (K.GAL_R * 0.8f - 24) * sqrt((j + 0.5f) / n)
                a = j * 2.39996f
            }
            m.orbit.r = r
            m.orbit.ph = a + g.spin0
        }
        relaxStars(g, null, 40 + n)
    }

    /**
     * Gap between stars: the full [K.STAR_GAP] while the disk has room, tighter for a crowded
     * galaxy so the relaxation stays solvable (labels then make room by zooming in, see CosmicHud).
     */
    private fun starGap(n: Int): Float {
        val area = CM.PI * (K.STAR_MAX * K.STAR_MAX - K.STAR_MIN * K.STAR_MIN)
        return min(K.STAR_GAP, sqrt(area / (max(n, 1) * 1.3f)))
    }

    /** Pushes stars apart inside a galaxy disk; [fixed] does not move. */
    fun relaxStars(g: Galaxy, fixed: CModule?, iters: Int) {
        val n = g.mods.size
        val gap = starGap(n)
        val px = FloatArray(n) { cos(g.mods[it].orbit.ph) * g.mods[it].orbit.r }
        val py = FloatArray(n) { sin(g.mods[it].orbit.ph) * g.mods[it].orbit.r }
        repeat(iters) {
            for (i in 0 until n) for (j in i + 1 until n) {
                var dx = px[j] - px[i]
                var dy = py[j] - py[i]
                var d = sqrt(dx * dx + dy * dy)
                if (d >= gap) continue
                if (d < 1e-3f) { dx = 1f; dy = 0f; d = 1f }
                val push = (gap - d) / d
                val wa = if (g.mods[i] === fixed) 0f else if (g.mods[j] === fixed) 1f else 0.5f
                val wb = 1 - wa
                px[i] -= dx * push * wa; py[i] -= dy * push * wa
                px[j] += dx * push * wb; py[j] += dy * push * wb
            }
            for (i in 0 until n) {
                val r = CM.len(px[i], py[i])
                val cr = CM.clamp(r, K.STAR_MIN, K.STAR_MAX)
                if (r > 1e-3f && cr != r) { px[i] *= cr / r; py[i] *= cr / r }
            }
        }
        for (i in 0 until n) {
            g.mods[i].orbit.r = CM.len(px[i], py[i])
            g.mods[i].orbit.ph = atan2(py[i], px[i])
        }
    }

    /** Pushes galaxies apart (Hill spheres) and clamps them to the [Roche, outer] band. */
    fun relaxGalaxies(fixed: Galaxy?, iters: Int) {
        val n = gals.size
        val px = FloatArray(n) { cos(gals[it].orbit.ph) * gals[it].orbit.r }
        val py = FloatArray(n) { sin(gals[it].orbit.ph) * gals[it].orbit.r }
        val minD = K.HILL * 2
        repeat(iters) {
            for (i in 0 until n) for (j in i + 1 until n) {
                var dx = px[j] - px[i]
                var dy = py[j] - py[i]
                var d = sqrt(dx * dx + dy * dy)
                if (d >= minD) continue
                if (d < 1e-3f) { dx = 1f; dy = 0f; d = 1f }
                val push = (minD - d) / d
                val wa = if (gals[i] === fixed) 0f else if (gals[j] === fixed) 1f else 0.5f
                val wb = 1 - wa
                px[i] -= dx * push * wa; py[i] -= dy * push * wa
                px[j] += dx * push * wb; py[j] += dy * push * wb
            }
            for (i in 0 until n) {
                val r = CM.len(px[i], py[i])
                val cr = CM.clamp(r, K.R_MIN, K.R_MAX)
                if (r > 1e-3f && cr != r) { px[i] *= cr / r; py[i] *= cr / r }
            }
        }
        for (i in 0 until n) {
            gals[i].orbit.r = CM.len(px[i], py[i])
            gals[i].orbit.ph = atan2(py[i], px[i])
        }
    }

    fun rubber(r: Float, lo: Float, hi: Float, k: Float) = when {
        r < lo -> lo - (lo - r) * k
        r > hi -> hi + (r - hi) * k
        else -> r
    }

    // --------------------------------------------------------------- positions
    /** View coordinates -> orbit plane (undo the tilt). */
    fun toPlaneY(y: Float) = y / K.PY

    /** Overall visibility of a module star for the current level and search. */
    fun starAlpha(m: CModule): Float {
        var a = 1f
        if (S.level >= 1 && S.focusGal !== m.gal) a = 0.3f
        if (S.level >= 2) a = min(a, 0.5f)
        a *= CM.lerp(1f, if (m.sT > 0) 1f else 0.2f, S.searchAmt)
        return a * m.alpha
    }

    fun galBaseX(g: Galaxy, T: Float) = cos(g.orbit.ph + K.OMEGA * T) * g.orbit.r
    fun galBaseY(g: Galaxy, T: Float) = sin(g.orbit.ph + K.OMEGA * T) * g.orbit.r

    /** Lagrange point in the orbit plane, projected to view coordinates. */
    fun lagPoint(g: Galaxy, which: String, out: FloatArray = FloatArray(2)): FloatArray {
        val L = K.LAG.getValue(which)
        val a = atan2(g.py, g.px) + L.a
        val r = CM.len(g.px, g.py) * L.r
        out[0] = cos(a) * r
        out[1] = sin(a) * r * K.PY
        return out
    }

    /** Gravitational lens in screen space, mirroring the shader (true -> apparent). */
    fun lens(x: Float, y: Float, out: FloatArray) {
        val rE = S.bhRs * S.lensK
        val dx = x - S.bhX
        val dy = y - S.bhY
        val rt = sqrt(dx * dx + dy * dy)
        if (rE < 0.5f || rt < 1e-3f) { out[0] = x; out[1] = y; return }
        val ri = (rt + sqrt(rt * rt + 4 * rE * rE)) / 2
        val k = ri / rt
        out[0] = S.bhX + dx * k
        out[1] = S.bhY + dy * k
    }

    /** Apparent -> true. */
    fun unlens(x: Float, y: Float, out: FloatArray) {
        val rE = S.bhRs * S.lensK
        val dx = x - S.bhX
        val dy = y - S.bhY
        val ri = sqrt(dx * dx + dy * dy)
        if (rE < 0.5f || ri < 1e-3f) { out[0] = x; out[1] = y; return }
        val rt = ri - rE * rE / max(ri, S.bhRs * 0.6f)
        val k = rt / ri
        out[0] = S.bhX + dx * k
        out[1] = S.bhY + dy * k
    }

    private fun glyphSize(zoom: Float) = CM.clamp(2.3f + (zoom / S.zoomL0 - 1) * 1.5f, 2.3f, 8f)

    private val tmp = FloatArray(2)
    private val lp = FloatArray(2)

    /** Phase 1: world-space positions (camera independent). */
    fun updateWorld(dt: Float) {
        val T = S.T
        val dragG = (S.drag as? DragState.GalaxyDrag)?.takeIf { it.active }?.g
        for (g in gals) {
            g.focus = CM.damp(g.focus, if (S.level >= 1 && S.focusGal === g) 1f else 0f, 4.5f, dt)
            val bx = galBaseX(g, T)
            val by = galBaseY(g, T)
            var tx = 0f
            var ty = 0f
            if (g === dragG) {
                tx = g.dragX - bx; ty = g.dragY - by
            } else if (dragG != null) {
                val dx = bx - dragG.px
                val dy = by - dragG.py
                val d = CM.len(dx, dy).let { if (it == 0f) 1f else it }
                val minD = K.HILL * 2
                if (d < minD) { tx = dx / d * (minD - d) * 0.85f; ty = dy / d * (minD - d) * 0.85f }
            }
            g.off.step(tx, ty, if (g === dragG) 15f else 8f, dt)
            g.px = bx + g.off.x
            g.py = by + g.off.y
            g.x = g.px
            g.y = g.py * K.PY
            g.depth = CM.clamp(g.py / K.R_MAX, -1f, 1f)
            val focus = CM.clamp(g.focus, 0f, 1f)
            val ds = 1 + 0.17f * g.depth * (1 - focus)
            val rad = CM.len(g.px, g.py)
            g.stretch = CM.damp(g.stretch, CM.clamp((K.R_MIN - rad) / (K.R_MIN * 0.3f), 0f, 1f), 10f, dt)
            val cosT = CM.lerp(g.tiltBase, 0.94f, CM.easeInOut(focus))
            var m = Mat2.scale(ds, ds) * Mat2.axisScale(g.axis, 1f, cosT)
            if (g.stretch > 0.002f) {
                val a = atan2(g.y, g.x)
                m = Mat2.axisScale(a, 1 + 0.9f * g.stretch, 1 - 0.32f * g.stretch) * m
            }
            g.m = m
            g.cosT = cosT
            g.ds = ds
            g.spin = g.spin0 + K.SPIN * T
            var dim = 0.86f + 0.14f * g.depth
            if (S.level >= 1) dim = if (S.focusGal === g) 1f else 0.28f
            if (S.level >= 2) dim = min(dim, 0.4f)
            dim *= CM.lerp(1f, 0.3f, S.searchAmt)
            g.dim = CM.damp(g.dim, dim, 6f, dt)
            val hovered = S.hover?.let { it.kind == HitKind.Galaxy && it.galaxy === g } == true
            g.hover = CM.damp(g.hover, if (hovered) 1f else 0f, 10f, dt)
            g.onCount = 0
        }

        val cluster = HashMap<String, Int>()
        for (m in mods) {
            val g = m.gal
            if (m.enabled) g.onCount++
            var tx = 0f
            var ty = 0f
            val a = m.orbit.ph + K.SPIN * T
            val bx = cos(a) * m.orbit.r
            val by = sin(a) * m.orbit.r
            val drag = m.drag
            if (m.dragging && drag != null && !drag.fav) { tx = drag.x - bx; ty = drag.y - by }
            m.lo.step(tx, ty, if (m.dragging) 18f else 9f, dt)
            m.hx = g.x + g.m.applyX(bx + m.lo.x, by + m.lo.y)
            m.hy = g.y + g.m.applyY(bx + m.lo.x, by + m.lo.y)

            val favT = if (m.fav && !(S.level >= 1 && S.focusGal === g)) 1f else 0f
            m.favAmt = CM.damp(m.favAmt, favT, 4f, dt)
            if (m.favAmt > 0.002f) {
                val key = g.cat.id + m.lag
                val k = cluster[key] ?: 0
                cluster[key] = k + 1
                lagPoint(g, m.lag, lp)
                val row = if (k == 0) 0 else ceil(k / 2f).toInt() * (if (k % 2 == 1) 1 else -1)
                val bob = sin(T * 0.5f + k) * 2
                val cx = lp[0] + row * 6
                val cy = lp[1] + row * 27 + bob
                var wtx = 0f
                var wty = 0f
                if (m.dragging && drag != null && drag.fav) { wtx = drag.x - cx; wty = drag.y - cy }
                m.wo.step(wtx, wty, if (m.dragging) 16f else 8f, dt)
                m.lagX = cx + m.wo.x
                m.lagY = cy + m.wo.y
                val e = CM.easeInOut(CM.clamp(m.favAmt, 0f, 1f))
                val mx = (m.hx + m.lagX) / 2
                val my = (m.hy + m.lagY) / 2
                val nx = -(m.lagY - m.hy) * 0.18f
                val ny = (m.lagX - m.hx) * 0.18f
                val it = 1 - e
                m.x = it * it * m.hx + 2 * it * e * (mx + nx) + e * e * m.lagX
                m.y = it * it * m.hy + 2 * it * e * (my + ny) + e * e * m.lagY
            } else {
                m.x = m.hx; m.y = m.hy
            }
            m.glow = CM.damp(m.glow, if (m.enabled) 1f else 0f, 7f, dt)
            m.flash = max(0f, m.flash - dt * 1.4f)
            m.hover = CM.damp(m.hover, if (S.hover?.mod === m && S.hover?.kind != HitKind.SysStar) 1f else 0f, 12f, dt)
        }
    }

    /** Phase 2: screen-space positions (after the camera has been updated for this frame). */
    fun updateScreen(dt: Float) {
        for (g in gals) {
            g.tx = S.toScreenX(g.x); g.ty = S.toScreenY(g.y)
            lens(g.tx, g.ty, tmp)
            g.sx = tmp[0]; g.sy = tmp[1]
        }
        val glyph = glyphSize(S.cam.zoom)
        val flyDur = S.motion.spec.flyDur
        val full = S.motion == CosmicMotion.Full
        for (m in mods) {
            val rate = dt / (if (m.flyDur > 0) m.flyDur else flyDur)
            val prevT = m.sT
            m.sT = if (m.matched) min(1f, m.sT + rate) else max(0f, m.sT - rate * 1.25f)
            val hpx = S.toScreenX(m.x)
            val hpy = S.toScreenY(m.y)
            if (m.matched && prevT <= 0 && m.sT > 0) {
                m.fly0 = floatArrayOf(hpx, hpy)
                m.st0 = floatArrayOf(hpx, hpy)
                val dist = CM.len(hpx - S.bhX, hpy - S.bhY)
                m.flyDur = flyDur * CM.clamp(0.75f + dist / 1400, 0.8f, 1.6f)
            }
            if (m.sT <= 0) { m.fly0 = null; m.st0 = null; m.flyDur = 0f }
            var startX = hpx
            var startY = hpy
            m.st0?.let { st0 ->
                val fly0 = m.fly0
                val gx = if (m.matched && fly0 != null) fly0[0] else hpx
                val gy = if (m.matched && fly0 != null) fly0[1] else hpy
                st0[0] = CM.damp(st0[0], gx, 6f, dt)
                st0[1] = CM.damp(st0[1], gy, 6f, dt)
                startX = st0[0]; startY = st0[1]
            }
            val favSize = CM.lerp(glyph, max(glyph, 4.2f), m.favAmt)
            m.size = favSize * (1 + 0.3f * m.hover)
            m.alpha = 1f
            m.tailCount = 0
            if (m.sT > 0) {
                if (m.matched) {
                    slotTarget(m.rank, results.size, tmp)
                    unlens(tmp[0], tmp[1], tmp)
                    if (m.slot.fresh) {
                        m.slot.x = tmp[0]; m.slot.y = tmp[1]; m.slot.vx = 0f; m.slot.vy = 0f; m.slot.fresh = false
                    }
                    m.slot.step(tmp[0], tmp[1], 9f, dt)
                }
                val e = m.sT
                if (S.motion == CosmicMotion.Minimal) {
                    val inSlot = m.sT > 0.5f
                    m.tx = if (inSlot) m.slot.x else startX
                    m.ty = if (inSlot) m.slot.y else startY
                    m.alpha = abs(m.sT * 2 - 1)
                } else {
                    flightPos(startX, startY, m.slot.x, m.slot.y, e, full, tmp)
                    m.tx = tmp[0]; m.ty = tmp[1]
                    if (m.sT < 0.999f && full) {
                        for (i in 1..14) {
                            val ee = CM.clamp(m.sT - i * 0.022f, 0f, 1f)
                            flightPos(startX, startY, m.slot.x, m.slot.y, ee, true, tmp)
                            m.tail[(i - 1) * 2] = tmp[0]
                            m.tail[(i - 1) * 2 + 1] = tmp[1]
                        }
                        m.tailCount = 14
                    }
                }
                m.size = CM.lerp(favSize, 6.2f, CM.easeInOut(e)) * (1 + 0.3f * m.hover)
            } else {
                m.tx = hpx; m.ty = hpy
            }
            lens(m.tx, m.ty, tmp)
            m.sx = tmp[0]; m.sy = tmp[1]
        }
        updateSystem(dt)
        buildHits()
    }

    fun update(dt: Float) {
        updateWorld(dt)
        updateScreen(dt)
    }

    /** Spiral path from home to slot around the hole (screen space). */
    fun flightPos(hx: Float, hy: Float, sx: Float, sy: Float, e: Float, spiral: Boolean, out: FloatArray) {
        if (e <= 0) { out[0] = hx; out[1] = hy; return }
        if (e >= 1) { out[0] = sx; out[1] = sy; return }
        val r0 = CM.len(hx - S.bhX, hy - S.bhY)
        val a0 = atan2(hy - S.bhY, hx - S.bhX)
        val r1 = CM.len(sx - S.bhX, sy - S.bhY)
        val a1 = atan2(sy - S.bhY, sx - S.bhX)
        val da = CM.wrap(a1 - a0)
        val E = (1 - cos(CM.PI * e)) / 2
        val swirl = if (spiral) (if (da >= 0) 0.9f else -0.9f) * sin(CM.PI * E) * (1 - E * 0.35f) else 0f
        val re = CM.lerp(r0, r1, (1 - cos(CM.PI * e.pow(0.8f))) / 2)
        val ae = a0 + da * E + swirl
        out[0] = S.bhX + cos(ae) * re
        out[1] = S.bhY + sin(ae) * re
    }

    private fun ringAngle(rank: Int, count: Int, gap: Float): Float {
        val step = (CM.TAU - gap) / max(count, 1)
        if (rank == 0) return -CM.PI / 2
        val k = ceil(rank / 2f)
        val side = if (rank % 2 == 1) 1 else -1
        return -CM.PI / 2 + side * k * step
    }

    /** Search result slots: elliptical rings around the hole in the tilted plane. */
    fun slotTarget(rank: Int, n: Int, out: FloatArray) {
        val ey = K.SLOT_Y
        val r1 = S.bhRs * 4.7f
        val r2 = r1 + max(110f, S.bhRs * 2.8f)
        val r: Float
        var a: Float
        if (n <= 26) {
            if (rank < 10) {
                r = r1; a = ringAngle(rank, min(n, 10), 1.2f)
            } else {
                r = r2; a = ringAngle(rank - 10, min(n - 10, 16), 0.6f) + CM.PI / min(n - 10, 16)
            }
        } else {
            val rmax = min(S.W * 0.44f, S.H * 0.45f / ey)
            r = r1 + (rmax - r1) * sqrt((rank + 0.5f) / n)
            a = -CM.PI / 2 + rank * 2.39996f
            if (r < r2 && abs(CM.wrap(a - CM.PI / 2)) < 0.5f) a += 1f
        }
        out[0] = S.bhX + cos(a) * r
        out[1] = S.bhY + sin(a) * r * ey
    }

    // ------------------------------------------------------------- star system
    /** What the open system shows: the innermost opened group, else the module itself. */
    fun viewNode(): Any? = S.path.lastOrNull() ?: S.sysMod

    private val clusters = java.util.IdentityHashMap<Any, HashMap<String, CSetting>>()
    private class Partition(val raw: List<CSetting>, val out: List<CSetting>)
    private val partitions = java.util.IdentityHashMap<Any, Partition>()

    /**
     * The entries one level shows. Up to [K.PLANET_CAP] they are the visible children as declared.
     * A crowded level is folded only as far as it needs: settings named after the same subject
     * (PlaceSpeed, PlaceRange, Place...) become one cluster, largest family first, and if that is
     * not enough a leftover setting joins the section declared right before it, since related
     * settings are written next to each other. Groups, Bind and Drawn always stay planets.
     * Clusters keep their identity (and so their animation state) across frames.
     */
    fun viewChildren(node: Any?): List<CSetting> {
        val raw = when (node) {
            is CModule -> node.visibleSettings()
            is CSetting -> node.visibleChildren()
            else -> return emptyList()
        }
        if (raw.size <= K.PLANET_CAP) return raw
        partitions[node]?.let { if (it.raw == raw) return it.out }
        val out = partition(node, raw)
        partitions[node] = Partition(raw, out)
        return out
    }

    private fun partition(node: Any, raw: List<CSetting>): List<CSetting> {
        val module = (node as? CModule) ?: (node as CSetting).module
        val parent = node as? CSetting
        val n = raw.size
        val cap = K.PLANET_CAP
        val fixed = BooleanArray(n) { val s = raw[it]; s.type == SType.Group || s.name.equals("Bind", true) || s.name.equals("Drawn", true) }
        val free = fixed.count { !it }
        val fams = LinkedHashMap<String, ArrayList<Int>>()
        for (i in 0 until n) if (!fixed[i]) fams.getOrPut(subject(raw[i].name)) { ArrayList() } += i
        // a pair only counts when declared side by side; a subject nearly everything shares says nothing
        val ranked = fams.entries
            .filter { (_, v) -> (v.size >= 3 || v.size == 2 && v[1] - v[0] == 1) && v.size <= max(2, free * 3 / 5) }
            .sortedByDescending { it.value.size }
        val owner = arrayOfNulls<String>(n)
        val label = HashMap<String, String>()
        var count = n
        for ((k, v) in ranked) {
            if (count <= cap) break
            for (i in v) owner[i] = k
            label[k] = familyLabel(v.map { raw[it].name }, k)
            count -= v.size - 1
        }
        // still crowded: a leftover joins the section it follows
        var grew = true
        while (count > cap && grew) {
            grew = false
            for (i in 1 until n) {
                if (count <= cap) break
                if (owner[i] != null || fixed[i]) continue
                owner[i] = owner[i - 1] ?: continue
                count--
                grew = true
            }
        }
        // nothing to lean on (no shared subjects): fold the longest runs of plain settings
        while (count > cap) {
            var best = -1; var len = 0; var i = 0
            while (i < n) {
                if (owner[i] != null || fixed[i]) { i++; continue }
                var j = i
                while (j < n && owner[j] == null && !fixed[j]) j++
                if (j - i > len) { best = i; len = j - i }
                i = j
            }
            if (len < 2) break
            val k = "#$best"
            for (x in best until best + len) owner[x] = k
            label[k] = rangeName(raw[best].name, raw[best + len - 1].name)
            count -= len - 1
        }
        val out = ArrayList<CSetting>(count)
        val done = HashSet<String>()
        for (i in 0 until n) {
            val k = owner[i]
            if (k == null) { out += raw[i]; continue }
            if (!done.add(k)) continue
            var name = label.getValue(k)
            if (out.any { it.name == name }) name += " ·${out.size}"
            out += cluster(node, module, parent, name, raw.filterIndexed { x, _ -> owner[x] == k })
        }
        return out
    }

    /** Entries from the module down to [s] as the views show them (clusters included), or null if hidden. */
    fun locate(m: CModule, s: CSetting): List<CSetting>? {
        val out = ArrayList<CSetting>()
        fun dfs(node: Any): Boolean {
            for (k in viewChildren(node)) {
                out += k
                if (k === s) return true
                if (k.type == SType.Group && dfs(k)) return true
                out.removeAt(out.size - 1)
            }
            return false
        }
        return if (dfs(m)) out else null
    }

    private fun cluster(owner: Any, module: CModule, parent: CSetting?, name: String, kids: List<CSetting>): CSetting {
        val map = clusters.getOrPut(owner) { HashMap() }
        val c = map.getOrPut(name) { CSetting(CosmicCluster(name), module, parent) }
        c.clusterKids = kids
        return c
    }

    private fun rangeName(a: String, b: String) = "$a – $b"

    /** The words of a setting name: "Auto Take-Off", "PlaceRangeEye", "YawStep-Limit". */
    private fun words(name: String): List<String> = name.split(SEP).filter { it.isNotEmpty() }.flatMap { part ->
        WORD.findAll(part).map { it.value }.toList().ifEmpty { listOf(part) }
    }

    /** predict / prediction, rotate / rotation share a stem. */
    private fun stem(w: String): String { val l = w.lowercase(); return if (l.length >= 6) l.take(5) else l }

    /** What a setting is about: its first word that is not a qualifier ("Auto Rocket" is about rockets). */
    private fun subject(name: String): String {
        val ws = words(name)
        return ws.firstOrNull { it.lowercase() !in QUALIFIERS && !it[0].isDigit() }?.let(::stem)
            ?: ws.firstOrNull()?.let(::stem) ?: name.lowercase()
    }

    /** The subject spelled the way the settings spell it. */
    private fun familyLabel(names: List<String>, key: String): String {
        for (nm in names) for (w in words(nm)) if (stem(w) == key) return w.replaceFirstChar { it.uppercaseChar() }
        return key
    }

    /** Planet slots of the current view. */
    fun planetLayout(): List<PlanetSlot> {
        val settings = viewChildren(viewNode())
        val n = settings.size
        val step = min(1.3f, (K.SYS_R - K.SYS_IN) / max(1, n - 1))
        return settings.mapIndexed { i, s ->
            val orbitR = K.SYS_IN + i * step
            val ac = -CM.PI / 2 + i * 2.39996f + 0.5f
            var angle = ac
            if (s.type == SType.Number) {
                val f = ((s.number - s.min) / (s.max - s.min).let { if (it == 0.0) 1.0 else it }).toFloat()
                angle = ac - K.SPAN + 2 * K.SPAN * CM.clamp(f, 0f, 1f)
            }
            PlanetSlot(s, i, orbitR, ac, angle)
        }
    }

    /** Kick (discrete pop), active (continuous glow), smoothed colour, sliding enum selection. */
    private fun tickFeedback(s: CSetting, dt: Float) {
        s.kick = max(0f, s.kick - dt * 2.6f)
        s.active = max(0f, s.active - dt * 1.4f)
        val sig = s.signature()
        if (sig != s.lastSig) {
            s.lastSig = sig
            if (s.type == SType.Number || s.type == SType.Color) s.active = 1f else s.kick = 1f
        }
        if (s.type == SType.Color) {
            val c = s.colorRgb
            val col = s.col ?: c.copyOf().also { s.col = it }
            for (i in 0..2) col[i] = CM.damp(col[i], c[i], 16f, dt)
        }
        if (s.type == SType.Enum) {
            val i = s.enumIndex
            val n = s.options.size.coerceAtLeast(1)
            if (s.seg.isNaN()) s.seg = i.toFloat()
            var d = i - s.seg
            if (d > n / 2f) d -= n else if (d < -n / 2f) d += n
            s.seg = (((s.seg + d * (1 - exp(-14 * dt))) % n) + n) % n
        }
    }

    fun pop(s: CSetting) = 1 + 0.2f * sin(CM.PI * s.kick)

    private fun hoverOf(s: CSetting) = S.hover?.setting === s || S.panelHover === s

    fun updateSystem(dt: Float) {
        val m = S.sysMod
        if (m == null) { sys = null; sysEnterNode = null; return }
        val z = S.cam.zoom
        val vis = CM.smooth(0.12f, 0.55f, z / S.zoomL2)
        if (vis <= 0.001f) { sys = null; sysEnterNode = null; return }
        val node = viewNode()
        if (sysEnterNode !== node) {
            // a new system or a group opened inside it: the planets unfold again
            if (sysEnterNode == null || node === m) m.walk { it.lastSig = it.signature() }
            sysEnterNode = node
            sysEnterT = S.time
        }
        val since = S.time - sysEnterT
        val tcx = S.toScreenX(m.x)
        val tcy = S.toScreenY(m.y)
        lens(tcx, tcy, tmp)
        val system = StarSystem(
            m, vis, m.x, m.y, tcx, tcy, tmp[0], tmp[1],
            starPx = max(m.size, min(K.STAR_BODY * z, 62f)),
            pPx = CM.clamp(K.PLANET_R * z, 2.5f, 50f),
            mPx = CM.clamp(K.MOON_R * z, 1.5f, 16f),
        )
        val minimal = S.motion == CosmicMotion.Minimal
        for (P in planetLayout()) {
            val s = P.s
            if (s.ang.isNaN()) s.ang = P.angle
            s.ang += CM.wrap(P.angle - s.ang) * (1 - exp(-14 * dt))
            if (s.orbitR.isNaN()) s.orbitR = P.orbitR
            s.orbitR = CM.damp(s.orbitR, P.orbitR, 10f, dt)
            val ap = if (minimal) 1f else CM.clamp((since - 0.1f - P.i * 0.055f) / 0.6f, 0f, 1f)
            val swing = (1 - CM.easeOut(ap)) * -1.1f
            val rr = s.orbitR * CM.lerp(0.55f, 1f, CM.easeOutBack(ap))
            val x = m.x + cos(s.ang + swing) * rr
            val y = m.y + sin(s.ang + swing) * rr
            val spx = S.toScreenX(x)
            val spy = S.toScreenY(y)
            lens(spx, spy, tmp)
            if (s.type == SType.Bool) s.form = CM.damp(s.form, if (s.bool) 1f else 0f, 5f, dt)
            tickFeedback(s, dt)
            s.hover = CM.damp(s.hover, if (hoverOf(s)) 1f else 0f, 12f, dt)
            s.focus = CM.damp(s.focus, if (S.focusSet === s) 1f else 0f, 6f, dt)
            val pl = Planet(
                s, P, x, y, spx, spy, tmp[0], tmp[1], ap,
                system.pPx * (1 + 0.25f * s.focus) * (1 + 0.15f * s.hover) * pop(s),
            )
            val kids = if (s.type == SType.Group) s.visibleChildren() else emptyList()
            if (kids.size > K.MOON_CAP) {
                // too many to read as moons: the planet carries a ring and is entered instead
                pl.inner = kids.size
                system.planets += pl
                continue
            }
            val form = if (s.type == SType.Bool) s.form else 1f
            kids.forEachIndexed { k, ch ->
                tickFeedback(ch, dt)
                ch.hover = CM.damp(ch.hover, if (hoverOf(ch)) 1f else 0f, 12f, dt)
                if (ch.type == SType.Bool) ch.form = CM.damp(ch.form, if (ch.bool) 1f else 0f, 5f, dt)
                val ma = -CM.PI / 2 + 0.7f + k * CM.TAU / max(kids.size, 3) + (1 - form) * 2.2f
                val mr = K.MOON_ORBIT * CM.lerp(1.7f, 1f, CM.easeOut(form))
                val mx = x + cos(ma) * mr
                val my = y + sin(ma) * mr
                val msx = S.toScreenX(mx)
                val msy = S.toScreenY(my)
                lens(msx, msy, tmp)
                pl.moons += Moon(ch, mx, my, msx, msy, tmp[0], tmp[1], form * ap, ma)
            }
            system.planets += pl
        }
        sys = system
    }

    // -------------------------------------------------------------------- hits
    fun buildHits() {
        hits.clear()
        if (S.openAmt < 0.95f) return
        hits += Hit(HitKind.Bh, S.bhX, S.bhY, r = max(26f, S.bhRs * 1.25f), pri = 9f)
        val search = S.searchAmt > 0.5f && results.isNotEmpty()
        val z = S.cam.zoom
        when {
            S.level == 0 -> {
                if (search) {
                    for (res in results) {
                        val m = res.m
                        if (m.sT > 0.6f) hits += Hit(HitKind.Result, m.sx, m.sy, r = 15f, pri = 6f, mod = m)
                    }
                } else if (S.searchAmt < 0.5f) {
                    for (m in mods) if (m.favAmt > 0.8f) hits += Hit(HitKind.Fav, m.sx, m.sy, r = max(10f, m.size * 2.4f), pri = 6f, mod = m)
                    for (g in gals) hits += Hit(HitKind.Galaxy, g.sx, g.sy, r = K.GAL_R * z * 0.85f, pri = 2f, galaxy = g)
                }
            }
            S.level == 1 -> {
                val g = S.focusGal ?: return
                for (m in g.mods) hits += Hit(HitKind.Star, m.sx, m.sy, r = max(11f, m.size * 2), pri = 6f, mod = m)
                for (o in gals) if (o !== g) hits += Hit(HitKind.Galaxy, o.sx, o.sy, r = K.GAL_R * z * 0.7f, pri = 1f, galaxy = o)
            }
            else -> {
                val system = sys ?: return
                hits += Hit(HitKind.SysStar, system.csx, system.csy, r = max(16f, system.starPx * 0.9f), pri = 5f, mod = system.m)
                for (pl in system.planets) {
                    val s = pl.s
                    if (pl.appear < 0.8f) continue
                    hits += Hit(HitKind.Planet, pl.sx, pl.sy, r = max(11f, pl.px + 5), pri = 7f, setting = s)
                    if (s.type == SType.Number) {
                        hits += Hit(HitKind.Track, system.csx, system.csy, pri = 4f, setting = s, R = s.orbitR * z, ac = pl.P.ac, span = K.SPAN, w = 10f)
                    }
                    for (mo in pl.moons) {
                        if (mo.form < 0.5f) continue
                        hits += Hit(HitKind.Moon, mo.sx, mo.sy, r = max(8f, system.mPx + 5), pri = 8f, setting = mo.s, parent = s)
                        moonTrack(mo, system)?.let { mt ->
                            hits += Hit(HitKind.Track, mo.sx, mo.sy, pri = 8.5f, setting = mo.s, R = mt[0], ac = mt[1], span = mt[2], w = 7f)
                        }
                    }
                    if (S.level == 3 && S.focusSet === s && s.type == SType.Color) {
                        hits += Hit(HitKind.Hue, pl.sx, pl.sy, pri = 9.5f, setting = s, R = hueRingR(pl), w = 10f)
                    }
                    if (S.level == 3 && S.focusSet === s && s.type == SType.Enum) {
                        enumOptionPos(pl).forEachIndexed { i, o ->
                            hits += Hit(HitKind.EnumOpt, o[0], o[1], r = 16f, pri = 9f, setting = s, opt = i)
                        }
                    }
                }
            }
        }
    }

    /** Number moons get a small arc gauge (R, centre angle, half span) once they are big enough. */
    fun moonTrack(mo: Moon, system: StarSystem): FloatArray? {
        if (mo.s.type != SType.Number || system.mPx < 6 || mo.form < 0.5f) return null
        val r = system.mPx * (0.5f + 0.5f * mo.form)
        return floatArrayOf(r + 12, mo.a, 1.35f)
    }

    fun hueRingR(pl: Planet) = pl.px + 30

    /** Screen positions (x, y, angle) of the option pills around a focused enum planet. */
    fun enumOptionPos(pl: Planet): List<FloatArray> {
        val n = pl.s.options.size
        val R = pl.px + 34
        return List(n) { i ->
            val a = -CM.PI / 2 + (i - (n - 1) / 2f) * 0.55f
            floatArrayOf(pl.sx + cos(a) * R * 1.6f, pl.sy + sin(a) * R * 1.6f - 6, a)
        }
    }

    /** Distance from (x, y) to the edge of the nearest interactive thing. */
    fun clearance(x: Float, y: Float): Float {
        var best = Float.POSITIVE_INFINITY
        for (h in hits) {
            val d = when (h.kind) {
                HitKind.Hue -> abs(CM.len(x - h.x, y - h.y) - h.R) - h.w
                HitKind.Track -> {
                    val r = CM.len(x - h.x, y - h.y)
                    val da = CM.wrap(atan2(y - h.y, x - h.x) - h.ac)
                    if (abs(da) <= h.span) abs(r - h.R) - h.w
                    else {
                        val ea = h.ac + sign(da) * h.span
                        CM.len(x - (h.x + cos(ea) * h.R), y - (h.y + sin(ea) * h.R)) - h.w
                    }
                }
                else -> CM.len(x - h.x, y - h.y) - h.r
            }
            if (d < best) best = d
        }
        return best
    }

    fun hitTest(x: Float, y: Float): Hit? {
        var best: Hit? = null
        var bestScore = Float.NEGATIVE_INFINITY
        for (h in hits) {
            val inside: Boolean
            val d: Float
            when (h.kind) {
                HitKind.Hue -> {
                    d = abs(CM.len(x - h.x, y - h.y) - h.R)
                    inside = d < h.w
                }
                HitKind.Track -> {
                    val dx = x - h.x
                    val dy = y - h.y
                    val r = CM.len(dx, dy)
                    val da = CM.wrap(atan2(dy, dx) - h.ac)
                    d = abs(r - h.R)
                    inside = d < h.w && abs(da) <= h.span + 0.06f
                }
                else -> {
                    d = CM.len(x - h.x, y - h.y)
                    inside = d <= h.r
                }
            }
            if (!inside) continue
            val score = h.pri * 1000 - d
            if (score > bestScore) { bestScore = score; best = h }
        }
        return best
    }

    // ------------------------------------------------------------------ search
    private fun splitWords(name: String) =
        name.replace(Regex("([a-z])([A-Z])"), "$1 $2").lowercase().split(Regex("\\s+"))

    private fun fuzzy(q: String, name: String): Pair<IntArray, Int>? {
        val idx = ArrayList<Int>()
        var j = 0
        var i = 0
        while (i < name.length && j < q.length) {
            if (name[i] == q[j]) { idx += i; j++ }
            i++
        }
        if (j < q.length) return null
        var gaps = 0
        for (k in 1 until idx.size) gaps += idx[k] - idx[k - 1] - 1
        return idx.toIntArray() to gaps + idx[0]
    }

    private fun score(m: CModule, q: String): SearchResult? {
        val name = m.name.lowercase()
        val at = name.indexOf(q)
        fun range(i: Int) = IntArray(q.length) { i + it }
        if (name == q) return SearchResult(m, 1000, range(0))
        if (at == 0) return SearchResult(m, 800 - name.length, range(0))
        var pos = 0
        for (w in splitWords(m.name)) {
            val wi = name.indexOf(w, pos)
            if (wi < 0) continue
            pos = wi + w.length
            if (w.startsWith(q)) return SearchResult(m, 600 - name.length, range(wi))
        }
        if (at > 0) return SearchResult(m, 400 - name.length, range(at))
        if (q.length >= 2) {
            val f = fuzzy(q, name)
            if (f != null && f.second <= q.length * 2 + 2) return SearchResult(m, 200 - f.second * 6, f.first)
        }
        if (q.length >= 2) {
            val found = ArrayList<CSetting>()
            m.walk { if (it.name.lowercase().contains(q)) found += it }
            if (found.isNotEmpty()) return SearchResult(m, 120, IntArray(0), settings = found)
        }
        if (q.length >= 3 && m.gal.cat.name.lowercase().startsWith(q)) return SearchResult(m, 80, IntArray(0), cat = true)
        return null
    }

    fun runSearch(query: String) {
        val q = query.trim().lowercase()
        var res: List<SearchResult> = emptyList()
        if (q.isNotEmpty()) {
            val all = mods.mapNotNull { score(it, q) }
                .sortedWith(compareByDescending<SearchResult> { it.score }.thenBy { it.m.name })
            totalMatches = all.size
            res = all.take(26)
        } else {
            totalMatches = 0
        }
        val set = res.mapTo(HashSet()) { it.m }
        res.forEachIndexed { i, r ->
            val m = r.m
            if (!m.matched && m.sT <= 0) {
                m.sT = -min(i, 20) * 0.035f
                m.slot.fresh = true
            }
            m.matched = true
            m.rank = i
            m.match = r
        }
        for (m in mods) if (m !in set) { m.matched = false; m.match = null }
        results = res
    }

    // ----------------------------------------------------------------- actions
    fun setNumber(s: CSetting, v: Double) {
        val stepped = ((v - s.min) / s.step).roundToLong() * s.step + s.min
        s.number = stepped.coerceIn(s.min, s.max)
    }

    fun cycleEnum(s: CSetting, dir: Int) {
        val n = s.options.size
        if (n == 0) return
        s.selectEnum(((s.enumIndex + dir) % n + n) % n)
    }

    // ------------------------------------------------------------- persistence
    fun snapshotLayout() = CosmicLayout(
        gals.associate { it.cat.id to floatArrayOf(it.orbit.r, it.orbit.ph) },
        mods.associate { it.id to floatArrayOf(it.orbit.r, it.orbit.ph) },
        mods.associate { it.id to it.lag },
    )

    /** Applies a layout; with [animate] the springs carry the stars from where they are shown now. */
    fun applyLayout(L: CosmicLayout, animate: Boolean) {
        val T = S.T
        for (g in gals) {
            val v = L.gal[g.cat.id] ?: continue
            val bx = g.px
            val by = g.py
            g.orbit.r = v[0]; g.orbit.ph = v[1]
            if (animate) {
                g.off.x = bx - galBaseX(g, T)
                g.off.y = by - galBaseY(g, T)
            }
        }
        for (m in mods) {
            L.star[m.id]?.let { v ->
                if (animate) {
                    val a0 = m.orbit.ph + K.SPIN * T
                    val a1 = v[1] + K.SPIN * T
                    m.lo.x += cos(a0) * m.orbit.r - cos(a1) * v[0]
                    m.lo.y += sin(a0) * m.orbit.r - sin(a1) * v[0]
                }
                m.orbit.r = v[0]; m.orbit.ph = v[1]
            }
            L.lag[m.id]?.takeIf { it in K.LAG }?.let { m.lag = it }
        }
    }

    companion object {
        const val FIELD_TOTAL = 4000
        private val SEP = Regex("""[\s\-_]+""")
        private val WORD = Regex("""[A-Z]+(?![a-z])|[A-Z]?[a-z]+|\d+(?:\.\d+)*""")
        /** Words that qualify a subject; grouping by them would sort by adjective. */
        private val QUALIFIERS = hashSetOf(
            "auto", "max", "min", "anti", "only", "no", "force", "custom", "enable", "use", "prefer", "smart",
            "strict", "safe", "self", "allow", "keep", "hold", "while", "on", "off", "is", "show", "render",
        )
    }
}
