package org.zhebushigudu.lover.loverreset.mod.gui.cosmic

import org.zhebushigudu.lover.loverreset.mod.Category
import org.zhebushigudu.lover.loverreset.mod.modules.Module
import org.zhebushigudu.lover.loverreset.mod.modules.settings.NestedSettings
import org.zhebushigudu.lover.loverreset.mod.modules.settings.Setting
import org.zhebushigudu.lover.loverreset.mod.modules.settings.impl.*
import java.awt.Color
import kotlin.math.*

enum class CosmicLook { Realistic, Holographic }
enum class CosmicQuality { Low, Medium, High, Ultra }
enum class CosmicMotion { Full, Reduced, Minimal }

/** Galaxy appearance of a module category. [form] uses the prototype names (spiral2, barred, ...). */
internal class CosmicCategory(
    val category: Category,
    val color: Int,
    val form: String,
    val arms: Int,
    val wind: Float,
) {
    val id: String get() = category.name
    val name: String get() = category.displayName
    val rgb: FloatArray = CM.rgb(color)
    /** Star colour in linear 0..1 (category tint lifted towards white). */
    val lin: FloatArray = CM.mix(rgb, floatArrayOf(255f, 255f, 255f), 0.3f).let { floatArrayOf(it[0] / 255, it[1] / 255, it[2] / 255) }

    companion object {
        fun of(category: Category): CosmicCategory = when (category) {
            Category.Combat -> CosmicCategory(category, 0xff5d4f, "spiral2", 2, 1.7f)
            Category.Movement -> CosmicCategory(category, 0x36cfff, "barred", 2, 1.4f)
            Category.Render -> CosmicCategory(category, 0xb583ff, "spiral3", 3, 1.9f)
            Category.Player -> CosmicCategory(category, 0x4fe39a, "spiral2", 2, 2.2f)
            Category.Exploit -> CosmicCategory(category, 0xffb547, "spiral4", 4, 1.5f)
            Category.Misc -> CosmicCategory(category, 0xff6fb8, "elliptical", 0, 0f)
            Category.Client, Category.Hud -> CosmicCategory(category, 0x9fb4ff, "lenticular", 2, 1.2f)
        }

        /** Spiral arm angle at radius [r] of a disk with radius [R] (shared by sprites and the star layout). */
        fun armAngle(cat: CosmicCategory, k: Int, r: Float, R: Float): Float {
            if (cat.form == "barred") {
                val r0 = 0.3f * R
                return k * CM.PI + cat.wind * ln(max(r, r0) / r0)
            }
            return k * CM.TAU / cat.arms + cat.wind * ln(r / (0.06f * R))
        }
    }
}

internal enum class SType { Bool, Number, Enum, Color, Key, Text, Group }

/** Live adapter over a LoverReset [Setting] plus the per-setting animation state of the star map. */
internal class CSetting(val setting: Setting, val module: CModule, val parent: CSetting?) {
    val type: SType = when (setting) {
        is NestedSettings, is CosmicCluster -> SType.Group
        is BooleanSetting -> SType.Bool
        is SliderSetting -> if (setting.max - setting.min in 1e-9..1e6) SType.Number else SType.Text
        is EnumSetting<*> -> SType.Enum
        is ColorSetting -> SType.Color
        is BindSetting -> SType.Key
        else -> SType.Text
    }

    val name: String get() = setting.name
    val visible: Boolean get() = setting.isVisible

    /** A cluster the star map made up to split a crowded level; it is not part of the module. */
    val isCluster: Boolean get() = setting is CosmicCluster

    /** Direct children: a nested group stays a group (one more level), it is not flattened. */
    val children: List<CSetting> by lazy {
        val nested = setting as? NestedSettings ?: return@lazy emptyList()
        nested.children.map { CSetting(it, module, this) }
    }

    /** Members of a cluster, reassigned whenever the crowded level is partitioned. */
    var clusterKids: List<CSetting> = emptyList()

    fun visibleChildren(): List<CSetting> = if (isCluster) clusterKids.filter { it.visible } else children.filter { it.visible }

    // ---- values
    var bool: Boolean
        get() = (setting as? BooleanSetting)?.value ?: false
        set(v) { (setting as? BooleanSetting)?.value = v }

