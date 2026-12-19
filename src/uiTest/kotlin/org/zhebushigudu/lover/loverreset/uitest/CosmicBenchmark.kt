package org.zhebushigudu.lover.loverreset.uitest

import java.io.File
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.minecraft.client.MinecraftClient
import net.minecraft.client.gui.screen.TitleScreen
import net.minecraft.client.option.InactivityFpsLimit
import net.minecraft.client.util.ScreenshotRecorder
import org.lwjgl.glfw.GLFW
import org.zhebushigudu.lover.loverreset.LoverReset
import org.zhebushigudu.lover.loverreset.mod.gui.clickgui.ClickGuiScreen
import org.zhebushigudu.lover.loverreset.mod.gui.cosmic.CosmicClickGuiScreen
import org.zhebushigudu.lover.loverreset.mod.gui.cosmic.CosmicLook
import org.zhebushigudu.lover.loverreset.mod.gui.cosmic.CosmicQuality
import org.zhebushigudu.lover.loverreset.mod.modules.impl.client.ClickGuiSettings
import org.zhebushigudu.lover.loverreset.mod.modules.impl.client.ClickGuiStyle

/**
 * Real GPU, normal game loop, inside a world (menus without a world are capped at 60 fps):
 * when the star map programs finish compiling in the background, frame rate against the bare
 * world and the classic GUI, every look × quality, then a dive into a galaxy and a system.
 */
internal object CosmicBenchmark {
    private val startedAt = System.nanoTime()

    private fun gpuReady(): Boolean = runCatching {
        val c = Class.forName("org.zhebushigudu.lover.loverreset.mod.gui.cosmic.CosmicGpu")
        c.getMethod("getReady").invoke(c.getField("INSTANCE").get(null)) as Boolean
    }.getOrDefault(false)

    private fun level(screen: CosmicClickGuiScreen): Int {
        val field = CosmicClickGuiScreen::class.java.getDeclaredField("state").apply { isAccessible = true }
        val state = field.get(screen)
        return state.javaClass.getMethod("getLevel").invoke(state) as Int
    }

    private fun call(o: Any, name: String, vararg args: Any?): Any? =
        o.javaClass.methods.first { it.name == name && it.parameterCount == args.size }.invoke(o, *args)

    private fun controller(screen: CosmicClickGuiScreen): Any =
        CosmicClickGuiScreen::class.java.getDeclaredField("controller").apply { isAccessible = true }.get(screen)!!

    private fun planets(screen: CosmicClickGuiScreen): List<Any> {
        val world = call(controller(screen), "getW")!!
        val sys = call(world, "getSys") ?: return emptyList()
        @Suppress("UNCHECKED_CAST")
        return call(sys, "getPlanets") as List<Any>
    }

