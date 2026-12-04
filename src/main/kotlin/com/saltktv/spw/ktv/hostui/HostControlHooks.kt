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
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import com.xuncorp.spw.workshop.api.hook.ComposableHook
import com.xuncorp.spw.workshop.api.hook.MethodHook
import com.xuncorp.spw.workshop.api.hook.MethodHookParam
import com.xuncorp.spw.workshop.api.hook.UiHookCall
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Modifier as JavaModifier

/**
 * Replaces a host composable call site when [hidden] is true, and replays the exact original
 * composable cleanly when [hidden] is false so host controls and layout never lose state.
 */
internal class NativeControlHook(
    private val hidden: State<Boolean>,
    private val original: Method
) : ComposableHook() {

    private val isStatic: Boolean = JavaModifier.isStatic(original.modifiers)

    init {
        original.trySetAccessible()
        val paramTypes = original.parameterTypes
        val composerIdx = paramTypes.indexOfFirst { Composer::class.java.isAssignableFrom(it) }
        require(composerIdx >= 0 && composerIdx + 1 < paramTypes.size) {
            "Expected Compose method with Composer + \$changed parameters: $original"
        }
        for (i in (composerIdx + 1) until paramTypes.size) {
            require(paramTypes[i] == Int::class.javaPrimitiveType) {
                "Expected int mask parameter at index $i in $original, got ${paramTypes[i]}"
            }
        }
    }

    @Composable
    override fun Content(call: UiHookCall) {
        if (!hidden.value) {
            renderOriginal(call, currentComposer)
        }
    }

    private fun renderOriginal(call: UiHookCall, composer: Composer) {
        if (!isStatic && call.thisObject == null) return
        val arguments = originalArguments(
            rawArgs = call.arguments,
            composer = composer,
            original = original,
            namedDefaultLookup = { defaultIndex ->
                val name = if (defaultIndex == 0) "\$default" else "\$default$defaultIndex"
                runCatching { (call.getArgument(name) as? Number)?.toInt() }.getOrNull()
            }
        )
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

        @JvmStatic
        fun originalArguments(
            rawArgs: List<Any?>,
            composer: Composer,
            original: Method,
            namedDefaultLookup: ((Int) -> Int?)? = null
        ): Array<Any?> {
            val paramTypes = original.parameterTypes
            val count = paramTypes.size
            val composerIdx = paramTypes.indexOfFirst { Composer::class.java.isAssignableFrom(it) }
            require(composerIdx >= 0 && composerIdx + 1 < count) {
                "Missing Compose Composer/\$changed signature on ${original.declaringClass.name}.${original.name}"
            }

            val trackedParams = composerIdx + if (JavaModifier.isStatic(original.modifiers)) 0 else 1
            val expectedChanged = if (trackedParams == 0) 1 else (trackedParams - 1) / 10 + 1
            val trailingMasks = count - (composerIdx + 1)
            val changedCount = expectedChanged.coerceAtMost(trailingMasks)
            val defaultCount = (trailingMasks - changedCount).coerceAtLeast(0)

            val hasBusinessOnly = rawArgs.size == composerIdx
            val hasBusinessPlusDefault = defaultCount > 0 && rawArgs.size == composerIdx + defaultCount
            val hasFullArgs = rawArgs.size == count
            require(hasBusinessOnly || hasBusinessPlusDefault || hasFullArgs) {
                "Composable hook arity mismatch for ${original.declaringClass.name}.${original.name}: " +
                    "got ${rawArgs.size} args, expected $composerIdx (business)" +
                    (if (defaultCount > 0) ", ${composerIdx + defaultCount} (business+\$default)" else "") +
                    ", or $count (full)"
            }

            val inferredDefaultMasks = IntArray(defaultCount)
            val out = arrayOfNulls<Any?>(count)

            for (i in 0 until composerIdx) {
                val supplied = rawArgs[i]
                val expectedType = paramTypes[i]
                if (supplied == null && expectedType.isPrimitive) {
                    out[i] = defaultPrimitiveValue(expectedType)
                    val maskSlot = i / 32
                    if (maskSlot < defaultCount) {
                        inferredDefaultMasks[maskSlot] = inferredDefaultMasks[maskSlot] or (1 shl (i % 32))
                    }
                } else {
                    out[i] = supplied
                }
            }

            out[composerIdx] = composer

            val changedStart = composerIdx + 1
            for (c in 0 until changedCount) {
                out[changedStart + c] = 0
            }

            val defaultStart = changedStart + changedCount
            for (d in 0 until defaultCount) {
                val mask = when {
                    hasBusinessPlusDefault -> (rawArgs[composerIdx + d] as? Number)?.toInt() ?: inferredDefaultMasks[d]
                    hasFullArgs -> (rawArgs[defaultStart + d] as? Number)?.toInt() ?: inferredDefaultMasks[d]
                    else -> namedDefaultLookup?.invoke(d) ?: inferredDefaultMasks[d]
                }
                out[defaultStart + d] = mask
            }

            return out
        }

        private fun defaultPrimitiveValue(type: Class<*>): Any = when (type) {
            Boolean::class.javaPrimitiveType -> false
            Int::class.javaPrimitiveType -> 0
            Long::class.javaPrimitiveType -> 0L
            Float::class.javaPrimitiveType -> 0f
            Double::class.javaPrimitiveType -> 0.0
            Byte::class.javaPrimitiveType -> 0.toByte()
            Short::class.javaPrimitiveType -> 0.toShort()
            Char::class.javaPrimitiveType -> '\u0000'
            else -> 0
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
 * Disables SPW's outer glass lens / backdrop flag on playbackChromeAppearance() while hidden,
 * and restores the original field value when leaving hidden/embedded mode so cached or memoized
 * PlaybackChromeAppearance instances are never permanently mutated.
 */
internal class NativeGlassHook(
    private val hidden: State<Boolean>,
    private val backdropField: Field
) : MethodHook() {

    private val lock = Any()
    private val refQueue = ReferenceQueue<Any>()
    private val originalValues = HashMap<IdentityWeakKey, Boolean>()

    init {
        check(backdropField.type == Boolean::class.javaPrimitiveType) {
            "Expected boolean backdropEffectsEnabled field, got ${backdropField.type}"
        }
        backdropField.trySetAccessible()
    }

    override fun after(call: MethodHookParam) {
        if (call.throwable != null) return
        val appearance = call.result ?: return
        if (!backdropField.declaringClass.isInstance(appearance)) return

        synchronized(lock) {
            expungeStaleRefsLocked()
            val lookupKey = IdentityWeakKey(appearance)
            if (hidden.value) {
                if (call.args.firstOrNull() != true) return
                if (!originalValues.containsKey(lookupKey)) {
                    val original = backdropField.getBoolean(appearance)
                    originalValues[IdentityWeakKey(appearance, refQueue)] = original
                }
                backdropField.setBoolean(appearance, false)
            } else {
                val original = originalValues.remove(lookupKey)
                if (original != null) {
                    backdropField.setBoolean(appearance, original)
                }
            }
        }
    }

    fun restoreAll() {
        synchronized(lock) {
            expungeStaleRefsLocked()
            for ((key, original) in originalValues) {
                val instance = key.get() ?: continue
                runCatching { backdropField.setBoolean(instance, original) }
            }
            originalValues.clear()
        }
    }

    private fun expungeStaleRefsLocked() {
        while (true) {
            val stale = refQueue.poll() as? IdentityWeakKey ?: break
            originalValues.remove(stale)
        }
    }

    private class IdentityWeakKey(
        referent: Any,
        queue: ReferenceQueue<Any>? = null
    ) : WeakReference<Any>(referent, queue) {
        private val identityHash: Int = System.identityHashCode(referent)

        override fun hashCode(): Int = identityHash

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is IdentityWeakKey) return false
            if (identityHash != other.identityHash) return false
            val a = get()
            val b = other.get()
            return a != null && a === b
        }
    }
}

/**
 * Wraps the embedded KTV stage above SPW's MainSurface while blocking unconsumed pointer events
 * from bleeding down into hidden SPW controls or sidebar overlays underneath.
 *
 * Important for Compose 1.13+ (SPW 1.20.0+):
 * - Sibling blocking against MainSurface underneath is already handled by having a pointerInput
 *   node on this overlay Box (sharePointerInputWithSiblings defaults to false).
 * - Never consume PointerEventPass.Final (which runs top-down, parent before child) or Move
 *   events: Compose 1.13's ClickableNode checks checkForCancellation() during Final and cancels
 *   any in-flight click (such as after desktop requestFocus-on-click) if any non-down change is
 *   consumed.
 * - Consuming only unconsumed Press/Release/Scroll during PointerEventPass.Main (bottom-up,
 *   after all children) keeps ancestors isolated without cancelling child clicks or drags.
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
                        val event = awaitPointerEvent(PointerEventPass.Main)
                        when (event.type) {
                            PointerEventType.Press,
                            PointerEventType.Release,
                            PointerEventType.Scroll -> {
                                event.changes.forEach { change ->
                                    if (!change.isConsumed) {
                                        change.consume()
                                    }
                                }
                            }
                            else -> Unit
                        }
                    }
                }
            }
    ) {
        content()
    }
}
