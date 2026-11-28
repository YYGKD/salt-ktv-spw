package com.saltktv.spw.ktv

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import com.saltktv.spw.ktv.audio.AccompanimentMode
import com.saltktv.spw.ktv.audio.BassNative
import com.saltktv.spw.ktv.audio.BassStagePlayer
import com.saltktv.spw.ktv.audio.MdxVocalSeparator
import com.saltktv.spw.ktv.audio.TrackAiStatus
import com.saltktv.spw.ktv.audio.WasapiCoreAudioMonitor
import com.saltktv.spw.ktv.remote.LanKtvServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.Path
import kotlin.math.PI
import kotlin.math.sin

class LanAndBassIntegrationTest {

    @Test
    fun lanHttpServerServesWebAppAndApiEndpoints() {
        val engine = KtvEngine()
        val server = LanKtvServer(engine)
        val port = 18977
        try {
            server.start(port)
            assertTrue(server.state.value.running)

            val htmlConn = URI("http://127.0.0.1:$port/").toURL().openConnection() as HttpURLConnection
            assertEquals(200, htmlConn.responseCode)
            val html = htmlConn.inputStream.bufferedReader().readText()
            assertTrue(html.contains("SaltKTV"))

            val stateConn = URI("http://127.0.0.1:$port/api/state").toURL().openConnection() as HttpURLConnection
            assertEquals(200, stateConn.responseCode)
            val json = stateConn.inputStream.bufferedReader().readText()
            assertTrue(json.contains("\"mode\":\"FOLLOW_SPW\""))
            assertTrue(json.contains("\"queueCount\":0"))
        } finally {
            server.close()
            engine.close()
        }
    }

    @Test
    fun bassNativeFfmLoadsSpwDllsAndProcessesPitchAndDspWhenSpwInstalled() {
        val resourcesDir = BassNative.findSpwResourcesDir() ?: return
        val wavFile = Files.createTempFile("saltktv-test", ".wav")
        try {
            writeStereoTestWav(wavFile, sampleRate = 44100, seconds = 1)
            BassStagePlayer().use { player ->
                assertTrue("Expected BassStagePlayer available with $resourcesDir", player.isAvailable)
                assertTrue("Expected bass_fx pitch shift supported", player.supportsPitchShift)

                val info = player.openTrack(wavFile, autoPlay = false)
                assertTrue("Duration should be > 800 ms, got ${info.durationMs}", info.durationMs >= 800L)
                player.setPitchSemitones(2f)
                player.setMixVolumes(master = 0.8f, accompaniment = 1.2f, vocal = 0.25f)
                val devices = player.listOutputDevices()
                assertTrue("Expected at least 1 BASS output device", devices.isNotEmpty())
                val resolvedOut = player.resolvedOutputDeviceInfo()
                assertTrue("Resolved default output should not be null", resolvedOut != null)

                val wasapi = player.wasapiNativeOrNull()
                assertTrue("Expected basswasapi.dll loaded cleanly", wasapi != null && wasapi.version() > 0)
                val wasapiDevs = wasapi!!.listDevices()
                assertTrue("Expected WASAPI devices", wasapiDevs.isNotEmpty())

                // Verify direct Windows CoreAudio COM shared event-driven monitor starts/closes cleanly
                WasapiCoreAudioMonitor.tryStart(resolvedOut?.driver) { seg, frames, chans ->
                    seg.reinterpret(frames.toLong() * chans * 4L).fill(0)
                }?.use { coreMon ->
                    assertTrue(coreMon.sampleRate >= 44100)
                    assertTrue(coreMon.channels >= 1)
                    assertTrue(coreMon.bufferFrames > 0)
                    Thread.sleep(60)
                }

                val firstHardware = devices.firstOrNull { !it.isDefault && it.index > 1 } ?: devices.first()
                player.switchOutputDevice(firstHardware.index)
                player.switchOutputDevice(-1)

                val bass = player.bassNativeOrNull()
                if (bass != null) {
                    val recDevices = bass.listRecordDevices()
                    // Verify native BASS recording + Ear-Return start/rebind/stop cleanly when mic exists
                    if (recDevices.isNotEmpty()) {
                        val engine = KtvEngine()
                        try {
                            engine.scorer.setMonitorEnabled(true)
                            Thread.sleep(150)
                            val st = engine.scoringState.value
                            assertTrue(
                                "Enabling ear-return should either start mic capture or report busy/unavailable error cleanly",
                                st.enabled || st.errorMessage != null
                            )
                            // Critical regression check: enabling Ear-Return MUST NOT pause or block stage playback!
                            val stageInfo = engine.stagePlayer.openTrack(wavFile, autoPlay = true)
                            assertTrue(stageInfo.durationMs >= 800L)
                            Thread.sleep(180)
                            assertTrue("Stage playback must stay playing while Ear-Return is active", engine.stagePlayer.isPlaying())
                            engine.stagePlayer.pause()
                            Thread.sleep(50)
                            engine.stagePlayer.play()
                            Thread.sleep(100)
                            assertTrue("Resuming playback with Ear-Return active must not immediately pause", engine.stagePlayer.isPlaying())

                            engine.switchOutputDevice(firstHardware.index)
                            engine.switchOutputDevice(-1)
                            engine.onLeaveKtvMode()
                            assertFalse("Leaving KTV mode must disable ear-return monitor", engine.scoringState.value.monitorEnabled)
                            assertFalse("Leaving KTV mode must stop microphone capture", engine.scoringState.value.enabled)
                        } finally {
                            engine.close()
                        }
                    }
                }

                // Verify preview playback & seek on saved WAV file
                val previewDur = player.startPreview(wavFile, startPositionMs = 150L)
                assertTrue("Preview duration should be > 800 ms, got $previewDur", previewDur >= 800L)
                assertTrue(player.isPreviewPlaying())
                val seeked = player.seekPreview(450L)
                assertEquals(450L, seeked)
                player.stopPreview()
                assertFalse(player.isPreviewPlaying())

                player.seekTo(200L)
                assertEquals(AccompanimentMode.AI_SEPARATED, player.accompanimentMode)
                assertEquals(0.8f, player.masterVolume, 0.01f)
                assertEquals(1.2f, player.accompanimentVolume, 0.01f)
                assertEquals(0.25f, player.vocalVolume, 0.01f)
                assertEquals(2f, player.pitchSemitones, 0.01f)
                player.stopAndReleaseStream()
            }
        } finally {
            Files.deleteIfExists(wavFile)
        }
    }

