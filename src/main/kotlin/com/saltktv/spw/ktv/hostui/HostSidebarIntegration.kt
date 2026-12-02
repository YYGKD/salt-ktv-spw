@file:OptIn(
    androidx.compose.runtime.InternalComposeApi::class,
    com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class
)

package com.saltktv.spw.ktv.hostui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.saltktv.spw.ktv.KtvEngine
import com.saltktv.spw.ktv.ui.KtvStageWindow
import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.ComposableHook
import com.xuncorp.spw.workshop.api.hook.HookHandle
import com.xuncorp.spw.workshop.api.hook.UiHookCall
import java.awt.EventQueue
import java.awt.Frame
import java.awt.KeyEventDispatcher
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.awt.event.WindowStateListener
import java.lang.invoke.MethodType
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier as JavaModifier
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.JFrame
import javax.swing.SwingUtilities

/**
 * Integrates SaltKTV natively into Salt Player for Windows:
 * 1) Embeds the "KTV 欢唱" entry below "音乐库" in SPW's left sidebar.
 * 2) Embeds KTV Stage directly inside SPW's main window (overlaying MainSurface while hiding
 *    MiniPlayer, PlayerSurfaceGlass blur backdrop, playback chrome backdrop, MainTitleBar controls,
 *    and Windows caption buttons cleanly using spw-immersive-playback's replayable hook design).
 * 3) Preserves full bidirectional handoff to/from the standalone KtvStageWindow.
 */
