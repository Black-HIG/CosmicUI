package org.zhebushigudu.lover.loverreset.mod.gui.cosmic

import org.jetbrains.skia.*
import org.zhebushigudu.lover.loverreset.LoverReset
import kotlin.math.roundToInt

internal enum class TAlign { Left, Center, Right }

/** The bundled M PLUS 2 faces, loaded once and shared by every star map instance. */
internal object CosmicFonts {
    private val NAMES = arrayOf("regular", "medium", "semibold", "bold")

    private val faces: Array<Typeface?> by lazy {
        Array(NAMES.size) { i ->
            try {
                val bytes = read("assets/loverreset/font/mplus2-${NAMES[i]}.ttf")
                if (bytes == null) null else FontMgr.default.makeFromData(Data.makeFromBytes(bytes), 0)
            } catch (failure: Throwable) {
                LoverReset.LOGGER.warn("Cosmic GUI font mplus2-${NAMES[i]} could not be loaded", failure)
                null
            }
        }
    }

    /** CSS-like weight to face slot: 400 regular, 500 medium, 600 semibold, 650+ bold. */
    fun slot(weight: Int) = when {
        weight < 450 -> 0
        weight < 575 -> 1
        weight < 650 -> 2
        else -> 3
    }

    fun face(slot: Int): Typeface? = faces[slot] ?: faces.firstOrNull { it != null }

    private fun read(path: String): ByteArray? {
        val loaders = arrayOf(CosmicFonts::class.java.classLoader, Typeface::class.java.classLoader, Thread.currentThread().contextClassLoader)
        for (loader in loaders) {
            val stream = loader?.getResourceAsStream(path) ?: continue
            return stream.use { it.readBytes() }
        }
        return null
    }
}

/** A shaped, cached piece of text. [width] includes letter spacing after every glyph, like canvas letterSpacing. */
internal class CosmicLabel(val blob: TextBlob?, val width: Float, private val line: TextLine?) : AutoCloseable {
    override fun close() {
        blob?.close()
        line?.close()
    }
}

/**
 * Skia text for the star map HUD: Font per (weight, size, letter spacing), TextBlob per string in a bounded LRU.
 * Sizes are quantised to 0.5 px so animated sizes do not flood the cache. Halo = stroke pass, then fill.
 */
