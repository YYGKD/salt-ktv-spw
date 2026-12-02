package com.saltktv.spw.ktv.library

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicLong

data class QueuedSong(
    val queueId: Long,
    val item: MediaItem,
    val requestedBy: String = "本机点歌",
    val orderedAtMs: Long = System.currentTimeMillis()
)

data class SongScoreSummary(
    val finalScore: Int,
    val rank: String,
    val pitchAccuracyPercent: Int,
    val rhythmActivityPercent: Int,
    val bestCombo: Int,
    val gradedLines: Int
)

data class SungRecord(
    val item: MediaItem,
    val score: SongScoreSummary?,
    val finishedAtMs: Long = System.currentTimeMillis()
)

class KtvQueueManager {
    private val lock = Any()
    private val idGen = AtomicLong(1L)

    private val _queue = MutableStateFlow<List<QueuedSong>>(emptyList())
    val queue: StateFlow<List<QueuedSong>> = _queue.asStateFlow()

    private val _current = MutableStateFlow<QueuedSong?>(null)
    val current: StateFlow<QueuedSong?> = _current.asStateFlow()

    private val _history = MutableStateFlow<List<SungRecord>>(emptyList())
    val history: StateFlow<List<SungRecord>> = _history.asStateFlow()

    fun enqueue(item: MediaItem, requestedBy: String = "本机点歌"): QueuedSong {
        val entry = QueuedSong(idGen.getAndIncrement(), item, requestedBy)
        synchronized(lock) {
            _queue.value = _queue.value + entry
        }
        return entry
    }

    fun insertNext(item: MediaItem, requestedBy: String = "本机点歌"): QueuedSong {
        val entry = QueuedSong(idGen.getAndIncrement(), item, requestedBy)
        synchronized(lock) {
            _queue.value = listOf(entry) + _queue.value
        }
        return entry
    }

    fun setCurrentDirect(item: MediaItem, requestedBy: String = "本机点歌"): QueuedSong {
        val entry = QueuedSong(idGen.getAndIncrement(), item, requestedBy)
        synchronized(lock) {
            _current.value = entry
        }
        return entry
    }

    fun moveToTop(queueId: Long): Boolean {
        synchronized(lock) {
            val list = _queue.value.toMutableList()
            val idx = list.indexOfFirst { it.queueId == queueId }
            if (idx <= 0) return false
            val target = list.removeAt(idx)
            list.add(0, target)
            _queue.value = list
            return true
        }
    }

    fun moveUp(queueId: Long): Boolean {
        synchronized(lock) {
            val list = _queue.value.toMutableList()
            val idx = list.indexOfFirst { it.queueId == queueId }
            if (idx <= 0) return false
            val item = list.removeAt(idx)
            list.add(idx - 1, item)
            _queue.value = list
            return true
        }
    }

    fun moveDown(queueId: Long): Boolean {
        synchronized(lock) {
            val list = _queue.value.toMutableList()
            val idx = list.indexOfFirst { it.queueId == queueId }
            if (idx < 0 || idx >= list.size - 1) return false
            val item = list.removeAt(idx)
            list.add(idx + 1, item)
            _queue.value = list
            return true
        }
    }

    fun remove(queueId: Long): Boolean {
        synchronized(lock) {
            val before = _queue.value
            val after = before.filterNot { it.queueId == queueId }
            if (after.size == before.size) return false
            _queue.value = after
            return true
        }
    }

    /**
     * Removes a queued entry by id and returns it, without touching [current].
     * Used for click-to-sing from the remote queue list.
     */
    fun popByQueueId(queueId: Long): QueuedSong? {
        synchronized(lock) {
            val list = _queue.value.toMutableList()
            val idx = list.indexOfFirst { it.queueId == queueId }
            if (idx < 0) return null
            val entry = list.removeAt(idx)
            _queue.value = list
            return entry
        }
    }

    fun containsTrack(path: String): Boolean {
        if (path.isBlank()) return false
        synchronized(lock) {
            if (_current.value?.item?.path == path) return true
            return _queue.value.any { it.item.path == path }
        }
    }

    fun clearQueue() {
        synchronized(lock) {
            _queue.value = emptyList()
        }
    }

    fun popNext(): QueuedSong? {
        synchronized(lock) {
            val list = _queue.value
            if (list.isEmpty()) {
                _current.value = null
                return null
            }
            val next = list.first()
            _queue.value = list.drop(1)
            _current.value = next
            return next
        }
    }

    fun clearCurrent() {
        synchronized(lock) {
            _current.value = null
        }
    }

    fun recordFinished(item: MediaItem, score: SongScoreSummary?) {
        synchronized(lock) {
            val updated = (listOf(SungRecord(item, score)) + _history.value).take(50)
            _history.value = updated
        }
    }

