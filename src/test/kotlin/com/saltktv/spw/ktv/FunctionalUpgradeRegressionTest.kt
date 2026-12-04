package com.saltktv.spw.ktv

import com.saltktv.spw.ktv.audio.AccompanimentMatcher
import com.saltktv.spw.ktv.audio.AccompanimentMode
import com.saltktv.spw.ktv.hostui.HostUiDiscovery
import com.saltktv.spw.ktv.library.KtvQueueManager
import com.saltktv.spw.ktv.library.PinyinSearch
import com.saltktv.spw.ktv.library.SongPrefsStore
import com.saltktv.spw.ktv.library.SongScoreSummary
import com.saltktv.spw.ktv.lyrics.DuetPart
import com.saltktv.spw.ktv.lyrics.LyricsParser
import com.saltktv.spw.ktv.remote.LanKtvServer
import com.saltktv.spw.ktv.scoring.YinPitchDetector
import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

class FunctionalUpgradeRegressionTest {

    @Test
    fun ttmlPreservesInterSpanSpacesAndHandlesMalformedXmlGracefully() {
        val ttml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
              <head>
                <metadata>
                  <ttm:agent xml:id="v1" type="person"/>
                  <ttm:agent xml:id="v2000" type="group"/>
                </metadata>
              </head>
              <body>
                <div>
                  <p begin="00:01.000" end="00:03.000" ttm:agent="v2000">
                    <span begin="00:01.000" end="00:01.800">Hello</span> <span begin="00:01.900" end="00:02.900">world</span>
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()
        val parsed = LyricsParser.parse(ttml, "ttml")
        assertEquals(1, parsed.lines.size)
        val line = parsed.lines[0]
        assertEquals(DuetPart.DEFAULT, line.duetPart)
        assertEquals("Hello world", line.words.joinToString("") { it.text })

        // Malformed TTML must not throw out of LyricsParser.parse
        val broken = LyricsParser.parse("<tt><body><p begin='00:01.000'>unclosed", "ttml")
        assertTrue(broken.lines.isEmpty())
    }

    @Test
    fun elrcSplQrcAndInterludeSkipWorkCleanly() {
        // eLRC prefix before first inline <...> tag must not be dropped
        val elrc = "[00:10.00]Hello <00:10.50>world<00:11.20>\n[00:12.00]Next\n"
        val parsedElrc = LyricsParser.parse(elrc, "elrc")
        assertEquals(2, parsedElrc.lines.size)
        assertEquals("Hello ", parsedElrc.lines[0].words.first().text)
        assertEquals(10_000L, parsedElrc.lines[0].words.first().startMs)

        // SPL without trailing closing timestamp must not crush final char to 50ms
        val spl = "[00:10.00]我[00:10.50]爱[00:11.00]你\n[00:14.00]下一句\n"
        val parsedSpl = LyricsParser.parse(spl, "spl")
        val lastWord = parsedSpl.lines[0].words.last()
        assertEquals("你", lastWord.text)
        assertTrue("Expected final SPL char duration > 300ms, got ${lastWord.durationMs}", lastWord.durationMs > 300L)

        // XML-wrapped QRC + parentheses inside lyrics
        val xmlQrc = """<?xml version="1.0" encoding="utf-8"?><QrcInfos><LyricInfo><Lyric_1 LyricContent="[1000,3000]Love (live)(1000,1500) you(2500,500)"/></LyricInfo></QrcInfos>"""
        val parsedQrc = LyricsParser.parse(xmlQrc, "qrc")
        assertEquals(1, parsedQrc.lines.size)
        assertTrue(parsedQrc.lines[0].mainText.contains("Love (live)"))

        // LRC empty timestamp interlude marker bounds previous line -> enables countdown & skipIntroOrInterlude
        val lrc = "[00:12.00]第一句\n[00:15.00]\n[00:30.00]第二句\n"
        val parsedLrc = LyricsParser.parse(lrc, "lrc")
        assertEquals(2, parsedLrc.lines.size)
        assertEquals(15_000L, parsedLrc.lines[0].endMs)
        assertEquals(12_000L, parsedLrc.nextSingingLineStartMs(1_000L))
        assertEquals(30_000L, parsedLrc.nextSingingLineStartMs(16_000L))
        assertNull(parsedLrc.nextSingingLineStartMs(13_000L)) // currently singing line 0
    }

