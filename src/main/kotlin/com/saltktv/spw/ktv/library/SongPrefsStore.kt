package com.saltktv.spw.ktv.library

import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

data class SongPref(
    val pitchSemitones: Float = 0f,
    val lyricsOffsetMs: Long = 0L,
    val vocalMode: String? = null // "ORIGINAL", "GUIDE", "ACCOMPANIMENT", or null
)

data class RuntimeAudioPrefs(
    val outputDeviceIndex: Int = -1,
    val micDeviceName: String? = null,
    val micGain: Float = 1.6f,
    val monitorVolume: Float = 0.72f,
    val reverbLevel: Float = 0.20f,
    val recordingSyncOffsetMs: Long = 0L
)

class SongPrefsStore(
    private val baseDir: Path = defaultDataDir()
) {
    private val lock = Any()
    private val songPrefsFile: Path = baseDir.resolve(SONG_PREFS_FILENAME)
    private val runtimePrefsFile: Path = baseDir.resolve(RUNTIME_AUDIO_PREFS_FILENAME)

    private var songPrefsLoaded = false
    private val songPrefs = LinkedHashMap<String, SongPref>()

    private var runtimePrefsLoaded = false
    private var runtimePrefs = RuntimeAudioPrefs()

    fun getSongPref(trackKey: String): SongPref? {
        if (trackKey.isBlank()) return null
        synchronized(lock) {
            ensureSongPrefsLoadedLocked()
            return songPrefs[trackKey]
        }
    }

    fun updateSongPref(trackKey: String, transform: (SongPref) -> SongPref) {
        if (trackKey.isBlank()) return
        synchronized(lock) {
            ensureSongPrefsLoadedLocked()
            val current = songPrefs[trackKey] ?: SongPref()
            val updated = runCatching { transform(current) }.getOrElse { return }
            val sanitized = sanitizeSongPref(updated)
            songPrefs.remove(trackKey)
            songPrefs[trackKey] = sanitized
            while (songPrefs.size > MAX_SONG_PREFS) {
                val oldestKey = songPrefs.keys.firstOrNull() ?: break
                songPrefs.remove(oldestKey)
            }
            saveSongPrefsLocked()
        }
    }

    fun getRuntimeAudioPrefs(): RuntimeAudioPrefs {
        synchronized(lock) {
            return ensureRuntimePrefsLoadedLocked()
        }
    }

    fun updateRuntimeAudioPrefs(transform: (RuntimeAudioPrefs) -> RuntimeAudioPrefs) {
        synchronized(lock) {
            val current = ensureRuntimePrefsLoadedLocked()
            val updated = runCatching { transform(current) }.getOrElse { return }
            val sanitized = sanitizeRuntimePrefs(updated)
            runtimePrefs = sanitized
            saveRuntimePrefsLocked(sanitized)
        }
    }

    private fun ensureSongPrefsLoadedLocked() {
        if (songPrefsLoaded) return
        songPrefsLoaded = true
        songPrefs.clear()
        if (!Files.isRegularFile(songPrefsFile)) return

        val parsed = runCatching {
            val raw = Files.readString(songPrefsFile, StandardCharsets.UTF_8)
            MiniJson.parse(raw)
        }.getOrNull() ?: return

        val rootMap = parsed as? Map<*, *> ?: return
        val entriesList = rootMap["entries"] as? List<*>
        if (entriesList != null) {
            for (entry in entriesList) {
                val obj = entry as? Map<*, *> ?: continue
                val key = (obj["trackKey"] as? String)?.takeIf { it.isNotBlank() } ?: continue
                val pref = parseSongPrefMap(obj)
                songPrefs.remove(key)
                songPrefs[key] = pref
            }
        } else {
            for ((rawKey, rawVal) in rootMap) {
                val key = (rawKey as? String)?.takeIf { it.isNotBlank() && it != "version" } ?: continue
                val obj = rawVal as? Map<*, *> ?: continue
                val pref = parseSongPrefMap(obj)
                songPrefs.remove(key)
                songPrefs[key] = pref
            }
        }

        while (songPrefs.size > MAX_SONG_PREFS) {
            val oldestKey = songPrefs.keys.firstOrNull() ?: break
            songPrefs.remove(oldestKey)
        }
    }

    private fun ensureRuntimePrefsLoadedLocked(): RuntimeAudioPrefs {
        if (runtimePrefsLoaded) return runtimePrefs
        runtimePrefsLoaded = true
        if (!Files.isRegularFile(runtimePrefsFile)) {
            runtimePrefs = RuntimeAudioPrefs()
            return runtimePrefs
        }

        val parsed = runCatching {
            val raw = Files.readString(runtimePrefsFile, StandardCharsets.UTF_8)
            MiniJson.parse(raw)
        }.getOrNull()

        val obj = parsed as? Map<*, *>
        runtimePrefs = if (obj != null) {
            val defaults = RuntimeAudioPrefs()
            sanitizeRuntimePrefs(
                RuntimeAudioPrefs(
                    outputDeviceIndex = (obj["outputDeviceIndex"] as? Number)?.toInt() ?: defaults.outputDeviceIndex,
                    micDeviceName = (obj["micDeviceName"] as? String)?.takeIf { it.isNotBlank() },
                    micGain = (obj["micGain"] as? Number)?.toFloat() ?: defaults.micGain,
                    monitorVolume = (obj["monitorVolume"] as? Number)?.toFloat() ?: defaults.monitorVolume,
                    reverbLevel = (obj["reverbLevel"] as? Number)?.toFloat() ?: defaults.reverbLevel,
                    recordingSyncOffsetMs = (obj["recordingSyncOffsetMs"] as? Number)?.toLong() ?: defaults.recordingSyncOffsetMs
                )
            )
        } else {
            RuntimeAudioPrefs()
        }
        return runtimePrefs
    }

    private fun parseSongPrefMap(obj: Map<*, *>): SongPref {
        val pitch = (obj["pitchSemitones"] as? Number)?.toFloat() ?: 0f
        val offset = (obj["lyricsOffsetMs"] as? Number)?.toLong() ?: 0L
        val vocal = (obj["vocalMode"] as? String)?.takeIf { it.isNotBlank() }
        return sanitizeSongPref(SongPref(pitchSemitones = pitch, lyricsOffsetMs = offset, vocalMode = vocal))
    }

    private fun sanitizeSongPref(pref: SongPref): SongPref {
        val safePitch = if (pref.pitchSemitones.isFinite()) pref.pitchSemitones else 0f
        val safeVocal = pref.vocalMode?.takeIf { it.isNotBlank() }
        return SongPref(
            pitchSemitones = safePitch,
            lyricsOffsetMs = pref.lyricsOffsetMs,
            vocalMode = safeVocal
        )
    }

    private fun sanitizeRuntimePrefs(prefs: RuntimeAudioPrefs): RuntimeAudioPrefs {
        val defaults = RuntimeAudioPrefs()
        return RuntimeAudioPrefs(
            outputDeviceIndex = prefs.outputDeviceIndex,
            micDeviceName = prefs.micDeviceName?.takeIf { it.isNotBlank() },
            micGain = if (prefs.micGain.isFinite()) prefs.micGain else defaults.micGain,
            monitorVolume = if (prefs.monitorVolume.isFinite()) prefs.monitorVolume else defaults.monitorVolume,
            reverbLevel = if (prefs.reverbLevel.isFinite()) prefs.reverbLevel else defaults.reverbLevel,
            recordingSyncOffsetMs = prefs.recordingSyncOffsetMs
        )
    }

    private fun saveSongPrefsLocked() {
        val sb = StringBuilder(256 + songPrefs.size * 128)
        sb.append("{\n  \"version\": 1,\n  \"entries\": [")
        var first = true
        for ((key, pref) in songPrefs) {
            if (!first) sb.append(',')
            first = false
            sb.append("\n    {")
            sb.append("\"trackKey\": ").append(MiniJson.quote(key)).append(", ")
            sb.append("\"pitchSemitones\": ").append(formatFiniteFloat(pref.pitchSemitones)).append(", ")
            sb.append("\"lyricsOffsetMs\": ").append(pref.lyricsOffsetMs).append(", ")
            sb.append("\"vocalMode\": ").append(pref.vocalMode?.let(MiniJson::quote) ?: "null")
            sb.append('}')
        }
        if (!first) sb.append('\n').append("  ")
        sb.append("]\n}\n")
        writeAtomically(songPrefsFile, sb.toString())
    }

    private fun saveRuntimePrefsLocked(prefs: RuntimeAudioPrefs) {
        val sb = StringBuilder(256)
        sb.append("{\n")
        sb.append("  \"outputDeviceIndex\": ").append(prefs.outputDeviceIndex).append(",\n")
        sb.append("  \"micDeviceName\": ").append(prefs.micDeviceName?.let(MiniJson::quote) ?: "null").append(",\n")
        sb.append("  \"micGain\": ").append(formatFiniteFloat(prefs.micGain)).append(",\n")
        sb.append("  \"monitorVolume\": ").append(formatFiniteFloat(prefs.monitorVolume)).append(",\n")
        sb.append("  \"reverbLevel\": ").append(formatFiniteFloat(prefs.reverbLevel)).append(",\n")
        sb.append("  \"recordingSyncOffsetMs\": ").append(prefs.recordingSyncOffsetMs).append('\n')
        sb.append("}\n")
        writeAtomically(runtimePrefsFile, sb.toString())
    }

    private fun formatFiniteFloat(value: Float): String =
        if (value.isFinite()) value.toString() else "0.0"

    private fun writeAtomically(target: Path, content: String) {
        val tmp = target.resolveSibling("${target.fileName}.tmp")
        runCatching {
            target.parent?.let { Files.createDirectories(it) }
            Files.writeString(tmp, content, StandardCharsets.UTF_8)
            try {
                Files.move(
                    tmp,
                    target,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING)
            }
        }.onFailure {
            runCatching { Files.deleteIfExists(tmp) }
        }
    }

    companion object {
        private const val MAX_SONG_PREFS = 500
        private const val SONG_PREFS_FILENAME = "song_prefs.json"
        private const val RUNTIME_AUDIO_PREFS_FILENAME = "runtime_audio_prefs.json"

        fun defaultDataDir(): Path {
            val localAppData = System.getenv("LOCALAPPDATA")
            if (!localAppData.isNullOrBlank()) {
                return Path.of(localAppData).resolve("SaltKTV")
            }
            val userHome = System.getProperty("user.home").orEmpty().ifBlank { "." }
            val winLocalAppData = Path.of(userHome, "AppData", "Local")
            return if (Files.isDirectory(winLocalAppData)) {
                winLocalAppData.resolve("SaltKTV")
            } else {
                Path.of(userHome, ".saltktv")
            }
        }
    }
}

