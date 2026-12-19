package org.zhebushigudu.lover.loverreset.mod.gui.cosmic

import org.zhebushigudu.lover.loverreset.mod.modules.settings.NestedSettings
import kotlin.math.*

/** What the controller needs from the screen hosting it. */
internal interface CosmicHost {
    fun toast(text: String)
    /** Toggles a module (the HUD editor module opens its editor instead). */
    fun toggleModule(m: CModule)
    fun listen(s: CSetting)
    fun close()
    fun levelChanged()
}

/** Camera, black hole, navigation, input and drags (port of app.js). Render thread only. */
internal class CosmicController(val S: CosmicState, val W: CosmicWorld, private val host: CosmicHost) {
    private val tmp = FloatArray(2)
    private var saveAt = -1f
    private var closing = false

    // ------------------------------------------------------------------ setup
    fun resize(w: Float, h: Float, dpr: Float) {
        S.W = w
        S.H = h
        S.dpr = dpr
        val avail = if (w > 900) w - K.PANEL_W else w
        S.zoomL0 = min(w * 0.5f / (K.R_MAX + 70), (h * 0.5f - 30) / (K.R_MAX * K.PY + 105))
        S.zoomL1 = min(w, h) * 0.4f / K.GAL_R
        S.zoomL2 = min(avail, h) * 0.45f / K.SYS_R
        S.zoomL3 = min(avail, h) * 0.3f / (K.MOON_ORBIT * 1.7f)
    }

    /** Every launch restores the rest pose and plays the opening out of the hole. */
    fun open() {
        S.open = true
        closing = false
        S.openAmt = if (S.motion == CosmicMotion.Minimal) 1f else 0f
        S.T = 0f
        S.level = 0
        S.focusGal = null; S.sysMod = null; S.focusSet = null
        S.panX = 0f; S.panY = 0f
        S.camAnim = null
        S.drag = null; S.down = null; S.hover = null
        S.timeRate = 1f
        S.searchAmt = 0f; S.l0Amt = 1f; S.l1Amt = 0f; S.panelInset = 0f
        S.realMix = if (S.real) 1f else 0f
        if (S.query.isNotEmpty()) setQuery("")
        for (g in W.gals) { g.off.reset(); g.focus = 0f }
        for (m in W.mods) { m.lo.reset(); m.wo.reset(); m.glow = if (m.enabled) 1f else 0f; m.favAmt = if (m.fav) 1f else 0f }
        S.gridX = Float.NaN; S.gridY = Float.NaN
        W.update(0f)
        snapCamera()
        updateBlackHole()
        W.update(0f)
        host.levelChanged()
    }

    /** Collapses back into the hole, then closes the screen. */
    fun requestClose() {
        if (closing) return
        endDrag(true)
        closing = true
        S.open = false
        if (S.motion == CosmicMotion.Minimal) finishClose()
    }

    private fun finishClose() {
        flushSave()
        host.close()
    }

    fun flushSave() {
        if (saveAt >= 0) {
            saveAt = -1f
            CosmicStore.save(W)
        }
    }

    private fun saveSoon() {
        saveAt = S.time + 0.35f
    }

    // ----------------------------------------------------------------- camera
    private class Target(val x: Float, val y: Float, val zoom: Float, val ox: Float)

    private fun camTarget(): Target {
        val ox = if (S.level >= 2 && S.W > 900) -K.PANEL_W / 2 else 0f
        val g = S.focusGal
        val m = S.sysMod
        if (S.level == 0 || g == null) {
            return Target(S.panX, S.panY, S.zoomL0 * (1 + 1.15f * CM.easeInOut(S.searchAmt)), ox)
        }
        if (S.level == 1 || m == null) return Target(g.x + S.panX, g.y + S.panY, S.zoomL1 * S.l1Zoom, ox)
        val fs = S.focusSet
        val P = if (S.level >= 3 && fs != null) W.planetLayout().find { it.s === fs } else null
        if (P == null) return Target(m.x + S.panX, m.y + S.panY, S.zoomL2, ox)
        val ang = if (fs!!.ang.isNaN()) P.angle else fs.ang
        return Target(m.x + cos(ang) * P.orbitR + S.panX, m.y + sin(ang) * P.orbitR + S.panY, S.zoomL3, ox)
    }

    /** van Wijk & Nuij optimal zoom/pan path between views (cx, cy, width). */
    private class ZoomPath(ux0: Float, uy0: Float, w0: Float, ux1: Float, uy1: Float, w1: Float) {
        private val x0 = ux0.toDouble()
        private val y0 = uy0.toDouble()
        private val dx = (ux1 - ux0).toDouble()
        private val dy = (uy1 - uy0).toDouble()
        private val w0 = w0.toDouble()
        private val d1: Double
        private val r0: Double
        private val degenerate: Boolean
        val length: Double

