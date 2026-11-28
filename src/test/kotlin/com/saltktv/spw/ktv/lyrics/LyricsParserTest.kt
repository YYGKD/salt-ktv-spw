package com.saltktv.spw.ktv.lyrics

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsParserTest {

    @Test
    fun parsesTtmlWordTimingAndTranslationsAndDuets() {
        val ttml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <tt xmlns="http://www.w3.org/ns/ttml"
                xmlns:ttm="http://www.w3.org/ns/ttml#metadata"
                xmlns:itunes="http://music.apple.com/lyric-ttml-internal">
              <body>
                <div>
                  <p begin="00:10.000" end="00:14.000" ttm:agent="v1">
                    <span begin="00:10.000" end="00:11.500">素胚</span>
                    <span begin="00:11.500" end="00:14.000">勾勒</span>
                    <span ttm:role="x-translation">Blue and white porcelain</span>
                    <span ttm:role="x-roman">su pei gou le</span>
                  </p>
                  <p begin="00:15.000" end="00:18.000" ttm:agent="v2">
                    <span begin="00:15.000" end="00:18.000">出青花</span>
                  </p>
                </div>
              </body>
            </tt>
        """.trimIndent()

        val parsed = LyricsParser.parse(ttml, "ttml")
        assertTrue(parsed.hasWordTiming)
        assertEquals(2, parsed.lines.size)

        val line1 = parsed.lines[0]
        assertEquals("素胚勾勒", line1.mainText)
        assertEquals("Blue and white porcelain", line1.subText)
        assertEquals("su pei gou le", line1.romanText)
        assertEquals(DuetPart.PRIMARY, line1.duetPart)
        assertEquals(2, line1.words.size)
        assertEquals(10_000L, line1.words[0].startMs)
        assertEquals(11_500L, line1.words[0].endMs)

        val line2 = parsed.lines[1]
        assertEquals(DuetPart.SECONDARY, line2.duetPart)
        assertEquals(15_000L, line2.startMs)
    }

    @Test
    fun parsesEnhancedLrcAndStandardBilingualLrc() {
        val elrc = """
            [00:05.00]<00:05.00>天<00:05.50>青<00:06.00>色<00:07.00>等烟雨
            [00:10.00]而我在等你
            [00:10.00]And I am waiting for you
        """.trimIndent()

        val parsed = LyricsParser.parse(elrc)
        assertEquals(2, parsed.lines.size)
        assertTrue(parsed.lines[0].isWordTimed)
        assertEquals(4, parsed.lines[0].words.size)
        assertEquals("天", parsed.lines[0].words[0].text)
        assertEquals(5500L, parsed.lines[0].words[0].endMs)

        assertFalse(parsed.lines[1].isWordTimed)
        assertEquals("而我在等你", parsed.lines[1].mainText)
        assertEquals("And I am waiting for you", parsed.lines[1].subText)

        val trilingual = """
            [00:12.00]<00:12.00>Sakura<00:12.50>舞う
            [00:12.00]sakura mau
            [00:12.00]樱花飞舞
        """.trimIndent()
        val tri = LyricsParser.parse(trilingual)
        assertEquals(1, tri.lines.size)
        assertEquals("Sakura舞う", tri.lines[0].mainText)
        assertEquals("sakura mau", tri.lines[0].romanText)
        assertEquals("樱花飞舞", tri.lines[0].subText)
    }

    @Test
    fun convertsSpwLyricsLinesAndComputesCountdown() {
        val spwLines = listOf(
            PlaybackExtensionPoint.LyricsLine(
                startTime = 8_000L,
                endTime = 11_000L,
                lyricsCells = listOf(
                    PlaybackExtensionPoint.LyricsLine.Cell(8_000L, 9_500L, "Hello "),
                    PlaybackExtensionPoint.LyricsLine.Cell(9_500L, 11_000L, "World")
                ),
                pureMainText = "Hello World",
                pureSubText = "你好世界"
            ),
            PlaybackExtensionPoint.LyricsLine(
                startTime = 20_000L,
                endTime = 24_000L,
                lyricsCells = emptyList(),
                pureMainText = "Second line",
                pureSubText = null
            )
        )

        val converted = KaraokeLyrics.fromSpwLyricsLines(spwLines)
        assertTrue(converted.hasWordTiming)
        assertEquals(2, converted.lines.size)
        assertEquals(3, converted.countdownSecondsAt(5_200L))
        assertEquals(1, converted.countdownSecondsAt(7_400L))
        assertEquals(2, converted.countdownSecondsAt(18_500L))
        assertNull(converted.countdownSecondsAt(12_000L))
        assertNotNull(converted.lines[0].subText)
    }
}