    // ---------------------------------------------------------------------
    // Lightweight zero-dependency JSON persistence
    // ---------------------------------------------------------------------

    private val fileWriteLock = Any()

    fun saveTo(file: Path) {
        synchronized(fileWriteLock) {
            val json = synchronized(lock) { buildStateJson() }
            var temp: Path? = null
            runCatching {
                val parent = file.parent
                if (parent != null) {
                    Files.createDirectories(parent)
                    temp = Files.createTempFile(parent, "queue_state.", ".tmp")
                } else {
                    temp = Files.createTempFile("queue_state.", ".tmp")
                }
                val tmpFile = temp!!
                Files.writeString(tmpFile, json, StandardCharsets.UTF_8)
                try {
                    Files.move(tmpFile, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: Throwable) {
                    Files.move(tmpFile, file, StandardCopyOption.REPLACE_EXISTING)
                }
                temp = null
            }
            temp?.let { runCatching { Files.deleteIfExists(it) } }
        }
    }

    fun loadFrom(file: Path, trackLookup: (id: String, path: String) -> MediaItem?) {
        val text = runCatching {
            if (Files.isRegularFile(file)) Files.readString(file, StandardCharsets.UTF_8) else null
        }.getOrNull() ?: return
        val root = runCatching { MiniJson.parse(text) as? Map<*, *> }.getOrNull() ?: return
        val queueRaw = root["queue"] as? List<*> ?: emptyList<Any?>()
        val historyRaw = root["history"] as? List<*> ?: emptyList<Any?>()

        val restoredQueue = ArrayList<QueuedSong>()
        for (raw in queueRaw) {
            val obj = raw as? Map<*, *> ?: continue
            val id = obj["id"] as? String ?: ""
            val path = obj["path"] as? String ?: ""
            val item = trackLookup(id, path) ?: continue
            val requestedBy = ((obj["requestedBy"] as? String) ?: (obj["by"] as? String))
                ?.takeIf { it.isNotBlank() } ?: "本机点歌"
            restoredQueue += QueuedSong(idGen.getAndIncrement(), item, requestedBy)
        }

        val restoredHistory = ArrayList<SungRecord>()
        for (raw in historyRaw) {
            val obj = raw as? Map<*, *> ?: continue
            val id = obj["id"] as? String ?: ""
            val path = obj["path"] as? String ?: ""
            val item = trackLookup(id, path) ?: continue
            val finishedAtMs = (obj["finishedAtMs"] as? Number)?.toLong() ?: System.currentTimeMillis()
            val score = parseScore(obj["score"] as? Map<*, *>)
            restoredHistory += SungRecord(item, score, finishedAtMs)
        }

        synchronized(lock) {
            _queue.value = restoredQueue
            _history.value = restoredHistory.take(50)
        }
    }

    private fun buildStateJson(): String {
        val queueSnapshot = _queue.value
        val historySnapshot = _history.value.take(50)
        return buildString {
            append("{\"queue\":[")
            queueSnapshot.forEachIndexed { idx, entry ->
                if (idx > 0) append(',')
                append("{\"id\":\"").append(jsonEscape(entry.item.id)).append("\",")
                append("\"path\":\"").append(jsonEscape(entry.item.path)).append("\",")
                append("\"requestedBy\":\"").append(jsonEscape(entry.requestedBy)).append("\"}")
            }
            append("],\"history\":[")
            historySnapshot.forEachIndexed { idx, record ->
                if (idx > 0) append(',')
                append("{\"id\":\"").append(jsonEscape(record.item.id)).append("\",")
                append("\"path\":\"").append(jsonEscape(record.item.path)).append("\",")
                append("\"finishedAtMs\":").append(record.finishedAtMs)
                record.score?.let { score ->
                    append(",\"score\":{")
                    append("\"finalScore\":").append(score.finalScore).append(',')
                    append("\"rank\":\"").append(jsonEscape(score.rank)).append("\",")
                    append("\"pitchAccuracyPercent\":").append(score.pitchAccuracyPercent).append(',')
                    append("\"rhythmActivityPercent\":").append(score.rhythmActivityPercent).append(',')
                    append("\"bestCombo\":").append(score.bestCombo).append(',')
                    append("\"gradedLines\":").append(score.gradedLines)
                    append('}')
                }
                append('}')
            }
            append("]}")
        }
    }

    private fun parseScore(map: Map<*, *>?): SongScoreSummary? {
        if (map == null) return null
        return SongScoreSummary(
            finalScore = (map["finalScore"] as? Number)?.toInt() ?: 0,
            rank = map["rank"] as? String ?: "",
            pitchAccuracyPercent = (map["pitchAccuracyPercent"] as? Number)?.toInt() ?: 0,
            rhythmActivityPercent = (map["rhythmActivityPercent"] as? Number)?.toInt() ?: 0,
            bestCombo = (map["bestCombo"] as? Number)?.toInt() ?: 0,
            gradedLines = (map["gradedLines"] as? Number)?.toInt() ?: 0
        )
    }

    private fun jsonEscape(text: String): String {
        val sb = StringBuilder(text.length + 8)
        for (ch in text) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code < 0x20) {
                    sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                } else {
                    sb.append(ch)
                }
            }
        }
        return sb.toString()
    }

    /** Minimal JSON reader/writer support (objects, arrays, strings, numbers, booleans, null). */
    private object MiniJson {
        fun parse(text: String): Any? {
            val parser = Parser(text)
            val value = parser.parseValue()
            parser.skipWhitespace()
            return value
        }

        private class Parser(private val text: String) {
            private var index = 0

            fun skipWhitespace() {
                while (index < text.length && text[index].isWhitespace()) index++
            }

            fun parseValue(): Any? {
                skipWhitespace()
                if (index >= text.length) return null
                return when (text[index]) {
                    '{' -> parseObject()
                    '[' -> parseArray()
                    '"' -> parseString()
                    't' -> { expect("true"); true }
                    'f' -> { expect("false"); false }
                    'n' -> { expect("null"); null }
                    else -> parseNumber()
                }
            }

            private fun parseObject(): Map<String, Any?> {
                val result = LinkedHashMap<String, Any?>()
                index++ // {
                skipWhitespace()
                if (index < text.length && text[index] == '}') {
                    index++
                    return result
                }
                while (index < text.length) {
                    skipWhitespace()
                    val key = parseString()
                    skipWhitespace()
                    if (index < text.length && text[index] == ':') index++
                    result[key] = parseValue()
                    skipWhitespace()
                    if (index < text.length && text[index] == ',') {
                        index++
                        continue
                    }
                    if (index < text.length && text[index] == '}') {
                        index++
                        break
                    }
                    break
                }
                return result
            }

            private fun parseArray(): List<Any?> {
                val result = ArrayList<Any?>()
                index++ // [
                skipWhitespace()
                if (index < text.length && text[index] == ']') {
                    index++
                    return result
                }
                while (index < text.length) {
                    result += parseValue()
                    skipWhitespace()
                    if (index < text.length && text[index] == ',') {
                        index++
                        continue
                    }
                    if (index < text.length && text[index] == ']') {
                        index++
                        break
                    }
                    break
                }
                return result
            }

            private fun parseString(): String {
                skipWhitespace()
                if (index >= text.length || text[index] != '"') return ""
                index++
                val sb = StringBuilder()
                while (index < text.length) {
                    val ch = text[index]
                    if (ch == '"') {
                        index++
                        break
                    }
                    if (ch == '\\' && index + 1 < text.length) {
                        val esc = text[index + 1]
                        when (esc) {
                            '"' -> { sb.append('"'); index += 2 }
                            '\\' -> { sb.append('\\'); index += 2 }
                            '/' -> { sb.append('/'); index += 2 }
                            'b' -> { sb.append('\b'); index += 2 }
                            'f' -> { sb.append('\u000C'); index += 2 }
                            'n' -> { sb.append('\n'); index += 2 }
                            'r' -> { sb.append('\r'); index += 2 }
                            't' -> { sb.append('\t'); index += 2 }
                            'u' -> {
                                if (index + 6 <= text.length) {
                                    val code = text.substring(index + 2, index + 6).toIntOrNull(16)
                                    if (code != null) {
                                        sb.append(code.toChar())
                                        index += 6
                                    } else {
                                        sb.append(esc)
                                        index += 2
                                    }
                                } else {
                                    sb.append(esc)
                                    index += 2
                                }
                            }
                            else -> { sb.append(esc); index += 2 }
                        }
                    } else {
                        sb.append(ch)
                        index++
                    }
                }
                return sb.toString()
            }

            private fun parseNumber(): Any? {
                val start = index
                if (index < text.length && (text[index] == '-' || text[index] == '+')) index++
                while (index < text.length && (text[index].isDigit() || text[index] == '.' ||
                        text[index] == 'e' || text[index] == 'E' || text[index] == '-' || text[index] == '+')
                ) {
                    index++
                }
                val raw = text.substring(start, index)
                if (raw.isEmpty()) return null
                return raw.toLongOrNull() ?: raw.toDoubleOrNull()
            }

            private fun expect(literal: String) {
                if (text.startsWith(literal, index)) {
                    index += literal.length
                }
            }
        }
    }
}
