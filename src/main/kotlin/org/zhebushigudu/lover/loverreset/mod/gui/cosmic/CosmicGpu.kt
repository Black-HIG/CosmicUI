package org.zhebushigudu.lover.loverreset.mod.gui.cosmic

import org.jetbrains.skia.ColorType
import org.zhebushigudu.lover.loverreset.mod.modules.impl.client.ClickGuiSettings
import org.zhebushigudu.lover.loverreset.mod.modules.impl.client.ClickGuiStyle
import org.zhebushigudu.lover.loverreset.ui.compose.graphics.GpuShader
import org.zhebushigudu.lover.loverreset.ui.compose.graphics.GpuWarmup

/**
 * Star map GPU programs. [prepare] only queues them: [GpuWarmup] compiles one per client tick in
 * the background, so the player never waits unless the GUI is opened within the first seconds.
 */
internal object CosmicGpu {
    lateinit var main: GpuShader private set
    lateinit var prefilter: GpuShader private set
    lateinit var down: GpuShader private set
    lateinit var up: GpuShader private set
    lateinit var final: GpuShader private set
    lateinit var points: GpuShader private set
    private var all: List<GpuShader> = emptyList()
    @Volatile private var warmed = false

    fun prepare() {
        if (all.isNotEmpty()) return
        val f16 = ColorType.RGBA_F16
        // the heaviest program first: it is the one a hurried first frame would stall on
        main = GpuWarmup.shader("cosmic-main", CosmicShaders.MAIN, listOf("uA", "uP", "uT0", "uT1", "uT2", "uNeb"), f16)
        points = GpuWarmup.shader("cosmic-points", CosmicShaders.POINTS, emptyList(), f16)
        final = GpuWarmup.shader("cosmic-final", CosmicShaders.FINAL, listOf("uMain", "uBloom"))
        prefilter = GpuWarmup.shader("cosmic-prefilter", CosmicShaders.PREFILTER, listOf("uTex"), f16)
        down = GpuWarmup.shader("cosmic-down", CosmicShaders.DOWN, listOf("uTex"), f16)
        up = GpuWarmup.shader("cosmic-up", CosmicShaders.UP, listOf("uTex", "uBase"), f16)
        all = listOf(main, points, final, prefilter, down, up)
        // one tiny end-to-end frame so the driver builds every pipeline variant (surface formats,
        // samplers, blend modes) before the GUI is ever shown
        GpuWarmup.task("cosmic-pipeline") {
            try {
                if (all.all { it.isReady }) CosmicRenderer.warm(this)
            } finally {
                warmed = true
            }
        }
        if (ClickGuiSettings.style == ClickGuiStyle.Cosmic) CosmicSprites.request(ClickGuiSettings.cosmicLook, ClickGuiSettings.cosmicQuality)
    }

    /** All programs are compiled; drawing with them cannot hitch. */
    val ready: Boolean
        get() = warmed && all.all { it.isReady }

    val pending: Int
        get() = all.count { !it.isReady } + if (warmed) 0 else 1

    val total: Int
        get() = all.size + 1
}
