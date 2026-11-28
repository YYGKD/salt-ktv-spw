package com.saltktv.spw.ktv.audio

import java.nio.file.Files
import java.nio.file.Path

object AccompanimentMatcher {

    private val AUDIO_EXTENSIONS = setOf("flac", "wav", "mp3", "m4a", "ogg", "opus", "aac", "ape", "wv")

    private val SUFFIX_KEYWORDS = listOf(
        "(伴奏)", "（伴奏）", "[伴奏]", "【伴奏】", " - 伴奏", "_伴奏", " 伴奏",
        "(纯伴奏)", "（纯伴奏）", " - 纯伴奏", "_纯伴奏",
        "(Instrumental)", "(instrumental)", " - Instrumental", "_instrumental", "_inst", " (inst)", "-inst",
        "(Off Vocal)", "(off vocal)", " - Off Vocal", "(Karaoke)", "(karaoke)"
    )

    fun findPairedInstrumental(originalAudioPath: String?): Path? {
        if (originalAudioPath.isNullOrBlank()) return null
        val original = runCatching { Path.of(originalAudioPath) }.getOrNull() ?: return null
        val parent = original.parent ?: return null
        if (!Files.isDirectory(parent)) return null

        val fileName = original.fileName?.toString() ?: return null
        val baseName = fileName.substringBeforeLast('.')

        // 1. Direct candidate filenames in the same directory and common accompaniment subfolders
        val dirs = listOf(
            parent,
            parent.resolve("伴奏"),
            parent.resolve("instrumental"),
            parent.resolve("Instrumental")
        )
        for (dir in dirs) {
            if (!Files.isDirectory(dir)) continue
            for (suffix in SUFFIX_KEYWORDS) {
                for (ext in AUDIO_EXTENSIONS) {
                    val candidate = dir.resolve("$baseName$suffix.$ext")
                    if (Files.isRegularFile(candidate) && candidate != original) {
                        return candidate
                    }
                }
            }
            // Fuzzy scan in small directories: file starts with baseName and contains accompaniment marker
            val fuzzy = runCatching {
                Files.list(dir).use { stream ->
                    stream
                        .filter { Files.isRegularFile(it) && it != original }
                        .filter { candidate ->
                            val name = candidate.fileName.toString()
                            val ext = name.substringAfterLast('.', "").lowercase()
                            if (ext !in AUDIO_EXTENSIONS) return@filter false
                            val stem = name.substringBeforeLast('.')
                            stem.startsWith(baseName, ignoreCase = true) &&
                                hasAccompanimentKeyword(stem.removePrefix(baseName))
                        }
                        .findFirst()
                        .orElse(null)
                }
            }.getOrNull()
            if (fuzzy != null) return fuzzy
        }
        return null
    }

    private fun hasAccompanimentKeyword(tail: String): Boolean {
        val lower = tail.lowercase()
        return lower.contains("伴奏") ||
            lower.contains("instrumental") ||
            lower.contains("off vocal") ||
            lower.contains("offvocal") ||
            lower.contains("karaoke") ||
            Regex("""(?:^|[\s\-_(\[（【])inst(?:$|[\s\-_)\]）】])""").containsMatchIn(lower)
    }
}
