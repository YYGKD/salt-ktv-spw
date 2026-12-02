package com.saltktv.spw.ktv.library

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.PluginPermissionDeniedException
import com.xuncorp.spw.workshop.api.WorkshopApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.text.Collator
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CompletionException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class IndexedTrack(
    val item: MediaItem,
    val titleInitials: String,
    val artistInitials: String
)

data class LibraryState(
    val loading: Boolean = false,
    val permissionGranted: Boolean = true,
    val errorMessage: String? = null,
    val tracks: List<IndexedTrack> = emptyList()
)

class LibraryIndex(
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(LibraryState())
    val state: StateFlow<LibraryState> = _state.asStateFlow()

    @Volatile
    private var tracksById: ConcurrentHashMap<String, MediaItem> = ConcurrentHashMap()
    @Volatile
    private var tracksByPath: ConcurrentHashMap<String, MediaItem> = ConcurrentHashMap()

    private val coverCache: MutableMap<String, ByteArray> = Collections.synchronizedMap(
        object : LinkedHashMap<String, ByteArray>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?): Boolean {
                return size > 48
            }
        }
    )

    @Volatile
    private var refreshJob: Job? = null

    fun refresh(force: Boolean = false) {
        if (!force && _state.value.tracks.isNotEmpty()) return
        val granted = runCatching {
            WorkshopApi.manager.isPermissionGranted(PluginPermission.LIBRARY_READ)
        }.getOrDefault(false)
        if (!granted) {
            _state.value = LibraryState(
                loading = false,
                permissionGranted = false,
                errorMessage = "未授予“读取曲库 (LIBRARY_READ)”权限，无法加载点歌台曲库；请在 SPW 模组管理中重新启用并授权。"
            )
            return
        }

        refreshJob?.cancel()
        refreshJob = scope.launch(Dispatchers.IO) {
            _state.value = _state.value.copy(loading = true, permissionGranted = true, errorMessage = null)
            try {
                val allItems = ArrayList<MediaItem>()
                var afterId: String? = null
                val pageSize = 500
                while (true) {
                    val page = WorkshopApi.library.getTracks(afterId, pageSize)
                        .toCompletableFuture()
                        .get(15, TimeUnit.SECONDS)
                    if (page.isEmpty()) break
                    allItems.addAll(page)
                    if (page.size < pageSize) break
                    val nextId = page.last().id
                    // Defensive guard: a buggy/duplicate cursor must never spin forever.
                    if (nextId == afterId || nextId.isBlank()) break
                    afterId = nextId
                }

                val collator = Collator.getInstance(Locale.CHINA).apply {
                    strength = Collator.PRIMARY
                }
                val newById = ConcurrentHashMap<String, MediaItem>(allItems.size)
                val newByPath = ConcurrentHashMap<String, MediaItem>(allItems.size)
                val indexed = allItems
                    .filter { it.path.isNotBlank() }
                    .map { item ->
                        newById[item.id] = item
                        newByPath[item.path] = item
                        IndexedTrack(
                            item = item,
                            titleInitials = PinyinSearch.toInitials(item.title),
                            artistInitials = PinyinSearch.toInitials(item.artist)
                        )
                    }
                    .sortedWith { a, b ->
                        val artistA = a.item.artist.trim()
                        val artistB = b.item.artist.trim()
                        val emptyA = artistA.isEmpty()
                        val emptyB = artistB.isEmpty()
                        if (emptyA != emptyB) {
                            return@sortedWith if (emptyA) 1 else -1
                        }
                        val artistCmp = collator.compare(artistA, artistB)
                        if (artistCmp != 0) artistCmp else collator.compare(a.item.title.trim(), b.item.title.trim())
                    }

                // Atomic swap so deleted tracks disappear from lookups immediately.
                tracksById = newById
                tracksByPath = newByPath
                _state.value = LibraryState(
                    loading = false,
                    permissionGranted = true,
                    errorMessage = null,
                    tracks = indexed
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                val cause = (t as? CompletionException)?.cause ?: t.cause ?: t
                val denied = cause is PluginPermissionDeniedException
                _state.value = _state.value.copy(
                    loading = false,
                    permissionGranted = !denied,
                    errorMessage = if (denied) {
                        "未授予“读取曲库 (LIBRARY_READ)”权限，无法读取曲库"
                    } else {
                        "读取曲库失败：${cause.message ?: cause::class.simpleName}"
                    }
                )
            }
        }
    }

    fun search(query: String, favoritesOnly: Boolean = false, limit: Int = Int.MAX_VALUE): List<IndexedTrack> {
        val list = _state.value.tracks
        if (list.isEmpty()) return emptyList()
        val result = ArrayList<IndexedTrack>(minOf(limit, list.size))
        for (entry in list) {
            if (favoritesOnly && !entry.item.isFavorite) continue
            if (PinyinSearch.matches(
                    query = query,
                    title = entry.item.title,
                    artist = entry.item.artist,
                    album = entry.item.album,
                    cachedTitleInitials = entry.titleInitials,
                    cachedArtistInitials = entry.artistInitials
                )
            ) {
                result += entry
                if (result.size >= limit) break
            }
        }
        return result
    }

    fun findById(id: String): MediaItem? = tracksById[id]

    fun findByPath(path: String): MediaItem? = tracksByPath[path]

    /** Distinct artists sorted by track count (descending), for desktop artist filter chips. */
    fun topArtists(limit: Int = 40): List<Pair<String, Int>> {
        val counts = HashMap<String, Int>()
        for (track in _state.value.tracks) {
            val artist = track.item.artist.trim()
            if (artist.isEmpty()) continue
            counts[artist] = (counts[artist] ?: 0) + 1
        }
        return counts.entries
            .sortedWith(
                compareByDescending<Map.Entry<String, Int>> { it.value }
                    .thenBy { it.key }
            )
            .take(limit.coerceAtLeast(0))
            .map { it.key to it.value }
    }

    fun loadCoverAsync(trackId: String, onLoaded: (ByteArray?) -> Unit) {
        if (trackId.isBlank()) {
            onLoaded(null)
            return
        }
        coverCache[trackId]?.let { cached ->
            onLoaded(cached)
            return
        }
        val granted = runCatching {
            WorkshopApi.manager.isPermissionGranted(PluginPermission.LIBRARY_READ)
        }.getOrDefault(false)
        if (!granted) {
            onLoaded(null)
            return
        }
        scope.launch(Dispatchers.IO) {
            val bytes = runCatching {
                WorkshopApi.library.getCoverById(trackId)
                    .toCompletableFuture()
                    .get(8, TimeUnit.SECONDS)
            }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) {
                coverCache[trackId] = bytes
            }
            onLoaded(bytes)
        }
    }

    fun clear() {
        refreshJob?.cancel()
        refreshJob = null
        coverCache.clear()
        tracksById = ConcurrentHashMap()
        tracksByPath = ConcurrentHashMap()
    }
}
