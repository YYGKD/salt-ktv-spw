package com.saltktv.spw.ktv.audio

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

object AccompanimentMatcher {

    private val AUDIO_EXTENSIONS = setOf("flac", "wav", "mp3", "m4a", "ogg", "opus", "aac", "ape", "wv")
    private val FORMAT_RANK = mapOf(
        "flac" to 0,
        "wav" to 1,
        "ape" to 2,
        "wv" to 3,
        "m4a" to 4,
        "ogg" to 5,
        "opus" to 6,
        "aac" to 7,
        "mp3" to 8
    )
    private val BOUNDARY_DELIMITERS = setOf(' ', '-', '_', '(', '[', '（', '【', '.', '·')
    private const val CACHE_TTL_MS = 5_000L

    private val SUFFIX_KEYWORDS = listOf(
        "(伴奏)", "（伴奏）", "[伴奏]", "【伴奏】", " - 伴奏", "_伴奏", " 伴奏",
        "(纯伴奏)", "（纯伴奏）", " - 纯伴奏", "_纯伴奏",
        "(Instrumental)", "(instrumental)", " - Instrumental", "_instrumental", "_inst", " (inst)", "-inst",
        "(inst.)", " (inst.)", ".inst",
        "(Off Vocal)", "(off vocal)", " - Off Vocal", "(Karaoke)", "(karaoke)",
        "(伴唱)", "（伴唱）", "(消音)", "(无人声)", "(纯音乐)", "(KTV版)", "(ktv版)", " - Minus One"
    )

    private data class DirAudioEntry(
        val path: Path,
        val stem: String,
        val extLower: String
    )

    private data class CachedDirScan(
        val timestampMs: Long,
        val entries: List<DirAudioEntry>
    )

    private val dirCache = ConcurrentHashMap<Path, CachedDirScan>()

    fun clearCache() {
        dirCache.clear()
    }

    fun findPairedInstrumental(originalAudioPath: String?): Path? {
        if (originalAudioPath.isNullOrBlank()) return null
        val original = runCatching { Path.of(originalAudioPath) }.getOrNull() ?: return null
        val normOriginal = original.toAbsolutePath().normalize()
        val parent = original.parent ?: return null
        if (!Files.isDirectory(parent)) return null

        val fileName = original.fileName?.toString() ?: return null
        val baseName = fileName.substringBeforeLast('.')

        val dirs = listOf(
            parent,
            parent.resolve("伴奏"),
            parent.resolve("instrumental"),
            parent.resolve("Instrumental")
        )
        for (dir in dirs) {
            if (!Files.isDirectory(dir)) continue
            val entries = scanDirectoryCached(dir)
            if (entries.isEmpty()) continue

            // 1. Direct candidate suffixes (prefer lossless if multiple formats exist)
            for (suffix in SUFFIX_KEYWORDS) {
                val expectedStem = "$baseName$suffix"
                val exactMatch = entries
                    .filter {
                        it.path.toAbsolutePath().normalize() != normOriginal &&
                            it.stem.equals(expectedStem, ignoreCase = true)
                    }
                    .minByOrNull { FORMAT_RANK[it.extLower] ?: 99 }
                if (exactMatch != null) return exactMatch.path
            }

            // 2. Fuzzy scan: file starts with baseName + boundary delimiter and contains accompaniment keyword
            val fuzzyMatch = entries
                .filter { entry ->
                    if (entry.path.toAbsolutePath().normalize() == normOriginal) return@filter false
                    val stem = entry.stem
                    stem.length > baseName.length &&
                        stem.startsWith(baseName, ignoreCase = true) &&
                        stem[baseName.length] in BOUNDARY_DELIMITERS &&
                        hasAccompanimentKeyword(stem.substring(baseName.length))
                }
                .minByOrNull { FORMAT_RANK[it.extLower] ?: 99 }
            if (fuzzyMatch != null) return fuzzyMatch.path
        }
        return null
    }

    private fun scanDirectoryCached(dir: Path): List<DirAudioEntry> {
        val normDir = dir.toAbsolutePath().normalize()
        val now = System.currentTimeMillis()
        val cached = dirCache[normDir]
        if (cached != null && (now - cached.timestampMs) < CACHE_TTL_MS) {
            return cached.entries
        }
        val scanned = runCatching {
            Files.list(normDir).use { stream ->
                val list = ArrayList<DirAudioEntry>()
                stream.forEach { candidate ->
                    if (Files.isRegularFile(candidate)) {
                        val name = candidate.fileName.toString()
                        val ext = name.substringAfterLast('.', "").lowercase()
                        if (ext in AUDIO_EXTENSIONS) {
                            list += DirAudioEntry(
                                path = candidate,
                                stem = name.substringBeforeLast('.'),
                                extLower = ext
                            )
                        }
                    }
                }
                list
            }
        }.getOrDefault(emptyList())
        if (dirCache.size > 256) {
            dirCache.entries.removeIf { (now - it.value.timestampMs) >= CACHE_TTL_MS }
            if (dirCache.size > 256) dirCache.clear()
        }
        dirCache[normDir] = CachedDirScan(now, scanned)
        return scanned
    }

    private fun hasAccompanimentKeyword(tail: String): Boolean {
        val lower = tail.lowercase()
        return lower.contains("伴奏") ||
            lower.contains("纯音乐") ||
            lower.contains("消音") ||
            lower.contains("无人声") ||
            lower.contains("伴唱") ||
            lower.contains("ktv版") ||
            lower.contains("minus one") ||
            lower.contains("instrumental") ||
            lower.contains("off vocal") ||
            lower.contains("offvocal") ||
            lower.contains("karaoke") ||
            lower.contains("(inst.)") ||
            Regex("""(?:^|[\s\-_(\[（【.])inst\.?(?:$|[\s\-_)\]）】.])""").containsMatchIn(lower)
    }
}