        init {
            val d2 = dx * dx + dy * dy
            degenerate = d2 < 1e-9
            if (degenerate) {
                d1 = 0.0; r0 = 0.0
                length = ln(w1 / this.w0) / RHO
            } else {
                d1 = sqrt(d2)
                val b0 = (w1.toDouble().pow(2) - this.w0 * this.w0 + RHO4 * d2) / (2 * this.w0 * RHO2 * d1)
                val b1 = (w1.toDouble().pow(2) - this.w0 * this.w0 - RHO4 * d2) / (2 * w1 * RHO2 * d1)
                r0 = ln(sqrt(b0 * b0 + 1) - b0)
                val r1 = ln(sqrt(b1 * b1 + 1) - b1)
                length = (r1 - r0) / RHO
            }
        }

        fun at(t: Float, out: FloatArray) {
            if (degenerate) {
                out[0] = (x0 + t * dx).toFloat(); out[1] = (y0 + t * dy).toFloat()
                out[2] = (w0 * exp(RHO * t * length)).toFloat()
                return
            }
            val sv = t * length
            val ch = cosh(r0)
            val sh = sinh(r0)
            val u = w0 / (RHO2 * d1) * (ch * tanh(RHO * sv + r0) - sh)
            out[0] = (x0 + u * dx).toFloat(); out[1] = (y0 + u * dy).toFloat()
            out[2] = (w0 * ch / cosh(RHO * sv + r0)).toFloat()
        }

        companion object {
            const val RHO = 1.25
            const val RHO2 = RHO * RHO
            const val RHO4 = RHO2 * RHO2
        }
    }

    private val pathOut = FloatArray(3)

    /** "anchor" when the destination is on screen (true zoom), "path" otherwise. */
    private fun startCam() {
        val c = S.cam
        val t = camTarget()
        val s0x = S.toScreenX(t.x)
        val s0y = S.toScreenY(t.y)
        val prev = S.camAnim
        val mx = S.W * 0.15f
        val my = S.H * 0.15f
        val onScreen = s0x > -mx && s0x < S.W + mx && s0y > -my && s0y < S.H + my
        var speed = 1f
        if (!onScreen) {
            val path = ZoomPath(c.x, c.y, S.W / c.zoom, t.x, t.y, S.W / t.zoom)
            speed = CM.clamp((2.4 / max(abs(path.length), 0.01)).toFloat(), 0.6f, 1f)
        }
        S.camAnim = CamAnim(0f, (prev?.v ?: 0f) * 0.3f, s0x, s0y, c.zoom, c.ox, c.x, c.y, !onScreen, speed)
    }

    private fun snapCamera() {
        val t = camTarget()
        S.cam.x = t.x; S.cam.y = t.y; S.cam.zoom = t.zoom; S.cam.ox = t.ox
    }

    private fun updateCamera(dt: Float) {
        val t = camTarget()
        val c = S.cam
        val prevX = c.x
        val prevY = c.y
        val mo = S.motion.spec
        val A = S.camAnim
        if (A != null) {
            val steps = max(1, ceil(dt / (1f / 240)).toInt())
            val h = dt / steps
            val w = mo.w * A.speed
            repeat(steps) {
                A.v += (-2 * mo.z * w * A.v - w * w * (A.p - 1)) * h
                A.p += A.v * h
            }
            val p = A.p
            val pc = CM.clamp(p, 0f, 1f)
            if (A.path) {
                ZoomPath(A.fx, A.fy, S.W / A.z0, t.x, t.y, S.W / t.zoom).at(pc, pathOut)
                c.x = pathOut[0]; c.y = pathOut[1]; c.zoom = S.W / pathOut[2]
                if (p > 1) c.zoom = t.zoom * exp((p - 1) * 0.6f * sign(ln(t.zoom / A.z0)))
                c.ox = CM.lerp(A.ox0, t.ox, pc)
            } else {
                val z0 = A.z0
                val z1 = t.zoom
                var dip = 0f
                if (mo.dip && abs(ln(z1 / z0)) < 0.35f) {
                    val distPx = CM.len(t.x - A.fx, t.y - A.fy) * min(z0, z1)
                    dip = max(0f, ln(1 + distPx / min(S.W, S.H))) * 0.85f
                }
                c.zoom = exp(CM.lerp(ln(z0), ln(z1), p) - dip * sin(CM.PI * pc))
                c.ox = CM.lerp(A.ox0, t.ox, pc)
                val sx = CM.lerp(A.s0x, S.W / 2 + t.ox, p)
                val sy = CM.lerp(A.s0y, S.H / 2, p)
                c.x = t.x - (sx - S.W / 2 - c.ox) / c.zoom
                c.y = t.y - (sy - S.H / 2) / c.zoom
            }
            if (abs(A.p - 1) < 0.0008f && abs(A.v) < 0.002f) S.camAnim = null
        } else {
            c.x = t.x; c.y = t.y; c.zoom = t.zoom; c.ox = t.ox
        }
        S.parX -= (c.x - prevX) * c.zoom * 0.6f
        S.parY -= (c.y - prevY) * c.zoom * 0.6f
        S.parZoom = ln(c.zoom / S.zoomL0)
    }

