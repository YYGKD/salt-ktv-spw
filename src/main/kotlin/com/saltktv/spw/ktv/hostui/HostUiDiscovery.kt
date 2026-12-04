package com.saltktv.spw.ktv.hostui

import com.xuncorp.spw.workshop.api.WorkshopApi
import java.lang.classfile.AnnotationValue
import java.lang.classfile.Attributes
import java.lang.classfile.ClassFile
import java.lang.classfile.ClassModel
import java.lang.classfile.instruction.ConstantInstruction
import java.lang.classfile.instruction.FieldInstruction
import java.lang.classfile.instruction.InvokeInstruction
import java.lang.constant.MethodTypeDesc
import java.net.JarURLConnection
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarFile

data class HostMethodKey(
    val owner: String,
    val name: String,
    val descriptor: String
) {
    val className: String get() = owner.replace('/', '.')
    val parameters: List<String> by lazy {
        MethodTypeDesc.ofDescriptor(descriptor).parameterList().map { toJvmBinaryName(it.descriptorString()) }
    }
    val beforeComposerParameters: List<String> by lazy {
        val raw = parameters
        val composerIdx = raw.indexOf("androidx.compose.runtime.Composer")
        if (composerIdx >= 0) raw.subList(0, composerIdx) else raw
    }
    val returnDescriptor: String get() = MethodTypeDesc.ofDescriptor(descriptor).returnType().descriptorString()

    companion object {
        fun toJvmBinaryName(desc: String): String = when (desc) {
            "Z" -> "boolean"
            "B" -> "byte"
            "C" -> "char"
            "S" -> "short"
            "I" -> "int"
            "J" -> "long"
            "F" -> "float"
            "D" -> "double"
            "V" -> "void"
            else -> if (desc.startsWith("L") && desc.endsWith(";")) {
                desc.substring(1, desc.length - 1).replace('/', '.')
            } else {
                desc.replace('/', '.')
            }
        }
    }
}

data class HostSiteKey(
    val target: HostMethodKey,
    val callerOwner: String
) {
    val callerClassName: String get() = callerOwner.replace('/', '.')
}

data class HostFieldKey(
    val owner: String,
    val name: String,
    val descriptor: String
) {
    val className: String get() = owner.replace('/', '.')
}

data class HostSidebarTargets(
    val entry: HostSiteKey,
    val control: HostMethodKey,
    val routeGetter: HostMethodKey,
    val style: HostSiteKey
)

data class HostEmbeddedUiTargets(
    val mainSurfaceSite: HostSiteKey,
    val miniPlayerSite: HostSiteKey,
    val miniSurfaceGlassSite: HostSiteKey,
    val playbackChromeMethod: HostMethodKey,
    val backdropEffectsField: HostFieldKey,
    val mainTitleBarSite: HostSiteKey,
    val captionHitTest: HostMethodKey,
    val captionFrameSite: HostSiteKey
)

data class HostKtvUiTargets(
    val sidebar: HostSidebarTargets,
    val embedded: HostEmbeddedUiTargets? = null
)

/**
 * Structural bytecode discovery over SPW's host archive using JDK 25's built-in ClassFile API.
 * Locates both the native left-sidebar "KTV 欢唱" entry and the R8-resilient outer composable/method
 * sites for embedding KTV inside SPW's main window while cleanly hiding MiniPlayer, glass backing,
 * and titlebar controls (matching spw-immersive-playback's architecture).
 */
object HostUiDiscovery {

    private data class MethodBody(
        val method: HostMethodKey,
        val flags: Int,
        val calls: List<HostMethodKey>,
        val stringConstants: List<String>,
        val fieldReads: List<HostFieldKey>
    ) {
        val isStatic: Boolean get() = (flags and 0x0008) != 0
        val isPublic: Boolean get() = (flags and 0x0001) != 0
    }

    private data class ClassInfo(
        val owner: String,
        val metadataKind: Int,
        val metadataTokens: Set<String>,
        val fields: List<HostFieldKey>,
        val methods: List<MethodBody>
    )

    fun locateHostSource(): Path {
        val hostClass = WorkshopApi.instance.javaClass
        val location = hostClass.protectionDomain?.codeSource?.location
        if (location?.protocol == "file") {
            return Path.of(location.toURI())
        }
        val resName = hostClass.name.replace('.', '/') + ".class"
        val res = hostClass.getResource("/$resName")
        if (res?.protocol == "jar") {
            val conn = res.openConnection() as JarURLConnection
            conn.useCaches = false
            val archive = conn.jarFileURL
            if (archive.protocol == "file") return Path.of(archive.toURI())
        }
        error("Unable to locate SPW host archive for ${hostClass.name}")
    }

