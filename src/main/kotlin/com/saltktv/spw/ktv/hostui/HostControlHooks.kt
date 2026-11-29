@file:OptIn(com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class)

package com.saltktv.spw.ktv.hostui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.State
import androidx.compose.runtime.currentComposer
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import com.xuncorp.spw.workshop.api.hook.ComposableHook
import com.xuncorp.spw.workshop.api.hook.MethodHook
import com.xuncorp.spw.workshop.api.hook.MethodHookParam
import com.xuncorp.spw.workshop.api.hook.UiHookCall
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/**
 * Replaces a host composable call site when [hidden] is true, and replays the exact original
 * composable cleanly when [hidden] is false so host controls and layout never lose state.
 */
internal class NativeControlHook(
    private val hidden: State<Boolean>,
    private val original: Method
) : ComposableHook() {

    @Composable
    override fun Content(call: UiHookCall) {
        if (!hidden.value) {
            renderOriginal(call, currentComposer)
        }
    }

    private fun renderOriginal(call: UiHookCall, composer: Composer) {
        val arguments = originalArguments(call.arguments, composer, original.parameterCount)
        try {
            original.invoke(call.thisObject, *arguments)
        } catch (failure: InvocationTargetException) {
            throw failure.targetException
        }
    }

    companion object {
        @JvmStatic
        fun originalArguments(business: List<Any?>, composer: Composer, count: Int): Array<Any?> {
            require(count > business.size + 1) { "Missing Compose changed masks: count=$count, business=${business.size}" }
            return Array(count) { index ->
                when {
                    index < business.size -> business[index]
                    index == business.size -> composer
                    else -> 0
                }
            }
        }
    }
}

/**
 * Replaces SPW's visible MainTitleBar with its native PlatformCaptionBarHitTest when embedded
 * KTV mode is active so dragging / double-clicking the top caption strip continues working.
 */
internal class NativeCaptionHook(
    private val hidden: State<Boolean>,
    original: Method,
    private val captionHitTest: Method
) : ComposableHook() {

    private val ordinary = NativeControlHook(hidden, original)

    @Composable
    override fun Content(call: UiHookCall) {
        if (!hidden.value) {
            ordinary.Content(call)
            return
        }
        val composer = currentComposer
        try {
            captionHitTest.invoke(null, Modifier, composer, 0, 0)
        } catch (failure: InvocationTargetException) {
            throw failure.targetException
        }
    }
}

/**
 * Disables SPW's outer glass lens / backdrop flag on playbackChromeAppearance() while hidden.
 */
internal class NativeGlassHook(
    private val hidden: State<Boolean>,
    private val backdropField: Field
) : MethodHook() {

    init {
        check(backdropField.type == Boolean::class.javaPrimitiveType) {
            "Expected boolean backdropEffectsEnabled field, got ${backdropField.type}"
        }
        backdropField.trySetAccessible()
    }

    override fun after(call: MethodHookParam) {
        if (!hidden.value || call.args.firstOrNull() != true || call.throwable != null) return
        val appearance = call.result ?: return
        backdropField.setBoolean(appearance, false)
    }
}

/**
 * Wraps the embedded KTV stage above SPW's MainSurface while blocking unconsumed pointer events
 * from bleeding down into hidden SPW controls or sidebar overlays underneath.
 */
@Composable
internal fun EmbeddedPointerBoundary(
    content: @Composable () -> Unit
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        event.changes.forEach { it.consume() }
                    }
                }
            }
    ) {
        content()
    }
}
