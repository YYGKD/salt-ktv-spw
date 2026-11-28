package com.saltktv.spw.ktv.library

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    fun remove(queueId: Long): Boolean {
        synchronized(lock) {
            val before = _queue.value
            val after = before.filterNot { it.queueId == queueId }
            if (after.size == before.size) return false
            _queue.value = after
            return true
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
}
