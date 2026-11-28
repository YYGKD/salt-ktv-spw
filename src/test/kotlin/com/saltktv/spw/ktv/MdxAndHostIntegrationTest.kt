package com.saltktv.spw.ktv

import com.saltktv.spw.ktv.audio.MdxStft
import com.saltktv.spw.ktv.audio.MdxVocalSeparator
import com.saltktv.spw.ktv.hostui.HostUiDiscovery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class MdxAndHostIntegrationTest {

    @Test
    fun mdxStftReconstructsAudioCleanly() {
        val stft = MdxStft(nFft = 6144, hopLength = 1024, dimF = 3072)
        val dimT = 256
        val samples = 1024 * (dimT - 1) // 261,120
        val left = FloatArray(samples) { i -> (0.4 * sin(2.0 * PI * 440.0 * i / 44100.0)).toFloat() }
        val right = FloatArray(samples) { i -> (0.3 * sin(2.0 * PI * 880.0 * i / 44100.0)).toFloat() }
        val spec = FloatArray(4 * 3072 * dimT)
        val outL = FloatArray(samples)
        val outR = FloatArray(samples)

        stft.forward(left, right, samples, dimT, spec)
        stft.inverse(spec, dimT, outL, outR, samples)

        var sqErr = 0.0
        var count = 0
        for (i in 4096 until samples - 4096) {
            val dl = outL[i] - left[i]
            val dr = outR[i] - right[i]
            sqErr += dl * dl + dr * dr
            count += 2
        }
        val rmse = sqrt(sqErr / count)
        assertTrue("STFT roundtrip RMSE should be < 1e-3, was $rmse", rmse < 1e-3)
    }

    @Test
    fun mdxOnnxModelSeparatesChunkWithoutErrors() {
        val sep = MdxVocalSeparator.createOrNull().getOrThrow()
        sep.use { model ->
            val n = MdxVocalSeparator.CHUNK_SAMPLES
            val left = FloatArray(n) { i ->
                (0.25 * sin(2.0 * PI * 220.0 * i / 44100.0) + 0.25 * sin(2.0 * PI * 520.0 * i / 44100.0)).toFloat()
            }
            val right = FloatArray(n) { i ->
                (0.25 * sin(2.0 * PI * 220.0 * i / 44100.0) + 0.25 * sin(2.0 * PI * 520.0 * i / 44100.0)).toFloat()
            }
            val instL = FloatArray(n)
            val instR = FloatArray(n)
            model.separateChunk(left, right, instL, instR)

            var hasFiniteNonZero = false
            for (i in 4096 until n - 4096 step 64) {
                assertTrue("Output must be finite", instL[i].isFinite() && instR[i].isFinite())
                if (abs(instL[i]) > 1e-5f) hasFiniteNonZero = true
            }
            assertTrue("Expected separated output samples", hasFiniteNonZero)
        }
    }

    @Test
    fun hostUiDiscoveryFindsUniqueSidebarEntryTargetOnLocalSpw() {
        val spwJar = Path.of("D:\\Program Files (x86)\\Steam\\steamapps\\common\\Salt Player for Windows\\app\\ffmpeg-x64.dll")
        if (!Files.isRegularFile(spwJar)) return

        val targets = HostUiDiscovery.discover(spwJar)
        assertNotNull(targets.sidebar)
        assertEquals(11, targets.sidebar.control.parameters.size)
        assertTrue(targets.sidebar.routeGetter.returnDescriptor.contains("ScreenRoute"))

        // Verify AppConfig reflection methods & sidebar entry target against real SPW archive
        java.net.URLClassLoader(arrayOf(spwJar.toUri().toURL()), this::class.java.classLoader).use { loader ->
            val appConfigCls = Class.forName("com.xuncorp.voxzen.util.AppConfig", false, loader)
            assertEquals(Float::class.javaPrimitiveType, appConfigCls.getMethod("getVolume").returnType)
            assertEquals(String::class.java, appConfigCls.getMethod("getAudioOutputDeviceId").returnType)
        }

        java.net.URLClassLoader(arrayOf(spwJar.toUri().toURL()), ClassLoader.getPlatformClassLoader()).use { spwLoader ->
            val resolverCls = Class.forName("com.xuncorp.voxzen.workshop.hooks.\u052a", false, spwLoader)
            val resolverInst = resolverCls.getField("\u037f").get(null)
            val resolveComposable = resolverCls.getDeclaredMethod(
                "\u037f",
                String::class.java,
                String::class.java,
                String::class.java,
                List::class.java
            ).apply { trySetAccessible() }
            assertNotNull(
                resolveComposable.invoke(
                    resolverInst,
                    targets.sidebar.entry.target.className,
                    targets.sidebar.entry.target.name,
                    targets.sidebar.entry.callerClassName,
                    targets.sidebar.entry.target.parameters.dropLast(2)
                )
            )
        }
    }
}
