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
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.currentComposer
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
import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.ComposableHook
import com.xuncorp.spw.workshop.api.hook.HookHandle
import com.xuncorp.spw.workshop.api.hook.UiHookCall
import java.awt.EventQueue
import java.lang.invoke.MethodType
import java.lang.reflect.Method
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Integrates a native "KTV 欢唱" item directly into Salt Player for Windows' left sidebar
 * below "音乐库". Clicking it launches the dedicated standalone KTV stage window without
 * altering SPW's MiniPlayer, main navigation, or host layouts.
 */
class HostSidebarIntegration(
    private val onOpenKtvWindow: () -> Unit,
    private val onStatusReported: (String) -> Unit
) : AutoCloseable {

    private val stopped = AtomicBoolean(false)
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "SaltKTV-HostUiDiscovery").apply { isDaemon = true }
    }
    private val handles = ArrayList<HookHandle>()

    fun start() {
        if (!WorkshopApi.manager.isPermissionGranted(PluginPermission.CLASS_TRANSFORM)) {
            onStatusReported("未授予“类变换 (CLASS_TRANSFORM)”权限，已跳过左侧栏嵌入（仍可用 Ctrl+Alt+K 独立窗口）")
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
                        onStatusReported("已嵌入 SPW 左侧栏入口「KTV 欢唱」（点击弹出独立窗口）")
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

    private fun installHooks(bridge: PreparedBridge) {
        if (!WorkshopApi.manager.isPermissionGranted(PluginPermission.CLASS_TRANSFORM)) return
        val registrar = WorkshopApi.hookRegistrar

        // Inject "KTV 欢唱" right below "音乐库" in SPW's left sidebar
        val entrySite = bridge.targets.sidebar.entry
        handles += registrar.afterComposable(
            className = entrySite.target.className,
            methodName = entrySite.target.name,
            inClass = entrySite.callerClassName,
            parameterTypes = entrySite.target.parameters.dropLast(2),
            priority = 26,
            content = object : ComposableHook() {
                @Composable
                override fun Content(call: UiHookCall) {
                    val item = call.getArgument(0) ?: return
                    val routeName = bridge.routeGetter.invoke(item)?.javaClass?.name ?: return
                    if (routeName == "com.xuncorp.voxzen.ui.navigation.ScreenRoute\$MusicLibrary") {
                        val style = bridge.sidebarStyleLocal.current
                        val iconTint = remember(style) {
                            bridge.sidebarIconColor(style, active = false)
                        }
                        val modifier = Modifier
                            .semantics {
                                contentDescription = "KTV 欢唱"
                                selected = false
                            }
                            .clickable { onOpenKtvWindow() }
                        val icon: @Composable BoxScope.() -> Unit = {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                KtvSidebarMicIcon(color = iconTint)
                            }
                        }
                        bridge.sidebarRowMethod.invoke(
                            null,
                            "KTV 欢唱",
                            false,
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
    }

    private fun rollbackHandles() {
        handles.asReversed().forEach { h -> runCatching { h.close() } }
        handles.clear()
    }

    override fun close() {
        stopped.set(true)
        worker.shutdownNow()
        if (handles.isEmpty()) return
        if (EventQueue.isDispatchThread()) {
            rollbackHandles()
        } else {
            EventQueue.invokeLater { rollbackHandles() }
        }
    }

    private class PreparedBridge(
        val targets: HostKtvUiTargets,
        private val loader: ClassLoader
    ) {
        val sidebarRowMethod: Method = reflectMethod(targets.sidebar.control)
        val routeGetter: Method = reflectMethod(targets.sidebar.routeGetter)

        private val styleOwner = sidebarRowMethod.declaringClass
        private val styleType: Class<*> = styleOwner.declaredMethods.single {
            java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                it.parameterTypes.toList() == listOf(androidx.compose.runtime.Composer::class.java) &&
                !it.returnType.isPrimitive
        }.returnType

        @Suppress("UNCHECKED_CAST")
        val sidebarStyleLocal: ProvidableCompositionLocal<Any?> = styleOwner.declaredMethods.single {
            java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                it.parameterCount == 0 &&
                it.returnType == ProvidableCompositionLocal::class.java
        }.invoke(null) as ProvidableCompositionLocal<Any?>

        private val styleColor = styleType.declaredMethods.single {
            it.parameterTypes.toList() == listOf(Boolean::class.javaPrimitiveType) && it.returnType == Long::class.javaPrimitiveType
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

        private fun reflectMethod(key: HostMethodKey): Method {
            val mt = MethodType.fromMethodDescriptorString(key.descriptor, loader)
            return Class.forName(key.className, false, loader)
                .getDeclaredMethod(key.name, *mt.parameterArray())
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