    fun discover(hostArchive: Path): HostKtvUiTargets {
        val bodies = ArrayList<MethodBody>(40_000)
        val classes = ArrayList<ClassInfo>(12_000)
        val cf = ClassFile.of()

        fun parseBytes(bytes: ByteArray) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("Host discovery cancelled")
            val raw = String(bytes, StandardCharsets.ISO_8859_1)
            val relevant = raw.contains("androidx/compose/runtime/") ||
                raw.contains("playbackChromeAppearance") ||
                raw.contains("backdropEffectsEnabled") ||
                raw.contains("WindowsSaltWindowFrame")
            if (!relevant) return

            val cm = cf.parse(bytes)
            val owner = cm.thisClass().asInternalName()
            val (metaKind, metaTokens) = extractMetadata(cm)
            val classFields = cm.fields().map { f ->
                HostFieldKey(owner, f.fieldName().stringValue(), f.fieldType().stringValue())
            }
            val classMethods = ArrayList<MethodBody>(cm.methods().size)
            for (mm in cm.methods()) {
                val calls = ArrayList<HostMethodKey>()
                val strings = ArrayList<String>()
                val fieldReads = ArrayList<HostFieldKey>()
                mm.code().ifPresent { code ->
                    for (el in code) {
                        when (el) {
                            is InvokeInstruction -> {
                                calls += HostMethodKey(
                                    el.owner().asInternalName(),
                                    el.name().stringValue(),
                                    el.type().stringValue()
                                )
                            }
                            is ConstantInstruction -> {
                                val v: Any = el.constantValue()
                                if (v is String) strings += v
                            }
                            is FieldInstruction -> {
                                fieldReads += HostFieldKey(
                                    el.owner().asInternalName(),
                                    el.name().stringValue(),
                                    el.type().stringValue()
                                )
                            }
                            else -> Unit
                        }
                    }
                }
                val body = MethodBody(
                    method = HostMethodKey(owner, mm.methodName().stringValue(), mm.methodType().stringValue()),
                    flags = mm.flags().flagsMask(),
                    calls = calls,
                    stringConstants = strings,
                    fieldReads = fieldReads
                )
                bodies += body
                classMethods += body
            }
            classes += ClassInfo(owner, metaKind, metaTokens, classFields, classMethods)
        }

