package com.saltktv.spw.ktv.hostui

import com.xuncorp.spw.workshop.api.WorkshopApi
import java.lang.classfile.ClassFile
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

data class HostSidebarTargets(
    val entry: HostSiteKey,
    val control: HostMethodKey,
    val routeGetter: HostMethodKey,
    val style: HostSiteKey
)

data class HostKtvUiTargets(
    val sidebar: HostSidebarTargets
)

/**
 * Structural bytecode discovery over SPW's host archive using JDK 25's built-in ClassFile API.
 * Locates only the left sidebar entry injection target so clicking "KTV 欢唱" launches the
 * standalone KTV window without modifying SPW's MiniPlayer or navigation surfaces.
 */
object HostUiDiscovery {

    private data class MethodBody(
        val method: HostMethodKey,
        val flags: Int,
        val calls: List<HostMethodKey>
    ) {
        val isStatic: Boolean get() = (flags and 0x0008) != 0
        val isPublic: Boolean get() = (flags and 0x0001) != 0
    }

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
        val cf = ClassFile.of()

        fun parseBytes(bytes: ByteArray) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException("Host discovery cancelled")
            val raw = String(bytes, StandardCharsets.ISO_8859_1)
            if (!raw.contains("androidx/compose/runtime/")) return

            val cm = cf.parse(bytes)
            val owner = cm.thisClass().asInternalName()
            for (mm in cm.methods()) {
                val calls = ArrayList<HostMethodKey>()
                mm.code().ifPresent { code ->
                    for (el in code) {
                        if (el is InvokeInstruction) {
                            calls += HostMethodKey(
                                el.owner().asInternalName(),
                                el.name().stringValue(),
                                el.type().stringValue()
                            )
                        }
                    }
                }
                bodies += MethodBody(
                    method = HostMethodKey(owner, mm.methodName().stringValue(), mm.methodType().stringValue()),
                    flags = mm.flags().flagsMask(),
                    calls = calls
                )
            }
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
        val styleProvider = unique(
            bodies.filter { it.method.owner == routeRow.method.owner }
                .flatMap { it.calls }
                .filter {
                    it.owner == "androidx/compose/runtime/CompositionLocalKt" &&
                        it.name == "CompositionLocalProvider" &&
                        it.descriptor == "(Landroidx/compose/runtime/ProvidedValue;Lkotlin/jvm/functions/Function2;Landroidx/compose/runtime/Composer;I)V"
                }
                .distinct(),
            "sidebar style provider"
        )
        val styleSite = HostSiteKey(styleProvider, routeRow.method.owner)
        val rowControl = unique(routeRow.calls.filter(::isSidebarRow).distinct(), "sidebar row control")

        return HostKtvUiTargets(
            sidebar = HostSidebarTargets(
                entry = entrySite,
                control = rowControl,
                routeGetter = routeGetter,
                style = styleSite
            )
        )
    }

    private fun <T> unique(matches: List<T>, role: String): T {
        check(matches.size == 1) { "$role: expected 1 match, found ${matches.size}" }
        return matches.single()
    }
}