    val min: Double get() = (setting as? SliderSetting)?.min ?: 0.0
    val max: Double get() = (setting as? SliderSetting)?.max ?: 1.0
    val step: Double get() = (setting as? SliderSetting)?.increment?.takeIf { it > 0 } ?: 0.01
    val unit: String get() = (setting as? SliderSetting)?.suffix.orEmpty()
    val decimals: Int by lazy {
        val s = step
        (0..6).firstOrNull { abs(s * 10.0.pow(it) - (s * 10.0.pow(it)).roundToLong()) < 1e-6 } ?: 2
    }

    var number: Double
        get() = (setting as? SliderSetting)?.value ?: 0.0
        set(v) { (setting as? SliderSetting)?.value = v }

    val options: List<String> by lazy {
        val e = setting as? EnumSetting<*> ?: return@lazy emptyList()
        e.defaultValue.declaringJavaClass.enumConstants.map { it.name }
    }

    val enumIndex: Int get() = (setting as? EnumSetting<*>)?.value?.ordinal ?: 0
    val enumValue: String get() = options.getOrElse(enumIndex) { "" }
    fun selectEnum(index: Int) {
        val e = setting as? EnumSetting<*> ?: return
        options.getOrNull(index)?.let(e::selectByName)
    }

    /** Colour as 0..255 RGB floats (rainbow colours report their current hue). */
    val colorRgb: FloatArray
        get() {
            val c = (setting as? ColorSetting)?.value ?: Color.WHITE
            return floatArrayOf(c.red.toFloat(), c.green.toFloat(), c.blue.toFloat())
        }

    fun setColor(rgb: FloatArray) {
        val c = setting as? ColorSetting ?: return
        val alpha = c.rawValue.alpha
        c.isRainbow = false
        c.value = Color(CM.clamp(rgb[0], 0f, 255f).roundToInt(), CM.clamp(rgb[1], 0f, 255f).roundToInt(), CM.clamp(rgb[2], 0f, 255f).roundToInt(), alpha)
    }

    val bind: BindSetting? get() = setting as? BindSetting
    val keyName: String?
        get() = bind?.let { if (it.key == 0 || it.key == -1) null else it.bindName }

    val text: String
        get() = when (val s = setting) {
            is StringSetting -> s.value
            is SliderSetting -> CosmicFormat.number(s.value, decimals) + s.suffix
            else -> setting.displayValue?.invoke().orEmpty()
        }

    /** Cheap signature of the current value; a change outside the star map still pops the planet. */
    fun signature(): Long = when (type) {
        SType.Bool -> if (bool) 1 else 0
        SType.Number -> java.lang.Double.doubleToLongBits(number)
        SType.Enum -> enumIndex.toLong()
        SType.Color -> ((setting as ColorSetting).rawValue.rgb.toLong() shl 1) or (if (setting.isRainbow) 1 else 0)
        SType.Key -> (bind?.key ?: 0).toLong()
        SType.Text -> text.hashCode().toLong()
        SType.Group -> 0
    }

    // ---- star map runtime state (prototype `s.rt`)
    var form = if (type == SType.Bool && bool) 1f else if (type == SType.Bool) 0f else 1f
    var hover = 0f
    var kick = 0f
    var active = 0f
    var focus = 0f
    var ang = Float.NaN
    var orbitR = Float.NaN
    var seg = Float.NaN
    var col: FloatArray? = null
    var lastSig: Long = signature()
}

/** A module (star) with its layout and animation state. */
internal class CModule(val module: Module, val gal: Galaxy) {
    val name: String get() = module.name
    val id: String get() = module.name
    val desc: String get() = module.description
    val enabled: Boolean get() = module.isOn
    var fav = false

    /** Top level settings in declaration order, with Drawn and Bind moved to the end like the prototype. */
    val settings: List<CSetting> by lazy {
        val top = module.settings.filter { it.parentSettings == null }
        val tail = listOf(module.drawnSetting, module.bindSetting)
        (top.filter { it !in tail } + tail.filter { it in top }).map { CSetting(it, this, null) }
    }

    fun visibleSettings(): List<CSetting> = settings.filter { it.visible }

    /** Every real setting at any depth. */
    fun walk(fn: (CSetting) -> Unit) {
        fun visit(s: CSetting) {
            fn(s)
            s.children.forEach(::visit)
        }
        settings.forEach(::visit)
    }

