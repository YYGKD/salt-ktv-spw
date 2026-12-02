package com.saltktv.spw.ktv.lyrics

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint

enum class DuetPart {
    DEFAULT,
    PRIMARY,
    SECONDARY
}

data class KaraokeWord(
    val startMs: Long,
    val endMs: Long,
    val text: String
) {
    val durationMs: Long
        get() = (endMs - startMs).coerceAtLeast(1L)
}

data class KaraokeLine(
    val startMs: Long,
    val endMs: Long,
    val words: List<KaraokeWord>,
    val mainText: String,
    val subText: String? = null,
    val romanText: String? = null,
    val duetPart: DuetPart = DuetPart.DEFAULT,
    val isWordTimed: Boolean = false
) {
    val durationMs: Long
        get() = (endMs - startMs).coerceAtLeast(1L)
}

data class KaraokeLyrics(
    val lines: List<KaraokeLine>,
    val source: String,
    val hasWordTiming: Boolean
) {
    fun activeLineIndexAt(positionMs: Long): Int {
        if (lines.isEmpty()) return -1
        var candidate = -1
        for (i in lines.indices) {
            val line = lines[i]
            if (positionMs >= line.startMs) {
                candidate = i
            } else {
                break
            }
        }
        return candidate
    }

    /**
     * Returns seconds remaining (3, 2, 1) when there is a long instrumental intro or interlude
     * right before the upcoming line.
     */
    fun countdownSecondsAt(positionMs: Long): Int? {
        if (lines.isEmpty()) return null
        val nextIndex = lines.indexOfFirst { it.startMs > positionMs }
        if (nextIndex < 0) return null
        val nextLine = lines[nextIndex]
        val prevEnd = if (nextIndex == 0) 0L else lines[nextIndex - 1].endMs
        val gap = nextLine.startMs - prevEnd
        if (gap < 4000L && nextIndex > 0) return null
        if (nextIndex == 0 && nextLine.startMs < 3500L) return null
        val remainingMs = nextLine.startMs - positionMs
        return when (remainingMs) {
            in 2001L..3000L -> 3
            in 1001L..2000L -> 2
            in 1L..1000L -> 1
            else -> null
        }
    }

    fun isNearSingingLine(positionMs: Long, paddingMs: Long = 220L): Boolean {
        if (lines.isEmpty()) return true
        for (line in lines) {
            if (positionMs in (line.startMs - paddingMs)..(line.endMs + paddingMs)) return true
            if (line.startMs - paddingMs > positionMs) break
        }
        return false
    }

    /**
     * Returns the [startMs] of the next upcoming singing line when we are currently in a
     * long instrumental intro/interlude (more than 6s before the next line) and are NOT
     * inside an active line's singing window. Used to offer "skip intro/interlude".
     */
    fun nextSingingLineStartMs(positionMs: Long): Long? {
        if (lines.isEmpty()) return null
        val next = lines.firstOrNull { it.startMs > positionMs } ?: return null
        val current = lines.lastOrNull { it.startMs <= positionMs }
        if (current != null && positionMs <= current.endMs + 400L) return null
        return if (next.startMs - positionMs > 6000L) next.startMs else null
    }

    companion object {
        val EMPTY = KaraokeLyrics(emptyList(), "none", false)

        fun fromSpwLyricsLines(rawLines: List<PlaybackExtensionPoint.LyricsLine>): KaraokeLyrics {
            if (rawLines.isEmpty()) return EMPTY
            val sorted = rawLines.sortedBy { it.startTime }
            val result = ArrayList<KaraokeLine>(sorted.size)
            var lastNonBlankIndex = -1
            for (i in sorted.indices) {
                val cur = sorted[i]
                // Blank timestamped host entries mark the end of the previous line's singing
                // window (e.g. before a long interlude) but must not become lyric entries.
                if (cur.pureMainText.isBlank()) {
                    if (lastNonBlankIndex >= 0) {
                        val prev = result[lastNonBlankIndex]
                        val blankStart = cur.startTime
                        if (blankStart > prev.startMs && blankStart < prev.endMs) {
                            result[lastNonBlankIndex] = prev.copy(
                                endMs = blankStart,
                                words = prev.words.map { w ->
                                    if (w.endMs > blankStart) {
                                        w.copy(endMs = maxOf(w.startMs + 1L, blankStart))
                                    } else {
                                        w
                                    }
                                }
                            )
                        }
                    }
                    continue
                }
                val nextStart = sorted.getOrNull(i + 1)?.startTime
                val inferredEnd = when {
                    cur.endTime > cur.startTime -> cur.endTime
                    nextStart != null && nextStart > cur.startTime -> minOf(nextStart, cur.startTime + 6000L)
                    else -> cur.startTime + 4000L
                }
                val cells = cur.lyricsCells
                val words = if (cells.isNotEmpty()) {
                    cells.mapIndexed { idx, cell ->
                        val cellStart = cell.startTime.coerceAtLeast(cur.startTime)
                        val fallbackCellEnd = cells.getOrNull(idx + 1)?.startTime ?: inferredEnd
                        val cellEnd = if (cell.endTime > cellStart) cell.endTime else maxOf(cellStart + 80L, fallbackCellEnd)
                        KaraokeWord(cellStart, cellEnd, cell.text)
                    }
                } else {
                    synthesizeWords(cur.pureMainText, cur.startTime, inferredEnd)
                }
                val wordTimed = cells.size > 1 || (cells.size == 1 && cells[0].endTime > cells[0].startTime && cells[0].endTime < inferredEnd)
                result += KaraokeLine(
                    startMs = cur.startTime,
                    endMs = inferredEnd,
                    words = words,
                    mainText = cur.pureMainText,
                    subText = cur.pureSubText?.takeIf { it.isNotBlank() },
                    isWordTimed = wordTimed
                )
                lastNonBlankIndex = result.size - 1
            }
            return KaraokeLyrics(
                lines = result,
                source = "spw-host",
                hasWordTiming = result.any { it.isWordTimed }
            )
        }

        internal fun synthesizeWords(text: String, startMs: Long, endMs: Long): List<KaraokeWord> {
            if (text.isEmpty()) return emptyList()
            val span = (endMs - startMs).coerceAtLeast(100L)
            return listOf(KaraokeWord(startMs, startMs + span, text))
        }
    }
}
