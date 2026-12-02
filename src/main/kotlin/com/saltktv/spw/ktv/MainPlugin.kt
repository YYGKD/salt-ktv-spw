@file:OptIn(UnstableSpwWorkshopApi::class)
@file:Suppress("unused")

package com.saltktv.spw.ktv

import com.xuncorp.spw.workshop.api.ActionShortcut
import com.xuncorp.spw.workshop.api.PluginContext
import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.PluginPermissionDeniedException
import com.xuncorp.spw.workshop.api.SpwPlugin
import com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.config.ConfigHelper
import com.xuncorp.spw.workshop.api.config.ConfigManager
import com.saltktv.spw.ktv.audio.AccompanimentMode
import com.saltktv.spw.ktv.hostui.HostSidebarIntegration
import com.saltktv.spw.ktv.remote.LanKtvServer
import com.saltktv.spw.ktv.ui.KtvStageWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.awt.event.KeyEvent
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer
import javax.swing.SwingUtilities

internal object PluginRuntime {
    @Volatile
    var engine: KtvEngine? = null

    @Volatile
    var lanServer: LanKtvServer? = null

    @Volatile
    var stageWindow: KtvStageWindow? = null

    @Volatile
    var sidebarIntegration: HostSidebarIntegration? = null
}

class MainPlugin(
    pluginContext: PluginContext
) : SpwPlugin(pluginContext) {

    private var engine: KtvEngine? = null
    private var lanServer: LanKtvServer? = null
    private var stageWindow: KtvStageWindow? = null
    private var sidebarIntegration: HostSidebarIntegration? = null
    private var configManager: ConfigManager? = null
    private val shortcutHandles = ArrayList<AutoCloseable>()
    private val isWritingConfig = AtomicBoolean(false)
    private val configWriteLock = Any()

    @Volatile
    private var started = false

    private val configListener = Consumer<ConfigHelper> { config ->
        applyConfig(config)
    }

    override fun start() {
        started = true
        val createdEngine = KtvEngine()
        val createdServer = LanKtvServer(createdEngine)
        val createdWindow = KtvStageWindow(createdEngine, createdServer)
        val createdSidebar = HostSidebarIntegration(
            engine = createdEngine,
            stageWindow = createdWindow,
            onStatusReported = { status -> createdEngine.updateSidebarStatus(status) }
        )

        createdWindow.onUiDefaultsChanged = { centered, showTrans, openPicker ->
            persistUiConfig(centered, showTrans, openPicker)
        }
        createdEngine.onAiPreseparationUserChanged = { enabled ->
            persistAiPresepConfig(enabled)
        }

        engine = createdEngine
        lanServer = createdServer
        stageWindow = createdWindow
        sidebarIntegration = createdSidebar

        PluginRuntime.engine = createdEngine
        PluginRuntime.lanServer = createdServer
        PluginRuntime.stageWindow = createdWindow
        PluginRuntime.sidebarIntegration = createdSidebar

        registerShortcuts(createdEngine, createdSidebar)

        runCatching {
            val mgr = WorkshopApi.manager.createConfigManager()
            configManager = mgr
            val cfg = mgr.getConfig().apply { reload() }
            applyConfig(cfg)
            mgr.addConfigChangeListener(configListener)
        }

        createdEngine.initializeFromHost()
        createdSidebar.start()
        if (consumeFirstInstallToastFlag()) {
            WorkshopApi.ui.toast("SaltKTV 欢唱插件已就绪（左侧栏「KTV 欢唱」或 Ctrl+Alt+K）", WorkshopApi.Ui.ToastType.Success)
        }
    }

    private fun consumeFirstInstallToastFlag(): Boolean {
        val stateCfg = runCatching { configManager?.getConfig("internal_state.json") }.getOrNull()
        if (stateCfg != null) {
            runCatching { stateCfg.reload() }
            val shown = runCatching { stateCfg.get("first_install_notified", false) }.getOrDefault(false)
            if (shown) return false
            runCatching {
                stateCfg.set("first_install_notified", true)
                stateCfg.save()
            }
            return true
        }
        val marker = com.saltktv.spw.ktv.audio.MdxVocalSeparator.appDataRoot().resolve(".first_install_notified")
        if (java.nio.file.Files.exists(marker)) return false
        runCatching {
            java.nio.file.Files.createDirectories(marker.parent)
            java.nio.file.Files.writeString(marker, "1")
        }
        return true
    }

    override fun stop() {
        if (!started && engine == null && sidebarIntegration == null && stageWindow == null && lanServer == null && shortcutHandles.isEmpty()) {
            return
        }
        started = false
        shortcutHandles.forEach { handle -> runCatching { handle.close() } }
        shortcutHandles.clear()

        runCatching { configManager?.removeConfigChangeListener(configListener) }
        configManager = null

        stageWindow?.onUiDefaultsChanged = null
        engine?.onAiPreseparationUserChanged = null

        runCatching {
            PluginRuntime.sidebarIntegration = null
            PluginRuntime.stageWindow = null
            PluginRuntime.lanServer = null
            PluginRuntime.engine = null
        }

        runCatching { sidebarIntegration?.close() }
        sidebarIntegration = null

        runCatching { stageWindow?.close() }
        stageWindow = null

        runCatching { lanServer?.close() }
        lanServer = null

        runCatching { engine?.close() }
        engine = null
    }

    override fun delete() {
        if (started || engine != null || sidebarIntegration != null || stageWindow != null || lanServer != null || shortcutHandles.isNotEmpty()) {
            runCatching { stop() }
        }
    }

    override fun update() {
        WorkshopApi.ui.toast("SaltKTV 欢唱插件已更新", WorkshopApi.Ui.ToastType.Success)
    }

    private fun registerShortcuts(eng: KtvEngine, sidebar: HostSidebarIntegration) {
        if (!WorkshopApi.manager.isPermissionGranted(PluginPermission.KEY_BINDINGS)) return
        val kbm = WorkshopApi.manager.keyBindingManager
        val specs = listOf(
            ShortcutSpec(
                id = "ktv-open-stage",
                title = "打开 KTV 欢唱舞台",
                shortcut = ActionShortcut(KeyEvent.VK_K, ActionShortcut.CONTROL or ActionShortcut.ALT),
                hasGlobal = true
            ) { sidebar.openKtv() },
            ShortcutSpec(
                id = "ktv-toggle-vocal",
                title = "切换 KTV 原唱/伴奏",
                shortcut = ActionShortcut(KeyEvent.VK_V, ActionShortcut.CONTROL or ActionShortcut.ALT),
                hasGlobal = true
            ) {
                val mode = eng.toggleVocalMode()
                val modeLabel = when (mode) {
                    AccompanimentMode.ORIGINAL -> "原唱"
                    AccompanimentMode.PAIRED_INSTRUMENTAL -> "同目录真伴奏"
                    AccompanimentMode.AI_SEPARATED -> "AI 纯净伴奏"
                }
                WorkshopApi.ui.toast("KTV：$modeLabel", WorkshopApi.Ui.ToastType.Success)
            },
            ShortcutSpec(
                id = "ktv-pitch-up",
                title = "KTV 升调 (+1 半音)",
                shortcut = ActionShortcut(KeyEvent.VK_PAGE_UP, ActionShortcut.CONTROL or ActionShortcut.ALT),
                hasGlobal = false
            ) { eng.shiftPitch(1f) },
            ShortcutSpec(
                id = "ktv-pitch-down",
                title = "KTV 降调 (-1 半音)",
                shortcut = ActionShortcut(KeyEvent.VK_PAGE_DOWN, ActionShortcut.CONTROL or ActionShortcut.ALT),
                hasGlobal = false
            ) { eng.shiftPitch(-1f) },
            ShortcutSpec(
                id = "ktv-next-song",
                title = "KTV 切歌（下一首）",
                shortcut = ActionShortcut(KeyEvent.VK_RIGHT, ActionShortcut.CONTROL or ActionShortcut.ALT),
                hasGlobal = false
            ) { eng.nextSong() }
        )

        for (spec in specs) {
            try {
                shortcutHandles += kbm.register(
                    actionId = spec.id,
                    title = spec.title,
                    defaultShortcut = spec.shortcut,
                    hasGlobal = spec.hasGlobal,
                    handler = Runnable { spec.action() }
                )
            } catch (_: PluginPermissionDeniedException) {
                break
            } catch (_: Throwable) {
                // Keep remaining capabilities active on shortcut conflicts.
            }
        }
    }

    private fun persistUiConfig(centered: Boolean, showTrans: Boolean, openPicker: Boolean) {
        val mgr = configManager ?: return
        synchronized(configWriteLock) {
            isWritingConfig.set(true)
            try {
                runCatching {
                    val cfg = mgr.getConfig()
                    cfg.set("ui.centered_lyrics", centered)
                    cfg.set("ui.show_translation", showTrans)
                    cfg.set("ui.open_picker_default", openPicker)
                    cfg.save()
                }
            } finally {
                isWritingConfig.set(false)
            }
        }
    }

    private fun persistAiPresepConfig(enabled: Boolean) {
        val mgr = configManager ?: return
        synchronized(configWriteLock) {
            isWritingConfig.set(true)
            try {
                runCatching {
                    val cfg = mgr.getConfig()
                    cfg.set("audio.ai_preseparation", enabled)
                    cfg.save()
                }
            } finally {
                isWritingConfig.set(false)
            }
        }
    }

    private fun applyConfig(config: ConfigHelper) {
        if (isWritingConfig.get()) return
        val eng = engine ?: return
        val win = stageWindow ?: return
        val srv = lanServer ?: return

        runCatching { config.reload() }
        if (isWritingConfig.get()) return

        val centered = config.get("ui.centered_lyrics", false)
        val showTrans = config.get("ui.show_translation", true)
        val openPicker = config.get("ui.open_picker_default", true)
        val preferStandalone = config.get("ui.prefer_standalone_window", false)
        SwingUtilities.invokeLater {
            if (stageWindow === win) {
                win.applyConfigDefaults(centered, showTrans, openPicker)
            }
        }
        sidebarIntegration?.preferStandaloneWindow = preferStandalone

        val aiPresep = config.get("audio.ai_preseparation", true)
        eng.setAiPreseparationEnabled(aiPresep, fromUser = false)

        val micDefault = config.get("mic.default_enabled", false)
        val monitorDefault = config.get("mic.monitor_enabled", false)
        eng.configureMicDefaults(autoMicOnEnter = micDefault, autoMonitorOnEnter = monitorDefault)

        val autoLan = config.get("lan.auto_start", false)
        val port = config.get("lan.port", "18668").trim().toIntOrNull()?.coerceIn(1024, 65535) ?: 18668
        srv.setConfiguredPort(port)
        if (autoLan && !srv.state.value.running) {
            eng.scope.launch(Dispatchers.IO) {
                srv.start(port)
            }
        }
    }

    private data class ShortcutSpec(
        val id: String,
        val title: String,
        val shortcut: ActionShortcut,
        val hasGlobal: Boolean,
        val action: () -> Unit
    )

    companion object {
        @JvmStatic
        @JvmName("openKtvStage")
        fun openKtvStage() {
            val sidebar = PluginRuntime.sidebarIntegration
            val win = PluginRuntime.stageWindow
            when {
                sidebar != null -> sidebar.openKtv()
                win != null -> win.open()
                else -> WorkshopApi.ui.toast("请先启用 SaltKTV 插件", WorkshopApi.Ui.ToastType.Warning)
            }
        }

        @JvmStatic
        @JvmName("openStandaloneKtvStage")
        fun openStandaloneKtvStage() {
            val sidebar = PluginRuntime.sidebarIntegration
            val win = PluginRuntime.stageWindow
            when {
                sidebar != null -> sidebar.switchEmbeddedToStandalone()
                win != null -> win.open()
                else -> WorkshopApi.ui.toast("请先启用 SaltKTV 插件", WorkshopApi.Ui.ToastType.Warning)
            }
        }

        @JvmStatic
        @JvmName("refreshLibraryIndex")
        fun refreshLibraryIndex() {
            val eng = PluginRuntime.engine
            if (eng != null) {
                eng.libraryIndex.refresh(force = true)
                WorkshopApi.ui.toast("正在后台刷新 KTV 点歌台曲库索引", WorkshopApi.Ui.ToastType.Success)
            } else {
                WorkshopApi.ui.toast("请先启用 SaltKTV 插件", WorkshopApi.Ui.ToastType.Warning)
            }
        }
    }
}
