package com.saltktv.spw.ktv

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import com.saltktv.spw.ktv.audio.AccompanimentMatcher
import com.saltktv.spw.ktv.audio.KtvRecorder
import com.saltktv.spw.ktv.library.KtvQueueManager
import com.saltktv.spw.ktv.library.PinyinSearch
import com.saltktv.spw.ktv.lyrics.KaraokeLine
import com.saltktv.spw.ktv.lyrics.KaraokeLyrics
import com.saltktv.spw.ktv.remote.LanKtvServer
import com.saltktv.spw.ktv.remote.QrCodeGenerator
import com.saltktv.spw.ktv.scoring.ReferenceMelodyExtractor
import com.saltktv.spw.ktv.scoring.YinPitchDetector
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.foreign.Arena
import java.lang.foreign.ValueLayout
import java.nio.file.Files
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class AudioAndSearchTest {

    @Test
    fun ktvRecorderMixesMusicAndMicToValidStereoWavFile() {
        val frames = 24_000 // > 0.5s required threshold
        val micBuf = FloatArray(frames) { i -> (0.3 * sin(2.0 * PI * 440.0 * i / 44100.0)).toFloat() }
        val recorder = KtvRecorder()
        try {
            recorder.beginTake("测试歌曲", "测试歌手")
            recorder.pushMicSamples(micBuf, frames)

            Arena.ofConfined().use { arena ->
                val seg = arena.allocate(frames.toLong() * 8L, 8L)
                for (i in 0 until frames) {
                    val m = (0.25 * sin(2.0 * PI * 220.0 * i / 44100.0)).toFloat()
                    seg.set(ValueLayout.JAVA_FLOAT, (i * 2).toLong() * 4L, m)
                    seg.set(ValueLayout.JAVA_FLOAT, (i * 2 + 1).toLong() * 4L, m)
                }
                recorder.captureMixedFrameChunk(seg, frames)
            }

            val take = recorder.finishTake()
            assertNotNull("Expected finished RecordedTake", take)
            assertTrue(Files.isRegularFile(take!!.file))
            val wavBytes = Files.readAllBytes(take.file)
            assertEquals("RIFF", String(wavBytes, 0, 4, Charsets.US_ASCII))
            assertEquals("WAVE", String(wavBytes, 8, 4, Charsets.US_ASCII))
            assertEquals(44 + frames * 4, wavBytes.size)
        } finally {
            recorder.close()
        }
    }

    @Test
    fun yinDetectorIdentifiesMusicalPitchesAccurately() {
        val sampleRate = 22050
        val detector = YinPitchDetector(sampleRate = sampleRate, bufferSize = 1024)
        val samples = FloatArray(1024) { i ->
            (0.5 * sin(2.0 * PI * 440.0 * i / sampleRate)).toFloat()
        }
        val res = detector.detect(samples)
        assertNotNull(res)
        assertTrue(abs(res!!.frequencyHz - 440f) < 3.0f)
        assertTrue(abs(res.midiNote - 69.0f) < 0.15f)
        assertEquals(-1.0f, YinPitchDetector.octaveFoldedSemitoneDiff(80f, 69f), 0.01f)
    }

    @Test
    fun pinyinSearchMatchesChineseInitialsAndEnglishWords() {
        val tInit = PinyinSearch.toInitials("青花瓷")
        val aInit = PinyinSearch.toInitials("周杰伦")
        assertEquals("qhc", tInit)
        assertEquals("zjl", aInit)
        assertEquals("cyx", PinyinSearch.toInitials("陈奕迅"))
        assertTrue(PinyinSearch.matches("zjl qhc", "青花瓷", "周杰伦", "我很忙", tInit, aInit))
        assertTrue(PinyinSearch.matches("mh", "My Heart", "Celine", "", PinyinSearch.toInitials("My Heart"), "c"))
    }

    @Test
    fun accompanimentMatcherDetectsSiblingInstrumentalFile() {
        val dir = Files.createTempDirectory("ktv-match-test")
        try {
            val orig = Files.createFile(dir.resolve("青花瓷.flac"))
            val inst = Files.createFile(dir.resolve("青花瓷 (伴奏).flac"))
            val matched = AccompanimentMatcher.findPairedInstrumental(orig.toString())
            assertEquals(inst, matched)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun queueManagerSupportsOrderPinNextAndHistory() {
        val qm = KtvQueueManager()
        val s1 = MediaItem("Song A", "Artist 1", "Alb", "Artist 1", "a.flac", id = "1")
        val s2 = MediaItem("Song B", "Artist 2", "Alb", "Artist 2", "b.flac", id = "2")
        val s3 = MediaItem("Song C", "Artist 3", "Alb", "Artist 3", "c.flac", id = "3")

        val q1 = qm.enqueue(s1)
        val q2 = qm.enqueue(s2)
        val q3 = qm.insertNext(s3)
        assertEquals(listOf(q3.queueId, q1.queueId, q2.queueId), qm.queue.value.map { it.queueId })

        assertTrue(qm.moveToTop(q2.queueId))
        assertEquals(q2.queueId, qm.queue.value.first().queueId)

        val popped = qm.popNext()
        assertEquals("2", popped?.item?.id)
        assertEquals(2, qm.queue.value.size)
    }

    @Test
    fun qrGeneratorAndJsonParserWork() {
        val qr = QrCodeGenerator.encode("http://192.168.1.100:18668/")
        assertNotNull(qr)
        assertTrue(qr!!.size >= 21)

        val parsed = LanKtvServer.parseFlatJsonFields("""{"id":"abc-1","next":true,"queueId":42}""")
        assertEquals("abc-1", parsed["id"])
        assertEquals("true", parsed["next"])
        assertEquals("42", parsed["queueId"])
    }

    @Test
    fun referenceMelodyExtractorReadsIsolatedVocalInsteadOfAccompaniment() = runBlocking {
        // 1.5s stereo 44.1kHz:
        // [0.0s..0.5s]: Accompaniment only (220 Hz)
        // [0.5s..1.2s]: Accompaniment (220 Hz loud) + Lead Vocal (440 Hz -> MIDI 69)
        // [1.2s..1.5s]: Accompaniment only (220 Hz)
        val totalFrames = (44100 * 1.5).toInt()
        val orig = ShortArray(totalFrames * 2)
        val inst = ShortArray(totalFrames * 2)
        for (i in 0 until totalFrames) {
            val acc = 0.55 * sin(2.0 * PI * 220.0 * i / 44100.0)
            val voc = if (i in 22050 until 52920) 0.25 * sin(2.0 * PI * 440.0 * i / 44100.0) else 0.0
            val iSample = (acc * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            val oSample = ((acc + voc) * 32767.0).toInt().coerceIn(-32768, 32767).toShort()
            inst[i * 2] = iSample
            inst[i * 2 + 1] = iSample
            orig[i * 2] = oSample
            orig[i * 2 + 1] = oSample
        }
        val lyrics = KaraokeLyrics(
            lines = listOf(KaraokeLine(startMs = 500L, endMs = 1200L, words = emptyList(), mainText = "唱这一句")),
            source = "lrc",
            hasWordTiming = false
        )
        val track = ReferenceMelodyExtractor.extractFromStems(orig, inst, blockReady = null, lyrics = lyrics)
        assertTrue(track.fromIsolatedVocals)
        // Accompaniment intro at 200ms must NOT show accompaniment pitch
        assertEquals(null, track.targetMidiAt(200L, 0f))
        // Singing segment at 850ms must extract 440 Hz vocal (MIDI ~69), NOT 220 Hz accompaniment (MIDI 57)
        val singingMidi = track.targetMidiAt(850L, 0f)
        assertNotNull("Expected pure vocal pitch around 850ms", singingMidi)
        assertTrue("Expected vocal MIDI ~69, got $singingMidi", abs(singingMidi!! - 69f) < 0.6f)
        // Octave folding snaps 1 octave low (MIDI 57) cleanly onto target 69
        assertEquals(69f, YinPitchDetector.foldToNearestOctave(57f, 69f), 0.05f)
    }

    @Test
    fun ktvRecorderBurstMusicAndSteadyMicProducesGlitchFreeContinuousAudio() {
        val totalFrames = 44_100 // 1 full second
        val recorder = KtvRecorder()
        try {
            recorder.beginTake("防卡顿电流测试", "歌手")
            Arena.ofConfined().use { arena ->
                val burstFrames = 2048
                val seg = arena.allocate(burstFrames.toLong() * 8L, 8L)
                var musicPos = 0
                var micPos = 0
                val micChunk = FloatArray(144)

                // Simulate BASS pre-filling initial 4410-frame (100ms) buffer before audio hits speakers,
                // then interleaved irregular 2048-frame music bursts with steady 144-frame WASAPI mic pushes.
                while (musicPos < totalFrames || micPos < totalFrames) {
                    if (musicPos < totalFrames) {
                        val n = minOf(burstFrames, totalFrames - musicPos)
                        for (i in 0 until n) {
                            val m = (0.35 * sin(2.0 * PI * 220.0 * (musicPos + i) / 44100.0)).toFloat()
                            seg.set(ValueLayout.JAVA_FLOAT, (i * 2).toLong() * 4L, m)
                            seg.set(ValueLayout.JAVA_FLOAT, (i * 2 + 1).toLong() * 4L, m)
                        }
                        recorder.captureMixedFrameChunk(seg, n, leadFrames = 4410)
                        musicPos += n
                    }
                    if (musicPos >= 4410 || musicPos >= totalFrames) {
                        repeat(15) {
                            if (micPos < totalFrames) {
                                val m = minOf(144, totalFrames - micPos)
                                for (i in 0 until m) {
                                    micChunk[i] = (0.4 * sin(2.0 * PI * 440.0 * (micPos + i) / 44100.0)).toFloat()
                                }
                                recorder.pushMicSamples(micChunk, m)
                                micPos += m
                            }
                        }
                    }
                }
            }
            val take = recorder.finishTake()
            assertNotNull(take)
            val wav = Files.readAllBytes(take!!.file)
            assertEquals(44 + totalFrames * 4, wav.size)
            // Verify zero mid-take zero-dropouts or sample discontinuities in the mixed recording
            val bb = java.nio.ByteBuffer.wrap(wav, 44, wav.size - 44).slice().order(java.nio.ByteOrder.LITTLE_ENDIAN)
            var maxJump = 0
            var prev = bb.getShort(0).toInt()
            for (i in 1 until totalFrames) {
                val cur = bb.getShort(i * 4).toInt()
                val jump = abs(cur - prev)
                if (jump > maxJump) maxJump = jump
                prev = cur
            }
            assertTrue("Expected smooth continuous mixed waveform without crackle jumps, maxJump=$maxJump", maxJump < 2500)
        } finally {
            recorder.close()
        }
    }

    @Test
    fun mainPluginDeleteAndStopNeverCrashWhenClassLoaderAlreadyClosed() {
        val ctx = com.xuncorp.spw.workshop.api.PluginContext(
            pluginId = "com.saltktv.spw.ktv",
            pluginVersion = "1.2.5",
            pluginPath = ".",
            spwVersion = "1.19.3",
            spwChannel = com.xuncorp.spw.workshop.api.Channel.Steam
        )
        val mainCls = MainPlugin::class.java
        val jarDir = mainCls.protectionDomain.codeSource.location
        // Load MainPlugin in an isolated URLClassLoader, close it (simulating PF4J deletePlugin -> unloadPlugin
        // closing PluginClassLoader BEFORE calling Plugin.delete()), then invoke stop() and delete() -> zero crash!
        val parentFiltered = object : ClassLoader(this::class.java.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name.startsWith("com.saltktv.spw.ktv.")) {
                    throw ClassNotFoundException(name)
                }
                return super.loadClass(name, resolve)
            }
        }
        java.net.URLClassLoader(arrayOf(jarDir), parentFiltered).use { pluginLoader ->
            val loadedPluginCls = Class.forName("com.saltktv.spw.ktv.MainPlugin", false, pluginLoader)
            val inst = loadedPluginCls.getConstructor(com.xuncorp.spw.workshop.api.PluginContext::class.java).newInstance(ctx)
            pluginLoader.close() // Simulate PF4J unloadPlugin closing PluginClassLoader before Plugin.delete()
            loadedPluginCls.getMethod("stop").invoke(inst)
            loadedPluginCls.getMethod("delete").invoke(inst)
        }
    }

    @Test
    fun nativeControlHookOriginalArgumentsPreservesBusinessAndZeroesMasks() {
        val fakeComposer = java.lang.reflect.Proxy.newProxyInstance(
            androidx.compose.runtime.Composer::class.java.classLoader,
            arrayOf(androidx.compose.runtime.Composer::class.java)
        ) { _, method, _ ->
            when (method.returnType) {
                Boolean::class.javaPrimitiveType -> false
                Int::class.javaPrimitiveType -> 0
                Long::class.javaPrimitiveType -> 0L
                else -> null
            }
        } as androidx.compose.runtime.Composer

        val args2Masks = com.saltktv.spw.ktv.hostui.NativeControlHook.originalArguments(
            business = listOf("t", true, "mv", "mod"),
            composer = fakeComposer,
            count = 7
        )
        assertEquals(7, args2Masks.size)
        assertEquals("t", args2Masks[0])
        assertEquals(true, args2Masks[1])
        assertEquals("mod", args2Masks[3])
        assertTrue(args2Masks[4] === fakeComposer)
        assertEquals(0, args2Masks[5])
        assertEquals(0, args2Masks[6])
    }
}