    /** The hole sits at its true projected position; off screen it sticks to the edge, pointing home. */
    private fun updateBlackHole() {
        val rs0 = 0.062f * min(S.W, S.H)
        var x = S.toScreenX(0f)
        var y = S.toScreenY(0f)
        val m = rs0 * 0.95f
        val x0 = m + 10
        val x1 = S.W - S.panelInset - m - 10
        val y0 = m + 44
        val y1 = S.H - m - 24
        var out = 0f
        if (x < x0 || x > x1 || y < y0 || y > y1) {
            val cx = (x0 + x1) / 2
            val cy = (y0 + y1) / 2
            val dx = x - cx
            val dy = y - cy
            val kx = if (dx != 0f) (if (dx > 0) (x1 - cx) / dx else (x0 - cx) / dx) else Float.POSITIVE_INFINITY
            val ky = if (dy != 0f) (if (dy > 0) (y1 - cy) / dy else (y0 - cy) / dy) else Float.POSITIVE_INFINITY
            val k = min(kx, ky)
            val ex = cx + dx * k
            val ey = cy + dy * k
            out = CM.len(x - ex, y - ey)
            x = ex; y = ey
        }
        val edge = CM.smooth(0f, rs0 * 6, out)
        S.bhCorner = edge
        S.bhX = x
        S.bhY = y
        S.bhRs = rs0 * CM.lerp(1f, 0.62f, edge) * CM.smooth(0f, 0.35f, S.openAmt)
    }

    // ----------------------------------------------------------------- update
    fun update(dt: Float) {
        S.time += dt
        val mo = S.motion.spec
        if (closing) {
            S.openAmt = CM.approach(S.openAmt, 0f, dt / CLOSE_TIME)
            if (S.openAmt <= 0f) { finishClose(); return }
        } else {
            S.openAmt = CM.approach(S.openAmt, 1f, dt / mo.open)
        }

        // time dilation: hovering slows the universe down, dragging freezes it
        val hovering = S.hover != null && S.hover?.kind != HitKind.Bh
        val rateT = if (S.dragActive) 0f else if (hovering) 0.2f else 1f
        S.timeRate = CM.damp(S.timeRate, rateT, 5f, dt)
        S.T += dt * S.timeRate * mo.time
        if (S.query.isNotEmpty()) S.ringRot += dt * 0.035f * S.timeRate * mo.time

        S.searchAmt = CM.damp(S.searchAmt, if (S.query.isNotEmpty() && S.level == 0) 1f else 0f, 5f, dt)
        S.hunger = CM.damp(S.hunger, if (S.query.isNotEmpty() && W.results.isEmpty()) 1f else 0f, 6f, dt)
        S.l0Amt = CM.damp(S.l0Amt, if (S.level == 0) 1f else 0f, 6f, dt)
        S.l1Amt = CM.damp(S.l1Amt, if (S.level >= 1) 1f else 0f, 6f, dt)

        W.updateWorld(dt)
        updateCamera(dt)
        val insetT = if (S.level >= 2 && S.W > 900) K.PANEL_W + 24 else 0f
        S.panelInset = if (S.motion == CosmicMotion.Minimal) insetT else CM.damp(S.panelInset, insetT, 7.5f, dt)
        updateBlackHole()
        val realT = if (S.real) 1f else 0f
        S.realMix = if (S.motion == CosmicMotion.Minimal) realT else CM.damp(S.realMix, realT, 4f, dt)
        S.lensK = CM.lerp(1.25f, 1.6f, S.realMix)

        W.updateScreen(dt)

        // holographic grid anchor
        var ax = S.bhX
        var ay = S.bhY
        val fg = S.focusGal
        val sys = W.sys
        if (S.level == 1 && fg != null) { ax = fg.sx; ay = fg.sy }
        if (S.level >= 2 && sys != null) { ax = sys.csx; ay = sys.csy }
        S.gridX = if (S.gridX.isNaN()) ax else CM.damp(S.gridX, ax, 6f, dt)
        S.gridY = if (S.gridY.isNaN()) ay else CM.damp(S.gridY, ay, 6f, dt)

        // hover
        val h = if (S.open && !S.dragActive) W.hitTest(S.mouseX, S.mouseY) else S.hover
        if (h != null && h.same(S.hover)) S.hoverTime += dt else S.hoverTime = 0f
        S.hover = h

        if (saveAt >= 0 && S.time >= saveAt) flushSave()
    }