internal class CosmicText : AutoCloseable {
    private class Entry(val key: Int, val font: Font, val ls: Float) {
        /** Baseline offset that centres the em box on y (canvas textBaseline = 'middle'). */
        val mid: Float = font.metrics.let { -(it.ascent + it.descent) / 2 }
        val lines = object : LinkedHashMap<String, CosmicLabel>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CosmicLabel>?): Boolean {
                if (size <= LINES_PER_FONT) return false
                eldest?.value?.close()
                return true
            }
        }

        fun close() {
            lines.values.forEach { it.close() }
            lines.clear()
            font.close()
        }
    }

    private val entries = ArrayList<Entry>()
    private val fillPaint = Paint().apply { isAntiAlias = true; mode = PaintMode.FILL }
    private val haloPaint = Paint().apply {
        isAntiAlias = true
        mode = PaintMode.STROKE
        strokeJoin = PaintStrokeJoin.ROUND
        strokeCap = PaintStrokeCap.ROUND
    }

    private fun entry(size: Float, weight: Int, ls: Float): Entry {
        val slot = CosmicFonts.slot(weight)
        val q = (size * 2).roundToInt().coerceIn(2, 4000)
        val lq = (ls * 4).roundToInt().coerceIn(0, 255)
        val key = slot or (lq shl 2) or (q shl 10)
        for (i in entries.indices) {
            val e = entries[i]
            if (e.key == key) {
                if (i > 0) { entries.removeAt(i); entries.add(0, e) }
                return e
            }
        }
        val px = q / 2f
        val face = CosmicFonts.face(slot)
        val font = if (face != null) Font(face, px) else Font().apply { this.size = px }
        font.edging = FontEdging.ANTI_ALIAS
        val e = Entry(key, font, lq / 4f)
        entries.add(0, e)
        if (entries.size > MAX_FONTS) entries.removeAt(entries.size - 1).close()
        return e
    }

    private fun label(e: Entry, str: String): CosmicLabel {
        e.lines[str]?.let { return it }
        val made = shape(e, str)
        e.lines[str] = made
        return made
    }

    private fun shape(e: Entry, str: String): CosmicLabel {
        if (str.isEmpty()) return CosmicLabel(null, 0f, null)
        if (e.ls > 0f) {
            // letter spacing: place the glyphs ourselves when the bundled face covers every character
            val glyphs = e.font.getStringGlyphs(str)
            if (glyphs.isNotEmpty() && glyphs.none { it.toInt() == 0 }) {
                val xs = e.font.getXPositions(glyphs, 0f)
                for (i in xs.indices) xs[i] += i * e.ls
                var advance = 0f
                for (w in e.font.getWidths(glyphs)) advance += w
                val blob: TextBlob? = TextBlob.makeFromPosH(glyphs, xs, 0f, e.font)
                return CosmicLabel(blob, advance + glyphs.size * e.ls, null)
            }
        }
        // shaped line (kerning, fallback for glyphs the face lacks); letter spacing is dropped here
        val line: TextLine? = TextLine.make(str, e.font)
        val blob: TextBlob? = line?.textBlob
        return CosmicLabel(blob, line?.width ?: 0f, line)
    }

    fun width(str: String, size: Float, weight: Int = 500, ls: Float = 0f): Float =
        if (str.isEmpty()) 0f else label(entry(size, weight, ls), str).width

    /** Width without creating a cache entry (used for wrapping long descriptions). */
    fun measure(str: String, size: Float, weight: Int = 500): Float =
        if (str.isEmpty()) 0f else entry(size, weight, 0f).font.measureTextWidth(str)

    /**
     * Draws [str] with its vertical middle at [y]. [color] is ARGB, multiplied by [alpha].
     * [rot] (radians) rotates around (x, y). Returns the advance width.
     */
    fun draw(
        c: Canvas, str: String, x: Float, y: Float,
        size: Float, weight: Int, color: Int, alpha: Float = 1f,
        align: TAlign = TAlign.Left, ls: Float = 0f, halo: Float = 0f, haloW: Float = 4f, rot: Float = 0f,
    ): Float {
        if (str.isEmpty() || alpha <= 0.004f) return 0f
        val e = entry(size, weight, ls)
        val l = label(e, str)
        val blob = l.blob ?: return l.width
        val x0 = when (align) {
            TAlign.Left -> x
            TAlign.Center -> x - l.width / 2
            TAlign.Right -> x - l.width
        }
        val by = y + e.mid
        val rotated = rot != 0f
        if (rotated) {
            c.save()
            c.rotate(Math.toDegrees(rot.toDouble()).toFloat(), x, y)
        }
        if (halo > 0f) {
            haloPaint.color = argb(BLACK, halo * alpha)
            haloPaint.strokeWidth = haloW
            c.drawTextBlob(blob, x0, by, haloPaint)
        }
        fillPaint.color = argb(color, alpha)
        c.drawTextBlob(blob, x0, by, fillPaint)
        if (rotated) c.restore()
        return l.width
    }

    override fun close() {
        entries.forEach { it.close() }
        entries.clear()
        fillPaint.close()
        haloPaint.close()
    }

    companion object {
        private const val MAX_FONTS = 32
        private const val LINES_PER_FONT = 192

        private const val BLACK = -0x1000000 // opaque black

        /** ARGB colour with its alpha further multiplied by [alpha]. */
        fun argb(color: Int, alpha: Float): Int {
            val a = ((color ushr 24) * alpha.coerceIn(0f, 1f)).roundToInt().coerceIn(0, 255)
            return (a shl 24) or (color and 0xffffff)
        }
    }
}