    @Test
    fun pinyinSearchSupportsTraditionalPolyphonicAndArtistTitleOrder() {
        fun match(q: String, title: String, artist: String): Boolean =
            PinyinSearch.matches(q, title, artist, "", PinyinSearch.toInitials(title), PinyinSearch.toInitials(artist))

        assertTrue(match("cyx", "富士山下", "陳奕迅"))
        assertTrue(match("dzq", "光年之外", "鄧紫棋"))
        assertTrue(match("zjl", "青花瓷", "周杰倫"))
        assertTrue(match("zjlqhc", "青花瓷", "周杰伦"))
        assertTrue(match("qhczjl", "青花瓷", "周杰伦"))
        assertTrue(match("yy", "我的音乐", "歌手"))
        assertTrue(match("cx", "重新出发", "歌手"))
    }

    @Test
    fun accompanimentMatcherRespectsWordBoundariesAndNewKeywords() {
        val dir = Files.createTempDirectory("saltktv-acc-test")
        try {
            val orig = dir.resolve("晴天.flac")
            val falseMatch = dir.resolve("晴天2 (伴奏).flac")
            val trueMatch = dir.resolve("晴天 (纯音乐).wav")
            Files.write(orig, ByteArray(16))
            Files.write(falseMatch, ByteArray(16))
            AccompanimentMatcher.clearCache()

            // Must NOT falsely match "晴天2 (伴奏).flac"
            assertNull(AccompanimentMatcher.findPairedInstrumental(orig.toString()))

            Files.write(trueMatch, ByteArray(16))
            AccompanimentMatcher.clearCache()
            assertEquals(trueMatch, AccompanimentMatcher.findPairedInstrumental(orig.toString()))
        } finally {
            AccompanimentMatcher.clearCache()
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun lanServerUnescapeJsonPortConfigAndNewEndpointsWork() {
        val parsed = LanKtvServer.parseFlatJsonFields("""{"id":"C:\\Users\\new\\test\\readme.mp3","by":"小明\u266A"}""")
        assertEquals("""C:\Users\new\test\readme.mp3""", parsed["id"])
        assertEquals("小明♪", parsed["by"])

        val engine = KtvEngine()
        val server = LanKtvServer(engine)
        try {
            // Configured port must apply even when not started yet
            server.setConfiguredPort(18988)
            assertEquals(18988, server.state.value.port)
            server.start(server.state.value.port)

            val stateConn = URI("http://127.0.0.1:18988/api/state").toURL().openConnection() as HttpURLConnection
            assertEquals(200, stateConn.responseCode)
            val stateJson = stateConn.inputStream.bufferedReader().readText()
            assertTrue(stateJson.contains("\"canSkipIntro\":"))
            assertTrue(stateJson.contains("\"lyricsOffsetMs\":0"))

            val histConn = URI("http://127.0.0.1:18988/api/history").toURL().openConnection() as HttpURLConnection
            assertEquals(200, histConn.responseCode)
            assertTrue(histConn.inputStream.bufferedReader().readText().contains("\"items\":[]"))

            val clearConn = (URI("http://127.0.0.1:18988/api/queue/clear").toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                OutputStreamWriter(outputStream, StandardCharsets.UTF_8).use { it.write("{}") }
            }
            assertEquals(200, clearConn.responseCode)
        } finally {
            server.close()
            engine.close()
        }
    }

    @Test
    fun queuePersistenceAndSongPrefsStoreRoundTripCleanly() {
        val dir = Files.createTempDirectory("saltktv-persist-test")
        try {
            val itemA = MediaItem("晴天", "周杰伦", "叶惠美", "周杰伦", "/music/qt.flac", id = "id-qt", duration = 269_000L)
            val itemB = MediaItem("稻香", "周杰伦", "魔杰座", "周杰伦", "/music/dx.flac", id = "id-dx", duration = 223_000L)

            val qm1 = KtvQueueManager()
            val qA = qm1.enqueue(itemA, "小红")
            val qB = qm1.enqueue(itemB, "小明")
            qm1.moveDown(qA.queueId)
            assertEquals(itemB.path, qm1.queue.value.first().item.path)
            qm1.recordFinished(itemA, SongScoreSummary(95, "SSS", 94, 96, 18, 24))
            val qFile = dir.resolve("queue_state.json")
            qm1.saveTo(qFile)

            val qm2 = KtvQueueManager()
            qm2.loadFrom(qFile) { id, _ ->
                when (id) {
                    "id-qt" -> itemA
                    "id-dx" -> itemB
                    else -> null
                }
            }
            assertEquals(2, qm2.queue.value.size)
            assertEquals("小明", qm2.queue.value[0].requestedBy)
            assertEquals(1, qm2.history.value.size)
            assertEquals(95, qm2.history.value[0].score?.finalScore)
            val popped = qm2.popByQueueId(qm2.queue.value[1].queueId)
            assertNotNull(popped)
            assertEquals(itemA.path, popped!!.item.path)

            // SongPrefsStore round-trip
            val store1 = SongPrefsStore(dir)
            store1.updateSongPref("/music/qt.flac") { it.copy(pitchSemitones = -2f, lyricsOffsetMs = 300L, vocalMode = "GUIDE") }
            store1.updateRuntimeAudioPrefs { it.copy(micGain = 2.1f, reverbLevel = 0.45f, recordingSyncOffsetMs = -40L) }

            val store2 = SongPrefsStore(dir)
            val pref = store2.getSongPref("/music/qt.flac")
            assertNotNull(pref)
            assertEquals(-2f, pref!!.pitchSemitones, 0.01f)
            assertEquals(300L, pref.lyricsOffsetMs)
            assertEquals("GUIDE", pref.vocalMode)
            val rt = store2.getRuntimeAudioPrefs()
            assertEquals(2.1f, rt.micGain, 0.01f)
            assertEquals(0.45f, rt.reverbLevel, 0.01f)
            assertEquals(-40L, rt.recordingSyncOffsetMs)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun yinPitchDetectorCapsOctaveFoldingToOneOctave() {
        // Exact 1 octave (+12) folds to 0 semitone diff
        assertEquals(0f, YinPitchDetector.octaveFoldedSemitoneDiff(72f, 60f), 0.01f)
        // 2 octaves (+24) must NOT fold all the way to 0 (capped to +/-1 octave -> diff = +12)
        assertEquals(12f, YinPitchDetector.octaveFoldedSemitoneDiff(84f, 60f), 0.01f)
        assertEquals(-12f, YinPitchDetector.octaveFoldedSemitoneDiff(36f, 60f), 0.01f)
        assertFalse(YinPitchDetector.octaveFoldedSemitoneDiff(84f, 60f) < 6f)
    }

    @Test
    fun pitchAndMixAdjustmentsInPausedStandbyNeverAutoPlay() {
        val dir = Files.createTempDirectory("saltktv-paused-handoff-test")
        try {
            val wavPath = dir.resolve("standby_test.wav")
            writeValidStereoWav(wavPath, durationSeconds = 1)
            val item = MediaItem(
                title = "Standby Test",
                artist = "Tester",
                album = "Album",
                albumArtist = "Tester",
                path = wavPath.toString(),
                id = "id-standby",
                duration = 1_000L
            )

            val engine1 = KtvEngine()
            try {
                engine1.onHostIsPlayingChanged(false)
                engine1.onHostBeforeLoadLyrics(item)
                waitUntil(2_000L) { engine1.uiState.value.activeTrack?.path == wavPath.toString() }
                assertEquals(KtvEngineMode.FOLLOW_SPW, engine1.uiState.value.mode)
                assertFalse(engine1.uiState.value.isPlaying)

                engine1.setPitchSemitones(2f)
                if (engine1.stagePlayer.isAvailable) {
                    waitUntil(2_000L) {
                        engine1.stagePlayer.hasActiveStream() ||
                            engine1.uiState.value.statusHint?.startsWith("打开音频失败") == true
                    }
                    Thread.sleep(100L)
                }
                assertFalse(engine1.uiState.value.isPlaying)
                assertFalse(engine1.stagePlayer.isPlaying())
                assertEquals(2f, engine1.uiState.value.pitchSemitones, 0.01f)
            } finally {
                engine1.close()
            }

            val engine2 = KtvEngine()
            try {
                engine2.onHostIsPlayingChanged(false)
                engine2.onHostBeforeLoadLyrics(item)
                waitUntil(2_000L) { engine2.uiState.value.activeTrack?.path == wavPath.toString() }
                assertFalse(engine2.uiState.value.isPlaying)

                engine2.setAccompanimentMode(AccompanimentMode.AI_SEPARATED)
                if (engine2.stagePlayer.isAvailable) {
                    waitUntil(2_000L) {
                        engine2.stagePlayer.hasActiveStream() ||
                            engine2.uiState.value.statusHint?.startsWith("正在加载") == false
                    }
                    Thread.sleep(100L)
                }
                assertFalse(engine2.uiState.value.isPlaying)
                assertFalse(engine2.stagePlayer.isPlaying())
                assertEquals(AccompanimentMode.AI_SEPARATED, engine2.uiState.value.accompanimentMode)
                assertEquals(0f, engine2.uiState.value.vocalVolume, 0.01f)
            } finally {
                engine2.close()
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    private fun waitUntil(timeoutMs: Long, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(20L)
        }
    }

    private fun writeValidStereoWav(path: Path, durationSeconds: Int) {
        val sampleRate = 44_100
        val channels = 2
        val bitsPerSample = 16
        val blockAlign = channels * (bitsPerSample / 8)
        val byteRate = sampleRate * blockAlign
        val dataSize = sampleRate * durationSeconds * blockAlign
        val buf = ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(StandardCharsets.US_ASCII))
        buf.putInt(36 + dataSize)
        buf.put("WAVE".toByteArray(StandardCharsets.US_ASCII))
        buf.put("fmt ".toByteArray(StandardCharsets.US_ASCII))
        buf.putInt(16)
        buf.putShort(1.toShort())
        buf.putShort(channels.toShort())
        buf.putInt(sampleRate)
        buf.putInt(byteRate)
        buf.putShort(blockAlign.toShort())
        buf.putShort(bitsPerSample.toShort())
        buf.put("data".toByteArray(StandardCharsets.US_ASCII))
        buf.putInt(dataSize)
        Files.write(path, buf.array())
    }

    @Test
    fun hostUiDiscoverySupportsSpw120VarargAndLegacySingleCompositionLocalProvider() {
        val singleDesc = "(Landroidx/compose/runtime/ProvidedValue;Lkotlin/jvm/functions/Function2;Landroidx/compose/runtime/Composer;I)V"
        val varargDesc = "([Landroidx/compose/runtime/ProvidedValue;Lkotlin/jvm/functions/Function2;Landroidx/compose/runtime/Composer;I)V"
        for (providerDesc in listOf(singleDesc, varargDesc)) {
            val dir = Files.createTempDirectory("saltktv-spw120-disc")
            try {
                val cf = java.lang.classfile.ClassFile.of(java.lang.classfile.ClassFile.StackMapsOption.DROP_STACK_MAPS)
                val sidebarOwner = java.lang.constant.ClassDesc.of("test.host.SidebarKt")
                val rowOwner = java.lang.constant.ClassDesc.of("test.host.SidebarRowKt")
                val itemOwner = java.lang.constant.ClassDesc.of("test.host.RouteItem")
                val lazyCallerOwner = java.lang.constant.ClassDesc.of("test.host.SidebarLazyCaller")
                val rowDesc = java.lang.constant.MethodTypeDesc.ofDescriptor(
                    "(Ljava/lang/String;ZLandroidx/compose/ui/Modifier;ZLandroidx/compose/ui/Modifier;Landroidx/compose/ui/graphics/Color;Ltest/host/Metrics;Lkotlin/jvm/functions/Function3;Landroidx/compose/runtime/Composer;II)V"
                )
                val routeRowDesc = java.lang.constant.MethodTypeDesc.ofDescriptor(
                    "(Ltest/host/RouteItem;Landroidx/compose/runtime/Composer;I)V"
                )

                val rowBytes = cf.build(rowOwner) { cb ->
                    cb.withMethodBody("row", rowDesc, java.lang.classfile.ClassFile.ACC_PUBLIC or java.lang.classfile.ClassFile.ACC_STATIC) { cob ->
                        cob.return_()
                    }
                }
                val sidebarBytes = cf.build(sidebarOwner) { cb ->
                    cb.withMethodBody(
                        "Sidebar",
                        java.lang.constant.MethodTypeDesc.ofDescriptor("(Landroidx/compose/runtime/Composer;I)V"),
                        java.lang.classfile.ClassFile.ACC_PUBLIC or java.lang.classfile.ClassFile.ACC_STATIC
                    ) { cob ->
                        cob.invokestatic(
                            java.lang.constant.ClassDesc.of("androidx.compose.runtime.CompositionLocalKt"),
                            "CompositionLocalProvider",
                            java.lang.constant.MethodTypeDesc.ofDescriptor(providerDesc)
                        )
                        cob.return_()
                    }
                    cb.withMethodBody("routeRow", routeRowDesc, java.lang.classfile.ClassFile.ACC_PRIVATE or java.lang.classfile.ClassFile.ACC_STATIC) { cob ->
                        cob.invokevirtual(
                            itemOwner,
                            "getRoute",
                            java.lang.constant.MethodTypeDesc.ofDescriptor("()Lcom/xuncorp/voxzen/ui/navigation/ScreenRoute;")
                        )
                        cob.invokestatic(
                            java.lang.constant.ClassDesc.of("org.jetbrains.compose.resources.StringResourcesKt"),
                            "stringResource",
                            java.lang.constant.MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;Landroidx/compose/runtime/Composer;I)Ljava/lang/String;")
                        )
                        cob.invokestatic(rowOwner, "row", rowDesc)
                        cob.return_()
                    }
                    cb.withMethodBody("accessRouteRow", routeRowDesc, java.lang.classfile.ClassFile.ACC_PUBLIC or java.lang.classfile.ClassFile.ACC_STATIC) { cob ->
                        cob.invokestatic(sidebarOwner, "routeRow", routeRowDesc)
                        cob.return_()
                    }
                }
                val lazyCallerBytes = cf.build(lazyCallerOwner) { cb ->
                    cb.withMethodBody(
                        "invoke",
                        java.lang.constant.MethodTypeDesc.ofDescriptor("(Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"),
                        java.lang.classfile.ClassFile.ACC_PUBLIC
                    ) { cob ->
                        cob.invokestatic(sidebarOwner, "accessRouteRow", routeRowDesc)
                        cob.aconst_null()
                        cob.areturn()
                    }
                }

                Files.createDirectories(dir.resolve("test/host"))
                Files.write(dir.resolve("test/host/SidebarRowKt.class"), rowBytes)
                Files.write(dir.resolve("test/host/SidebarKt.class"), sidebarBytes)
                Files.write(dir.resolve("test/host/SidebarLazyCaller.class"), lazyCallerBytes)

                val targets = HostUiDiscovery.discover(dir)
                assertEquals("test/host/SidebarKt", targets.sidebar.entry.target.owner)
                assertEquals("accessRouteRow", targets.sidebar.entry.target.name)
                assertEquals("test/host/SidebarLazyCaller", targets.sidebar.entry.callerOwner)
                assertEquals("test/host/SidebarRowKt", targets.sidebar.control.owner)
                assertEquals("getRoute", targets.sidebar.routeGetter.name)
                assertEquals(providerDesc, targets.sidebar.style.target.descriptor)
            } finally {
                dir.toFile().deleteRecursively()
            }
        }
    }
}