        if (Files.isDirectory(hostArchive)) {
            Files.walk(hostArchive).use { stream ->
                stream.filter { it.toString().endsWith(".class") }.forEach {
                    parseBytes(Files.readAllBytes(it))
                }
            }
        } else {
            JarFile(hostArchive.toFile()).use { jar ->
                val entries = jar.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (!entry.isDirectory && entry.name.endsWith(".class") && !entry.name.startsWith("META-INF/")) {
                        jar.getInputStream(entry).use { parseBytes(it.readBytes()) }
                    }
                }
            }
        }

        val sidebar = discoverSidebar(bodies)
        val embedded = runCatching { discoverEmbeddedUi(bodies, classes) }.getOrNull()

        return HostKtvUiTargets(
            sidebar = sidebar,
            embedded = embedded
        )
    }

    private fun discoverSidebar(bodies: List<MethodBody>): HostSidebarTargets {
        val byMethod = bodies.associateBy { it.method }

        fun isSidebarRow(m: HostMethodKey): Boolean {
            val mtd = runCatching { MethodTypeDesc.ofDescriptor(m.descriptor) }.getOrNull() ?: return false
            if (mtd.parameterCount() != 11 || mtd.returnType().descriptorString() != "V") return false
            val p = mtd.parameterList()
            val ok = p[0].descriptorString() == "Ljava/lang/String;" &&
                p[1].descriptorString() == "Z" &&
                p[2].descriptorString() == "Landroidx/compose/ui/Modifier;" &&
                p[3].descriptorString() == "Z" &&
                p[4].descriptorString() == "Landroidx/compose/ui/Modifier;" &&
                p[7].descriptorString() == "Lkotlin/jvm/functions/Function3;" &&
                p[8].descriptorString() == "Landroidx/compose/runtime/Composer;" &&
                p[9].descriptorString() == "I" &&
                p[10].descriptorString() == "I"
            return ok && byMethod[m]?.isStatic == true
        }

        val routeRow = unique(
            bodies.filter { b ->
                b.isStatic &&
                    b.method.descriptor.endsWith(";Landroidx/compose/runtime/Composer;I)V") &&
                    MethodTypeDesc.ofDescriptor(b.method.descriptor).parameterCount() == 3 &&
                    b.calls.any(::isSidebarRow) &&
                    b.calls.any {
                        it.owner == "org/jetbrains/compose/resources/StringResourcesKt" && it.name == "stringResource"
                    }
            },
            "sidebar route row"
        )
        val param0Owner = MethodTypeDesc.ofDescriptor(routeRow.method.descriptor)
            .parameterType(0).descriptorString().removePrefix("L").removeSuffix(";")
        val routeGetter = unique(
            routeRow.calls.filter { it.owner == param0Owner && it.descriptor.startsWith("()L") }.distinct(),
            "sidebar route getter"
        )
        val accessor = unique(
            bodies.filter { b ->
                b.isStatic &&
                    b.isPublic &&
                    b.method.owner == routeRow.method.owner &&
                    b.method.descriptor == routeRow.method.descriptor &&
                    routeRow.method in b.calls
            },
            "sidebar route accessor"
        )
        val lazyCaller = unique(
            bodies.filter { b ->
                b.method.owner != accessor.method.owner &&
                    accessor.method in b.calls &&
                    b.method.descriptor == "(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"
            }.map { it.method.owner }.distinct(),
            "sidebar lazy-item caller"
        )
        val entrySite = HostSiteKey(accessor.method, lazyCaller)
        val styleProviders = bodies.filter { it.method.owner == routeRow.method.owner }
            .flatMap { it.calls }
            .filter {
                it.owner == "androidx/compose/runtime/CompositionLocalKt" &&
                    it.name == "CompositionLocalProvider" &&
                    (it.descriptor == "(Landroidx/compose/runtime/ProvidedValue;Lkotlin/jvm/functions/Function2;Landroidx/compose/runtime/Composer;I)V" ||
                        it.descriptor == "([Landroidx/compose/runtime/ProvidedValue;Lkotlin/jvm/functions/Function2;Landroidx/compose/runtime/Composer;I)V")
            }
            .distinct()
        check(styleProviders.isNotEmpty()) { "sidebar style provider: expected at least 1 match, found 0" }
        val styleProvider = styleProviders.first()
        val styleSite = HostSiteKey(styleProvider, routeRow.method.owner)
        val rowControl = unique(routeRow.calls.filter(::isSidebarRow).distinct(), "sidebar row control")

        return HostSidebarTargets(
            entry = entrySite,
            control = rowControl,
            routeGetter = routeGetter,
            style = styleSite
        )
    }

    private fun discoverEmbeddedUi(
        bodies: List<MethodBody>,
        classes: List<ClassInfo>
    ): HostEmbeddedUiTargets {
        fun facadeClass(vararg requiredTokens: String): ClassInfo {
            val hits = classes.filter { c ->
                (c.metadataKind == 2 || c.metadataKind == 5) &&
                    requiredTokens.all { it in c.metadataTokens }
            }
            return unique(hits, "facade ${requiredTokens.joinToString()}")
        }

        fun traceComposable(semantic: String, paramCount: Int, firstParamDesc: String? = null): MethodBody {
            val prefix = "$semantic ("
            val hits = bodies.filter { b ->
                b.method.returnDescriptor == "V" &&
                    MethodTypeDesc.ofDescriptor(b.method.descriptor).parameterCount() == paramCount &&
                    (firstParamDesc == null || MethodTypeDesc.ofDescriptor(b.method.descriptor).parameterType(0).descriptorString() == firstParamDesc) &&
                    b.stringConstants.any { s -> s.startsWith(prefix) || s.contains(".$prefix") }
            }
            return unique(hits, "composable $semantic/$paramCount")
        }

        fun uniqueCallerOwner(target: HostMethodKey, role: String): String {
            val callers = bodies.filter { b ->
                b.method.owner != target.owner &&
                    !b.method.owner.startsWith(target.owner + "$") &&
                    target in b.calls
            }.map { it.method.owner }.distinct()
            return unique(callers, "caller of $role")
        }

        fun requireCalledIn(target: HostMethodKey, callerOwner: String, role: String): HostSiteKey {
            val callerClasses = classes.filter { it.owner == callerOwner }
            val count = callerClasses.flatMap { it.methods }.sumOf { m -> m.calls.count { it == target } }
            check(count >= 1) { "missing call from $callerOwner to $role (${target.className}.${target.name})" }
            return HostSiteKey(target, callerOwner)
        }

        // 1. MainSurface (5 params: PlaybackChromeVisibilityState, boolean, MusicVideoPlaybackUiState, Composer, int)
        val mainSurface = traceComposable("com.xuncorp.voxzen.ui.main.surface.MainSurface", 5)
        val mainSurfaceSite = HostSiteKey(mainSurface.method, uniqueCallerOwner(mainSurface.method, "MainSurface"))

        // 2. MainTitleBar (7 params) + PlatformCaptionBarHitTest (4 params, param0 = Modifier)
        val mainTitleBar = traceComposable("com.xuncorp.voxzen.ui.main.titlebar.MainTitleBar", 7)
        val mainTitleBarSite = HostSiteKey(mainTitleBar.method, uniqueCallerOwner(mainTitleBar.method, "MainTitleBar"))
        val captionHitTest = traceComposable(
            "com.xuncorp.voxzen.ui.main.titlebar.PlatformCaptionBarHitTest",
            4,
            "Landroidx/compose/ui/Modifier;"
        )

        // 3. ChangeSaltThemeIsDark(boolean, Function2, Composer, int)
        val themeFacade = facadeClass("ChangeSaltThemeIsDark")
        val themeMethod = unique(
            themeFacade.methods.filter { m ->
                m.method.descriptor == "(ZLkotlin/jvm/functions/Function2;Landroidx/compose/runtime/Composer;I)V"
            },
            "ChangeSaltThemeIsDark"
        )

        // 4. MiniPlayer capsule content (ChangeSaltThemeIsDark inside MiniPlayer / miniPlayerCapsuleSurface)
        val miniPlayerFacade = facadeClass("MiniPlayer", "miniPlayerCapsuleSurface")
        val miniPlayerSite = requireCalledIn(themeMethod.method, miniPlayerFacade.owner, "MiniPlayer ChangeSaltThemeIsDark")

        // 5. MiniPlayer blur backdrop Box (BoxKt.Box(Modifier, Composer, int) inside MainSurface / PlayerSurfaceGlass)
        val mainSurfaceFacade = facadeClass("MainSurface", "PlayerSurfaceGlass")
        val boxMethod = HostMethodKey(
            owner = "androidx/compose/foundation/layout/BoxKt",
            name = "Box",
            descriptor = "(Landroidx/compose/ui/Modifier;Landroidx/compose/runtime/Composer;I)V"
        )
        val miniSurfaceGlassSite = requireCalledIn(boxMethod, mainSurfaceFacade.owner, "PlayerSurfaceGlass Box")

        // 6. playbackChromeAppearance(boolean, boolean) -> PlaybackChromeAppearance.backdropEffectsEnabled
        val chromeFacade = facadeClass("playbackChromeAppearance")
        val chromeMethod = unique(
            chromeFacade.methods.filter { m ->
                m.isStatic &&
                    m.method.descriptor.startsWith("(ZZ)L")
            },
            "playbackChromeAppearance"
        )
        val appearanceInternal = chromeMethod.method.returnDescriptor.removePrefix("L").removeSuffix(";")
        val appearanceClass = unique(classes.filter { it.owner == appearanceInternal }, "PlaybackChromeAppearance")
        check("backdropEffectsEnabled" in appearanceClass.metadataTokens) {
            "PlaybackChromeAppearance missing backdropEffectsEnabled metadata"
        }
        val backdropField = unique(
            appearanceClass.fields.filter { it.descriptor == "Z" },
            "PlaybackChromeAppearance.backdropEffectsEnabled"
        )

        // 7. WindowsSaltWindowFrame caption buttons (ChangeSaltThemeIsDark inside WindowsSaltWindowFrame)
        val windowFrameFacade = facadeClass("WindowsSaltWindowFrame")
        val captionFrameSite = requireCalledIn(themeMethod.method, windowFrameFacade.owner, "WindowsSaltWindowFrame ChangeSaltThemeIsDark")

        return HostEmbeddedUiTargets(
            mainSurfaceSite = mainSurfaceSite,
            miniPlayerSite = miniPlayerSite,
            miniSurfaceGlassSite = miniSurfaceGlassSite,
            playbackChromeMethod = chromeMethod.method,
            backdropEffectsField = backdropField,
            mainTitleBarSite = mainTitleBarSite,
            captionHitTest = captionHitTest.method,
            captionFrameSite = captionFrameSite
        )
    }

    private fun extractMetadata(cm: ClassModel): Pair<Int, Set<String>> {
        val attr = cm.findAttribute(Attributes.runtimeVisibleAnnotations()).orElse(null) ?: return -1 to emptySet()
        for (ann in attr.annotations()) {
            if (!ann.className().equalsString("Lkotlin/Metadata;")) continue
            var k = -1
            val tokens = HashSet<String>()
            for (el in ann.elements()) {
                when (el.name().stringValue()) {
                    "k" -> k = (el.value() as? AnnotationValue.OfInt)?.intValue() ?: -1
                    "d2" -> {
                        val arr = el.value() as? AnnotationValue.OfArray ?: continue
                        for (item in arr.values()) {
                            val s = (item as? AnnotationValue.OfString)?.stringValue()
                            if (!s.isNullOrEmpty()) tokens += s
                        }
                    }
                }
            }
            return k to tokens
        }
        return -1 to emptySet()
    }

    private fun <T> unique(matches: List<T>, role: String): T {
        check(matches.size == 1) { "$role: expected 1 match, found ${matches.size}" }
        return matches.single()
    }
}
