package com.saltktv.spw.ktv.audio

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

enum class TrackAiStatus {
    PAIRED,
    CACHED,
    PROCESSING,
    QUEUED,
    ON_DEMAND
}

data class PreseparationState(
    val enabled: Boolean = true,
    val activeJobPath: String? = null,
    val activeJobTitle: String? = null,
    val activeProgress: Float = 0f,
    val trackStates: Map<String, TrackAiStatus> = emptyMap(),
    val trackProgress: Map<String, Float> = emptyMap()
)

data class PartialSeparationData(
    val path: Path,
    val totalFrames: Int,
    val instBuf: ShortArray,
    val blockReady: BooleanArray,
    val doneCount: Int
)

/**
 * Single-threaded reactive AI separation scheduler:
 * - When enabled: separates the currently playing track first (prioritizing the playhead),
 *   then sequentially pre-separates queued songs in exact queue order (1st -> 2nd -> ...).
 * - Reacts immediately to queue reordering (top/insert-next/remove), track skips, or toggling OFF.
 * - When disabled: stays completely idle unless the user explicitly activates accompaniment/导唱 on
 *   the current track.
 */
internal class AiPreseparationCoordinator(
    private val activeSessionSupplier: () -> BassStagePlayer.StemStreamSession?,
    private val mdxProvider: () -> MdxVocalSeparator?,
    private val mdxErrorProvider: () -> String?,
    private val pcmDecoder: (Path) -> ShortArray?,
    private val isAiRequestedForActiveMix: () -> Boolean,
    private val activeStatusConsumer: (SeparationStatus) -> Unit
) : AutoCloseable {

    private val workLock = ReentrantLock()
    private val workCond = workLock.newCondition()

    @Volatile
    private var closed = false

    @Volatile
    private var enabled = true

    @Volatile
    private var queuedEntries: List<Pair<String, String>> = emptyList()

    private val partialLock = Any()
    private var partialJob: QueuedPartialJob? = null
    private val failedPaths = ConcurrentHashMap<String, Int>()

    private val _state = MutableStateFlow(PreseparationState(enabled = true))
    val state: StateFlow<PreseparationState> = _state.asStateFlow()

    private val workerThread: Thread = thread(
        isDaemon = true,
        name = "SaltKTV-AiQueueCoordinator",
        priority = (Thread.MIN_PRIORITY + 1).coerceIn(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY)
    ) {
        runLoop()
    }

    fun isEnabled(): Boolean = enabled

    fun setEnabled(enable: Boolean) {
        if (enabled == enable) return
        enabled = enable
        if (!enable) {
            synchronized(partialLock) {
                partialJob?.handedOff?.set(true)
                partialJob = null
            }
        }
        refreshQueueStatesSnapshot()
        notifyWorkAvailable()
    }

    fun updateQueue(entries: List<Pair<String, String>>) {
        val copy = entries.toList()
        if (copy != queuedEntries) {
            failedPaths.clear()
        }
        queuedEntries = copy
        val queuedNorm = copy.mapNotNull { runCatching { Path.of(it.first).toAbsolutePath().normalize() }.getOrNull() }.toSet()
        synchronized(partialLock) {
            val job = partialJob
            if (job != null && job.path.toAbsolutePath().normalize() !in queuedNorm) {
                job.handedOff.set(true)
                partialJob = null
            }
        }
        refreshQueueStatesSnapshot()
        notifyWorkAvailable()
    }

    fun notifyWorkAvailable() {
        workLock.withLock {
            workCond.signalAll()
        }
    }

    fun takePartialIfMatching(path: Path): PartialSeparationData? {
        val norm = path.toAbsolutePath().normalize()
        synchronized(partialLock) {
            val job = partialJob ?: return null
            if (job.path.toAbsolutePath().normalize() != norm) return null
            if (!job.handedOff.compareAndSet(false, true)) return null
            partialJob = null
            return PartialSeparationData(
                path = job.path,
                totalFrames = job.totalFrames,
                instBuf = job.instBuf,
                blockReady = job.blockReady.copyOf(),
                doneCount = job.doneCount
            )
        }
    }

    private fun refreshQueueStatesSnapshot(
        processingPath: String? = _state.value.activeJobPath,
        processingTitle: String? = _state.value.activeJobTitle,
        processingProgress: Float = _state.value.activeProgress
    ) {
        val snapshotQueue = queuedEntries
        val presepOn = enabled
        val activeSession = activeSessionSupplier()

        val statuses = LinkedHashMap<String, TrackAiStatus>(snapshotQueue.size + 1)
        val progresses = LinkedHashMap<String, Float>(snapshotQueue.size + 1)

        if (activeSession != null) {
            val pStr = activeSession.originalPath.toString()
            when {
                activeSession.pairedPath != null -> {
                    statuses[pStr] = TrackAiStatus.PAIRED
                    progresses[pStr] = 1f
                }
                activeSession.isComplete() -> {
                    statuses[pStr] = TrackAiStatus.CACHED
                    progresses[pStr] = 1f
                }
                pStr == processingPath -> {
                    statuses[pStr] = TrackAiStatus.PROCESSING
                    progresses[pStr] = activeSession.progressFraction()
                }
                presepOn || activeSession.aiExplicitlyRequested || isAiRequestedForActiveMix() -> {
                    statuses[pStr] = TrackAiStatus.QUEUED
                    progresses[pStr] = activeSession.progressFraction()
                }
                else -> {
                    statuses[pStr] = TrackAiStatus.ON_DEMAND
                    progresses[pStr] = activeSession.progressFraction()
                }
            }
        }

        val partialSnapshot = synchronized(partialLock) { partialJob?.let { it.path.toString() to it.progress() } }
        for ((rawPath, _) in snapshotQueue) {
            if (statuses.containsKey(rawPath)) continue
            val path = runCatching { Path.of(rawPath) }.getOrNull()
            val failCount = path?.let { failedPaths[normKey(it)] ?: 0 } ?: 0
            when {
                path == null -> Unit
                AccompanimentMatcher.findPairedInstrumental(rawPath) != null -> {
                    statuses[rawPath] = TrackAiStatus.PAIRED
                    progresses[rawPath] = 1f
                }
                MdxVocalSeparator.hasCachedInstrumental(path) -> {
                    statuses[rawPath] = TrackAiStatus.CACHED
                    progresses[rawPath] = 1f
                }
                failCount >= MAX_RETRIES -> {
                    statuses[rawPath] = TrackAiStatus.ON_DEMAND
                    progresses[rawPath] = 0f
                }
                rawPath == processingPath -> {
                    statuses[rawPath] = TrackAiStatus.PROCESSING
                    progresses[rawPath] = processingProgress
                }
                partialSnapshot != null && partialSnapshot.first == rawPath -> {
                    statuses[rawPath] = if (presepOn) TrackAiStatus.QUEUED else TrackAiStatus.ON_DEMAND
                    progresses[rawPath] = partialSnapshot.second
                }
                else -> {
                    statuses[rawPath] = if (presepOn) TrackAiStatus.QUEUED else TrackAiStatus.ON_DEMAND
                    progresses[rawPath] = 0f
                }
            }
        }

        _state.update {
            PreseparationState(
                enabled = presepOn,
                activeJobPath = processingPath,
                activeJobTitle = processingTitle,
                activeProgress = processingProgress,
                trackStates = statuses,
                trackProgress = progresses
            )
        }
    }

    private fun runLoop() {
        while (!closed && !Thread.currentThread().isInterrupted) {
            val activeSession = activeSessionSupplier()
            val presepOn = enabled
            if (activeSession != null && activeSession.needsAiSeparation(presepOn, isAiRequestedForActiveMix())) {
                processActiveSessionBlock(activeSession)
                workLock.withLock {
                    if (!closed) workCond.await(15L, java.util.concurrent.TimeUnit.MILLISECONDS)
                }
                continue
            }

            if (presepOn) {
                val mdxReady = mdxProvider() != null
                val nextTarget = if (mdxReady) findNextQueuedTarget() else null
                if (nextTarget != null) {
                    processQueuedTargetOneBlock(nextTarget.first, nextTarget.second)
                    workLock.withLock {
                        if (!closed) workCond.await(80L, TimeUnit.MILLISECONDS)
                    }
                    continue
                }
            }

            // Nothing pending right now (or mdxProvider unavailable); update snapshot to idle and park
            refreshQueueStatesSnapshot(processingPath = null, processingTitle = null, processingProgress = 0f)
            workLock.withLock {
                if (!closed && !hasPendingWork()) {
                    workCond.await()
                }
            }
        }
    }

    private fun hasPendingWork(): Boolean {
        val activeSession = activeSessionSupplier()
        if (activeSession != null && activeSession.needsAiSeparation(enabled, isAiRequestedForActiveMix())) {
            return mdxProvider() != null
        }
        if (enabled && mdxProvider() != null && findNextQueuedTarget() != null) {
            return true
        }
        return false
    }

    private fun processActiveSessionBlock(session: BassStagePlayer.StemStreamSession) {
        val mdx = mdxProvider()
        if (mdx == null) {
            activeStatusConsumer(
                SeparationStatus(
                    active = false,
                    aiAvailable = false,
                    completedBlocks = session.completedBlockCount(),
                    totalBlocks = session.blockCount,
                    errorMessage = mdxErrorProvider() ?: "ONNX Runtime 初始化失败"
                )
            )
            workLock.withLock {
                if (!closed) workCond.await(500L, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
            return
        }

        val pathStr = session.originalPath.toString()
        val title = session.originalPath.fileName?.toString()?.substringBeforeLast('.') ?: "当前曲目"
        refreshQueueStatesSnapshot(pathStr, title, session.progressFraction())

        try {
            session.separateOneNextBlock(mdx)
            refreshQueueStatesSnapshot(
                processingPath = if (session.isComplete()) null else pathStr,
                processingTitle = if (session.isComplete()) null else title,
                processingProgress = session.progressFraction()
            )
        } catch (err: Throwable) {
            if (!session.isClosed() && !closed) {
                activeStatusConsumer(
                    SeparationStatus(
                        active = false,
                        aiAvailable = true,
                        completedBlocks = session.completedBlockCount(),
                        totalBlocks = session.blockCount,
                        errorMessage = "AI 分离出错：${err.message ?: err::class.simpleName}"
                    )
                )
            }
        }
    }

    private fun normKey(path: Path): String = path.toAbsolutePath().normalize().toString()

    private fun recordFailure(path: Path) {
        val key = normKey(path)
        val count = failedPaths.merge(key, 1, Int::plus) ?: 1
        if (count >= MAX_RETRIES) {
            val norm = path.toAbsolutePath().normalize()
            synchronized(partialLock) {
                val job = partialJob
                if (job != null && job.path.toAbsolutePath().normalize() == norm) {
                    job.handedOff.set(true)
                    partialJob = null
                }
            }
            refreshQueueStatesSnapshot(processingPath = null, processingTitle = null, processingProgress = 0f)
        }
    }

    private fun findNextQueuedTarget(): Pair<Path, String>? {
        val snapshot = queuedEntries
        for ((rawPath, title) in snapshot) {
            val path = runCatching { Path.of(rawPath) }.getOrNull() ?: continue
            if ((failedPaths[normKey(path)] ?: 0) >= MAX_RETRIES) continue
            if (!Files.isRegularFile(path)) continue
            if (AccompanimentMatcher.findPairedInstrumental(rawPath) != null) continue
            if (MdxVocalSeparator.hasCachedInstrumental(path)) continue
            return path to title
        }
        return null
    }

    private fun processQueuedTargetOneBlock(targetPath: Path, title: String) {
        val mdx = mdxProvider()
        if (mdx == null) {
            workLock.withLock {
                if (!closed) workCond.await(500L, TimeUnit.MILLISECONDS)
            }
            return
        }
        if (closed || mdx.closed) return

        val normTarget = targetPath.toAbsolutePath().normalize()
        var job = synchronized(partialLock) {
            partialJob?.takeIf { !it.handedOff.get() && it.path.toAbsolutePath().normalize() == normTarget }
        }

        if (job == null) {
            val pcm = runCatching { pcmDecoder(targetPath) }.getOrNull()
            if (pcm == null || pcm.isEmpty()) {
                if (!closed) recordFailure(targetPath)
                return
            }
            if (closed) return
            val totalFrames = pcm.size / 2
            val blkCount = MdxVocalSeparator.blockCountFor(totalFrames)
            if (blkCount <= 0) {
                recordFailure(targetPath)
                return
            }
            val created = QueuedPartialJob(
                path = targetPath,
                title = title,
                origPcm = pcm,
                totalFrames = totalFrames,
                instBuf = ShortArray(totalFrames * 2),
                blockReady = BooleanArray(blkCount)
            )
            synchronized(partialLock) {
                partialJob = created
            }
            job = created
        }

        // Check before starting block whether we got preempted
        val activeSession = activeSessionSupplier()
        if (closed || !enabled || (activeSession != null && activeSession.needsAiSeparation(enabled, isAiRequestedForActiveMix()))) {
            return
        }

        val blkIdx: Int
        val initialProgress: Float
        synchronized(partialLock) {
            if (job.handedOff.get()) return
            blkIdx = job.nextBlockIndex()
            initialProgress = job.progress()
        }

        if (blkIdx >= 0) {
            refreshQueueStatesSnapshot(targetPath.toString(), title, initialProgress)
            val ok = runCatching {
                val prevReady = blkIdx > 0 && synchronized(partialLock) { job.blockReady[blkIdx - 1] }
                val nextReady = blkIdx + 1 < job.blockReady.size && synchronized(partialLock) { job.blockReady[blkIdx + 1] }
                mdx.separateBlockInto(
                    blockIndex = blkIdx,
                    origInterleaved = job.origPcm,
                    instInterleaved = job.instBuf,
                    totalFrames = job.totalFrames,
                    prevBlockReady = prevReady,
                    nextBlockReady = nextReady
                )
            }.isSuccess
            if (!ok) {
                if (!closed) recordFailure(targetPath)
                return
            }
            if (closed || mdx.closed) return
        }

        val completedAll: Boolean
        val progressNow: Float
        synchronized(partialLock) {
            if (job.handedOff.get()) return
            if (blkIdx >= 0) {
                job.markDone(blkIdx)
            }
            completedAll = job.doneCount >= job.blockReady.size
            progressNow = job.progress()
        }

        if (completedAll) {
            MdxVocalSeparator.saveCachedInstrumentalSync(targetPath, job.totalFrames, job.instBuf)
            synchronized(partialLock) {
                if (partialJob === job) {
                    partialJob = null
                }
            }
            failedPaths.remove(normKey(targetPath))
            refreshQueueStatesSnapshot(processingPath = null, processingTitle = null, processingProgress = 0f)
        } else {
            refreshQueueStatesSnapshot(targetPath.toString(), title, progressNow)
        }
    }

    override fun close() {
        closed = true
        notifyWorkAvailable()
        workerThread.interrupt()
        if (workerThread !== Thread.currentThread()) {
            runCatching { workerThread.join(5000L) }
        }
        synchronized(partialLock) {
            partialJob?.handedOff?.set(true)
            partialJob = null
        }
    }

    private class QueuedPartialJob(
        val path: Path,
        val title: String,
        val origPcm: ShortArray,
        val totalFrames: Int,
        val instBuf: ShortArray,
        val blockReady: BooleanArray
    ) {
        val handedOff = AtomicBoolean(false)

        var doneCount: Int = 0
            private set

        fun nextBlockIndex(): Int {
            for (i in blockReady.indices) {
                if (!blockReady[i]) return i
            }
            return -1
        }

        fun markDone(idx: Int) {
            if (!blockReady[idx]) {
                blockReady[idx] = true
                doneCount++
            }
        }

        fun progress(): Float {
            return if (blockReady.isNotEmpty()) (doneCount.toFloat() / blockReady.size.toFloat()).coerceIn(0f, 1f) else 0f
        }
    }

    private companion object {
        const val MAX_RETRIES = 2
    }
}
