import com.xuncorp.spw.workshop.gradle.PluginPermission
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.net.URI
import java.security.MessageDigest
import java.util.HexFormat

plugins {
    id("java-library")
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.jetbrains.compose)
    alias(libs.plugins.compose.compiler)
    id("com.xuncorp.spw.workshop") version "0.1.0-dev23"
}

group = "com.saltktv.spw.ktv"
version = "1.2.6"

java {
    sourceCompatibility = JavaVersion.VERSION_25
    targetCompatibility = JavaVersion.VERSION_25
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
    }
}

kotlin {
    jvmToolchain(25)

    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_25)
        freeCompilerArgs.add("-jvm-default=no-compatibility")
    }
}

val onnxRuntimeFull = configurations.create("onnxRuntimeFull") {
    isTransitive = false
}

dependencies {
    compileOnly(kotlin("stdlib"))
    compileOnly(libs.spw.workshop.api) {
        isTransitive = false
    }
    compileOnly(libs.pf4j)
    compileOnly(libs.compose.desktop)
    compileOnly(libs.compose.foundation)
    compileOnly(libs.compose.ui)
    compileOnly(libs.kotlinx.coroutines.core)
    compileOnly(libs.kotlinx.coroutines.swing)

    compileOnly(libs.onnxruntime)
    onnxRuntimeFull(libs.onnxruntime)

    implementation(libs.zxing.core)

    testImplementation(libs.junit)
    testImplementation(kotlin("test-junit"))
    testImplementation(libs.spw.workshop.api) {
        isTransitive = false
    }
    testImplementation(libs.pf4j)
    testImplementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.compose.ui)
    testImplementation(libs.onnxruntime)
}

configurations.runtimeClasspath {
    // Host SPW already provides Kotlin stdlib, Coroutines, Skiko, Compose, JNA and Workshop API.
    exclude(group = "org.jetbrains.kotlin")
    exclude(group = "org.jetbrains.kotlinx")
    exclude(group = "org.jetbrains.skiko")
    exclude(group = "androidx.lifecycle")
    exclude(group = "org.jetbrains.androidx.lifecycle")
    exclude(group = "net.java.dev.jna")
    exclude(group = "org.pf4j")
    listOf("animation", "desktop", "foundation", "material", "material3", "runtime", "ui", "components")
        .forEach { component ->
            exclude(group = "org.jetbrains.compose.$component")
            exclude(group = "androidx.compose.$component")
        }
}

// Slim onnxruntime-1.22.0.jar from 139 MB down to ~5 MB by removing 357 MB .pdb debug symbols and non-win64 binaries.
val slimOnnxRuntimeJar = tasks.register<Jar>("slimOnnxRuntimeJar") {
    archiveBaseName.set("onnxruntime-win64")
    archiveVersion.set(libs.versions.onnxruntime.get())
    destinationDirectory.set(layout.buildDirectory.dir("intermediates/onnx"))
    from(onnxRuntimeFull.elements.map { files -> files.map { zipTree(it) } }) {
        exclude("**/*.pdb")
        exclude("ai/onnxruntime/native/linux-*/**")
        exclude("ai/onnxruntime/native/osx-*/**")
        exclude("ai/onnxruntime/native/win-arm64/**")
        exclude("ai/onnxruntime/native/win-x86/**")
    }
}

dependencies {
    runtimeOnly(files(slimOnnxRuntimeJar))
}

val mdxModelUrl = "https://github.com/TRvlvr/model_repo/releases/download/all_public_uvr_models/UVR-MDX-NET-Inst_HQ_3.onnx"
val mdxModelSha256 = "317554b07fe1ea5279a77f2b1520a41ea4b93432560c4ffd08792c30fddf9adc"
val mdxModelFile = layout.projectDirectory.file("model-cache/UVR-MDX-NET-Inst_HQ_3.onnx")

val downloadMdxModel = tasks.register("downloadMdxModel") {
    inputs.property("url", mdxModelUrl)
    inputs.property("sha256", mdxModelSha256)
    outputs.file(mdxModelFile)
    doLast {
        val target = mdxModelFile.asFile
        if (target.isFile) {
            val existingHash = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(target.readBytes())
            )
            if (existingHash == mdxModelSha256) return@doLast
        }
        target.parentFile.mkdirs()
        val conn = URI(mdxModelUrl).toURL().openConnection().apply {
            connectTimeout = 30_000
            readTimeout = 120_000
        }
        val bytes = conn.getInputStream().use { it.readAllBytes() }
        val actual = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(bytes)
        )
        check(actual == mdxModelSha256) { "Unexpected UVR-MDX-NET-Inst_HQ_3.onnx SHA-256: $actual" }
        target.writeBytes(bytes)
    }
}

tasks.processResources {
    dependsOn(downloadMdxModel)
    from(mdxModelFile) {
        into("models")
    }
}

configurations.testCompileOnly {
    extendsFrom(configurations.compileOnly.get())
}

spmod {
    PluginClass = "com.saltktv.spw.ktv.MainPlugin"
    PluginId = "com.saltktv.spw.ktv"
    PluginName = "SaltKTV 欢唱舞台"
    PluginDescription = "Salt Player for Windows 全功能 KTV 插件：原客户端左侧栏嵌入、内置 UVR MDX-Net AI 模型实时分离人声与伴奏、独立人声/伴奏/主音量调节、双行逐字歌词、拼音点歌台、麦克风打分与手机扫码点歌"
    PluginVersion = project.version.toString()
    PluginProvider = "YYGKD (SaltKTV)"
    PluginHasConfig = true
    PluginOpenSourceUrl = "https://github.com/YYGKD/salt-ktv-spw"
    PluginPermissions = listOf(
        PluginPermission.LIBRARY_READ,
        PluginPermission.KEY_BINDINGS,
        PluginPermission.CLASS_TRANSFORM
    )
}

tasks.withType<Test>().configureEach {
    jvmArgs("--enable-native-access=ALL-UNNAMED")
}
