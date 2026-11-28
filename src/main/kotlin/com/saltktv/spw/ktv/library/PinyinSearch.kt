package com.saltktv.spw.ktv.library

object PinyinSearch {

    private const val CJK_START = 0x4E00
    private const val CJK_END = 0x9FA5

    private val table: CharArray by lazy { loadLookupTable() }

    private fun loadLookupTable(): CharArray {
        val arr = CharArray(CJK_END - CJK_START + 1)
        val stream = PinyinSearch::class.java.getResourceAsStream("/ktv/pinyin_initials.txt") ?: return arr
        val raw = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        var i = 0
        val clean = buildString(raw.length) {
            for (ch in raw) {
                if (!ch.isWhitespace()) append(ch)
            }
        }
        while (i + 1 < clean.length) {
            val hanzi = clean[i]
            val initial = clean[i + 1]
            val code = hanzi.code
            if (code in CJK_START..CJK_END && initial in 'a'..'z') {
                arr[code - CJK_START] = initial
            }
            i += 2
        }
        return arr
    }

    fun initialOf(ch: Char): Char? {
        val code = ch.code
        if (code in CJK_START..CJK_END) {
            val mapped = table[code - CJK_START]
            if (mapped != '\u0000') return mapped
        }
        return if (ch.isLetterOrDigit()) ch.lowercaseChar() else null
    }

    /**
     * Extracts compact pinyin initials & ASCII word initials for fast KTV song search
     * (e.g., "周杰伦 - 青花瓷" -> "zjlqhc", "My Heart" -> "mh").
     */
    fun toInitials(text: String): String {
        if (text.isBlank()) return ""
        val sb = StringBuilder(text.length)
        var prevWasAsciiLetterOrDigit = false
        for (ch in text) {
            val code = ch.code
            if (code in CJK_START..CJK_END) {
                val mapped = table[code - CJK_START]
                if (mapped != '\u0000') {
                    sb.append(mapped)
                }
                prevWasAsciiLetterOrDigit = false
            } else if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9') {
                if (!prevWasAsciiLetterOrDigit) {
                    sb.append(ch.lowercaseChar())
                }
                prevWasAsciiLetterOrDigit = true
            } else {
                prevWasAsciiLetterOrDigit = false
            }
        }
        return sb.toString()
    }

    fun matches(query: String, title: String, artist: String, album: String, cachedTitleInitials: String, cachedArtistInitials: String): Boolean {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return true
        val tokens = trimmed.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val titleLower = title.lowercase()
        val artistLower = artist.lowercase()
        val albumLower = album.lowercase()
        val combinedInitials = cachedTitleInitials + cachedArtistInitials
        return tokens.all { token ->
            titleLower.contains(token) ||
                artistLower.contains(token) ||
                albumLower.contains(token) ||
                cachedTitleInitials.contains(token) ||
                cachedArtistInitials.contains(token) ||
                combinedInitials.contains(token)
        }
    }
}