    @Test
    fun rapidSongSwitchingNeverRevertsUiOrLyricsToPreviousSong() {
        BassNative.findSpwResourcesDir() ?: return
        val dir = Files.createTempDirectory("saltktv-switch")
        val wavA = dir.resolve("songA.wav")
        val wavB = dir.resolve("songB.wav")
        val wavC = dir.resolve("songC.wav")
        val lrcA = dir.resolve("songA.lrc")
        val lrcB = dir.resolve("songB.lrc")
        val lrcC = dir.resolve("songC.lrc")
        try {
            writeStereoTestWav(wavA, sampleRate = 44100, seconds = 2)
            writeStereoTestWav(wavB, sampleRate = 44100, seconds = 2)
            writeStereoTestWav(wavC, sampleRate = 44100, seconds = 2)
            Files.writeString(lrcA, "[00:00.00]LYRIC_ALPHA\n[00:01.00]END_A\n")
            Files.writeString(lrcB, "[00:00.00]LYRIC_BETA\n[00:01.00]END_B\n")
            Files.writeString(lrcC, "[00:00.00]LYRIC_GAMMA\n[00:01.00]END_C\n")

            val itemA = MediaItem("Song A", "Artist", "Album", "Artist", wavA.toString(), id = "id-a", duration = 2000L)
            val itemB = MediaItem("Song B", "Artist", "Album", "Artist", wavB.toString(), id = "id-b", duration = 2000L)
            val itemC = MediaItem("Song C", "Artist", "Album", "Artist", wavC.toString(), id = "id-c", duration = 2000L)

            val engine = KtvEngine()
            try {
                engine.initializeFromHost()
                engine.setAiPreseparationEnabled(false)
                engine.orderSong(itemA)
                engine.orderSong(itemB)
                engine.orderSong(itemC)
                assertEquals(2, engine.queueManager.queue.value.size)

                // Rapidly skip from A -> B -> C without waiting for A/B decode or lyrics to settle
                engine.nextSong()
                engine.nextSong()

                val deadline = System.currentTimeMillis() + 6000L
                while (System.currentTimeMillis() < deadline) {
                    val st = engine.uiState.value
                    if (st.activeTrack?.path == wavC.toString() &&
                        st.lyrics.lines.firstOrNull()?.mainText == "LYRIC_GAMMA" &&
                        st.isPlaying
                    ) {
                        break
                    }
                    Thread.sleep(30)
                }

                // Wait an extra 350ms to ensure no late ticker or stale job clobbers state back to A/B
                Thread.sleep(350)
                val finalState = engine.uiState.value
                assertEquals(wavC.toString(), finalState.activeTrack?.path)
                assertEquals("LYRIC_GAMMA", finalState.lyrics.lines.firstOrNull()?.mainText)
                assertFalse(finalState.aiPreseparationEnabled)

                // Verify queued track state reports ON_DEMAND when pre-separation is turned off
                engine.orderSong(itemA)
                Thread.sleep(80)
                assertEquals(TrackAiStatus.ON_DEMAND, engine.preseparationState.value.trackStates[wavA.toString()])

                // Turning pre-separation back ON marks queued songs as QUEUED/PROCESSING/CACHED and pre-separates in order
                engine.setAiPreseparationEnabled(true)
                val sepDeadline = System.currentTimeMillis() + 12_000L
                while (System.currentTimeMillis() < sepDeadline) {
                    if (MdxVocalSeparator.hasCachedInstrumental(wavA)) break
                    Thread.sleep(100)
                }
                assertTrue("Queued song A should be pre-separated & cached", MdxVocalSeparator.hasCachedInstrumental(wavA))
            } finally {
                engine.close()
            }
        } finally {
            listOf(wavA, wavB, wavC).forEach { runCatching { Files.deleteIfExists(MdxVocalSeparator.stemCachePath(it)) } }
            dir.toFile().deleteRecursively()
        }
    }

    private fun writeStereoTestWav(path: Path, sampleRate: Int, seconds: Int) {
        val totalFrames = sampleRate * seconds
        val dataSize = totalFrames * 4
        val baos = ByteArrayOutputStream(44 + dataSize)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + dataSize)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1) // PCM
        header.putShort(2) // stereo
        header.putInt(sampleRate)
        header.putInt(sampleRate * 4)
        header.putShort(4)
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(dataSize)
        baos.write(header.array())

        val pcm = ByteBuffer.allocate(dataSize).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until totalFrames) {
            val sample = (sin(2.0 * PI * 440.0 * i / sampleRate) * 12000.0).toInt().toShort()
            pcm.putShort(sample)
            pcm.putShort(sample)
        }
        baos.write(pcm.array())
        Files.write(path, baos.toByteArray())
    }
}
