@file:Suppress("unused")

package com.saltktv.spw.ktv

import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint
import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.LyricsLine
import com.xuncorp.spw.workshop.api.PlaybackExtensionPoint.MediaItem
import org.pf4j.Extension

@Extension
class KtvPlaybackExtension : PlaybackExtensionPoint {

    override fun onStateChanged(state: PlaybackExtensionPoint.State) {
        PluginRuntime.engine?.onHostStateChanged(state)
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        PluginRuntime.engine?.onHostIsPlayingChanged(isPlaying)
    }

    override fun onSeekTo(position: Long) {
        PluginRuntime.engine?.onHostSeekTo(position)
    }

    override fun onPositionUpdated(position: Long) {
        PluginRuntime.engine?.onHostPositionUpdated(position)
    }

    override fun onBeforeLoadLyrics(mediaItem: MediaItem): String? {
        PluginRuntime.engine?.onHostBeforeLoadLyrics(mediaItem)
        return null
    }

    override fun onLyricsLinesUpdated(lyricsLines: List<LyricsLine>) {
        PluginRuntime.engine?.onHostLyricsLinesUpdated(lyricsLines)
    }
}
