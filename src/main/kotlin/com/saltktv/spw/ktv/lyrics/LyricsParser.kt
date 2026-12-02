package com.saltktv.spw.ktv.lyrics

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.roundToLong

object LyricsParser {

    private const val XML_NS_URI = "http://www.w3.org/XML/1998/namespace"
    private const val TTML_METADATA_NS_URI = "http://www.w3.org/ns/ttml#metadata"

    private val LINE_TAG_REGEX = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val ENHANCED_WORD_REGEX = Regex("""<(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?>([^<\r\n]*)""")
    private val OFFSET_REGEX = Regex("""\[offset\s*:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    private val QRC_LINE_REGEX = Regex("""^\[(\d+),(\d+)](.*)$""")
    private val QRC_WORD_TAG_REGEX = Regex("""\((\d+),(\d+)\)""")
    private val QRC_XML_CONTENT_REGEX =
        Regex("""LyricContent\s*=\s*(["'])(.*?)\1""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

    fun parse(content: String, formatHint: String = "auto"): KaraokeLyrics {
        val trimmed = content.trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        if (trimmed.isEmpty()) return KaraokeLyrics.EMPTY
        return when {
            formatHint.equals("ttml", ignoreCase = true) || trimmed.startsWith("<tt", ignoreCase = true) ||
                (trimmed.startsWith("<?xml", ignoreCase = true) && trimmed.contains("<tt", ignoreCase = true)) ->
                parseTtml(trimmed)
            formatHint.equals("qrc", ignoreCase = true) || trimmed.contains("LyricContent=", ignoreCase = true) ->
                parseQrc(trimmed)
            else -> parseLrcOrSpl(trimmed)
        }
    }

    /** Malformed TTML must never crash the whole lyric pipeline; fall back to other sources. */
    fun parseTtml(xmlText: String): KaraokeLyrics =
        runCatching { parseTtmlInternal(xmlText) }.getOrDefault(KaraokeLyrics.EMPTY)

    private fun parseTtmlInternal(xmlText: String): KaraokeLyrics {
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
        val translationLangByKey = HashMap<String, String>()
        val romansByKey = HashMap<String, String>()

        // Support iTunesMetadata translations & transliterations if present.
        // Prefer a Chinese translation when multiple languages exist; otherwise keep the first.
        val translationNodes = doc.getElementsByTagNameNS("*", "translation")
        for (i in 0 until translationNodes.length) {
            val el = translationNodes.item(i) as? Element ?: continue
            val lang = elementLanguage(el)
            val textNodes = el.getElementsByTagNameNS("*", "text")
            for (j in 0 until textNodes.length) {
                val textEl = textNodes.item(j) as? Element ?: continue
                val key = textEl.getAttribute("for")
                val value = textEl.textContent?.trim().orEmpty()
                if (key.isNotBlank() && value.isNotBlank()) {
                    val existingLang = translationLangByKey[key].orEmpty()
                    if (key !in translationsByKey || (isChineseLang(lang) && !isChineseLang(existingLang))) {
                        translationsByKey[key] = value
                        translationLangByKey[key] = lang
                    }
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
                if (key.isNotBlank() && value.isNotBlank() && key !in romansByKey) {
                    romansByKey[key] = value
                }
            }
        }

        // ttm:agent metadata (id -> type). Apple TTML uses v1/v2 person agents and
        // v1000/v2000 group agents; group agents must not be treated as a duet part.
        val agentTypeById = HashMap<String, String>()
        val agentNodes = doc.getElementsByTagNameNS("*", "agent")
        for (i in 0 until agentNodes.length) {
            val el = agentNodes.item(i) as? Element ?: continue
            val id = el.getAttributeNS(XML_NS_URI, "id").ifBlank { el.getAttribute("xml:id") }
            if (id.isNotBlank()) {
                agentTypeById[id] = el.getAttribute("type")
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
            val agent = p.getAttributeNS(TTML_METADATA_NS_URI, "agent")
                .ifBlank { p.getAttribute("ttm:agent") }
            val agentType = agentTypeById[agent].orEmpty()
            val duetPart = when {
                agentType.equals("group", ignoreCase = true) ||
                    agent.contains("v1000", ignoreCase = true) ||
                    agent.contains("v2000", ignoreCase = true) -> DuetPart.DEFAULT
                agent.contains("v2", ignoreCase = true) -> DuetPart.SECONDARY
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
                        if (txt.isEmpty()) continue
                        if (txt.isBlank()) {
                            // Preserve simple inter-span spaces (e.g. "Hello " + "world")
                            // but ignore formatting indentation/newlines between spans.
                            if (txt.all { it == ' ' } && mainBuilder.isNotEmpty()) {
                                mainBuilder.append(txt)
                                if (words.isNotEmpty()) {
                                    val last = words[words.size - 1]
                                    words[words.size - 1] = last.copy(text = last.text + txt)
                                }
                            }
                        } else {
                            mainBuilder.append(txt)
                        }
                    }
                    Node.ELEMENT_NODE -> {
                        val span = node as Element
                        val role = span.getAttributeNS(TTML_METADATA_NS_URI, "role")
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
        // Full-file offset pre-pass so bottom-placed [offset:...] tags apply to all entries.
        var offsetMs = 0L
        for (m in OFFSET_REGEX.findAll(text)) {
            m.groupValues[1].toLongOrNull()?.let { offsetMs = it }
        }
        val entries = ArrayList<TempLine>()

        for (rawLine in text.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val cleaned = OFFSET_REGEX.replace(line, "").trim()
            if (cleaned.isEmpty()) continue

            // Skip QRC lines if passed accidentally
            if (QRC_LINE_REGEX.matches(cleaned)) {
                return parseQrc(text)
            }

            val matches = LINE_TAG_REGEX.findAll(cleaned).toList()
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
            val bodyAfterLeading = cleaned.substring(pos)

            if (ENHANCED_WORD_REGEX.containsMatchIn(bodyAfterLeading)) {
                // Enhanced LRC: [00:10.00]<00:10.00>字<00:10.30>词
                val startMs = (timeFromMatch(contiguousLeadingTags.first()) - offsetMs).coerceAtLeast(0L)
                val words = parseEnhancedWords(bodyAfterLeading, offsetMs, startMs)
                val cleanMain = words.joinToString("") { it.text }.trim()
                val lastOpen = words.lastOrNull()?.let { it.endMs <= it.startMs } == true
                val endMs = if (words.isNotEmpty() && !lastOpen) {
                    words.last().endMs.takeIf { it > startMs } ?: 0L
                } else {
                    0L
                }
                if (cleanMain.isNotEmpty()) {
                    entries += TempLine(startMs, endMs, cleanMain, words, isWordTimed = words.size > 1)
                }
            } else if (trailingMatches.isNotEmpty() && contiguousLeadingTags.size == 1) {
                // SPL style word timestamps: [00:10.00]Word1[00:10.50]Word2[00:11.00]
                val lineStart = (timeFromMatch(contiguousLeadingTags.first()) - offsetMs).coerceAtLeast(0L)
                val allTags = matches
                // A closing timestamp only exists when nothing follows the last tag.
                val afterLastTag = cleaned.substring(allTags.last().range.last + 1)
                val closingMs = if (afterLastTag.isBlank()) {
                    (timeFromMatch(allTags.last()) - offsetMs).coerceAtLeast(0L)
                } else {
                    null
                }
                val words = ArrayList<KaraokeWord>()
                for (idx in allTags.indices) {
                    val curTag = allTags[idx]
                    val nextTag = allTags.getOrNull(idx + 1)
                    val textStart = curTag.range.last + 1
                    val textEnd = nextTag?.range?.first ?: cleaned.length
                    val segment = cleaned.substring(textStart, textEnd)
                    val wStart = (timeFromMatch(curTag) - offsetMs).coerceAtLeast(0L)
                    val wEnd = when {
                        nextTag != null -> (timeFromMatch(nextTag) - offsetMs).coerceAtLeast(wStart + 50L)
                        closingMs != null -> closingMs.coerceAtLeast(wStart + 50L)
                        else -> wStart // open: normalizeLineBounds extends it
                    }
                    if (segment.isNotEmpty()) {
                        words += KaraokeWord(wStart, wEnd, segment)
                    }
                }
                val cleanMain = words.joinToString("") { it.text }.trim()
                val lineEnd = closingMs?.takeIf { it > lineStart } ?: 0L
                if (cleanMain.isNotEmpty()) {
                    entries += TempLine(lineStart, lineEnd, cleanMain, words, isWordTimed = words.size > 1)
                }
            } else {
                // Standard LRC (supports multiple leading tags per chorus line).
                // Retain empty timestamp entries as end bounds for the previous line.
                val body = bodyAfterLeading.trim()
                for (m in contiguousLeadingTags) {
                    val startMs = (timeFromMatch(m) - offsetMs).coerceAtLeast(0L)
                    entries += TempLine(startMs, 0L, body, emptyList(), isWordTimed = false)
                }
            }
        }

        // Apply empty timestamp entries as end bounds to all consecutive prior entries sharing prev.startMs.
        val sortedAll = entries.sortedBy { it.startMs }.toMutableList()
        for (idx in sortedAll.indices) {
            val entry = sortedAll[idx]
            if (entry.text.isNotBlank()) continue
            var prevIdx = idx - 1
            while (prevIdx >= 0 && sortedAll[prevIdx].text.isBlank()) prevIdx--
            if (prevIdx < 0) continue
            val prevStart = sortedAll[prevIdx].startMs
            if (entry.startMs > prevStart) {
                var k = prevIdx
                while (k >= 0 && sortedAll[k].text.isNotBlank() && sortedAll[k].startMs == prevStart) {
                    val item = sortedAll[k]
                    val capped = if (item.endMs > item.startMs) {
                        minOf(item.endMs, entry.startMs)
                    } else {
                        entry.startMs
                    }
                    if (capped > item.startMs) {
                        sortedAll[k] = item.copy(endMs = capped)
                    }
                    k--
                }
            }
        }
        val sorted = sortedAll.filter { it.text.isNotBlank() }

        // Merge translation entries sharing a timestamp (or within a small tolerance for
        // bilingual files), while never merging simultaneous word-timed duet entries.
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
            while (i + consume < sorted.size && shouldMergeEntries(first, sorted[i + consume])) {
                val extra = sorted[i + consume]
                if (extra.endMs > first.startMs && (endMs <= first.startMs || extra.endMs < endMs)) {
                    endMs = extra.endMs
                }
                if (extra.text.isNotBlank() && extra.text != mainText) {
                    if (subText == null) {
                        subText = extra.text
                    } else if (romanText == null) {
                        // When 3 entries share a timestamp (e.g. main + roman + translation),
                        // keep original subText as roman & latest as translation.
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
        // QRC may be wrapped in XML (e.g. <LyricInfo LyricContent="..."/>).
        val source = extractQrcLyricContent(text) ?: text
        var offsetMs = 0L
        for (m in OFFSET_REGEX.findAll(source)) {
            m.groupValues[1].toLongOrNull()?.let { offsetMs = it }
        }

        val lines = ArrayList<KaraokeLine>()
        for (rawLine in source.lineSequence()) {
            val line = rawLine.trim()
            val m = QRC_LINE_REGEX.matchEntire(line) ?: continue
            val startMs = ((m.groupValues[1].toLongOrNull() ?: continue) - offsetMs).coerceAtLeast(0L)
            val durMs = m.groupValues[2].toLongOrNull() ?: 4000L
            val body = m.groupValues[3]
            val words = ArrayList<KaraokeWord>()
            val mainBuilder = StringBuilder()
            // Scan timing tags so lyric text may itself contain parentheses like "(男)".
            var cursor = 0
            for (tag in QRC_WORD_TAG_REGEX.findAll(body)) {
                val txt = body.substring(cursor, tag.range.first)
                cursor = tag.range.last + 1
                if (txt.isEmpty()) continue
                mainBuilder.append(txt)
                val wStart = ((tag.groupValues[1].toLongOrNull() ?: startMs) - offsetMs).coerceAtLeast(0L)
                val wDur = (tag.groupValues[2].toLongOrNull() ?: 200L).coerceAtLeast(1L)
                words += KaraokeWord(wStart, wStart + wDur, txt)
            }
            val tail = body.substring(cursor)
            if (tail.isNotEmpty()) mainBuilder.append(tail)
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

    private fun parseEnhancedWords(body: String, offsetMs: Long, lineStartMs: Long): List<KaraokeWord> {
        val matches = ENHANCED_WORD_REGEX.findAll(body).toList()
        if (matches.isEmpty()) return emptyList()
        val words = ArrayList<KaraokeWord>(matches.size + 1)
        // Any plain text before the first inline timestamp belongs to the line start.
        val prefix = body.substring(0, matches.first().range.first)
        if (prefix.isNotBlank()) {
            val firstStart = (timeFromMatch(matches.first()) - offsetMs).coerceAtLeast(0L)
            words += KaraokeWord(lineStartMs, maxOf(lineStartMs + 1L, firstStart), prefix)
        }
        for (i in matches.indices) {
            val cur = matches[i]
            val next = matches.getOrNull(i + 1)
            val wStart = (timeFromMatch(cur) - offsetMs).coerceAtLeast(0L)
            // No closing tag: leave the end open so normalizeLineBounds can extend it cleanly
            // instead of crushing the final word to a hardcoded 450ms.
            val wEnd = next?.let { (timeFromMatch(it) - offsetMs).coerceAtLeast(wStart + 50L) } ?: wStart
            val txt = cur.groupValues[4]
            if (txt.isNotEmpty()) {
                words += KaraokeWord(wStart, wEnd, txt)
            }
        }
        return words
    }

    private fun shouldMergeEntries(first: TempLine, candidate: TempLine): Boolean {
        val delta = candidate.startMs - first.startMs
        if (delta == 0L) {
            // Same timestamp: merge translation entries, but never two word-timed (duet) entries.
            return !(first.isWordTimed && candidate.isWordTimed)
        }
        if (delta in 1L..60L) {
            return !first.isWordTimed && !candidate.isWordTimed &&
                scriptCategory(first.text) != scriptCategory(candidate.text)
        }
        return false
    }

    private fun scriptCategory(text: String): Int {
        var han = 0
        var latin = 0
        var kana = 0
        var hangul = 0
        for (ch in text) {
            val c = ch.code
            when {
                c in 0x4E00..0x9FFF || c in 0x3400..0x4DBF -> han++
                c in 0x3040..0x30FF -> kana++
                c in 0xAC00..0xD7AF -> hangul++
                ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' -> latin++
            }
        }
        return when {
            kana > 0 && han == 0 && latin == 0 -> 2
            hangul > 0 && han == 0 && latin == 0 -> 3
            han > 0 && latin == 0 && kana == 0 -> 0
            latin > 0 && han == 0 && kana == 0 -> 1
            else -> 4
        }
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

    private fun extractQrcLyricContent(text: String): String? {
        if (!text.contains("LyricContent", ignoreCase = true)) return null
        val match = QRC_XML_CONTENT_REGEX.find(text) ?: return null
        return xmlUnescape(match.groupValues[2])
    }

    private fun xmlUnescape(raw: String): String {
        if (raw.indexOf('&') < 0) return raw
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '&') {
                val end = raw.indexOf(';', i + 1)
                if (end > i) {
                    val entity = raw.substring(i + 1, end)
                    val replacement = when {
                        entity.equals("quot", ignoreCase = true) -> "\""
                        entity.equals("amp", ignoreCase = true) -> "&"
                        entity.equals("lt", ignoreCase = true) -> "<"
                        entity.equals("gt", ignoreCase = true) -> ">"
                        entity.equals("apos", ignoreCase = true) -> "'"
                        entity.startsWith("#x", ignoreCase = true) ->
                            entity.substring(2).toIntOrNull(16)?.toChar()?.toString()
                        entity.startsWith("#") -> entity.substring(1).toIntOrNull()?.toChar()?.toString()
                        else -> null
                    }
                    if (replacement != null) {
                        sb.append(replacement)
                        i = end + 1
                        continue
                    }
                }
            }
            sb.append(ch)
            i++
        }
        return sb.toString()
    }

    private fun elementLanguage(el: Element): String =
        el.getAttributeNS(XML_NS_URI, "lang").ifBlank { el.getAttribute("xml:lang") }

    private fun isChineseLang(lang: String): Boolean =
        lang.startsWith("zh", ignoreCase = true)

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