private object MiniJson {

    fun quote(value: String): String {
        val sb = StringBuilder(value.length + 8)
        sb.append('"')
        for (ch in value) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append("\\u")
                        val hex = ch.code.toString(16).padStart(4, '0')
                        sb.append(hex)
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
        return sb.toString()
    }

    fun parse(input: String): Any? {
        val parser = Parser(input)
        val result = parser.parseValue()
        parser.skipWhitespace()
        require(parser.isAtEnd()) { "Unexpected trailing characters at ${parser.pos}" }
        return result
    }

    private class Parser(private val src: String) {
        var pos: Int = 0
            private set

        fun isAtEnd(): Boolean = pos >= src.length

        fun skipWhitespace() {
            while (pos < src.length) {
                when (src[pos]) {
                    ' ', '\t', '\r', '\n' -> pos++
                    else -> return
                }
            }
        }

        fun parseValue(): Any? {
            skipWhitespace()
            require(pos < src.length) { "Unexpected end of JSON" }
            return when (val c = src[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't' -> {
                    expectLiteral("true")
                    true
                }
                'f' -> {
                    expectLiteral("false")
                    false
                }
                'n' -> {
                    expectLiteral("null")
                    null
                }
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected character '$c' at $pos")
            }
        }

        private fun parseObject(): Map<String, Any?> {
            expectChar('{')
            skipWhitespace()
            val map = LinkedHashMap<String, Any?>()
            if (peekChar('}')) {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                if (peekChar('}')) {
                    pos++
                    break
                }
                val key = parseString()
                skipWhitespace()
                expectChar(':')
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                when {
                    peekChar(',') -> pos++
                    peekChar('}') -> {
                        pos++
                        break
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at $pos")
                }
            }
            return map
        }

        private fun parseArray(): List<Any?> {
            expectChar('[')
            skipWhitespace()
            val list = ArrayList<Any?>()
            if (peekChar(']')) {
                pos++
                return list
            }
            while (true) {
                skipWhitespace()
                if (peekChar(']')) {
                    pos++
                    break
                }
                list += parseValue()
                skipWhitespace()
                when {
                    peekChar(',') -> pos++
                    peekChar(']') -> {
                        pos++
                        break
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at $pos")
                }
            }
            return list
        }

        private fun parseString(): String {
            expectChar('"')
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        require(pos < src.length) { "Unterminated escape sequence" }
                        when (val esc = src[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                require(pos + 4 <= src.length) { "Incomplete unicode escape" }
                                val code = src.substring(pos, pos + 4).toInt(16)
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> throw IllegalArgumentException("Invalid escape '\\$esc'")
                        }
                    }
                    else -> sb.append(c)
                }
            }
            throw IllegalArgumentException("Unterminated string")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (peekChar('-')) pos++
            var digits = 0
            while (pos < src.length && src[pos] in '0'..'9') {
                pos++
                digits++
            }
            require(digits > 0) { "Invalid number at $start" }
            var isFloating = false
            if (peekChar('.')) {
                isFloating = true
                pos++
                var fracDigits = 0
                while (pos < src.length && src[pos] in '0'..'9') {
                    pos++
                    fracDigits++
                }
                require(fracDigits > 0) { "Invalid fraction at $start" }
            }
            if (pos < src.length && (src[pos] == 'e' || src[pos] == 'E')) {
                isFloating = true
                pos++
                if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) pos++
                var expDigits = 0
                while (pos < src.length && src[pos] in '0'..'9') {
                    pos++
                    expDigits++
                }
                require(expDigits > 0) { "Invalid exponent at $start" }
            }
            val token = src.substring(start, pos)
            return if (isFloating) {
                val d = token.toDouble()
                require(d.isFinite()) { "Non-finite number: $token" }
                d
            } else {
                token.toLongOrNull() ?: token.toDouble().also {
                    require(it.isFinite()) { "Non-finite number: $token" }
                }
            }
        }

        private fun peekChar(expected: Char): Boolean =
            pos < src.length && src[pos] == expected

        private fun expectChar(expected: Char) {
            require(pos < src.length && src[pos] == expected) {
                "Expected '$expected' at $pos"
            }
            pos++
        }

        private fun expectLiteral(literal: String) {
            require(src.regionMatches(pos, literal, 0, literal.length)) {
                "Expected '$literal' at $pos"
            }
            pos += literal.length
        }
    }
}
