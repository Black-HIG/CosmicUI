package org.zhebushigudu.lover.loverreset.mod.gui.cosmic

/** World constants (prototype `CG.K`). World units; the universe plane is tilted by [PY]. */
internal object K {
    const val GAL_R = 145f
    const val HILL = 182f
    const val R_MIN = 370f
    const val R_MAX = 790f
    const val STAR_MIN = 24f
    const val STAR_MAX = 130f
    const val STAR_GAP = 20f
    const val OMEGA = CM.TAU / 240
    const val SPIN = CM.TAU / 120
    const val SYS_IN = 2.3f
    const val SYS_R = 9f
    const val PLANET_R = 0.36f
    const val MOON_R = 0.11f
    const val MOON_ORBIT = 0.95f
    const val STAR_BODY = 0.95f
    const val SPAN = 1.15f
    const val PY = 0.5f
    const val SLOT_Y = 0.62f
    const val PANEL_W = 340f
    /** Most planets one view shows; beyond that the level is split into clusters. */
    const val PLANET_CAP = 24
    /** Most entries a group planet shows as moons; a fuller group is entered instead. */
    const val MOON_CAP = 12
    /** Bottom of the breadcrumb row (14 top padding + a 32 high crumb) over the top of the map. */
    const val CRUMB_H = 46f
    const val L1_ZOOM_MAX = 4f

    class Lag(val r: Float, val a: Float)

    val LAG = mapOf("L1" to Lag(0.66f, 0f), "L4" to Lag(0.85f, 0.4f), "L5" to Lag(0.85f, -0.4f))
    val LAG_NAMES = listOf("L1", "L4", "L5")
}

internal class MotionSpec(val time: Float, val w: Float, val z: Float, val open: Float, val dip: Boolean, val flyDur: Float)

internal val CosmicMotion.spec: MotionSpec
    get() = when (this) {
        CosmicMotion.Full -> MotionSpec(1f, 7.2f, 0.8f, 0.75f, true, 1.05f)
        CosmicMotion.Reduced -> MotionSpec(0.3f, 9f, 1f, 0.4f, false, 0.6f)
        CosmicMotion.Minimal -> MotionSpec(0f, 40f, 1f, 0.001f, false, 0.22f)
    }

internal class Camera {
    var x = 0f
    var y = 0f
    var zoom = 0.5f
    var ox = 0f
}

internal class CamAnim(
    var p: Float, var v: Float,
    val s0x: Float, val s0y: Float, val z0: Float, val ox0: Float, val fx: Float, val fy: Float,
    val path: Boolean, val speed: Float,
)

internal class Pointer(val x: Float, val y: Float, val button: Int, val hit: Hit?) {
    var moved = false
}

internal sealed class DragState {
    var active = true

    class GalaxyDrag(val g: Galaxy, val snap: CosmicLayout) : DragState()
    class FavDrag(val m: CModule, var nearest: String, val snap: CosmicLayout) : DragState()
    class StarDrag(val m: CModule, val snap: CosmicLayout) : DragState()
    class NumberDrag(val s: CSetting, val track: Hit?) : DragState()
    class HueDrag(val s: CSetting, val ring: Hit) : DragState()
    class KnobDrag(val s: CSetting, val x0: Float, val v0: Double) : DragState()
    class Pan(val sx: Float, val sy: Float, val px: Float, val py: Float) : DragState()
}

/** Shared frame state (prototype `CG.S`). Screen units are logical pixels; [dpr] converts to device pixels. */
internal class CosmicState {
    var W = 1280f
    var H = 720f
    var dpr = 1f

    var time = 0f
    var T = 0f
    var timeRate = 1f

    var level = 0
    var levelTime = 0f
    var focusGal: Galaxy? = null
    var sysMod: CModule? = null
    var focusSet: CSetting? = null
    /** Groups opened inside the system, outermost first; the last one is what the planets show. */
    val path = ArrayList<CSetting>()
    /** Extra zoom inside a galaxy (1 = the whole galaxy), for dense galaxies. */
    var l1Zoom = 1f

    val cam = Camera()
    var camAnim: CamAnim? = null
    var panX = 0f
    var panY = 0f
    var zoomL0 = 0.5f
    var zoomL1 = 3f
    var zoomL2 = 40f
    var zoomL3 = 150f

    var query = ""
    var searchAmt = 0f
    var ringRot = 0f
    var hunger = 0f
    var l0Amt = 1f
    var l1Amt = 0f
    var bhCorner = 0f
    var lensK = 1.6f
    var realMix = 1f
    var bhX = 0f
    var bhY = 0f
    var bhRs = 30f

    var open = true
    var openAmt = 0f
    var parX = 0f
    var parY = 0f
    var parZoom = 0f
    var gridX = Float.NaN
    var gridY = Float.NaN
    var gridScale = 1f
    var panelInset = 0f

    // preferences, refreshed from ClickGuiSettings every frame
    var look = CosmicLook.Realistic
    var quality = CosmicQuality.High
    var motion = CosmicMotion.Full
    var lock = false
    val real: Boolean get() = look == CosmicLook.Realistic

    var drag: DragState? = null
    var down: Pointer? = null
    var hover: Hit? = null
    var hoverTime = 0f
    var mouseX = -999f
    var mouseY = -999f
    var panelHover: CSetting? = null
    val undo = ArrayList<CosmicLayout>()

    fun toScreenX(x: Float) = (x - cam.x) * cam.zoom + W / 2 + cam.ox
    fun toScreenY(y: Float) = (y - cam.y) * cam.zoom + H / 2
    fun toWorldX(sx: Float) = (sx - W / 2 - cam.ox) / cam.zoom + cam.x
    fun toWorldY(sy: Float) = (sy - H / 2) / cam.zoom + cam.y

    val dragActive: Boolean get() = drag?.active == true
}

/** Orbital layout snapshot (never raw coordinates). */
internal class CosmicLayout(
    val gal: Map<String, FloatArray>,
    val star: Map<String, FloatArray>,
    val lag: Map<String, String>,
)