    // ---------------------------------------------------------------- actions
    private fun setLevel(n: Int) {
        S.level = n
        S.levelTime = S.time
        S.panX = 0f; S.panY = 0f
        S.l1Zoom = 1f
        if (n < 2) S.path.clear()
        startCam()
        host.levelChanged()
    }

    fun enterGalaxy(g: Galaxy) {
        S.focusGal = g
        S.focusSet = null
        setLevel(1)
    }

    fun enterSystem(m: CModule) {
        if (S.query.isNotEmpty()) setQuery("")
        S.focusGal = m.gal
        S.sysMod = m
        S.focusSet = null
        S.path.clear()
        setLevel(2)
    }

    private fun focusTop(s: CSetting) {
        S.focusSet = s
        setLevel(3)
    }

    /**
     * Focuses a setting of the open system at any depth: the view opens the groups on the way and
     * focuses the planet that shows it (a moon focuses its planet).
     */
    fun focusSetting(s: CSetting) {
        val m = S.sysMod ?: return
        val chain = W.locate(m, s) ?: return
        val n = chain.size
        if (n >= 2 && chain[n - 2].visibleChildren().size <= K.MOON_CAP) {
            // shown as a moon of chain[n-2]
            setPath(chain.subList(0, n - 2))
            focusTop(chain[n - 2])
        } else {
            setPath(chain.subList(0, n - 1))
            focusTop(s)
        }
    }

    /** Opens a group (or a cluster) as its own system view. */
    fun openGroup(s: CSetting) {
        val m = S.sysMod ?: return
        val chain = W.locate(m, s) ?: return
        setPath(chain)
        // the panel follows: the opened groups unfold there too
        for (g in chain) (g.setting as? NestedSettings)?.expanded = true
        S.focusSet = null
        setLevel(2)
    }

    /** Back to depth [depth] of the opened groups (0 = the module itself). */
    fun goPath(depth: Int) {
        if (S.sysMod == null) return
        setPath(S.path.subList(0, depth.coerceIn(0, S.path.size)).toList())
        S.focusSet = null
        setLevel(2)
    }

    private fun setPath(chain: List<CSetting>) {
        val copy = chain.toList()
        S.path.clear()
        S.path.addAll(copy)
    }

    /** A group planet too full for moons: it is opened rather than focused. */
    private fun collapsed(s: CSetting) = W.sys?.planets?.any { it.s === s && it.inner > 0 } == true

    /** Deeper on a group planet: open it when it is full or already focused, else focus it. */
    private fun intoGroup(s: CSetting) {
        if (collapsed(s) || (S.level == 3 && S.focusSet === s)) openGroup(s) else focusTop(s)
    }

    fun back() {
        when (S.level) {
            3 -> { S.focusSet = null; setLevel(2) }
            2 -> if (S.path.isNotEmpty()) {
                S.path.removeAt(S.path.size - 1)
                S.focusSet = null
                setLevel(2)
            } else setLevel(1)
            1 -> setLevel(0)
        }
    }

    fun home() {
        S.focusSet = null
        setLevel(0)
    }

    fun goLevel(n: Int) {
        when {
            n == 0 -> home()
            n == 1 && S.focusGal != null -> { S.focusSet = null; setLevel(1) }
            n == 2 && S.sysMod != null -> { S.focusSet = null; S.path.clear(); setLevel(2) }
        }
    }

    fun setQuery(q: String) {
        if (q.isNotEmpty() && S.level != 0) home()
        S.query = q
        W.runSearch(q)
        host.levelChanged()
    }

    fun toggle(m: CModule) {
        host.toggleModule(m)
        m.flash = if (m.enabled) 1f else 0f
    }

    fun setFav(m: CModule, v: Boolean) {
        m.fav = v
        saveSoon()
        host.toast(if (v) "★ ${m.name} 已收藏：会停留在 ${m.gal.cat.name} 的拉格朗日点" else "${m.name} 已取消收藏")
    }