class HostSidebarIntegration(
    private val engine: KtvEngine,
    private val stageWindow: KtvStageWindow,
    private val onStatusReported: (String) -> Unit
) : AutoCloseable {

    private val stopped = AtomicBoolean(false)
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SaltKTV-HostUiDiscovery").apply { isDaemon = true }
    }
    private val handlesLock = Any()
    private val handles = ArrayList<HookHandle>()
    private val keyDispatcherInstalled = AtomicBoolean(false)

    @Volatile
    private var glassHook: NativeGlassHook? = null

    val embeddedActive: MutableState<Boolean> = mutableStateOf(false)
    private val isHostMaximizedState: MutableState<Boolean> = mutableStateOf(false)

    @Volatile
    var preferStandaloneWindow: Boolean = false

    @Volatile
    private var embeddedHooksReady: Boolean = false

    @Volatile
    private var hostWindow: JFrame? = null

    private val hostStateListener = WindowStateListener { e ->
        isHostMaximizedState.value = (e.newState and Frame.MAXIMIZED_BOTH) != 0
    }

    private val hostComponentListener = object : ComponentAdapter() {
        override fun componentHidden(e: ComponentEvent?) {
            if (embeddedActive.value) {
                leaveEmbedded(leaveKtvAudio = true)
            }
        }
    }

    private val hostWindowListener = object : WindowAdapter() {
        override fun windowClosing(e: WindowEvent?) {
            if (embeddedActive.value) {
                leaveEmbedded(leaveKtvAudio = true)
            }
        }

        override fun windowClosed(e: WindowEvent?) {
            if (embeddedActive.value) {
                leaveEmbedded(leaveKtvAudio = true)
            }
        }
    }

    @Volatile
    private var fullscreenButtonState: MutableState<Boolean>? = null

    @Volatile
    private var wasFullscreenButtonVisible: Boolean = true

    private val hostKeyDispatcher = KeyEventDispatcher { event ->
        if (!embeddedActive.value) return@KeyEventDispatcher false
        val targetHost = hostWindow ?: findHostComposeFrame()?.also { attachHostWindow(it) } ?: return@KeyEventDispatcher false
        val sourceWin = event.component?.let { (it as? Window) ?: SwingUtilities.getWindowAncestor(it) }
        if (sourceWin != null && sourceWin != targetHost) return@KeyEventDispatcher false
        if (sourceWin == null && !targetHost.isActive) return@KeyEventDispatcher false

        stageWindow.handleStageKeyEvent(
            event = event,
            isFullscreenActive = isHostMaximizedState.value,
            onToggleFs = ::toggleHostMaximized,
            onExitEmbedded = { leaveEmbedded(leaveKtvAudio = true) }
        )
    }

    init {
        stageWindow.isEmbeddedAvailableProvider = { embeddedHooksReady }
        stageWindow.onRequestDockToEmbedded = { switchStandaloneToEmbedded() }
    }

    fun isEmbeddedSupported(): Boolean = embeddedHooksReady

    fun start() {
        if (!WorkshopApi.manager.isPermissionGranted(PluginPermission.CLASS_TRANSFORM)) {
            onStatusReported("未授予“类变换 (CLASS_TRANSFORM)”权限，已降级为独立 KTV 窗口（Ctrl+Alt+K）")
            return
        }
        worker.execute {
            try {
                val hostArchive = HostUiDiscovery.locateHostSource()
                if (stopped.get()) return@execute
                val targets = HostUiDiscovery.discover(hostArchive)
                if (stopped.get()) return@execute

                val loader = WorkshopApi.instance.javaClass.classLoader
                val bridge = PreparedBridge(targets, loader)

                EventQueue.invokeLater {
                    if (stopped.get()) return@invokeLater
                    try {
                        installHooks(bridge)
                        val msg = if (embeddedHooksReady) {
                            "已挂载 SPW 左侧栏入口「KTV 欢唱」与主窗口内嵌舞台（支持切换独立窗口）"
                        } else {
                            "已挂载 SPW 左侧栏入口「KTV 欢唱」（内嵌位点未匹配，点击打开独立窗口）"
                        }
                        onStatusReported(msg)
                    } catch (err: Throwable) {
                        rollbackHandles()
                        onStatusReported("左侧栏挂载失败：${err.message ?: err::class.simpleName}")
                    }
                }
            } catch (_: InterruptedException) {
                // Stopped during scan
            } catch (err: Throwable) {
                onStatusReported("左侧栏结构发现失败：${err.message ?: err::class.simpleName}")
            }
        }
    }

    fun openKtv() {
        if (stopped.get()) return
        if (!preferStandaloneWindow && embeddedHooksReady) {
            if (stageWindow.isStandaloneOpen()) {
                switchStandaloneToEmbedded()
            } else {
                enterEmbedded(enterKtvAudioMode = true)
            }
        } else {
            if (embeddedActive.value) {
                switchEmbeddedToStandalone()
            } else {
                stageWindow.open(enterKtvAudioMode = true)
            }
        }
    }

    fun enterEmbedded(enterKtvAudioMode: Boolean = true) {
        if (stopped.get() || !embeddedHooksReady) {
            stageWindow.open(enterKtvAudioMode = enterKtvAudioMode)
            return
        }
        runOnEdt {
            if (stopped.get()) return@runOnEdt
            if (embeddedActive.value) {
                bringHostFrameToFront()
                return@runOnEdt
            }
            if (enterKtvAudioMode) {
                engine.onEnterKtvMode()
            }
            val frame = findHostComposeFrame()
            attachHostWindow(frame)
            fullscreenButtonState?.let { fs ->
                wasFullscreenButtonVisible = fs.value
                fs.value = false
            }
            if (keyDispatcherInstalled.compareAndSet(false, true)) {
                KeyboardFocusManager.getCurrentKeyboardFocusManager().addKeyEventDispatcher(hostKeyDispatcher)
            }
            embeddedActive.value = true
            bringHostFrameToFront()
        }
    }

    fun leaveEmbedded(leaveKtvAudio: Boolean) {
        runOnEdt {
            val wasActive = embeddedActive.value
            embeddedActive.value = false
            glassHook?.restoreAll()
            if (keyDispatcherInstalled.compareAndSet(true, false)) {
                KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(hostKeyDispatcher)
            }
            if (wasActive) {
                fullscreenButtonState?.let { fs -> fs.value = wasFullscreenButtonVisible }
            }
            detachHostWindow()
            if (leaveKtvAudio && wasActive) {
                engine.onLeaveKtvMode()
            }
        }
    }

    private fun attachHostWindow(frame: JFrame?) {
        val previous = hostWindow
        if (previous !== frame) {
            if (previous != null) {
                previous.removeWindowStateListener(hostStateListener)
                previous.removeComponentListener(hostComponentListener)
                previous.removeWindowListener(hostWindowListener)
            }
            if (frame != null) {
                frame.addWindowStateListener(hostStateListener)
                frame.addComponentListener(hostComponentListener)
                frame.addWindowListener(hostWindowListener)
            }
            hostWindow = frame
        }
        if (frame != null) {
            isHostMaximizedState.value = (frame.extendedState and Frame.MAXIMIZED_BOTH) != 0
        }
    }

    private fun detachHostWindow() {
        val previous = hostWindow
        if (previous != null) {
            previous.removeWindowStateListener(hostStateListener)
            previous.removeComponentListener(hostComponentListener)
            previous.removeWindowListener(hostWindowListener)
            hostWindow = null
        }
    }

    fun switchEmbeddedToStandalone() {
        val alreadyInKtv = embeddedActive.value || stageWindow.isStandaloneOpen()
        leaveEmbedded(leaveKtvAudio = false)
        stageWindow.open(enterKtvAudioMode = !alreadyInKtv)
    }

    fun switchStandaloneToEmbedded() {
        val alreadyInKtv = embeddedActive.value || stageWindow.isStandaloneOpen()
        stageWindow.closeForEmbeddedHandoff()
        enterEmbedded(enterKtvAudioMode = !alreadyInKtv)
    }

    private fun toggleHostMaximized() {
        runOnEdt {
            val frame = hostWindow ?: findHostComposeFrame()?.also {
                if (embeddedActive.value) attachHostWindow(it)
            } ?: return@runOnEdt
            val cur = frame.extendedState
            val nowMax = (cur and Frame.MAXIMIZED_BOTH) != 0
            frame.extendedState = if (nowMax) {
                cur and Frame.MAXIMIZED_BOTH.inv()
            } else {
                cur or Frame.MAXIMIZED_BOTH
            }
            isHostMaximizedState.value = !nowMax
        }
    }

    private fun bringHostFrameToFront() {
        val frame = hostWindow ?: findHostComposeFrame()?.also {
            if (embeddedActive.value) attachHostWindow(it)
        } ?: return
        if ((frame.extendedState and Frame.ICONIFIED) != 0) {
            frame.extendedState = frame.extendedState and Frame.ICONIFIED.inv()
        }
        frame.isVisible = true
        frame.toFront()
    }

    private fun findHostComposeFrame(): JFrame? {
        val active = KeyboardFocusManager.getCurrentKeyboardFocusManager().activeWindow as? JFrame
        if (active != null && active.javaClass.name == "androidx.compose.ui.awt.ComposeWindow" &&
            !active.title.startsWith("SaltKTV ")
        ) {
            return active
        }
        return Frame.getFrames()
            .filterIsInstance<JFrame>()
            .firstOrNull {
                it.isDisplayable &&
                    it.javaClass.name == "androidx.compose.ui.awt.ComposeWindow" &&
                    !it.title.startsWith("SaltKTV ")
            }
    }

    private fun installHooks(bridge: PreparedBridge) {
        if (stopped.get() || !WorkshopApi.manager.isPermissionGranted(PluginPermission.CLASS_TRANSFORM)) return
        val registrar = WorkshopApi.hookRegistrar

        // 1. Always inject "KTV 欢唱" right below "音乐库" in SPW's left sidebar
        val entrySite = bridge.targets.sidebar.entry
        val sidebarHandle = registrar.afterComposable(
            className = entrySite.target.className,
            methodName = entrySite.target.name,
            inClass = entrySite.callerClassName,
            parameterTypes = entrySite.target.beforeComposerParameters,
            priority = 26,
            content = object : ComposableHook() {
                @Composable
                override fun Content(call: UiHookCall) {
                    val item = call.getArgument(0) ?: return
                    val routeName = bridge.routeGetter.invoke(item)?.javaClass?.name ?: return
                    if (routeName == "com.xuncorp.voxzen.ui.navigation.ScreenRoute\$MusicLibrary") {
                        val isSelected = embeddedActive.value
                        val style = bridge.sidebarStyleLocal.current
                        val iconTint = remember(style, isSelected) {
                            bridge.sidebarIconColor(style, active = isSelected)
                        }
                        val modifier = Modifier
                            .semantics {
                                contentDescription = "KTV 欢唱"
                                selected = isSelected
                            }
                            .clickable { openKtv() }
                        val icon: @Composable BoxScope.() -> Unit = {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                KtvSidebarMicIcon(color = iconTint)
                            }
                        }
                        bridge.sidebarRowMethod.invoke(
                            null,
                            "KTV 欢唱",
                            isSelected,
                            null,
                            false,
                            modifier,
                            null,
                            null,
                            icon,
                            currentComposer,
                            0,
                            108
                        )
                    }
                }
            }
        )
        val retainedSidebar = synchronized(handlesLock) {
            if (stopped.get()) {
                false
            } else {
                handles += sidebarHandle
                true
            }
        }
        if (!retainedSidebar) {
            runCatching { sidebarHandle.close() }
            return
        }

        // 2. Embedded MainSurface overlay + clean spw-immersive-playback hiding hooks
        val emb = bridge.embedded ?: return
        val embHandles = ArrayList<HookHandle>(6)
        runCatching {
            fullscreenButtonState = emb.fullscreenButtonState

            // Overlay KtvStageRoot above MainSurface while keeping MainSurface mounted beneath
            embHandles += registrar.afterComposable(
                className = emb.targets.mainSurfaceSite.target.className,
                methodName = emb.targets.mainSurfaceSite.target.name,
                inClass = emb.targets.mainSurfaceSite.callerClassName,
                parameterTypes = emb.targets.mainSurfaceSite.target.beforeComposerParameters,
                priority = 28,
                content = object : ComposableHook() {
                    @Composable
                    override fun Content(call: UiHookCall) {
                        if (!embeddedActive.value) return
                        EmbeddedPointerBoundary {
                            stageWindow.EmbeddedStageContent(
                                isHostMaximized = isHostMaximizedState.value,
                                onToggleHostMaximize = ::toggleHostMaximized,
                                onPopOutStandalone = ::switchEmbeddedToStandalone,
                                onCloseEmbedded = { leaveEmbedded(leaveKtvAudio = true) }
                            )
                        }
                    }
                }
            )

            // Hide MiniPlayer inner capsule (cover, controls, progress bar, pointer hover interceptors)
            embHandles += registrar.replaceComposable(
                className = emb.targets.miniPlayerSite.target.className,
                methodName = emb.targets.miniPlayerSite.target.name,
                inClass = emb.targets.miniPlayerSite.callerClassName,
                parameterTypes = emb.targets.miniPlayerSite.target.beforeComposerParameters,
                priority = 50,
                content = NativeControlHook(embeddedActive, emb.themeMethod)
            )

            // Hide MiniPlayer hazeBlur glass Box in MainSurface/PlayerSurfaceGlass (zero black box / occlusion)
            embHandles += registrar.replaceComposable(
                className = emb.targets.miniSurfaceGlassSite.target.className,
                methodName = emb.targets.miniSurfaceGlassSite.target.name,
                inClass = emb.targets.miniSurfaceGlassSite.callerClassName,
                parameterTypes = emb.targets.miniSurfaceGlassSite.target.beforeComposerParameters,
                priority = 50,
                content = NativeControlHook(embeddedActive, emb.boxMethod)
            )

            // Turn off outer playback chrome backdrop lens flag while embedded
            val createdGlassHook = NativeGlassHook(embeddedActive, emb.backdropField)
            embHandles += registrar.hookMethod(
                className = emb.targets.playbackChromeMethod.className,
                methodName = emb.targets.playbackChromeMethod.name,
                parameterTypes = emb.targets.playbackChromeMethod.parameters,
                callback = createdGlassHook
            )

            // Hide SPW MainTitleBar controls while keeping native PlatformCaptionBarHitTest window dragging
            embHandles += registrar.replaceComposable(
                className = emb.targets.mainTitleBarSite.target.className,
                methodName = emb.targets.mainTitleBarSite.target.name,
                inClass = emb.targets.mainTitleBarSite.callerClassName,
                parameterTypes = emb.targets.mainTitleBarSite.target.beforeComposerParameters,
                priority = 50,
                content = NativeCaptionHook(embeddedActive, emb.mainTitleBarMethod, emb.captionHitTestMethod)
            )

            // Hide WindowsSaltWindowFrame caption buttons cleanly while embedded
            embHandles += registrar.replaceComposable(
                className = emb.targets.captionFrameSite.target.className,
                methodName = emb.targets.captionFrameSite.target.name,
                inClass = emb.targets.captionFrameSite.callerClassName,
                parameterTypes = emb.targets.captionFrameSite.target.beforeComposerParameters,
                priority = 50,
                content = NativeControlHook(embeddedActive, emb.themeMethod)
            )

            val retainedEmbedded = synchronized(handlesLock) {
                if (stopped.get()) {
                    false
                } else {
                    glassHook = createdGlassHook
                    handles.addAll(embHandles)
                    embeddedHooksReady = true
                    true
                }
            }
            if (!retainedEmbedded) {
                embHandles.asReversed().forEach { h -> runCatching { h.close() } }
                createdGlassHook.restoreAll()
            }
        }.onFailure {
            embHandles.asReversed().forEach { h -> runCatching { h.close() } }
            synchronized(handlesLock) {
                embeddedHooksReady = false
            }
        }
    }

    private fun runOnEdt(block: () -> Unit) {
        if (EventQueue.isDispatchThread()) {
            block()
        } else {
            EventQueue.invokeLater(block)
        }
    }

    private fun rollbackHandles() {
        val snapshot = synchronized(handlesLock) {
            val copy = handles.toList()
            handles.clear()
            embeddedHooksReady = false
            copy
        }
        snapshot.asReversed().forEach { h -> runCatching { h.close() } }
        glassHook?.restoreAll()
        glassHook = null
    }

    private fun cleanupOnEdt() {
        val wasActive = embeddedActive.value
        embeddedActive.value = false
        glassHook?.restoreAll()
        if (keyDispatcherInstalled.compareAndSet(true, false)) {
            KeyboardFocusManager.getCurrentKeyboardFocusManager().removeKeyEventDispatcher(hostKeyDispatcher)
        }
        if (wasActive) {
            fullscreenButtonState?.let { fs -> fs.value = wasFullscreenButtonVisible }
        }
        detachHostWindow()
        rollbackHandles()
    }

    override fun close() {
        stopped.set(true)
        worker.shutdownNow()
        val hasHandles = synchronized(handlesLock) { handles.isNotEmpty() }
        if (!hasHandles && !embeddedActive.value && !keyDispatcherInstalled.get() && hostWindow == null) return
        if (EventQueue.isDispatchThread()) {
            cleanupOnEdt()
        } else {
            runCatching { EventQueue.invokeAndWait { cleanupOnEdt() } }
                .onFailure {
                    rollbackHandles()
                    EventQueue.invokeLater { cleanupOnEdt() }
                }
        }
    }

    private class PreparedEmbeddedBridge(
        val targets: HostEmbeddedUiTargets,
        val themeMethod: Method,
        val boxMethod: Method,
        val backdropField: Field,
        val mainTitleBarMethod: Method,
        val captionHitTestMethod: Method,
        val fullscreenButtonState: MutableState<Boolean>?
    )

    private class PreparedBridge(
        val targets: HostKtvUiTargets,
        private val loader: ClassLoader
    ) {
        val sidebarRowMethod: Method = reflectMethod(targets.sidebar.control)
        val routeGetter: Method = reflectMethod(targets.sidebar.routeGetter)

        private val styleOwner = sidebarRowMethod.declaringClass
        private val styleType: Class<*> = styleOwner.declaredMethods.single {
            JavaModifier.isStatic(it.modifiers) &&
                it.parameterTypes.toList() == listOf(androidx.compose.runtime.Composer::class.java) &&
                !it.returnType.isPrimitive
        }.returnType

        @Suppress("UNCHECKED_CAST")
        val sidebarStyleLocal: ProvidableCompositionLocal<Any?> = styleOwner.declaredMethods.single {
            JavaModifier.isStatic(it.modifiers) &&
                it.parameterCount == 0 &&
                it.returnType == ProvidableCompositionLocal::class.java
        }.invoke(null) as ProvidableCompositionLocal<Any?>

        private val styleColor = styleType.declaredMethods.single {
            it.parameterTypes.toList() == listOf(Boolean::class.javaPrimitiveType) && it.returnType == Long::class.javaPrimitiveType
        }

        val embedded: PreparedEmbeddedBridge? = targets.embedded?.let { emb ->
            runCatching {
                val themeMethod = reflectMethod(emb.miniPlayerSite.target)
                val boxMethod = reflectMethod(emb.miniSurfaceGlassSite.target)
                val backdropField = reflectField(emb.backdropEffectsField)
                val mainTitleBarMethod = reflectMethod(emb.mainTitleBarSite.target)
                val captionHitTestMethod = reflectMethod(emb.captionHitTest)

                // Pre-verify caller classes exist on host loader
                Class.forName(emb.mainSurfaceSite.callerClassName, false, loader)
                Class.forName(emb.miniPlayerSite.callerClassName, false, loader)
                Class.forName(emb.miniSurfaceGlassSite.callerClassName, false, loader)
                Class.forName(emb.mainTitleBarSite.callerClassName, false, loader)
                Class.forName(emb.captionFrameSite.callerClassName, false, loader)
                reflectMethod(emb.mainSurfaceSite.target)
                reflectMethod(emb.playbackChromeMethod)

                val fsState = resolveFullscreenButtonState(loader)
                PreparedEmbeddedBridge(
                    targets = emb,
                    themeMethod = themeMethod,
                    boxMethod = boxMethod,
                    backdropField = backdropField,
                    mainTitleBarMethod = mainTitleBarMethod,
                    captionHitTestMethod = captionHitTestMethod,
                    fullscreenButtonState = fsState
                )
            }.getOrNull()
        }

        init {
            reflectMethod(targets.sidebar.entry.target)
            Class.forName(targets.sidebar.entry.callerClassName, false, loader)
        }

        fun sidebarIconColor(style: Any?, active: Boolean): Color {
            if (style == null || !styleType.isInstance(style)) return Color(0xFF94A3B8)
            val rawLong = styleColor.invoke(style, active) as? Long ?: return Color(0xFF94A3B8)
            return Color(rawLong.toULong())
        }

        @Suppress("UNCHECKED_CAST")
        private fun resolveFullscreenButtonState(loader: ClassLoader): MutableState<Boolean>? {
            return runCatching {
                val appConfigCls = Class.forName("com.xuncorp.voxzen.util.AppConfig", false, loader)
                val delField = appConfigCls.getDeclaredField("windowFullScreenButton\$delegate").apply { trySetAccessible() }
                val delegate = delField.get(null) ?: return null
                val stateField = delegate.javaClass.getDeclaredField("state").apply { trySetAccessible() }
                val state = stateField.get(delegate) as? MutableState<*> ?: return null
                if (state.value is Boolean) state as MutableState<Boolean> else null
            }.getOrNull()
        }

        private fun reflectMethod(key: HostMethodKey): Method {
            val mt = MethodType.fromMethodDescriptorString(key.descriptor, loader)
            return Class.forName(key.className, false, loader)
                .getDeclaredMethod(key.name, *mt.parameterArray())
                .also { it.trySetAccessible() }
        }

        private fun reflectField(key: HostFieldKey): Field {
            return Class.forName(key.className, false, loader)
                .getDeclaredField(key.name)
                .also { it.trySetAccessible() }
        }
    }
}

@Composable
private fun KtvSidebarMicIcon(color: Color) {
    Canvas(modifier = Modifier.size(16.dp)) {
        val w = size.width
        val h = size.height
        val stroke = 1.6.dp.toPx()

        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.34f, h * 0.08f),
            size = Size(w * 0.32f, h * 0.48f),
            cornerRadius = CornerRadius(w * 0.16f, w * 0.16f),
            style = Stroke(width = stroke)
        )
        drawArc(
            color = color,
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.20f, h * 0.28f),
            size = Size(w * 0.60f, h * 0.44f),
            style = Stroke(width = stroke, cap = StrokeCap.Round)
        )
        drawLine(
            color = color,
            start = Offset(w * 0.50f, h * 0.72f),
            end = Offset(w * 0.50f, h * 0.90f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
        drawLine(
            color = color,
            start = Offset(w * 0.30f, h * 0.90f),
            end = Offset(w * 0.70f, h * 0.90f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}
