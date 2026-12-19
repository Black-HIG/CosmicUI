package org.zhebushigudu.lover.loverreset.mod.gui.cosmic

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import net.fabricmc.loader.api.FabricLoader
import org.zhebushigudu.lover.loverreset.LoverReset
import org.zhebushigudu.lover.loverreset.core.impl.ConfigFile
import java.util.concurrent.Executors

/**
 * Star map layout and favourites, stored next to the regular config as `data/cosmic-gui.json`.
 * Module states and setting values stay in the normal config; this file only holds what the
 * classic GUI has no notion of. Writes happen off the render thread.
 */
internal object CosmicStore {
    private const val FILE = "cosmic-gui.json"
    private const val VERSION = 1
    private val file get() = ConfigFile(FabricLoader.getInstance().configDir.resolve("loverreset"))
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "LoverReset cosmic-gui save").apply { isDaemon = true } }

    fun load(world: CosmicWorld) {
        try {
            val root = file.loadAuxiliary(FILE)
            if (root.size() == 0 || root["version"]?.asInt != VERSION) return
            fun pairs(name: String) = root.getAsJsonObject(name)?.entrySet()?.associate { (k, v) ->
                val a = v.asJsonArray
                k to floatArrayOf(a[0].asFloat, a[1].asFloat)
            }.orEmpty()
            val lag = root.getAsJsonObject("lag")?.entrySet()?.associate { (k, v) -> k to v.asString }.orEmpty()
            world.applyLayout(CosmicLayout(pairs("galaxies"), pairs("stars"), lag), animate = false)
            val favs = root.getAsJsonArray("favorites")?.map { it.asString }?.toSet().orEmpty()
            for (m in world.mods) {
                m.fav = m.id in favs
                m.favAmt = if (m.fav) 1f else 0f
            }
        } catch (failure: Exception) {
            LoverReset.LOGGER.warn("Cosmic GUI layout could not be read; using the default layout", failure)
        }
    }

    fun save(world: CosmicWorld) {
        val layout = world.snapshotLayout()
        val favs = world.mods.filter { it.fav }.map { it.id }
        val root = JsonObject().apply {
            addProperty("version", VERSION)
            fun put(name: String, map: Map<String, FloatArray>) = add(name, JsonObject().apply {
                for ((k, v) in map) add(k, JsonArray().apply { add(v[0]); add(v[1]) })
            })
            put("galaxies", layout.gal)
            put("stars", layout.star)
            add("lag", JsonObject().apply { for ((k, v) in layout.lag) if (v != "L1") addProperty(k, v) })
            add("favorites", JsonArray().apply { favs.forEach(::add) })
        }
        writer.execute {
            try {
                file.saveAuxiliary(FILE, root)
            } catch (failure: Exception) {
                LoverReset.LOGGER.warn("Cosmic GUI layout could not be saved", failure)
            }
        }
    }
}