    /** Keeps displayed positions continuous across a layout change (springs carry the difference). */
    private fun withContinuity(fn: () -> Unit) {
        val T = S.T
        val gb = W.gals.map { floatArrayOf(it.px, it.py) }
        val sb = W.mods.map { m ->
            val a = m.orbit.ph + K.SPIN * T
            floatArrayOf(cos(a) * m.orbit.r + m.lo.x, sin(a) * m.orbit.r + m.lo.y)
        }
        val lags = W.mods.map { it.lag }
        val lps = W.mods.map { W.lagPoint(it.gal, it.lag) }
        fn()
        W.gals.forEachIndexed { i, g ->
            g.off.x = gb[i][0] - W.galBaseX(g, T)
            g.off.y = gb[i][1] - W.galBaseY(g, T)
        }
        W.mods.forEachIndexed { i, m ->
            val a = m.orbit.ph + K.SPIN * T
            m.lo.x = sb[i][0] - cos(a) * m.orbit.r
            m.lo.y = sb[i][1] - sin(a) * m.orbit.r
            if (m.lag != lags[i]) {
                val np = W.lagPoint(m.gal, m.lag)
                m.wo.x += lps[i][0] - np[0]
                m.wo.y += lps[i][1] - np[1]
            }
        }
    }

    private fun pushUndo(snap: CosmicLayout = W.snapshotLayout()) {
        S.undo += snap
        if (S.undo.size > 50) S.undo.removeAt(0)
    }

    fun undo() {
        val snap = S.undo.removeLastOrNull()
        if (snap == null) { host.toast("没有可撤销的布局修改"); return }
        withContinuity { W.applyLayout(snap, false) }
        saveSoon()
        host.toast("已撤销布局修改")
    }

    fun resetLayout() {
        pushUndo()
        withContinuity { W.defaultLayout(false) }
        saveSoon()
        host.toast("布局已恢复默认（Ctrl+Z 可撤销）")
    }

    // ------------------------------------------------------------------ input
    fun pointerMove(x: Float, y: Float) {
        S.mouseX = x; S.mouseY = y
        val d = S.down ?: return
        if (!d.moved && CM.len(x - d.x, y - d.y) > 4) {
            d.moved = true
            if (d.button == 0) startDrag(d.hit)
        }
        if (S.dragActive) moveDrag()
    }

    fun pointerExit() {
        if (S.down == null) { S.mouseX = -999f; S.mouseY = -999f }
    }

    fun pointerDown(x: Float, y: Float, button: Int) {
        if (!S.open) return
        S.mouseX = x; S.mouseY = y
        S.down = Pointer(x, y, button, W.hitTest(x, y))
    }

    fun pointerUp(x: Float, y: Float, button: Int) {
        val d = S.down
        S.down = null
        if (d == null || !S.open) return
        if (S.dragActive) { endDrag(false); return }
        if (d.moved) return
        val hit = W.hitTest(x, y)
        when (d.button) {
            0 -> leftClick(hit)
            2 -> rightClick(hit)
            1 -> middleClick(hit)
            3 -> back()
        }
    }

    private var wheelLock = 0f
    private var wheelOut = 0f
    private var wheelOutT = -10f
    private var wheelIn = 0f
    private var wheelInT = -10f
    private var stepAcc = 0f
    private var stepT = -10f
    private var stepSetting: CSetting? = null

    /**
     * [notches] > 0 scrolls away from the user (zoom out), like a browser deltaY. The host smooths
     * one physical notch into several fractional events, so everything here accumulates.
     */
    fun wheel(x: Float, y: Float, notches: Float, shift: Boolean) {
        if (!S.open || notches == 0f) return
        val now = S.time
        val h = W.hitTest(x, y)
        val s = h?.setting
        if (s != null && s.type == SType.Number && (h.kind == HitKind.Planet || h.kind == HitKind.Moon || h.kind == HitKind.Track)) {
            if (s !== stepSetting || now - stepT > 0.3f || stepAcc * notches < 0) stepAcc = 0f
            stepSetting = s
            stepT = now
            stepAcc += notches
            val mult = if (shift) 10 else 1
            while (abs(stepAcc) >= 0.999f) {
                val dir = if (stepAcc < 0) 1 else -1
                stepAcc += dir
                W.setNumber(s, s.number + dir * s.step * mult)
            }
            return
        }
        // galaxy view: the wheel over empty space zooms towards the cursor before it means "back"
        if (S.level == 1 && h?.kind != HitKind.Star) {
            if (notches < 0 && h == null && S.l1Zoom < K.L1_ZOOM_MAX - 1e-3f) {
                zoomGalaxy(x, y, S.l1Zoom * exp(-notches * L1_STEP))
                wheelOut = 0f
                return
            }
            if (notches > 0 && S.l1Zoom > 1.001f) {
                zoomGalaxy(x, y, S.l1Zoom * exp(-notches * L1_STEP))
                wheelOut = 0f
                wheelOutT = now
                return
            }
        }
        if (notches > 0) {
            // going back needs a deliberate scroll (several notches), not a single bump
            if (now - wheelOutT > 0.45f) wheelOut = 0f
            wheelOutT = now
            wheelOut += min(notches * 100, 120f)
            if (wheelOut >= 300 && now >= wheelLock) { wheelOut = 0f; wheelLock = now + 0.4f; back() }
            return
        }
        wheelOut = 0f
        if (now - wheelInT > 0.3f) wheelIn = 0f
        wheelInT = now
        wheelIn -= notches
        if (now < wheelLock || wheelIn < 0.4f) return
        wheelIn = 0f
        wheelLock = now + 0.32f
        when (h?.kind) {
            HitKind.Galaxy -> enterGalaxy(h.galaxy!!)
            HitKind.Star, HitKind.Fav, HitKind.Result -> enterSystem(h.mod!!)
            HitKind.Planet -> h.setting!!.let { if (it.type == SType.Group) intoGroup(it) else focusTop(it) }
            HitKind.Moon -> moonDeeper(h)
            else -> Unit
        }
    }

