@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package org.zhebushigudu.lover.loverreset.mod.gui.cosmic

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.minecraft.text.Text
import org.lwjgl.glfw.GLFW
import org.zhebushigudu.lover.loverreset.LoverReset
import org.zhebushigudu.lover.loverreset.api.Wrapper.Companion.mc
import org.zhebushigudu.lover.loverreset.mod.gui.clickgui.SettingsPopup
import org.zhebushigudu.lover.loverreset.mod.gui.clickgui.openSettings
import org.zhebushigudu.lover.loverreset.mod.gui.compose.*
import org.zhebushigudu.lover.loverreset.mod.modules.impl.client.openHudEditor
import org.zhebushigudu.lover.loverreset.mod.modules.impl.client.ClickGuiSettings
import org.zhebushigudu.lover.loverreset.ui.compose.*
import org.zhebushigudu.lover.loverreset.ui.compose.graphics.GpuWarmup
import kotlin.math.roundToInt

/**
 * The cosmic ClickGUI: categories are galaxies orbiting a black hole, modules are stars, settings
 * are planets. The star map is drawn with Skia inside one Compose canvas; breadcrumbs, the module
 * panel (reusing the classic setting controls) and toasts are ordinary Compose on top.
 */
class CosmicClickGuiScreen : MinecraftComposeScreen(Text.literal("LoverReset")) {
    val session = UiSession()
    private val state = CosmicState()
    private var world: CosmicWorld? = null
    private var controller: CosmicController? = null
    private var renderer: CosmicRenderer? = null
    private var scene: CosmicScene? = null
    private var hud: CosmicHud? = null

    /** Navigation snapshot taken each frame; the overlays only recompose when it changes. */
    private data class Nav(val level: Int, val gal: Galaxy?, val mod: CModule?, val set: CSetting?, val query: String, val path: List<CSetting>)
    private var nav by mutableStateOf(Nav(0, null, null, null, "", emptyList()))
    private var toast by mutableStateOf<Toast?>(null)
    private var overlayAlpha by mutableFloatStateOf(0f)
    private var warmup by mutableStateOf<Pair<Int, Int>?>(null)
    private var frameTick by mutableLongStateOf(0L)

    private class Toast(val text: String, val id: Long)

    override val backgroundColor: Int?
        get() = null

    private val host = object : CosmicHost {
        override fun toast(text: String) {
            toast = Toast(text, System.nanoTime())
        }

        override fun toggleModule(m: CModule) {
            session.finishEditing()
            m.module.toggle()
        }

        override fun listen(s: CSetting) {
            s.bind?.let(session::startListening)
        }

        override fun close() = this@CosmicClickGuiScreen.close()

        override fun levelChanged() = syncNav()
    }

    private fun ensureWorld(): CosmicController {
        controller?.let { return it }
        val w = CosmicWorld(state, LoverReset.MODULE.modules)
        CosmicStore.load(w)
        world = w
        scene = CosmicScene(state, w)
        hud = CosmicHud(state, w)
        return CosmicController(state, w, host).also { controller = it }
    }

    private fun syncNav() {
        val path = if (state.path == nav.path) nav.path else state.path.toList()
        nav = Nav(state.level, state.focusGal, state.sysMod, state.focusSet, state.query, path)
    }

    private fun syncPrefs() {
        val gui = ClickGuiSettings
        state.look = gui.cosmicLook
        state.quality = gui.cosmicQuality
        state.motion = gui.cosmicMotion
        state.lock = gui.lockLayout
    }

    override fun onShown() {
        syncPrefs()
        ensureWorld().open()
        toast = null
    }

    override fun onHidden() {
        controller?.let {
            it.endDrag(true)
            it.flushSave()
        }
        state.down = null
        state.hover = null
        session.dispose()
        // GPU memory is only held while the map is visible
        renderer?.close()
        renderer = null
        LoverReset.CONFIG.save()
    }

    override fun onEscapePressed(): Boolean {
        if (!session.back()) controller?.escape()
        return true
    }