    // layout (orbit inside the galaxy disk) and display state
    val orbit = Orbit()
    val lo = Spring2()
    val wo = Spring2()
    var glow = 0f
    var flash = 0f
    var favAmt = 0f
    var lag = "L1"
    var sT = 0f
    val slot = Spring2()
    var matched = false
    var match: SearchResult? = null
    var rank = 0
    var hx = 0f; var hy = 0f
    var x = 0f; var y = 0f
    var tx = 0f; var ty = 0f
    var sx = 0f; var sy = 0f
    var size = 2f
    var hover = 0f
    var alpha = 1f
    var dragging = false
    var drag: Drag? = null
    var lagX = 0f; var lagY = 0f
    var flyDur = 0f
    var fly0: FloatArray? = null
    var st0: FloatArray? = null
    /** Comet tail: up to 14 screen points, [tailCount] valid. */
    val tail = FloatArray(28)
    var tailCount = 0

    // star label placement in the galaxy view (side 0 right, 1 left, 2 above, 3 below)
    var labelA = 0f
    var labelSide = 0

    class Drag(var x: Float, var y: Float, val fav: Boolean = false)
}

internal class Orbit {
    var r = 0f
    var ph = 0f
}

/** A category galaxy. */
internal class Galaxy(val cat: CosmicCategory) {
    val orbit = Orbit()
    val off = Spring2()
    var spin0 = 0f
    var tiltBase = 0f
    var axis = 0f
    var focus = 0f
    var dim = 1f
    var stretch = 0f
    var hover = 0f
    var x = 0f; var y = 0f
    var m: Mat2 = Mat2.IDENTITY
    var spin = 0f
    var cosT = 1f
    var ds = 1f
    var sx = 0f; var sy = 0f
    var tx = 0f; var ty = 0f
    var px = 0f; var py = 0f
    var depth = 0f
    var dragging = false
    var dragX = 0f; var dragY = 0f
    var dragGx = 0f; var dragGy = 0f
    val mods = ArrayList<CModule>()
    var onCount = 0
}

internal class Moon(val s: CSetting, val x: Float, val y: Float, val tx: Float, val ty: Float, val sx: Float, val sy: Float, val form: Float, val a: Float)

internal class PlanetSlot(val s: CSetting, val i: Int, val orbitR: Float, val ac: Float, val angle: Float)

internal class Planet(
    val s: CSetting, val P: PlanetSlot,
    val x: Float, val y: Float, val tx: Float, val ty: Float, val sx: Float, val sy: Float,
    val appear: Float, val px: Float,
) {
    val moons = ArrayList<Moon>()

    /** Entries behind a group planet that is too full to show them as moons (0 = none hidden). */
    var inner = 0
}

internal class StarSystem(
    val m: CModule, val vis: Float,
    val cx: Float, val cy: Float, val tcx: Float, val tcy: Float, val csx: Float, val csy: Float,
    val starPx: Float, val pPx: Float, val mPx: Float,
) {
    val planets = ArrayList<Planet>()
}

internal enum class HitKind { Bh, Result, Fav, Galaxy, Star, SysStar, Planet, Track, Moon, Hue, EnumOpt }

internal class Hit(
    val kind: HitKind,
    val x: Float,
    val y: Float,
    val r: Float = 0f,
    val pri: Float,
    val galaxy: Galaxy? = null,
    val mod: CModule? = null,
    val setting: CSetting? = null,
    val parent: CSetting? = null,
    @get:JvmName("getRing") val R: Float = 0f,
    val ac: Float = 0f,
    val span: Float = 0f,
    val w: Float = 0f,
    val opt: Int = -1,
) {
    /** The object this hit refers to, for hover identity. */
    val ref: Any? get() = galaxy ?: mod ?: setting

    fun same(o: Hit?) = o != null && o.kind == kind && o.ref === ref && o.opt == opt
}

/** Stand-in setting for a cluster the star map creates to split a crowded level. */
internal class CosmicCluster(name: String) : Setting(name) {
    override fun loadSetting() = Unit
}

internal class SearchResult(val m: CModule, val score: Int, val idx: IntArray, val settings: List<CSetting>? = null, val cat: Boolean = false)

internal object CosmicFormat {
    fun number(v: Double, decimals: Int): String = if (decimals <= 0) v.roundToLong().toString() else "%.${decimals}f".format(v)

    /** Prototype fmtValue: how a setting's value reads on its planet label. */
    fun value(s: CSetting): String = when (s.type) {
        SType.Bool -> if (s.bool) "ON" else "OFF"
        SType.Number -> number(s.number, s.decimals) + (if (s.unit.isNotEmpty()) " " + s.unit else "")
        SType.Enum -> s.enumValue
        SType.Color -> CM.hex(s.colorRgb)
        SType.Key -> if (s.bind?.isListening == true) "按下按键…" else s.keyName ?: "NONE"
        SType.Text -> s.text
        SType.Group -> ""
    }
}