    private fun moonDeeper(h: Hit) {
        val s = h.setting ?: return
        if (s.type == SType.Group) openGroup(s) else h.parent?.let(::focusSetting)
    }

    /**
     * Galaxy zoom ([K.L1_ZOOM_MAX] x at most) for crowded galaxies. Zooming in keeps the point under
     * the cursor in place; zooming out eases the pan back so zoom 1 is the plain galaxy again.
     */
    private fun zoomGalaxy(x: Float, y: Float, target: Float) {
        val g = S.focusGal ?: return
        val z0 = S.zoomL1 * S.l1Zoom
        val nz = CM.clamp(target, 1f, K.L1_ZOOM_MAX)
        if (nz == S.l1Zoom) return
        val lim = PAN_LIMITS[1]
        if (nz > S.l1Zoom) {
            val z1 = S.zoomL1 * nz
            val dx = x - S.W / 2 - S.cam.ox
            val dy = y - S.H / 2
            val wx = g.x + S.panX + dx / z0
            val wy = g.y + S.panY + dy / z0
            S.panX = CM.clamp(wx - dx / z1 - g.x, -lim, lim)
            S.panY = CM.clamp(wy - dy / z1 - g.y, -lim, lim)
        } else {
            val k = (nz - 1) / max(S.l1Zoom - 1, 1e-4f)
            S.panX *= k
            S.panY *= k
        }
        S.l1Zoom = nz
    }

    /** Esc: clear the search, else go back, else close. */
    fun escape() {
        when {
            S.query.isNotEmpty() -> setQuery("")
            S.level > 0 -> back()
            else -> requestClose()
        }
    }

    fun enter() {
        if (S.query.isNotEmpty()) W.results.firstOrNull()?.let { toggle(it.m) }
    }

    fun backspace() {
        if (S.query.isNotEmpty()) setQuery(S.query.dropLast(1))
        else if (S.level > 0) back()
    }

    /** Returns true if the character was used for searching. */
    fun type(c: Char): Boolean {
        if (!S.open || !SEARCH_CHAR.matches(c.toString())) return false
        if (c == ' ' && S.query.isEmpty()) return false
        if (S.query.length >= 32) return true
        setQuery(S.query + c)
        return true
    }

    private fun leftClick(h: Hit?) {
        h ?: return
        when (h.kind) {
            HitKind.Bh -> if (S.level > 0) home() else if (S.query.isNotEmpty()) setQuery("")
            HitKind.Galaxy -> enterGalaxy(h.galaxy!!)
            HitKind.Fav, HitKind.Result, HitKind.Star, HitKind.SysStar -> toggle(h.mod!!)
            HitKind.Planet, HitKind.Moon -> settingClick(h.setting!!)
            HitKind.Track -> setFromTrack(h.setting!!, h)
            HitKind.Hue -> setHue(h.setting!!, h)
            HitKind.EnumOpt -> h.setting!!.selectEnum(h.opt)
        }
    }

    /**
     * Right click on objects goes deeper. On clearly empty space it goes back one level, guarded
     * against misfires: near anything interactive, or right after a level change, it does nothing.
     */
    private fun rightClick(h: Hit?) {
        if (h == null) {
            val clear = W.clearance(S.mouseX, S.mouseY) > 36
            val settled = S.time - S.levelTime > 0.4f
            if (clear && settled) {
                if (S.level == 0 && S.query.isNotEmpty()) setQuery("") else back()
            }
            return
        }
        when (h.kind) {
            HitKind.Galaxy -> enterGalaxy(h.galaxy!!)
            HitKind.Fav, HitKind.Result, HitKind.Star -> enterSystem(h.mod!!)
            HitKind.Planet -> h.setting!!.let { if (it.type == SType.Group) intoGroup(it) else if (S.focusSet !== it) focusTop(it) }
            HitKind.Moon -> moonDeeper(h)
            HitKind.EnumOpt -> W.cycleEnum(h.setting!!, -1)
            else -> Unit
        }
    }

