package com.saltktv.spw.ktv.lyrics

import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

object LyricsResolver {

    private val ACCOMPANIMENT_SUFFIX_REGEX = Regex(
        """(?i)(?:\s*[-_]\s*|\s*[(\[（【])?(?:伴奏|纯伴奏|消音|off\s*vocal|instrumental|inst|karaoke|backing\s*track)(?:[)\]）】])?$"""
    )

    private val LYRIC_EXTENSIONS = listOf("ttml", "elrc", "spl", "lrc", "qrc")

    fun resolveForTrack(audioPath: String?): KaraokeLyrics {
        if (audioPath.isNullOrBlank()) return KaraokeLyrics.EMPTY
        val path = runCatching { Path.of(audioPath) }.getOrNull() ?: return KaraokeLyrics.EMPTY

        // 1. Check sidecar lyric files next to the audio file (and in a ./lyrics subfolder)
        findSidecarLyrics(path)?.let { return it }

        // 2. Fallback: read embedded lyrics tag via host jaudiotagger if present
        readEmbeddedTagLyrics(path)?.let { embedded ->
            val parsed = LyricsParser.parse(embedded)
            if (parsed.lines.isNotEmpty()) return parsed.copy(source = "embedded-${parsed.source}")
        }

        return KaraokeLyrics.EMPTY
    }

    private fun findSidecarLyrics(audioPath: Path): KaraokeLyrics? {
        val dir = audioPath.parent ?: return null
        val fileName = audioPath.fileName?.toString() ?: return null
        val baseName = fileName.substringBeforeLast('.')
        val strippedBase = baseName.replace(ACCOMPANIMENT_SUFFIX_REGEX, "").trim()

        val candidateDirs = listOf(dir, dir.resolve("lyrics"), dir.resolve("Lyrics"))
        val candidateNames = linkedSetOf(baseName, strippedBase).filter { it.isNotBlank() }

        for (candidateDir in candidateDirs) {
            if (!Files.isDirectory(candidateDir)) continue
            for (name in candidateNames) {
                for (ext in LYRIC_EXTENSIONS) {
                    val candidateFile = candidateDir.resolve("$name.$ext")
                    if (Files.isRegularFile(candidateFile)) {
                        val content = readTextSmart(candidateFile) ?: continue
                        val parsed = LyricsParser.parse(content, ext)
                        if (parsed.lines.isNotEmpty()) {
                            return parsed.copy(source = "file:$ext")
                        }
                    }
                }
            }
        }
        return null
    }

    private fun readTextSmart(path: Path): String? {
        return runCatching {
            val bytes = Files.readAllBytes(path)
            if (bytes.size >= 2) {
                if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
                    return@runCatching String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
                }
                if (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
                    return@runCatching String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
                }
            }
            if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
                return@runCatching String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
            }
            val utf8 = String(bytes, StandardCharsets.UTF_8)
            if (!utf8.contains('\uFFFD')) {
                utf8
            } else {
                val fallbackCharset = when {
                    Charset.isSupported("GB18030") -> Charset.forName("GB18030")
                    Charset.isSupported("GBK") -> Charset.forName("GBK")
                    else -> Charset.defaultCharset()
                }
                String(bytes, fallbackCharset)
            }
        }.getOrNull()
    }

    /**
     * Reads embedded lyrics from SPW's bundled jaudiotagger via reflection so there is no hard
     * compile dependency if R8 strips or relocates tagger internals in future versions.
     */
    private fun readEmbeddedTagLyrics(audioPath: Path): String? {
        if (!Files.isRegularFile(audioPath)) return null
        return runCatching {
            val loader = LyricsResolver::class.java.classLoader
            val audioFileIo = Class.forName("org.jaudiotagger.audio.AudioFileIO", false, loader)
            val fieldKey = Class.forName("org.jaudiotagger.tag.FieldKey", false, loader)
            val readMethod = audioFileIo.getMethod("read", java.io.File::class.java)
            val audioFile = readMethod.invoke(null, audioPath.toFile()) ?: return null
            val tag = audioFile.javaClass.getMethod("getTag").invoke(audioFile) ?: return null
            val lyricsKey = java.lang.Enum.valueOf(fieldKey.asSubclass(Enum::class.java), "LYRICS")
            val getFirst = tag.javaClass.getMethod("getFirst", fieldKey)
            val text = getFirst.invoke(tag, lyricsKey) as? String
            text?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }
}