    private fun handleKey(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        val code = event.minecraftKeyCode ?: return false
        if (session.bindKey(code)) return true
        if (session.inputFocused || session.editor != null || session.popups.entries.any { it.parent != null }) return false
        val c = controller ?: return false
        if (code == LoverReset.guiOpenKey()) {
            c.requestClose()
            return true
        }
        if (event.isCtrlPressed && code == GLFW.GLFW_KEY_Z) {
            c.undo()
            return true
        }
        if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) return false
        when (code) {
            GLFW.GLFW_KEY_ENTER, GLFW.GLFW_KEY_KP_ENTER -> c.enter()
            GLFW.GLFW_KEY_BACKSPACE -> c.backspace()
            else -> return searchChar(code, event.isShiftPressed)?.let(c::type) ?: false
        }
        return true
    }

    /** Search accepts letters, digits, space, '-', '_' and '.'; layout independent and case insensitive. */
    private fun searchChar(code: Int, shift: Boolean): Char? = when (code) {
        in GLFW.GLFW_KEY_A..GLFW.GLFW_KEY_Z -> 'a' + (code - GLFW.GLFW_KEY_A)
        in GLFW.GLFW_KEY_0..GLFW.GLFW_KEY_9 -> if (shift) null else '0' + (code - GLFW.GLFW_KEY_0)
        in GLFW.GLFW_KEY_KP_0..GLFW.GLFW_KEY_KP_9 -> '0' + (code - GLFW.GLFW_KEY_KP_0)
        GLFW.GLFW_KEY_SPACE -> ' '
        GLFW.GLFW_KEY_MINUS -> if (shift) '_' else '-'
        GLFW.GLFW_KEY_PERIOD, GLFW.GLFW_KEY_KP_DECIMAL -> '.'
        else -> null
    }

    @Composable
    override fun Content() {
        LoverTheme {
            val gui = ClickGuiSettings
            val density = LocalDensity.current
            val focus = remember { FocusRequester() }
            val focusManager = LocalFocusManager.current
            SideEffect {
                session.clearFocus = {
                    focusManager.clearFocus()
                    focus.requestFocus()
                }
            }
            LaunchedEffect(presentation) { focus.requestFocus() }
            val scale = density.density * gui.scale.toFloat()

            // frame loop: simulate, then invalidate only the canvas draw (no recomposition)
            LaunchedEffect(presentation) {
                if (presentation == 0) return@LaunchedEffect
                var last = withFrameNanos { it }
                while (true) {
                    withFrameNanos { now ->
                        val dt = ((now - last) / 1e9f).coerceIn(0f, 0.05f)
                        last = now
                        val c = controller ?: return@withFrameNanos
                        syncPrefs()
                        c.update(dt)
                        syncNav()
                        overlayAlpha = CM.smooth(0.6f, 1f, state.openAmt)
                        CosmicSprites.request(state.look, state.quality)
                        val ready = CosmicGpu.ready
                        warmup = if (ready) null else (CosmicGpu.total - CosmicGpu.pending) to CosmicGpu.total
                        if (!ready) GpuWarmup.hurry()
                        frameTick = now
                    }
                }
            }

            CompositionLocalProvider(LocalDensity provides Density(scale, density.fontScale)) {
                Box(
                    Modifier.fillMaxSize()
                        .trackPointer(session)
                        .popupHostInput(session.popups)
                        .focusRequester(focus)
                        .onPreviewKeyEvent(::handleKey)
                        .focusable()
                        .captureMouseBinding(session)
                ) {
                    StarMap(scale)
                    Overlays()
                    PopupHost(session)
                    HoverDescription(session)
                }
            }
        }
    }

    @Composable
    private fun StarMap(scale: Float) {
        Canvas(
            Modifier.fillMaxSize()
                .onSizeChanged { size ->
                    ensureWorld().resize(size.width / scale, size.height / scale, scale)
                }
                .pointerInput(scale) {
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull() ?: continue
                            val c = controller ?: continue
                            val x = change.position.x / scale
                            val y = change.position.y / scale
                            when (event.type) {
                                PointerEventType.Press -> {
                                    session.finishEditing()
                                    c.pointerDown(x, y, buttonIndex(event.button))
                                    change.consume()
                                }
                                PointerEventType.Release -> {
                                    c.pointerUp(x, y, buttonIndex(event.button))
                                    change.consume()
                                }
                                PointerEventType.Move, PointerEventType.Enter -> c.pointerMove(x, y)
                                PointerEventType.Exit -> c.pointerExit()
                                PointerEventType.Scroll -> {
                                    // the host delivers 1.6 scroll units per physical notch (ComposeRenderTarget)
                                    c.wheel(x, y, change.scrollDelta.y / 1.6f, event.keyboardModifiers.isShiftPressed)
                                    change.consume()
                                }
                            }
                        }
                    }
                }
        ) {
            frameTick // invalidates the draw every frame
            if (presentation == 0) return@Canvas
            val c = controller ?: return@Canvas
            val s = scene ?: return@Canvas
            val h = hud ?: return@Canvas
            if (state.W <= 1f) c.resize(size.width / scale, size.height / scale, scale)
            val r = renderer ?: CosmicRenderer(state, world!!).also { renderer = it }
            drawIntoCanvas { r.render(it.nativeCanvas, s, h) }
        }
    }

    private fun buttonIndex(button: PointerButton?): Int = when (button) {
        PointerButton.Secondary -> 2
        PointerButton.Tertiary -> 1
        PointerButton.Back -> 3
        PointerButton.Forward -> 4
        else -> 0
    }

    // ------------------------------------------------------------- overlays
    @Composable
    private fun BoxScope.Overlays() {
        nav // recompose on navigation and search
        val c = controller ?: return
        val S = state
        Box(Modifier.fillMaxSize().graphicsLayer { alpha = overlayAlpha }) {
            Breadcrumbs(c, nav)
            val module = if (S.level >= 2) S.sysMod else null
            SidePanel(c, module)
            warmup?.let { (done, total) ->
                Text(
                    "正在编译星图着色器 $done/$total",
                    Modifier.align(Alignment.TopCenter).padding(top = 18.dp)
                        .background(GLASS, PILL).border(1.dp, LINE, PILL).padding(horizontal = 14.dp, vertical = 6.dp),
                    size = 11f, color = DIM,
                )
            }
            ToastView()
        }
    }

    @Composable
    private fun Breadcrumbs(c: CosmicController, nav: Nav) {
        data class Crumb(val text: String, val level: Int, val color: Color?, val depth: Int = -1)
        val parts = buildList {
            add(Crumb("UNIVERSE", 0, null))
            // built from the snapshot only: Compose skips on parameters, and ignores unused ones
            val g = nav.gal
            if (nav.level >= 1 && g != null) add(Crumb(g.cat.name.uppercase(), 1, Color(0xFF000000.toInt() or g.cat.color)))
            nav.mod?.takeIf { nav.level >= 2 }?.let { add(Crumb(it.name, 2, null)) }
            if (nav.level >= 2) nav.path.forEachIndexed { i, grp -> add(Crumb(grp.name, 2, null, i + 1)) }
            nav.set?.takeIf { nav.level >= 3 }?.let { add(Crumb(it.name, 3, null)) }
        }
        Row(Modifier.padding(start = 22.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            parts.forEachIndexed { i, p ->
                if (i > 0) Text("›", Modifier.padding(horizontal = 2.dp), color = DIM.copy(alpha = 0.6f), size = 12f)
                val current = i == parts.lastIndex
                val interactions = remember { MutableInteractionSource() }
                val hovered by interactions.collectIsHoveredAsState()
                Text(
                    p.text,
                    Modifier.hoverable(interactions)
                        .clickable(interactionSource = interactions, indication = null) { if (p.depth >= 0) c.goPath(p.depth) else c.goLevel(p.level) }
                        .background(if (hovered) Color.White.copy(alpha = 0.06f) else Color.Transparent, RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    color = when {
                        current -> p.color ?: Color.White
                        hovered -> Color.White
                        else -> DIM
                    },
                    size = 12f,
                    spacing = 2.5f,
                    weight = if (current) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
            if (nav.level == 0 && nav.query.isEmpty()) {
                val settingsAnchor = remember { MenuAnchor() }
                Text("SETTINGS", Modifier.padding(start = 8.dp).menuAnchor(settingsAnchor)
                    .clickable { session.openSettings(ClickGuiSettings, settingsAnchor) }
                    .background(GLASS, PILL).border(1.dp, LINE, PILL).padding(horizontal = 10.dp, vertical = 4.dp),
                    color = ACCENT, size = 10f, spacing = 1f)
                Text("HUD", Modifier.padding(start = 8.dp).controlBounds(session, "gui:hud")
                    .clickable { openHudEditor() }
                    .background(GLASS, PILL).border(1.dp, LINE, PILL).padding(horizontal = 10.dp, vertical = 4.dp),
                    color = ACCENT, size = 10f, spacing = 1f)
                Text("COMPONENTS", Modifier.padding(start = 8.dp).controlBounds(session, "gui:components")
                    .clickable { mc.send { mc.setScreen(org.zhebushigudu.lover.loverreset.mod.gui.ComponentsScreen(true)) } }
                    .background(GLASS, PILL).border(1.dp, LINE, PILL).padding(horizontal = 10.dp, vertical = 4.dp),
                    color = ACCENT, size = 10f, spacing = 1f)
            }
            if (nav.query.isNotEmpty()) {
                Text(
                    "⌕ " + nav.query,
                    Modifier.padding(start = 10.dp)
                        .background(Color(0x1FFFBE82), PILL)
                        .border(1.dp, Color(0x40FFBE82), PILL)
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                    color = ACCENT, size = 11f, spacing = 1f,
                )
            }
        }
    }

    @Composable
    private fun BoxScope.SidePanel(c: CosmicController, module: CModule?) {
        // keep the last module while sliding out
        var shown by remember { mutableStateOf<CModule?>(null) }
        if (module != null) shown = module
        val open = module != null
        val slide by animateFloatAsState(
            if (open) 0f else 1f,
            tween(if (state.motion == CosmicMotion.Minimal) 0 else 450),
        )
        val m = shown ?: return
        if (!open && slide >= 1f) return
        val catColor = Color(0xFF000000.toInt() or m.gal.cat.color)
        Column(
            Modifier.align(Alignment.TopEnd)
                .padding(top = 64.dp, end = 18.dp, bottom = 64.dp)
                .width(320.dp)
                .fillMaxHeight()
                .offset { IntOffset((slide * 360.dp.toPx()).roundToInt(), 0) }
                .graphicsLayer { alpha = 1f - slide }
                .blockMinecraftItems()
                .consumeClicks()
                .background(GLASS, PANEL_SHAPE)
                .border(1.dp, LINE, PANEL_SHAPE)
        ) {
            key(m) {
                PanelHead(c, m, catColor)
                Box(Modifier.fillMaxWidth().height(1.dp).background(LINE))
                PanelSettings(m, catColor)
            }
        }
    }

    @Composable
    private fun PanelHead(c: CosmicController, m: CModule, catColor: Color) {
        val enabled by rememberObservedState(intervalMillis = 50) { m.enabled }
        val fav by rememberObservedState(intervalMillis = 50) { m.fav }
        Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 18.dp, bottom = 14.dp)) {
            Text(m.gal.cat.name.uppercase(), color = catColor, size = 10f, spacing = 3.5f)
            Text(m.name, Modifier.padding(top = 4.dp, bottom = 2.dp), size = 22f, weight = FontWeight.SemiBold, spacing = 0.5f)
            if (m.desc.isNotEmpty()) Text(m.desc, color = DIM, size = 12f)
            Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PanelButton(if (enabled) "● 已启用" else "○ 已停用", enabled, catColor, Modifier.weight(1f)) { c.toggle(m) }
                PanelButton(if (fav) "★ 已收藏" else "☆ 收藏", fav, ACCENT, Modifier.weight(1f)) { c.setFav(m, !m.fav) }
            }
        }
    }

    @Composable
    private fun PanelButton(text: String, on: Boolean, color: Color, modifier: Modifier, onClick: () -> Unit) {
        val shape = RoundedCornerShape(8.dp)
        Box(
            modifier.background(if (on) color.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.04f), shape)
                .border(1.dp, if (on) color.copy(alpha = 0.5f) else LINE, shape)
                .clickable { session.finishEditing(); onClick() }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(text, color = if (on) color else TEXT, size = 12f, spacing = 1f)
        }
    }

    @Composable
    private fun PanelSettings(m: CModule, catColor: Color) {
        val popup = remember(m) { SettingsPopup(m.module, MenuAnchor()) }
        val settings by rememberObservedState(intervalMillis = 100) { popup.settings }
        val focused by rememberObservedState(intervalMillis = 50) { state.focusSet?.setting }
        val scroll = rememberScrollState()
        val rowTops = remember(m) { HashMap<Any, Int>() }
        // the deepest group opened on the map (clusters are map-only and have no row)
        val opened by rememberObservedState(intervalMillis = 100) {
            state.path.lastOrNull { !it.isCluster }?.setting
        }
        LaunchedEffect(focused, opened) {
            val top = (focused ?: opened)?.let(rowTops::get) ?: return@LaunchedEffect
            scroll.animateScrollTo((top - 40).coerceAtLeast(0))
        }
        val byName = remember(m) {
            HashMap<Any, CSetting>().also { map -> m.walk { map[it.setting] = it } }
        }
        Column(
            Modifier.fillMaxWidth().verticalScroll(scroll).padding(vertical = 6.dp, horizontal = 8.dp),
            verticalArrangement = Arrangement.spacedBy(UiTheme.controlSpacing),
        ) {
            settings.forEach { setting ->
                key(setting) {
                    val interactions = remember { MutableInteractionSource() }
                    val hovered by interactions.collectIsHoveredAsState()
                    val cs = byName[setting]
                    DisposableEffect(hovered, cs) {
                        if (hovered && cs != null) state.panelHover = cs
                        onDispose { if (state.panelHover === cs) state.panelHover = null }
                    }
                    val isFocused = focused === setting
                    Box(
                        Modifier.fillMaxWidth()
                            .onGloballyPositioned { rowTops[setting] = it.positionInParentY() }
                            .hoverable(interactions)
                            .background(if (isFocused) catColor.copy(alpha = 0.14f) else Color.Transparent, RoundedCornerShape(7.dp))
                    ) {
                        if (isFocused) Box(Modifier.width(2.dp).matchParentSize().background(catColor))
                        SettingControl(setting, session, popup)
                    }
                }
            }
        }
    }

    @Composable
    private fun BoxScope.ToastView() {
        val t = toast
        var visible by remember { mutableStateOf(false) }
        LaunchedEffect(t?.id) {
            visible = t != null
            if (t != null) {
                kotlinx.coroutines.delay(2400)
                visible = false
            }
        }
        val a by animateFloatAsState(if (visible) 1f else 0f, tween(250))
        if (t == null || a <= 0f) return
        Text(
            t.text,
            Modifier.align(Alignment.BottomCenter)
                .padding(bottom = 28.dp)
                .graphicsLayer { alpha = a; translationY = (1 - a) * 10.dp.toPx() }
                .background(GLASS, PILL)
                .border(1.dp, LINE, PILL)
                .padding(horizontal = 16.dp, vertical = 9.dp),
            size = 13f,
        )
    }

    @Composable
    private fun Text(
        text: String,
        modifier: Modifier = Modifier,
        color: Color = TEXT,
        size: Float = 12f,
        spacing: Float = 0f,
        weight: FontWeight = FontWeight.Normal,
    ) {
        BasicText(
            text,
            modifier,
            style = TextStyle(
                color = color,
                fontFamily = ComposeFonts.defaultFamily,
                fontSize = size.sp,
                letterSpacing = spacing.sp,
                fontWeight = weight,
            ),
            maxLines = 3,
        )
    }

    private fun androidx.compose.ui.layout.LayoutCoordinates.positionInParentY(): Int =
        (parentLayoutCoordinates?.let { it.localPositionOf(this, androidx.compose.ui.geometry.Offset.Zero).y } ?: 0f).roundToInt()

    companion object {
        private val GLASS = Color(0xB80A0C14)
        private val LINE = Color(0x1AFFFFFF)
        private val TEXT = Color(0xFFE8ECF5)
        private val DIM = Color(0xFF8D97AB)
        private val ACCENT = Color(0xFFFFCF9E)
        private val PILL = RoundedCornerShape(999.dp)
        private val PANEL_SHAPE = RoundedCornerShape(14.dp)
    }
}