    private fun middleClick(h: Hit?) {
        h ?: return
        if (h.kind == HitKind.Fav || h.kind == HitKind.Result || h.kind == HitKind.Star || h.kind == HitKind.SysStar) {
            val m = h.mod!!
            setFav(m, !m.fav)
        }
    }

    /** A planet of the current view (rather than a moon or something deeper). */
    private fun isTop(s: CSetting) = W.sys?.planets?.any { it.s === s } == true

    fun settingClick(s: CSetting) {
        when (s.type) {
            SType.Bool -> s.bool = !s.bool
            SType.Enum -> W.cycleEnum(s, 1)
            SType.Key -> host.listen(s)
            SType.Group -> if (isTop(s)) intoGroup(s) else openGroup(s)
            SType.Color, SType.Number, SType.Text -> if (!isTop(s)) focusSetting(s) else if (S.focusSet !== s) focusTop(s)
        }
    }

    private fun findHit(kind: HitKind, s: CSetting) = W.hits.find { it.kind == kind && it.setting === s }

    /** Value from the mouse angle around an arc track (planet orbit or moon gauge). */
    private fun setFromTrack(s: CSetting, fallback: Hit?) {
        val h = findHit(HitKind.Track, s) ?: fallback ?: return
        val a = atan2(S.mouseY - h.y, S.mouseX - h.x)
        val da = CM.wrap(a - h.ac)
        val f = CM.clamp((da + h.span) / (2 * h.span), 0f, 1f)
        W.setNumber(s, s.min + f * (s.max - s.min))
    }

    /** Hue ring around a focused colour planet: angle -> hue, keeping saturation and value. */
    private fun setHue(s: CSetting, fallback: Hit?) {
        val h = findHit(HitKind.Hue, s) ?: fallback ?: return
        val ang = atan2(S.mouseY - h.y, S.mouseX - h.x) + CM.PI / 2
        val hue = (Math.toDegrees(ang.toDouble()).toFloat() + 360) % 360
        val hsv = CM.rgb2hsv(s.colorRgb)
        val sat = if (hsv[1] < 0.15f) 0.8f else hsv[1]
        val v = if (hsv[2] < 0.2f) 0.9f else hsv[2]
        s.setColor(CM.hsv2rgb(hue, sat, v))
    }

    /** Drags work in "true" space: undo the lens the user is looking through. */
    private fun mouseWorld(out: FloatArray): FloatArray {
        W.unlens(S.mouseX, S.mouseY, out)
        val sx = out[0]
        val sy = out[1]
        out[0] = S.toWorldX(sx)
        out[1] = S.toWorldY(sy)
        return out
    }

    private fun diskLocal(g: Galaxy, wx: Float, wy: Float, out: FloatArray): FloatArray {
        val inv = g.m.inverse()
        out[0] = inv.applyX(wx - g.x, wy - g.y)
        out[1] = inv.applyY(wx - g.x, wy - g.y)
        return out
    }

    // ------------------------------------------------------------------- drag
    private fun startDrag(h: Hit?) {
        val lock = S.lock
        val wm = mouseWorld(FloatArray(2))
        val kind = h?.kind
        val s = h?.setting
        when {
            kind == HitKind.Galaxy && S.level == 0 && S.query.isEmpty() && !lock -> {
                val g = h.galaxy!!
                g.dragging = true
                g.dragX = g.px; g.dragY = g.py
                g.dragGx = wm[0] - g.px; g.dragGy = W.toPlaneY(wm[1]) - g.py
                S.drag = DragState.GalaxyDrag(g, W.snapshotLayout())
            }
            kind == HitKind.Fav && S.level == 0 && !lock -> {
                val m = h.mod!!
                m.dragging = true
                m.drag = CModule.Drag(m.x, m.y, fav = true)
                S.drag = DragState.FavDrag(m, m.lag, W.snapshotLayout())
            }
            kind == HitKind.Star && S.level == 1 && !lock -> {
                val m = h.mod!!
                m.dragging = true
                val loc = diskLocal(m.gal, wm[0], wm[1], FloatArray(2))
                m.drag = CModule.Drag(loc[0], loc[1])
                S.drag = DragState.StarDrag(m, W.snapshotLayout())
            }
            (kind == HitKind.Planet || kind == HitKind.Track) && s?.type == SType.Number ->
                S.drag = DragState.NumberDrag(s, if (kind == HitKind.Track) h else null)
            kind == HitKind.Hue && s != null -> S.drag = DragState.HueDrag(s, h)
            kind == HitKind.Moon && s?.type == SType.Number -> S.drag = DragState.KnobDrag(s, S.mouseX, s.number)
            else -> {
                if (lock && (kind == HitKind.Galaxy || kind == HitKind.Fav || kind == HitKind.Star)) host.toast("布局已锁定（ClickGui 设置中可解锁）")
                S.drag = DragState.Pan(S.mouseX, S.mouseY, S.panX, S.panY)
            }
        }
        moveDrag()
    }

