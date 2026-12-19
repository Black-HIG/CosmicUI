package org.zhebushigudu.lover.loverreset.mod.gui.cosmic

import org.jetbrains.skia.*
import java.util.IdentityHashMap
import kotlin.math.*

/**
 * Crisp text layer of the star map (prototype draw.js `D.hud`): galaxy names, favourites, star labels,
 * the search arc and results, star system labels, enum option pills, drag target names, the return hint and
 * the description tooltip. Drawn on top of the lensed scene in apparent (lensed) coordinates.
 * Breadcrumbs, the side panel, toasts and the settings menu are not part of this layer.
 */
internal class CosmicHud(val S: CosmicState, val W: CosmicWorld) : AutoCloseable {
    private val text = CosmicText()
    private val fill = Paint().apply { isAntiAlias = true; mode = PaintMode.FILL }
    private val stroke = Paint().apply { isAntiAlias = true; mode = PaintMode.STROKE; strokeWidth = 1f }
    private val c0 = FloatArray(3)
    private val pt = FloatArray(2)

    // per-frame strings that only change with their inputs
    private var galNames = emptyArray<String>()
    private var galCounts = emptyArray<String?>()
    private var galCountKey = IntArray(0)
    private var upperSrc = ""
    private var upper = ""
    private var arcShow = ""
    private var arcSize = -1f
    private var arcChars = emptyArray<String>()
    private var arcWidths = FloatArray(0)
    private var matchKey = -1L
    private var matchLabel = ""
    private var lastResults: List<SearchResult>? = null
    private val rich = IdentityHashMap<SearchResult, Rich>()
    private val values = IdentityHashMap<CSetting, Value>()
    private val wrapped = object : LinkedHashMap<String, List<String>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?) = size > 32
    }

    private class Rich(val parts: Array<String>, val hi: BooleanArray, val sub: String, val subBig: String)
    private class Value(var sig: Long, var str: String)

    fun draw(c: Canvas) {
        val A = CM.smooth(0.55f, 1f, S.openAmt)
        if (A <= 0.01f) return
        val real = S.real
        val halo = if (real) 0.75f else 0.55f
        val z = S.cam.zoom

        // ---- L0: galaxy names and favourites
        val l0 = S.l0Amt * (1 - S.searchAmt)
        if (l0 > 0.02f) {
            ensureGalaxyStrings()
            for ((i, g) in W.gals.withIndex()) {
                if (offscreen(g.sx, g.sy, 200f)) continue
                val ext = K.GAL_R * z * max(g.tiltBase, 0.6f) * (1 + 0.17f * g.depth)
                val above = g.sy < S.bhY - 20
                val y = if (above) g.sy - ext - 30 else g.sy + ext + 14
                val col = tint(g.cat.rgb, 0.45f)
                val a = A * l0 * (0.85f + 0.15f * g.hover)
                text.draw(c, galNames[i], g.sx, y, 13f, 600, col, a, TAlign.Center, ls = 4f, halo = halo)
                text.draw(c, galCount(i, g), g.sx, y + 16, 10f, 400, col, a * 0.55f, TAlign.Center, ls = 2f, halo = halo)
            }
            for (m in W.mods) {
                if (m.favAmt < 0.5f || m.sT > 0.05f) continue
                val a = A * l0 * CM.smooth(0.5f, 1f, m.favAmt)
                text.draw(
                    c, m.name, m.sx + 10, m.sy, 11f, if (m.hover > 0.5f) 600 else 500,
                    if (m.enabled) rgba(255, 255, 255, 0.92f) else rgba(170, 180, 195, 0.7f), a, ls = 0.5f, halo = halo,
                )
            }
        }

        // ---- L1: star labels in the focused galaxy, placed so they never cover each other
        val fg = S.focusGal
        val dt = CM.clamp(S.time - lastTime, 0f, 0.1f)
        lastTime = S.time
        frameDt = dt
        if (fg != null && S.l1Amt > 0.02f) {
            placeLabels(fg, dt)
            val sys = W.sys
            val a = A * S.l1Amt * (if (S.level >= 2) 0.35f else 1f)
            for (m in fg.mods) {
                if (sys != null && sys.m === m && sys.vis > 0.3f) continue
                if (m.labelA < 0.01f) continue
                val size = 12 + m.hover
                val weight = if (m.hover > 0.5f) 650 else 500
                val off = m.size * 2 + 6
                val (lx, ly, al) = when (m.labelSide) {
                    1 -> Triple(m.sx - off, m.sy, TAlign.Right)
                    2 -> Triple(m.sx, m.sy - off - 4, TAlign.Center)
                    3 -> Triple(m.sx, m.sy + off + 4, TAlign.Center)
                    else -> Triple(m.sx + off, m.sy, TAlign.Left)
                }
                text.draw(
                    c, m.name, lx, ly, size, weight,
                    if (m.enabled) rgba(255, 255, 255, 0.95f) else rgba(160, 172, 190, 0.7f), a * m.labelA, al, ls = 0.4f, halo = halo,
                )
            }
        }

        searchHud(c, A, halo)
        W.sys?.let { systemHud(c, it, A, halo) }
        dragHud(c, A, halo)

        // ---- corner hole hint, on the screen-inward side of the hole
        if (S.level >= 1) {
            val vx = S.W / 2 - S.bhX
            val vy = S.H / 2 - S.bhY
            val vl = CM.len(vx, vy).let { if (it == 0f) 1f else it }
            val lx = S.bhX + vx / vl * S.bhRs * 3.2f
            val ly = S.bhY + vy / vl * S.bhRs * 2.2f
            if (lx > 10 && lx < S.W - 10 && ly > 10 && ly < S.H - 10) {
                val bhHover = S.hover?.kind == HitKind.Bh
                // a planet orbiting past the hint takes precedence over it
                var clear = 1f
                if (!bhHover) W.sys?.takeIf { it.vis > 0.01f }?.planets?.forEach { pl ->
                    clear = min(clear, max(abs(pl.sx - lx) / 140f, abs(pl.sy - ly) / 34f))
                }
                val a = A * (if (bhHover) 1f else 0.5f * CM.smooth(0.55f, 1f, clear)) * S.l1Amt
                text.draw(c, "⟲ 返回宇宙", lx, ly, 11f, 500, rgba(255, 220, 190, 0.9f), a, TAlign.Center, ls = 1.5f, halo = halo)
            }
        }

        tooltip(c, A, real)
    }

    // ================================================================ label placement
    private var lastTime = 0f
    private val order = ArrayList<CModule>()
    private var boxes = FloatArray(64 * 4)
    private val byPriority = Comparator<CModule> { a, b -> labelPriority(b).compareTo(labelPriority(a)) }

    /** Hovered first, then what is near the cursor, enabled, favourite: those win a contested spot. */
    private fun labelPriority(m: CModule): Float {
        val d = CM.len(m.sx - S.mouseX, m.sy - S.mouseY)
        return m.hover * 1000 + (if (m.enabled) 60f else 0f) + (if (m.fav) 30f else 0f) - min(d, 600f) / 10
    }

    /**
     * Greedy label placement for a crowded galaxy: each label tries its previous side first, then
     * right, left, above and below, and takes the first that covers no placed label and no other star.
     * Labels without room fade out; zooming in (wheel) spreads the stars until they fit.
     */
    private fun placeLabels(g: Galaxy, dt: Float) {
        order.clear()
        order.addAll(g.mods)
        order.sortWith(byPriority)
        if (boxes.size < order.size * 4) boxes = FloatArray(order.size * 8)
        var nb = 0
        for (m in order) {
            val w = text.width(m.name, 12 + m.hover, if (m.hover > 0.5f) 650 else 500, 0.4f)
            val h = 15f
            val off = m.size * 2 + 6
            var placed = -1
            for (k in -1 until 4) {
                val side = if (k < 0) m.labelSide else k
                if (k >= 0 && side == m.labelSide) continue
                val x0: Float
                val y0: Float
                when (side) {
                    1 -> { x0 = m.sx - off - w; y0 = m.sy - h / 2 }
                    2 -> { x0 = m.sx - w / 2; y0 = m.sy - off - 4 - h / 2 }
                    3 -> { x0 = m.sx - w / 2; y0 = m.sy + off + 4 - h / 2 }
                    else -> { x0 = m.sx + off; y0 = m.sy - h / 2 }
                }
                val x1 = x0 + w
                val y1 = y0 + h
                if (x0 < 4 || y0 < 4 || x1 > S.W - S.panelInset - 4 || y1 > S.H - 4) continue
                if (!fits(x0, y0, x1, y1, nb, g, m)) continue
                placed = side
                boxes[nb * 4] = x0; boxes[nb * 4 + 1] = y0; boxes[nb * 4 + 2] = x1; boxes[nb * 4 + 3] = y1
                nb++
                break
            }
            if (placed >= 0) {
                if (m.labelA < 0.05f) m.labelSide = placed
                if (placed == m.labelSide) m.labelA = CM.damp(m.labelA, 1f, 10f, dt)
                else {
                    // fade out on the old side, come back on the new one
                    m.labelA = CM.damp(m.labelA, 0f, 14f, dt)
                }
            } else {
                m.labelA = CM.damp(m.labelA, 0f, 10f, dt)
            }
        }
    }

    // ---- planet labels: the same greedy placement for a crowded system
    private class PLabel(var side: Int, var a: Float)
    private val pLabels = IdentityHashMap<CSetting, PLabel>()
    private val pOrder = ArrayList<Planet>()
    private val box = FloatArray(4)
    private var frameDt = 0f
    private val byPlanetPriority = Comparator<Planet> { a, b -> planetPriority(b).compareTo(planetPriority(a)) }

    /** The focused and the hovered planet first, then the inner orbits. */
    private fun planetPriority(pl: Planet): Float {
        val h = S.hover
        val hov = h != null && (h.setting === pl.s || h.parent === pl.s) && h.kind != HitKind.SysStar
        return (if (S.focusSet === pl.s) 2000f else 0f) + (if (hov) 1000f else 0f) - pl.P.i
    }

    private fun labelOff(pl: Planet): Float {
        val s = pl.s
        val hueOn = s.type == SType.Color && S.level == 3 && S.focusSet === s
        return if (hueOn) W.hueRingR(pl) + 16 else pl.px + (if (s.type == SType.Key) pl.px + 10 else 12f)
    }

    /** Box of a two-line planet label: 0 right, 1 left, 2 above, 3 below. */
    private fun planetLabelBox(pl: Planet, side: Int, w: Float, off: Float, out: FloatArray) {
        val h = 34f
        when (side) {
            0 -> { out[0] = pl.sx + off; out[1] = pl.sy - 19 }
            1 -> { out[0] = pl.sx - off - w; out[1] = pl.sy - 19 }
            2 -> { out[0] = pl.sx - w / 2; out[1] = pl.sy - off + 2 - h }
            else -> { out[0] = pl.sx - w / 2; out[1] = pl.sy + off - 2 }
        }
        out[2] = out[0] + w
        out[3] = out[1] + h
    }

    /**
     * Places the planet labels of [sys] so none covers another label, the module title, a planet,
     * a moon or the black hole. A label keeps its side while it fits; one without room fades out
     * until it is hovered or focused, which puts it first.
     */
    private fun placePlanetLabels(sys: StarSystem, tl: Float, tt: Float, tr: Float, tb: Float) {
        if (pLabels.size > 512) pLabels.clear()
        pOrder.clear()
        pOrder.addAll(sys.planets)
        pOrder.sortWith(byPlanetPriority)
        if (boxes.size < (pOrder.size + 1) * 4) boxes = FloatArray((pOrder.size + 1) * 8)
        boxes[0] = tl; boxes[1] = tt; boxes[2] = tr; boxes[3] = tb
        var nb = 1
        val dt = frameDt
        for (pl in pOrder) {
            val pref = if (pl.sx - sys.csx >= -4) 0 else 1
            val st = pLabels.getOrPut(pl.s) { PLabel(pref, 0f) }
            val v = if (pl.inner > 0) innerLabel(pl.inner) else value(pl.s)
            val w = max(text.width(pl.s.name, 11f, 500, 0.6f), text.width(v, 13f, 650, 0.5f))
            val off = labelOff(pl)
            var placed = -1
            for (k in -1 until 4) {
                val side = when (k) { -1 -> st.side; 0 -> pref; 1 -> 1 - pref; else -> k }
                if (k >= 0 && side == st.side) continue
                planetLabelBox(pl, side, w, off, box)
                // the breadcrumb row along the top stays clear
                if (box[0] < 4 || box[1] < K.CRUMB_H || box[2] > S.W - S.panelInset - 4 || box[3] > S.H - 4) continue
                if (!planetFits(nb, sys, pl)) continue
                placed = side
                System.arraycopy(box, 0, boxes, nb * 4, 4)
                nb++
                break
            }
            if (placed < 0) st.a = CM.damp(st.a, 0f, 10f, dt)
            else {
                if (st.a < 0.05f) st.side = placed
                // fade out on the old side, come back on the new one
                st.a = if (placed == st.side) CM.damp(st.a, 1f, 10f, dt) else CM.damp(st.a, 0f, 14f, dt)
            }
        }
    }

    private fun planetFits(nb: Int, sys: StarSystem, self: Planet): Boolean {
        for (i in 0 until nb) {
            val j = i * 4
            if (box[0] < boxes[j + 2] + 3 && box[2] > boxes[j] - 3 && box[1] < boxes[j + 3] + 1 && box[3] > boxes[j + 1] - 1) return false
        }
        if (circleHits(S.bhX, S.bhY, S.bhRs * 2.3f) || circleHits(sys.csx, sys.csy, sys.starPx + 4)) return false
        for (o in sys.planets) {
            if (o === self) continue
            if (circleHits(o.sx, o.sy, if (o.s.type == SType.Key) o.px * 2 else o.px + 2)) return false
            for (mo in o.moons) if (mo.form > 0.3f && circleHits(mo.sx, mo.sy, sys.mPx + 1)) return false
        }
        return true
    }

    private fun circleHits(x: Float, y: Float, r: Float): Boolean {
        val dx = x - CM.clamp(x, box[0], box[2])
        val dy = y - CM.clamp(y, box[1], box[3])
        return dx * dx + dy * dy < r * r
    }

    private fun fits(x0: Float, y0: Float, x1: Float, y1: Float, nb: Int, g: Galaxy, self: CModule): Boolean {
        for (i in 0 until nb) {
            val j = i * 4
            if (x0 < boxes[j + 2] + 3 && x1 > boxes[j] - 3 && y0 < boxes[j + 3] + 1 && y1 > boxes[j + 1] - 1) return false
        }
        for (o in g.mods) {
            if (o === self) continue
            val r = o.size * 1.6f + 2
            val cx = CM.clamp(o.sx, x0, x1)
            val cy = CM.clamp(o.sy, y0, y1)
            val dx = o.sx - cx
            val dy = o.sy - cy
            if (dx * dx + dy * dy < r * r) return false
        }
        return true
    }

    // ================================================================ search
    private fun searchHud(c: Canvas, A: Float, halo: Float) {
        val q = S.query
        val sa = S.searchAmt
        val bx = S.bhX
        val by = S.bhY
        if (S.level == 0 && S.bhCorner < 0.5f) {
            // query text along the lower arc of the hole
            val R = S.bhRs * 2.65f
            val show = if (q.isNotEmpty()) upper(q) else if (S.hover?.kind == HitKind.Bh) "TYPE TO SEARCH" else ""
            if (show.isNotEmpty() && R > 1) {
                val size = (CM.clamp(S.bhRs * 0.42f, 14f, 22f) * 2).roundToInt() / 2f
                layoutArc(show, size)
                var total = 0f
                for (w in arcWidths) total += w
                var ang = CM.PI / 2 + total / R / 2
                val a = A * (if (q.isNotEmpty()) 1f else 0.4f)
                val col = if (q.isNotEmpty()) rgba(255, 236, 214, 0.98f) else rgba(255, 236, 214, 0.8f)
                for (i in arcChars.indices) {
                    val w = arcWidths[i]
                    val an = ang - w / 2 / R
                    text.draw(c, arcChars[i], bx + cos(an) * R, by + sin(an) * R, size, 600, col, a, TAlign.Center, halo = 0.6f, rot = an - CM.PI / 2)
                    ang -= w / R
                }
                if (q.isNotEmpty() && floor(S.time * 2).toInt() % 2 == 0) {
                    val an = ang - 3 / R
                    c.save()
                    c.translate(bx + cos(an) * R, by + sin(an) * R)
                    c.rotate(Math.toDegrees((an - CM.PI / 2).toDouble()).toFloat())
                    fill.color = rgba(255, 220, 180, 0.9f * a)
                    c.drawRect(Rect.makeLTRB(-1f, -size * 0.55f, 1f, size * 0.55f), fill)
                    c.restore()
                }
                if (q.isNotEmpty()) {
                    val n = W.results.size
                    val total2 = if (W.totalMatches > 0) W.totalMatches else n
                    text.draw(
                        c, matchLabel(n, total2), bx, by + R + size * 1.3f, 10f, 500,
                        if (n > 0) rgba(255, 220, 190, 0.6f) else rgba(255, 120, 100, 0.75f), A * sa, TAlign.Center, ls = 3f, halo = 0.6f,
                    )
                }
            }
        }
        // result labels
        val results = W.results
        if (results !== lastResults) {
            rich.clear()
            lastResults = results
        }
        for (res in results) {
            val m = res.m
            if (m.sT < 0.35f) continue
            val a = A * CM.smooth(0.35f, 0.9f, m.sT) * sa
            if (a < 0.01f) continue
            val dx = m.sx - bx
            val dy = m.sy - by
            val d = CM.len(dx, dy).let { if (it == 0f) 1f else it }
            val nx = dx / d
            val ny = dy / d
            val right = nx >= -0.15f
            val lx = m.sx + nx * 14 + (if (right) 6 else -6)
            val ly = m.sy + ny * 10
            val hi = tint(m.gal.cat.rgb, 0.55f)
            val big = m.rank == 0
            val r = rich.getOrPut(res) { makeRich(res) }
            val size = if (big) 14f else 12f
            val weight = if (m.hover > 0.5f || big) 650 else 500
            val base = if (m.enabled) rgba(255, 255, 255, 0.95f) else rgba(170, 180, 196, 0.78f)
            var total = 0f
            for (p in r.parts) total += text.width(p, size, weight, 0.4f)
            var x = if (right) lx else lx - total
            for (k in r.parts.indices) {
                x += text.draw(c, r.parts[k], x, ly, size, weight, if (r.hi[k]) hi else base, a, ls = 0.4f, halo = halo)
            }
            text.draw(c, if (big) r.subBig else r.sub, lx, ly + 14, 9f, 500, hi, a * 0.65f, if (right) TAlign.Left else TAlign.Right, ls = 1.5f, halo = halo)
        }
    }

    private fun makeRich(res: SearchResult): Rich {
        val name = res.m.name
        val set = res.idx.toHashSet()
        val parts = ArrayList<String>()
        val flags = ArrayList<Boolean>()
        var i = 0
        while (i < name.length) {
            val h = i in set
            var j = i
            while (j < name.length && (j in set) == h) j++
            parts += name.substring(i, j)
            flags += h
            i = j
        }
        val sub = res.settings?.let { list -> "↳ " + list.take(2).joinToString(", ") { it.name } } ?: res.m.gal.cat.name.uppercase()
        return Rich(parts.toTypedArray(), flags.toBooleanArray(), sub, "$sub   ⏎")
    }

    private fun layoutArc(show: String, size: Float) {
        if (show == arcShow && size == arcSize) return
        arcShow = show
        arcSize = size
        val chars = ArrayList<String>()
        var i = 0
        while (i < show.length) {
            val n = Character.charCount(show.codePointAt(i))
            chars += show.substring(i, i + n)
            i += n
        }
        arcChars = chars.toTypedArray()
        val spacing = size * 0.28f
        arcWidths = FloatArray(arcChars.size) { text.width(arcChars[it], size, 600) + spacing }
    }

    private fun upper(q: String): String {
        if (q != upperSrc) {
            upperSrc = q
            upper = q.uppercase()
        }
        return upper
    }

    private fun matchLabel(n: Int, total: Int): String {
        val key = (n.toLong() shl 32) or total.toLong()
        if (key != matchKey) {
            matchKey = key
            matchLabel = when {
                n == 0 -> "NO SIGNAL"
                total > n -> "$n / $total MATCHES · 继续输入以缩小范围"
                else -> "$n MATCH${if (n > 1) "ES" else ""}"
            }
        }
        return matchLabel
    }

    // ================================================================ star system
    private fun systemHud(c: Canvas, sys: StarSystem, A: Float, halo: Float) {
        val a = sys.vis
        if (a < 0.01f) return
        val m = sys.m
        val cat = m.gal.cat
        val col = tint(cat.rgb, 0.5f)
        // module title below the star, then the opened groups
        val ty = sys.csy + sys.starPx + 20
        text.draw(c, m.name, sys.csx, ty, 18f, 650, rgba(255, 255, 255, 0.97f), A * a, TAlign.Center, ls = 1.5f, halo = halo)
        var sy = ty + 19
        var titleW = text.width(m.name, 18f, 650, 1.5f)
        if (S.path.isNotEmpty()) {
            val path = pathLabel()
            text.draw(c, path, sys.csx, sy, 12f, 600, CosmicText.argb(col, 0.95f), A * a, TAlign.Center, ls = 1f, halo = halo)
            titleW = max(titleW, text.width(path, 12f, 600, 1f))
            sy += 17
        }
        val status = if (m.enabled) "● ACTIVE" else "○ INACTIVE"
        text.draw(
            c, status, sys.csx, sy, 10f, 500,
            if (m.enabled) CosmicText.argb(col, 0.95f) else rgba(170, 175, 190, 0.7f), A * a, TAlign.Center, ls = 2.5f, halo = halo,
        )
        // the title block: planet labels passing under it step aside
        titleW = max(titleW, text.width(status, 10f, 500, 2.5f))
        val tl = sys.csx - titleW / 2 - 8
        val tr = sys.csx + titleW / 2 + 8
        val tt = ty - 14
        val tb = sy + 8
        placePlanetLabels(sys, tl, tt, tr, tb)

        for (pl in sys.planets) {
            val s = pl.s
            val dim = (if (S.level == 3 && S.focusSet !== s) 0.45f else 1f) * CM.smooth(0.5f, 1f, pl.appear)
            val pa = A * a * dim
            val st = pLabels[s]
            if (st != null && pa * st.a > 0.01f) {
                val v = if (pl.inner > 0) innerLabel(pl.inner) else value(s)
                val w = max(text.width(s.name, 11f, 500, 0.6f), text.width(v, 13f, 650, 0.5f))
                planetLabelBox(pl, st.side, w, labelOff(pl), box)
                val lx = when (st.side) { 0 -> box[0]; 1 -> box[2]; else -> pl.sx }
                val al = when (st.side) { 0 -> TAlign.Left; 1 -> TAlign.Right; else -> TAlign.Center }
                val la = pa * st.a
                text.draw(c, s.name, lx, box[1] + 12, 11f, 500, rgba(200, 210, 228, 0.85f), la, al, ls = 0.6f, halo = halo)
                text.draw(c, v, lx, box[1] + 27, 13f, 650, if (pl.inner > 0) CosmicText.argb(col, 0.9f) else valueColor(s, col), la, al, ls = 0.5f, halo = halo)
            }

            // moon labels: always for the focused planet at L3, otherwise only when they are big enough
            if ((S.level == 3 && S.focusSet === s) || sys.mPx > 9) {
                for (mo in pl.moons) {
                    if (mo.form < 0.3f) continue
                    val ma = pa * mo.form
                    if (ma < 0.01f) continue
                    val mr = mo.sx >= pl.sx
                    val moff = sys.mPx + (if (mo.s.type == SType.Number && sys.mPx >= 6) 26 else 9)
                    val mx = mo.sx + (if (mr) moff else -moff)
                    val mal = if (mr) TAlign.Left else TAlign.Right
                    text.draw(c, mo.s.name, mx, mo.sy - 6, 10f, 500, rgba(190, 200, 220, 0.85f), ma, mal, ls = 0.5f, halo = halo)
                    val vc = if (mo.s.type == SType.Color) readable(CM.toArgb(mo.s.colorRgb)) else rgba(255, 255, 255, 0.95f)
                    text.draw(c, value(mo.s), mx, mo.sy + 7, 11f, 650, vc, ma, mal, halo = halo)
                }
            }

            // enum option pills at L3
            if (S.level == 3 && S.focusSet === s && s.type == SType.Enum) {
                val opts = W.enumOptionPos(pl)
                val sel = s.enumIndex
                val hv = S.hover
                for ((i, o) in opts.withIndex()) {
                    val name = s.options.getOrNull(i) ?: continue
                    val isSel = i == sel
                    val hov = hv != null && hv.kind == HitKind.EnumOpt && hv.opt == i && (hv.setting == null || hv.setting === s)
                    val w = text.width(name, 11f, 600, 1f) + 18
                    val pill = RRect.makeLTRB(o[0] - w / 2, o[1] - 11, o[0] + w / 2, o[1] + 11, 11f)
                    fill.color = CosmicText.argb(
                        when {
                            isSel -> CM.toArgb(cat.rgb, 0.45f)
                            hov -> rgba(255, 255, 255, 0.14f)
                            else -> rgba(10, 14, 24, 0.55f)
                        }, A * a,
                    )
                    c.drawRRect(pill, fill)
                    stroke.color = CosmicText.argb(if (isSel) CosmicText.argb(col, 0.9f) else rgba(255, 255, 255, 0.25f), A * a)
                    c.drawRRect(pill, stroke)
                    text.draw(c, name, o[0], o[1], 11f, 600, if (isSel) -0x1 else rgba(210, 220, 235, 0.85f), A * a, TAlign.Center, ls = 1f)
                }
            }
        }
    }

    private fun value(s: CSetting): String {
        if (s.type == SType.Key) return CosmicFormat.value(s) // the listening state is not part of the signature
        val sig = s.signature()
        val v = values[s]
        if (v != null && v.sig == sig) return v.str
        val str = CosmicFormat.value(s)
        if (v != null) { v.sig = sig; v.str = str } else values[s] = Value(sig, str)
        if (values.size > 512) values.clear()
        return str
    }

    private var pathKey: Any? = null
    private var pathSize = -1
    private var pathStr = ""
    private val innerLabels = HashMap<Int, String>()

    private fun pathLabel(): String {
        val last = S.path.lastOrNull()
        if (last !== pathKey || S.path.size != pathSize) {
            pathKey = last
            pathSize = S.path.size
            pathStr = S.path.joinToString(" › ", prefix = "› ") { it.name }
        }
        return pathStr
    }

    private fun innerLabel(n: Int) = innerLabels.getOrPut(n) { "$n 项 ›" }

    private fun valueColor(s: CSetting, col: Int): Int = when (s.type) {
        SType.Color -> readable(CM.toArgb(s.colorRgb))
        SType.Bool -> if (s.bool) col else rgba(150, 158, 175, 0.9f)
        else -> rgba(255, 255, 255, 0.97f)
    }

    /** A colour value is written in its own colour, lifted towards white until it reads on the dark sky. */
    private fun readable(argb: Int): Int {
        val r = argb shr 16 and 0xFF
        val g = argb shr 8 and 0xFF
        val b = argb and 0xFF
        val t = CM.clamp((120f - (0.3f * r + 0.59f * g + 0.11f * b)) / 120f, 0f, 1f) * 0.6f
        if (t <= 0f) return argb
        fun mix(v: Int) = (v + (255 - v) * t).toInt()
        return (argb and -0x1000000) or (mix(r) shl 16) or (mix(g) shl 8) or mix(b)
    }

    // ================================================================ drag, tooltip
    /** Only names for drop targets: the Roche ring and the snap-back speak for themselves. */
    private fun dragHud(c: Canvas, A: Float, halo: Float) {
        val d = S.drag as? DragState.FavDrag ?: return
        if (!d.active) return
        for (L in K.LAG_NAMES) {
            W.lagPoint(d.m.gal, L, pt)
            W.lens(S.toScreenX(pt[0]), S.toScreenY(pt[1]), pt)
            val on = d.nearest == L
            text.draw(c, L, pt[0] + 22, pt[1] - 16, 11f, 650, if (on) -0x1 else rgba(200, 210, 230, 0.6f), A, ls = 1.5f, halo = halo)
        }
    }

    /** Only content the canvas does not already show: the module description. */
    private fun tooltip(c: Canvas, A: Float, real: Boolean) {
        val h = S.hover ?: return
        if (S.hoverTime < 0.45f || S.dragActive) return
        if (h.kind != HitKind.Star && h.kind != HitKind.Fav && h.kind != HitKind.Result) return
        val desc = h.mod?.desc?.trim().orEmpty()
        if (desc.isEmpty()) return
        val lines = wrapped.getOrPut(desc) { wrap(desc, TIP_MAX_W) }
        var w = 0f
        for (l in lines) w = max(w, text.width(l, 11f, 550, 0.3f))
        w += 20
        val hgt = lines.size * 16f + 10
        val tx = min(S.mouseX + 16, S.W - w - 8)
        val ty = min(S.mouseY + 20, S.H - hgt - 8)
        val a = A * CM.smooth(0.45f, 0.7f, S.hoverTime)
        val box = RRect.makeLTRB(tx, ty, tx + w, ty + hgt, if (real) 8f else 2f)
        fill.color = if (real) rgba(6, 8, 14, 0.78f * a) else rgba(4, 16, 30, 0.82f * a)
        c.drawRRect(box, fill)
        stroke.color = if (real) rgba(255, 255, 255, 0.12f * a) else rgba(90, 190, 255, 0.4f * a)
        c.drawRRect(box, stroke)
        for ((i, l) in lines.withIndex()) {
            text.draw(c, l, tx + 10, ty + 13 + i * 16, 11f, 550, rgba(255, 255, 255, 0.95f), a, ls = 0.3f)
        }
    }

    /** Greedy wrap by characters (works for CJK and Latin alike); measured once per description. */
    private fun wrap(str: String, maxW: Float): List<String> {
        if (text.measure(str, 11f, 550) <= maxW) return listOf(str)
        val out = ArrayList<String>()
        var start = 0
        var lastSpace = -1
        var i = 0
        while (i < str.length) {
            if (str[i] == ' ') lastSpace = i
            if (text.measure(str.substring(start, i + 1), 11f, 550) > maxW && i > start) {
                val cut = if (lastSpace > start) lastSpace else i
                out += str.substring(start, cut).trim()
                start = if (lastSpace > start) cut + 1 else cut
                lastSpace = -1
                if (out.size == TIP_MAX_LINES - 1) break
            }
            i++
        }
        if (start < str.length) {
            var rest = str.substring(start).trim()
            if (out.size == TIP_MAX_LINES - 1 && text.measure(rest, 11f, 550) > maxW) {
                while (rest.isNotEmpty() && text.measure("$rest…", 11f, 550) > maxW) rest = rest.dropLast(1)
                rest += "…"
            }
            out += rest
        }
        return out
    }

    // ================================================================ helpers
    private fun ensureGalaxyStrings() {
        val n = W.gals.size
        if (galNames.size == n) return
        galNames = Array(n) { W.gals[it].cat.name.uppercase() }
        galCounts = arrayOfNulls(n)
        galCountKey = IntArray(n) { -1 }
    }

    private fun galCount(i: Int, g: Galaxy): String {
        val key = (g.onCount shl 16) or g.mods.size
        if (galCountKey[i] != key || galCounts[i] == null) {
            galCountKey[i] = key
            galCounts[i] = "${g.onCount} / ${g.mods.size} ACTIVE"
        }
        return galCounts[i]!!
    }

    /** Opaque [rgb] lifted towards white by [t]. */
    private fun tint(rgb: FloatArray, t: Float): Int {
        c0[0] = rgb[0] + (255 - rgb[0]) * t
        c0[1] = rgb[1] + (255 - rgb[1]) * t
        c0[2] = rgb[2] + (255 - rgb[2]) * t
        return CM.toArgb(c0)
    }

    private fun offscreen(x: Float, y: Float, r: Float) = x + r < 0 || y + r < 0 || x - r > S.W || y - r > S.H

    private fun rgba(r: Int, g: Int, b: Int, a: Float) =
        ((a.coerceIn(0f, 1f) * 255 + 0.5f).toInt() shl 24) or (r shl 16) or (g shl 8) or b

    override fun close() {
        text.close()
        fill.close()
        stroke.close()
        rich.clear()
        values.clear()
        wrapped.clear()
    }

    private companion object {
        const val TIP_MAX_W = 380f
        const val TIP_MAX_LINES = 4
    }
}