    fun initialize() {
        val report = StringBuilder()
        fun log(line: String) {
            println("COSMIC BENCH: $line")
            report.appendLine(line)
        }
        fun shot(client: MinecraftClient, name: String) =
            ScreenshotRecorder.saveScreenshot(File("."), "$name.png", client.framebuffer, 1) { println(it.string) }
        fun fps(client: MinecraftClient) = "${client.currentFps} fps (${"%.2f".format(1000.0 / client.currentFps.coerceAtLeast(1))} ms)"

        var stage = 0
        var stageAt = 0L
        var titleAt = 0L
        var readyLogged = false
        val combos = CosmicLook.entries.flatMap { look -> CosmicQuality.entries.map { look to it } }
        var combo = 0
        var measuring = false
        var probe = 0
        var lastProbe = 0L
        var zoomed = false

        ClientTickEvents.END_CLIENT_TICK.register { client ->
            val now = System.nanoTime()
            if (titleAt == 0L && client.currentScreen is TitleScreen) titleAt = now
            if (!readyLogged && gpuReady()) {
                readyLogged = true
                log("star map programs ready ${(now - startedAt) / 1_000_000} ms after mod init, ${(now - titleAt) / 1_000_000} ms after the title screen")
            }
            fun after(ms: Long) = now - stageAt >= ms * 1_000_000L
            fun next() { stageAt = now; stage++ }
            when (stage) {
                0 -> if (client.currentScreen is TitleScreen) {
                    LoverReset.MODULE.disableAll()
                    client.options.maxFps.value = 260
                    client.options.enableVsync.value = false
                    client.options.inactivityFpsLimit.value = InactivityFpsLimit.MINIMIZED
                    GLFW.glfwSetWindowSize(client.window.handle, 1920, 1080)
                    ClickGuiSettings.fade = false
                    client.createIntegratedServerLoader().start(System.getenv("LOVERRESET_TEST_WORLD") ?: "ChatGuiVerification20261009") {
                        error("benchmark world cancelled")
                    }
                    next()
                }
                1 -> if (client.world != null && client.player != null && client.currentScreen == null) next()
                2 -> if (after(5000)) {
                    log("window ${client.window.framebufferWidth}x${client.window.framebufferHeight}; world only: ${fps(client)}")
                    ClickGuiSettings.style = ClickGuiStyle.Modern
                    LoverReset.openClickGui()
                    next()
                }
                3 -> if (after(3500)) {
                    check(client.currentScreen is ClickGuiScreen)
                    log("classic GUI: ${fps(client)}")
                    client.setScreen(null)
                    ClickGuiSettings.style = ClickGuiStyle.Cosmic
                    next()
                }
                4 -> if (after(1000)) {
                    LoverReset.openClickGui()
                    next()
                }
                5 -> {
                    check(client.currentScreen is CosmicClickGuiScreen) { "cosmic GUI did not open: ${client.currentScreen}" }
                    if (!measuring && after(if (combo == 0) 3000 else 2500)) {
                        val (look, quality) = combos[combo]
                        ClickGuiSettings.cosmicLook = look
                        ClickGuiSettings.cosmicQuality = quality
                        measuring = true
                        stageAt = now
                    } else if (measuring && after(3500)) {
                        val (look, quality) = combos[combo]
                        log("$look/$quality: ${fps(client)}")
                        shot(client, "cosmic-${look.name.lowercase()}-${quality.name.lowercase()}")
                        measuring = false
                        stageAt = now
                        if (++combo == combos.size) {
                            ClickGuiSettings.cosmicLook = CosmicLook.Realistic
                            ClickGuiSettings.cosmicQuality = CosmicQuality.High
                            next()
                        }
                    }
                }
                6, 8 -> {
                    // sweep the wheel over a grid until it lands on a galaxy (6) or a star (8)
                    val screen = client.currentScreen as? CosmicClickGuiScreen ?: error("cosmic GUI closed")
                    val target = if (stage == 6) 1 else 2
                    if (level(screen) >= target) {
                        next()
                    } else if (after(1500) && now - lastProbe > 400_000_000L) {
                        check(probe < 400) { "wheel never hit a level-$target target" }
                        lastProbe = now
                        val w = client.window.scaledWidth.toDouble()
                        val h = client.window.scaledHeight.toDouble()
                        val gx = probe % 9
                        val gy = (probe / 9) % 6
                        probe++
                        val x = w * (0.1 + 0.8 * gx / 8)
                        val y = h * (0.12 + 0.76 * gy / 5)
                        screen.mouseMoved(x, y)
                        screen.mouseScrolled(x, y, 0.0, 1.0)
                    }
                }
                7 -> if (!zoomed && after(3000)) {
                    log("inside a galaxy (Realistic/High): ${fps(client)}")
                    shot(client, "cosmic-galaxy")
                    // wheel in over empty space: the galaxy zooms towards the cursor
                    val screen = client.currentScreen as CosmicClickGuiScreen
                    val ctl = controller(screen)
                    val world = call(ctl, "getW")!!
                    val st = call(ctl, "getS")!!
                    val sw = call(st, "getW") as Float
                    val sh = call(st, "getH") as Float
                    val spot = (0 until 60).asSequence().map { i -> floatArrayOf(sw * (0.3f + 0.4f * (i % 10) / 9), sh * (0.3f + 0.4f * (i / 10) / 5)) }
                        .firstOrNull { call(world, "hitTest", it[0], it[1]) == null }
                    if (spot != null) repeat(3) { call(ctl, "wheel", spot[0], spot[1], -1f, false) }
                    log("galaxy zoom at ${spot?.joinToString()}")
                    zoomed = true
                    stageAt = now
                } else if (zoomed && after(2500)) {
                    shot(client, "cosmic-zoom")
                    probe = 0
                    next()
                }
                9 -> if (after(3000)) {
                    log("inside a system (Realistic/High): ${fps(client)}")
                    shot(client, "cosmic-system")
                    // the module with the most settings, to see a crowded system stay readable
                    val screen = client.currentScreen as CosmicClickGuiScreen
                    val ctl = controller(screen)
                    @Suppress("UNCHECKED_CAST")
                    val mods = call(call(ctl, "getW")!!, "getMods") as List<Any>
                    val crowded = mods.maxBy { (call(it, "visibleSettings") as List<*>).size }
                    val module = call(crowded, "getModule") as org.zhebushigudu.lover.loverreset.mod.modules.Module
                    log("crowded module: ${module.name} with ${module.settings.size} settings")
                    call(ctl, "enterSystem", crowded)
                    next()
                }
                10 -> if (after(3500)) {
                    val screen = client.currentScreen as CosmicClickGuiScreen
                    val pls = planets(screen)
                    val full = pls.filter { (call(it, "getInner") as Int) > 0 }
                    log("crowded system: ${pls.size} planets, ${full.size} opened by entering; ${fps(client)}")
                    shot(client, "cosmic-crowded")
                    full.firstOrNull()?.let { call(controller(screen), "openGroup", call(it, "getS")) }
                    next()
                }
                11 -> if (after(3500)) {
                    val screen = client.currentScreen as CosmicClickGuiScreen
                    log("opened group: ${planets(screen).size} planets; ${fps(client)}")
                    shot(client, "cosmic-group")
                    // a module that fits flat: every setting is its own planet
                    @Suppress("UNCHECKED_CAST")
                    val mods = call(call(controller(screen), "getW")!!, "getMods") as List<Any>
                    mods.firstOrNull { (call(it, "getModule") as org.zhebushigudu.lover.loverreset.mod.modules.Module).name == "Sprint" }
                        ?.let { call(controller(screen), "enterSystem", it) }
                    next()
                }
                12 -> if (after(3500)) {
                    val screen = client.currentScreen as CosmicClickGuiScreen
                    log("flat system: ${planets(screen).size} planets; ${fps(client)}")
                    shot(client, "cosmic-flat")
                    client.setScreen(null)
                    next()
                }
                13 -> if (after(1000)) {
                    File("screenshots/cosmic-benchmark.txt").apply { parentFile.mkdirs() }.writeText(report.toString())
                    client.scheduleStop()
                    next()
                }
            }
        }
    }
}