    private val lagTmp = FloatArray(2)

    private fun moveDrag() {
        val d = S.drag ?: return
        val wm = mouseWorld(tmp)
        when (d) {
            is DragState.GalaxyDrag -> {
                val g = d.g
                val x = wm[0] - g.dragGx
                val y = W.toPlaneY(wm[1]) - g.dragGy
                val r = CM.len(x, y).let { if (it == 0f) 1f else it }
                val rr = W.rubber(r, K.R_MIN, K.R_MAX, 0.38f)
                g.dragX = x / r * rr
                g.dragY = y / r * rr
            }
            is DragState.FavDrag -> {
                val m = d.m
                m.drag?.let { it.x = wm[0]; it.y = wm[1] }
                var best = d.nearest
                var bd = Float.POSITIVE_INFINITY
                for (L in K.LAG_NAMES) {
                    val p = W.lagPoint(m.gal, L, lagTmp)
                    val dd = CM.len(p[0] - wm[0], p[1] - wm[1])
                    if (dd < bd) { bd = dd; best = L }
                }
                d.nearest = best
            }
            is DragState.StarDrag -> {
                val m = d.m
                val loc = diskLocal(m.gal, wm[0], wm[1], lagTmp)
                val r = CM.len(loc[0], loc[1]).let { if (it == 0f) 1f else it }
                val rr = W.rubber(r, K.STAR_MIN, K.STAR_MAX, 0.3f)
                m.drag?.let { it.x = loc[0] / r * rr; it.y = loc[1] / r * rr }
            }
            is DragState.NumberDrag -> setFromTrack(d.s, d.track)
            is DragState.HueDrag -> setHue(d.s, d.ring)
            is DragState.KnobDrag -> W.setNumber(d.s, d.v0 + (S.mouseX - d.x0) / 240.0 * (d.s.max - d.s.min))
            is DragState.Pan -> {
                val z = S.cam.zoom
                val lim = PAN_LIMITS[S.level.coerceIn(0, 3)]
                S.panX = CM.clamp(d.px - (S.mouseX - d.sx) / z, -lim, lim)
                S.panY = CM.clamp(d.py - (S.mouseY - d.sy) / z, -lim, lim)
            }
        }
    }

    fun endDrag(cancel: Boolean) {
        val d = S.drag ?: return
        S.drag = null
        S.down = null
        val T = S.T
        when (d) {
            is DragState.GalaxyDrag -> {
                val g = d.g
                g.dragging = false
                val r = CM.clamp(CM.len(g.dragX, g.dragY), K.R_MIN, K.R_MAX)
                val a = atan2(g.dragY, g.dragX)
                withContinuity {
                    g.orbit.r = r
                    g.orbit.ph = a - K.OMEGA * T
                    W.relaxGalaxies(g, 60)
                }
                pushUndo(d.snap)
                saveSoon()
            }
            is DragState.FavDrag -> {
                val m = d.m
                m.dragging = false
                if (!cancel && d.nearest != m.lag) {
                    pushUndo(d.snap)
                    withContinuity { m.lag = d.nearest }
                    saveSoon()
                }
                m.drag = null
            }
            is DragState.StarDrag -> {
                val m = d.m
                m.dragging = false
                val drag = m.drag
                if (drag != null) {
                    val r = CM.clamp(CM.len(drag.x, drag.y), K.STAR_MIN, K.STAR_MAX)
                    val a = atan2(drag.y, drag.x)
                    withContinuity {
                        m.orbit.r = r
                        m.orbit.ph = a - K.SPIN * T
                        W.relaxStars(m.gal, m, 40)
                    }
                }
                m.drag = null
                pushUndo(d.snap)
                saveSoon()
            }
            else -> Unit
        }
    }

    companion object {
        private const val CLOSE_TIME = 0.28f
        private val L1_STEP = ln(1.4f)
        private val PAN_LIMITS = floatArrayOf(480f, K.GAL_R * 1.2f, K.SYS_R * 0.8f, 1.5f)
        private val SEARCH_CHAR = Regex("[\\w\\s\\-.]")
    }
}
