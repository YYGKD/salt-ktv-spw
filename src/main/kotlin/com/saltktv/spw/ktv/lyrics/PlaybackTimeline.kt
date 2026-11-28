package com.saltktv.spw.ktv.lyrics

/**
 * High-precision monotonic playback timeline controller.
 * Smoothly interpolates SPW's 1 Hz updates to 60 FPS in Follow Mode, and accepts high-frequency
 * BASS stream position anchors in Stage Mode.
 */
class PlaybackTimeline(
    private val clockNanos: () -> Long = System::nanoTime
) {
    private val lock = Any()

    private var anchorPosMs: Double = 0.0
    private var anchorNanos: Long = clockNanos()
    private var playing: Boolean = false
    private var buffering: Boolean = false
    private var ended: Boolean = false
    private var durationMs: Long = 0L
    private var playbackRate: Double = 1.0

    private var seekTargetMs: Long = -1L
    private var seekExpiresNanos: Long = 0L
    private var preSeekPosMs: Double = 0.0

    fun reset() {
        synchronized(lock) {
            anchorPosMs = 0.0
            anchorNanos = clockNanos()
            playing = false
            buffering = false
            ended = false
            durationMs = 0L
            playbackRate = 1.0
            seekTargetMs = -1L
            seekExpiresNanos = 0L
        }
    }

    fun onTrackChanged(newDurationMs: Long, startPosMs: Long = 0L) {
        synchronized(lock) {
            durationMs = newDurationMs.coerceAtLeast(0L)
            anchorPosMs = startPosMs.toDouble()
            anchorNanos = clockNanos()
            ended = false
            seekTargetMs = -1L
        }
    }

    fun onIsPlayingChanged(isPlaying: Boolean) {
        synchronized(lock) {
            val now = clockNanos()
            val cur = computeLocked(now)
            anchorPosMs = cur
            anchorNanos = now
            playing = isPlaying
            if (isPlaying && durationMs > 0L && cur < durationMs - 250L) {
                ended = false
            }
        }
    }

    fun onBufferingChanged(isBuffering: Boolean) {
        synchronized(lock) {
            val now = clockNanos()
            anchorPosMs = computeLocked(now)
            anchorNanos = now
            buffering = isBuffering
            if (!isBuffering) ended = false
        }
    }

    fun onEnded() {
        synchronized(lock) {
            val now = clockNanos()
            anchorPosMs = if (durationMs > 0L) durationMs.toDouble() else computeLocked(now)
            anchorNanos = now
            playing = false
            ended = true
        }
    }

    fun onSeekTo(positionMs: Long) {
        synchronized(lock) {
            val now = clockNanos()
            preSeekPosMs = computeLocked(now)
            val clamped = clampDuration(positionMs.toDouble())
            anchorPosMs = clamped
            anchorNanos = now
            seekTargetMs = positionMs
            seekExpiresNanos = now + 2_500_000_000L
            ended = false
        }
    }

    fun onPositionUpdated(positionMs: Long, directHardwareClock: Boolean = false) {
        synchronized(lock) {
            val now = clockNanos()
            val reported = clampDuration(positionMs.toDouble())

            if (directHardwareClock) {
                anchorPosMs = reported
                anchorNanos = now
                seekTargetMs = -1L
                return
            }

            // Filter out stale 1 Hz SPW callbacks arriving right after a user seek.
            if (seekTargetMs >= 0L) {
                if (now <= seekExpiresNanos) {
                    val nearTarget = kotlin.math.abs(reported - seekTargetMs) <= 1500.0
                    val looksStale = kotlin.math.abs(reported - preSeekPosMs) <= 800.0 &&
                        kotlin.math.abs(seekTargetMs - preSeekPosMs) > 1200.0
                    if (looksStale && !nearTarget) {
                        return
                    }
                    seekTargetMs = -1L
                } else {
                    seekTargetMs = -1L
                }
            }

            val predicted = computeLocked(now)
            val residual = reported - predicted
            val absResidual = kotlin.math.abs(residual)
            anchorPosMs = when {
                !playing || buffering || ended -> reported
                absResidual <= 120.0 -> reported
                absResidual <= 800.0 -> predicted + residual * 0.25
                else -> reported
            }
            anchorNanos = now
        }
    }

    fun currentTimeMs(): Long {
        synchronized(lock) {
            return computeLocked(clockNanos()).toLong().coerceAtLeast(0L)
        }
    }

    fun isPlaying(): Boolean {
        synchronized(lock) {
            return playing && !buffering && !ended
        }
    }

    private fun computeLocked(nowNanos: Long): Double {
        if (!playing || buffering || ended) return anchorPosMs
        val elapsedMs = ((nowNanos - anchorNanos) / 1_000_000.0).coerceIn(0.0, 2500.0)
        val extrapolated = anchorPosMs + elapsedMs * playbackRate
        val cappedBySeek = if (seekTargetMs >= 0L && nowNanos <= seekExpiresNanos) {
            maxOf(extrapolated, anchorPosMs)
        } else {
            extrapolated
        }
        return clampDuration(cappedBySeek)
    }

    private fun clampDuration(pos: Double): Double {
        val nonNeg = pos.coerceAtLeast(0.0)
        return if (durationMs > 0L) nonNeg.coerceAtMost(durationMs.toDouble()) else nonNeg
    }
}
