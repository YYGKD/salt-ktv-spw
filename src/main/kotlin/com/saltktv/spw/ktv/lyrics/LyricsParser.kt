package com.saltktv.spw.ktv.lyrics

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.roundToLong

object LyricsParser {

    private val LINE_TAG_REGEX = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val ENHANCED_WORD_REGEX = Regex("""<(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?>([^<\r\n]*)""")
    private val OFFSET_REGEX = Regex("""\[offset\s*:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    private val QRC_LINE_REGEX = Regex("""^\[(\d+),(\d+)](.*)$""")
    private val QRC_WORD_REGEX = Regex("""([^()]*)\((\d+),(\d+)\)""")

    fun parse(content: String, formatHint: String = "auto"): KaraokeLyrics {
        val trimmed = content.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        if (trimmed.isEmpty()) return KaraokeLyrics.EMPTY
        return when {
            formatHint.equals("ttml", ignoreCase = true) || trimmed.startsWith("<tt", ignoreCase = true) ||
                (trimmed.startsWith("<?xml", ignoreCase = true) && trimmed.contains("<tt", ignoreCase = true)) ->
                parseTtml(trimmed)
            formatHint.equals("qrc", ignoreCase = true) -> parseQrc(trimmed)
            else -> parseLrcOrSpl(trimmed)
        }
    }

    fun parseTtml(xmlText: String): KaraokeLyrics {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            isExpandEntityReferences = false
        }
        val doc = factory.newDocumentBuilder().parse(InputSource(StringReader(xmlText)))
        val translationsByKey = HashMap<String, String>()
        val romansByKey = HashMap<String, String>()

        // Support iTunesMetadata translations & transliterations if present
        val translationNodes = doc.getElementsByTagNameNS("*", "translation")
        for (i in 0 until translationNodes.length) {
            val el = translationNodes.item(i) as? Element ?: continue
            val textNodes = el.getElementsByTagNameNS("*", "text")
            for (j in 0 until textNodes.length) {
                val textEl = textNodes.item(j) as? Element ?: continue
                val key = textEl.getAttribute("for")
                val value = textEl.textContent?.trim().orEmpty()
                if (key.isNotBlank() && value.isNotBlank()) {
                    translationsByKey[key] = value
                }
            }
        }
        val romanNodes = doc.getElementsByTagNameNS("*", "transliteration")
        for (i in 0 until romanNodes.length) {
            val el = romanNodes.item(i) as? Element ?: continue
            val textNodes = el.getElementsByTagNameNS("*", "text")
            for (j in 0 until textNodes.length) {
                val textEl = textNodes.item(j) as? Element ?: continue
                val key = textEl.getAttribute("for")
                val value = textEl.textContent?.trim().orEmpty()
                if (key.isNotBlank() && value.isNotBlank()) {
                    romansByKey[key] = value
                }
            }
        }

        val pNodes = doc.getElementsByTagNameNS("*", "p")
        val rawLines = ArrayList<KaraokeLine>(pNodes.length)
        for (i in 0 until pNodes.length) {
            val p = pNodes.item(i) as? Element ?: continue
            val beginMs = parseTtmlTimeMs(p.getAttribute("begin")) ?: continue
            val endAttrMs = parseTtmlTimeMs(p.getAttribute("end"))
            val key = p.getAttributeNS("http://music.apple.com/lyric-ttml-internal", "key")
                .ifBlank { p.getAttribute("itunes:key") }
            val agent = p.getAttributeNS("http://www.w3.org/ns/ttml#metadata", "agent")
                .ifBlank { p.getAttribute("ttm:agent") }
            val duetPart = when {
                agent.contains("v2", ignoreCase = true) || agent.contains("2") -> DuetPart.SECONDARY
                agent.contains("v1", ignoreCase = true) -> DuetPart.PRIMARY
                else -> DuetPart.DEFAULT
            }

            val words = ArrayList<KaraokeWord>()
            val mainBuilder = StringBuilder()
            var inlineTranslation: String? = null
            var inlineRoman: String? = null

            val children = p.childNodes
            for (c in 0 until children.length) {
                val node = children.item(c)
                when (node.nodeType) {
                    Node.TEXT_NODE -> {
                        val txt = node.textContent ?: ""
                        if (txt.isNotEmpty() && txt.isNotBlank()) {
                            mainBuilder.append(txt)
                        } else if (txt == " " && mainBuilder.isNotEmpty()) {
                            mainBuilder.append(" ")
                        }
                    }
                    Node.ELEMENT_NODE -> {
                        val span = node as Element
                        val role = span.getAttributeNS("http://www.w3.org/ns/ttml#metadata", "role")
                            .ifBlank { span.getAttribute("ttm:role") }
                        when {
                            role.equals("x-translation", ignoreCase = true) -> {
                                val t = span.textContent?.trim()
                                if (!t.isNullOrBlank()) inlineTranslation = t
                            }
                            role.equals("x-roman", ignoreCase = true) -> {
                                val r = span.textContent?.trim()
                                if (!r.isNullOrBlank()) inlineRoman = r
                            }
                            role.equals("x-bg", ignoreCase = true) -> {
                                // Ignore separate background vocal span or treat gently
                            }
                            span.localName.equals("span", ignoreCase = true) -> {
                                val wBegin = parseTtmlTimeMs(span.getAttribute("begin"))
                                val wEnd = parseTtmlTimeMs(span.getAttribute("end"))
                                val txt = span.textContent ?: ""
                                if (txt.isNotEmpty()) {
                                    mainBuilder.append(txt)
                                    if (wBegin != null) {
                                        val resolvedEnd = if (wEnd != null && wEnd > wBegin) wEnd else wBegin + 120L
                                        words += KaraokeWord(wBegin, resolvedEnd, txt)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val mainText = mainBuilder.toString().trim()
            if (mainText.isEmpty()) continue
            val resolvedEnd = endAttrMs?.takeIf { it > beginMs }
                ?: words.lastOrNull()?.endMs?.takeIf { it > beginMs }
                ?: (beginMs + 4000L)
            val finalWords = if (words.isNotEmpty()) words else KaraokeLyrics.synthesizeWords(mainText, beginMs, resolvedEnd)
            rawLines += KaraokeLine(
                startMs = beginMs,
                endMs = resolvedEnd,
                words = finalWords,
                mainText = mainText,
                subText = inlineTranslation ?: key.takeIf { it.isNotBlank() }?.let { translationsByKey[it] },
                romanText = inlineRoman ?: key.takeIf { it.isNotBlank() }?.let { romansByKey[it] },
                duetPart = duetPart,
                isWordTimed = words.size > 1 || (words.size == 1 && words[0].endMs < resolvedEnd)
            )
        }

        val normalized = normalizeLineBounds(rawLines)
        return KaraokeLyrics(normalized, "ttml", normalized.any { it.isWordTimed })
    }

    fun parseLrcOrSpl(text: String): KaraokeLyrics {
        var offsetMs = 0L
        val entries = ArrayList<TempLine>()

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            OFFSET_REGEX.find(line)?.let {
                offsetMs = it.groupValues[1].toLongOrNull() ?: 0L
                return@let
            }

            // Skip QRC lines if passed accidentally
            if (QRC_LINE_REGEX.matches(line)) {
                return parseQrc(text)
            }

            val matches = LINE_TAG_REGEX.findAll(line).toList()
            if (matches.isEmpty()) continue

            // Distinguish multi-timestamp line ([00:10.00][01:10.00]text) vs SPL inline word timestamps ([00:10.00]word1[00:10.50]word2)
            val contiguousLeadingTags = ArrayList<MatchResult>()
            var pos = 0
            for (m in matches) {
                if (m.range.first == pos) {
                    contiguousLeadingTags += m
                    pos = m.range.last + 1
                } else {
                    break
                }
            }

            if (contiguousLeadingTags.isEmpty()) continue

            val trailingMatches = matches.drop(contiguousLeadingTags.size)
            val bodyAfterLeading = line.substring(pos)

            if (ENHANCED_WORD_REGEX.containsMatchIn(bodyAfterLeading)) {
                // Enhanced LRC: [00:10.00]<00:10.00>字<00:10.30>词
                val words = parseEnhancedWords(bodyAfterLeading, offsetMs)
                val cleanMain = words.joinToString("") { it.text }.trim()
                val startMs = (timeFromMatch(contiguousLeadingTags.first()) - offsetMs).coerceAtLeast(0L)
                val endMs = words.lastOrNull()?.endMs?.takeIf { it > startMs } ?: (startMs + 4000L)
                if (cleanMain.isNotEmpty()) {
                    entries += TempLine(startMs, endMs, cleanMain, words, isWordTimed = words.size > 1)
                }
            } else if (trailingMatches.isNotEmpty() && contiguousLeadingTags.size == 1) {
                // SPL style word timestamps: [00:10.00]Word1[00:10.50]Word2[00:11.00]
                val lineStart = (timeFromMatch(contiguousLeadingTags.first()) - offsetMs).coerceAtLeast(0L)
                val allTags = matches
                val words = ArrayList<KaraokeWord>()
                for (idx in allTags.indices) {
                    val curTag = allTags[idx]
                    val nextTag = allTags.getOrNull(idx + 1)
                    val textStart = curTag.range.last + 1
                    val textEnd = nextTag?.range?.first ?: line.length
                    val segment = line.substring(textStart, textEnd)
                    val wStart = (timeFromMatch(curTag) - offsetMs).coerceAtLeast(0L)
                    val wEnd = nextTag?.let { (timeFromMatch(it) - offsetMs).coerceAtLeast(wStart + 50L) } ?: (wStart + 400L)
                    if (segment.isNotEmpty()) {
                        words += KaraokeWord(wStart, wEnd, segment)
                    }
                }
                val cleanMain = words.joinToString("") { it.text }.trim()
                val lineEnd = (timeFromMatch(allTags.last()) - offsetMs).takeIf { it > lineStart }
                    ?: words.lastOrNull()?.endMs ?: (lineStart + 4000L)
                if (cleanMain.isNotEmpty()) {
                    entries += TempLine(lineStart, lineEnd, cleanMain, words, isWordTimed = words.size > 1)
                }
            } else {
                // Standard LRC (supports multiple leading tags per chorus line)
                val body = bodyAfterLeading.trim()
                if (body.isEmpty()) continue
                for (m in contiguousLeadingTags) {
                    val startMs = (timeFromMatch(m) - offsetMs).coerceAtLeast(0L)
                    entries += TempLine(startMs, startMs, body, emptyList(), isWordTimed = false)
                }
            }
        }

        // Merge same-timestamp entries as translation lines (or split " // " bilingual lines)
        val sorted = entries.sortedBy { it.startMs }
        val merged = ArrayList<KaraokeLine>(sorted.size)
        var i = 0
        while (i < sorted.size) {
            val first = sorted[i]
            var mainText = first.text
            var subText: String? = null
            var words = first.words
            var endMs = first.endMs
            var wordTimed = first.isWordTimed

            var romanText: String? = null
            if (!wordTimed && mainText.contains(" // ")) {
                val parts = mainText.split(" // ", limit = 2)
                mainText = parts[0].trim()
                subText = parts[1].trim().takeIf { it.isNotEmpty() }
            }

            var consume = 1
            while (i + consume < sorted.size && sorted[i + consume].startMs == first.startMs) {
                val extra = sorted[i + consume]
                if (extra.text.isNotBlank() && extra.text != mainText) {
                    if (subText == null) {
                        subText = extra.text
                    } else if (romanText == null) {
                        // When 3 lines share a timestamp (e.g. main + roman + translation), keep original subText as roman & latest as translation
                        romanText = subText
                        subText = extra.text
                    }
                }
                consume++
            }
            i += consume

            merged += KaraokeLine(
                startMs = first.startMs,
                endMs = endMs,
                words = words,
                mainText = mainText,
                subText = subText,
                romanText = romanText,
                isWordTimed = wordTimed
            )
        }

        val normalized = normalizeLineBounds(merged)
        return KaraokeLyrics(
            lines = normalized,
            source = if (normalized.any { it.isWordTimed }) "elrc" else "lrc",
            hasWordTiming = normalized.any { it.isWordTimed }
        )
    }

    fun parseQrc(text: String): KaraokeLyrics {
        val lines = ArrayList<KaraokeLine>()
        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            val m = QRC_LINE_REGEX.matchEntire(line) ?: continue
            val startMs = m.groupValues[1].toLongOrNull() ?: continue
            val durMs = m.groupValues[2].toLongOrNull() ?: 4000L
            val body = m.groupValues[3]
            val words = ArrayList<KaraokeWord>()
            val mainBuilder = StringBuilder()
            for (wm in QRC_WORD_REGEX.findAll(body)) {
                val txt = wm.groupValues[1]
                val wStart = wm.groupValues[2].toLongOrNull() ?: startMs
                val wDur = wm.groupValues[3].toLongOrNull() ?: 200L
                mainBuilder.append(txt)
                if (txt.isNotEmpty()) {
                    words += KaraokeWord(wStart, wStart + wDur.coerceAtLeast(1L), txt)
                }
            }
            val main = mainBuilder.toString().trim()
            if (main.isNotEmpty()) {
                val endMs = startMs + durMs.coerceAtLeast(100L)
                lines += KaraokeLine(
                    startMs = startMs,
                    endMs = endMs,
                    words = if (words.isNotEmpty()) words else KaraokeLyrics.synthesizeWords(main, startMs, endMs),
                    mainText = main,
                    isWordTimed = words.size > 1
                )
            }
        }
        val normalized = normalizeLineBounds(lines)
        return KaraokeLyrics(normalized, "qrc", normalized.any { it.isWordTimed })
    }

    private fun parseEnhancedWords(body: String, offsetMs: Long): List<KaraokeWord> {
        val matches = ENHANCED_WORD_REGEX.findAll(body).toList()
        if (matches.isEmpty()) return emptyList()
        val words = ArrayList<KaraokeWord>(matches.size)
        for (i in matches.indices) {
            val cur = matches[i]
            val next = matches.getOrNull(i + 1)
            val wStart = (timeFromMatch(cur) - offsetMs).coerceAtLeast(0L)
            val wEnd = next?.let { (timeFromMatch(it) - offsetMs).coerceAtLeast(wStart + 50L) } ?: (wStart + 450L)
            val txt = cur.groupValues[4]
            if (txt.isNotEmpty()) {
                words += KaraokeWord(wStart, wEnd, txt)
            }
        }
        return words
    }

    private fun normalizeLineBounds(input: List<KaraokeLine>): List<KaraokeLine> {
        if (input.isEmpty()) return emptyList()
        val sorted = input.sortedBy { it.startMs }
        val result = ArrayList<KaraokeLine>(sorted.size)
        for (i in sorted.indices) {
            val cur = sorted[i]
            val nextStart = sorted.getOrNull(i + 1)?.startMs
            val resolvedEnd = when {
                cur.endMs > cur.startMs -> cur.endMs
                nextStart != null && nextStart > cur.startMs -> minOf(nextStart, cur.startMs + 6000L)
                else -> cur.startMs + 4000L
            }
            val resolvedWords = if (cur.words.isNotEmpty()) {
                cur.words.mapIndexed { idx, w ->
                    val nextWStart = cur.words.getOrNull(idx + 1)?.startMs ?: resolvedEnd
                    val wEnd = if (w.endMs > w.startMs) w.endMs else maxOf(w.startMs + 50L, nextWStart)
                    w.copy(endMs = minOf(wEnd, maxOf(resolvedEnd, w.startMs + 50L)))
                }
            } else {
                KaraokeLyrics.synthesizeWords(cur.mainText, cur.startMs, resolvedEnd)
            }
            result += cur.copy(endMs = resolvedEnd, words = resolvedWords)
        }
        return result
    }

    private fun timeFromMatch(match: MatchResult): Long {
        val min = match.groupValues[1].toLongOrNull() ?: 0L
        val sec = match.groupValues[2].toLongOrNull() ?: 0L
        val fracStr = match.groupValues[3]
        val ms = when (fracStr.length) {
            0 -> 0L
            1 -> fracStr.toLong() * 100L
            2 -> fracStr.toLong() * 10L
            else -> fracStr.take(3).toLong()
        }
        return min * 60_000L + sec * 1000L + ms
    }

    internal fun parseTtmlTimeMs(raw: String?): Long? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        if (value.endsWith("ms")) {
            return value.removeSuffix("ms").toDoubleOrNull()?.roundToLong()
        }
        if (value.endsWith("s")) {
            return value.removeSuffix("s").toDoubleOrNull()?.times(1000.0)?.roundToLong()
        }
        val parts = value.split(':')
        return when (parts.size) {
            1 -> parts[0].toDoubleOrNull()?.times(1000.0)?.roundToLong()
            2 -> {
                val m = parts[0].toLongOrNull() ?: return null
                val s = parts[1].toDoubleOrNull() ?: return null
                m * 60_000L + (s * 1000.0).roundToLong()
            }
            3 -> {
                val h = parts[0].toLongOrNull() ?: return null
                val m = parts[1].toLongOrNull() ?: return null
                val s = parts[2].toDoubleOrNull() ?: return null
                h * 3_600_000L + m * 60_000L + (s * 1000.0).roundToLong()
            }
            else -> null
        }
    }

    private data class TempLine(
        val startMs: Long,
        val endMs: Long,
        val text: String,
        val words: List<KaraokeWord>,
        val isWordTimed: Boolean
    )
}
