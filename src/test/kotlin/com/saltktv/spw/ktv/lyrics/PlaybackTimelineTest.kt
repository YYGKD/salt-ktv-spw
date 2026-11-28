package com.saltktv.spw.ktv.lyrics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackTimelineTest {

    @Test
    fun interpolatesBetweenOneHzAnchorsAndRejectsStalePreSeekUpdates() {
        var nowNs = 0L
        val timeline = PlaybackTimeline(clockNanos = { nowNs })

        timeline.onTrackChanged(200_000L, 0L)
        timeline.onIsPlayingChanged(true)
        timeline.onPositionUpdated(10_000L)

        // Advance 450 ms smoothly without new host callback
        nowNs += 450_000_000L
        assertEquals(10_450L, timeline.currentTimeMs())

        // Seek forward to 80_000 ms
        timeline.onSeekTo(80_000L)
        assertEquals(80_000L, timeline.currentTimeMs())

        // Stale 1 Hz update near 10_900 ms arrives right after seek -> ignored
        nowNs += 150_000_000L
        timeline.onPositionUpdated(10_900L)
        assertTrue(timeline.currentTimeMs() >= 80_100L)

        // Pause freezes clock
        val pausedAt = timeline.currentTimeMs()
        timeline.onIsPlayingChanged(false)
        nowNs += 1_000_000_000L
        assertEquals(pausedAt, timeline.currentTimeMs())
    }
}
