package com.saltktv.spw.ktv.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.util.Collections
import java.util.HexFormat
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import kotlin.math.roundToInt

/**
 * Built-in UVR-MDX-NET-Inst_HQ_3 AI vocal/instrumental separation engine running on ONNX Runtime
 * directly inside the JVM (zero Python or CUDA external dependencies required).
 */
class MdxVocalSeparator private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
    private val inputName: String
) : AutoCloseable {

    private val stft = MdxStft(nFft = N_FFT, hopLength = HOP_LENGTH, dimF = DIM_F)
    private val inferLock = Any()

    @Volatile
    var closed: Boolean = false
        private set

    // Reusable chunk inference buffers
    private val specInput = FloatArray(4 * DIM_F * DIM_T)
    private val outLeft = FloatArray(CHUNK_SAMPLES)
    private val outRight = FloatArray(CHUNK_SAMPLES)
    private val inLeft = FloatArray(CHUNK_SAMPLES)
    private val inRight = FloatArray(CHUNK_SAMPLES)

    /**
     * Separates a single 261,120-sample (44.1 kHz stereo) chunk into clean instrumental PCM.
     */
    fun separateChunk(left: FloatArray, right: FloatArray, outInstLeft: FloatArray, outInstRight: FloatArray) {
        require(left.size >= CHUNK_SAMPLES && right.size >= CHUNK_SAMPLES)
        synchronized(inferLock) {
            if (closed) return
            stft.forward(left, right, CHUNK_SAMPLES, DIM_T, specInput)
            val shape = longArrayOf(1L, 4L, DIM_F.toLong(), DIM_T.toLong())
            val specOutput: FloatArray
            OnnxTensor.createTensor(env, FloatBuffer.wrap(specInput), shape).use { tensor ->
                session.run(Collections.singletonMap(inputName, tensor)).use { result ->
                    val outTensor = result[0] as OnnxTensor
                    val buf = outTensor.floatBuffer
                    specOutput = FloatArray(buf.remaining())
                    buf.get(specOutput)
                }
            }
            stft.inverse(specOutput, DIM_T, outLeft, outRight, CHUNK_SAMPLES)
            for (i in 0 until CHUNK_SAMPLES) {
                outInstLeft[i] = (outLeft[i] * COMPENSATE).coerceIn(-1f, 1f)
                outInstRight[i] = (outRight[i] * COMPENSATE).coerceIn(-1f, 1f)
            }
        }
    }

    /**
     * Separates one logical block [blockIndex] inside a full 44.1 kHz stereo interleaved song buffer.
     * Uses overlap margins [TRIM] on both edges and blends cleanly across [CROSSFADE_SAMPLES]
     * with neighboring blocks so audio playback has zero seam artifacts.
     */
    fun separateBlockInto(
        blockIndex: Int,
        origInterleaved: ShortArray,
        instInterleaved: ShortArray,
        totalFrames: Int,
        prevBlockReady: Boolean = (blockIndex > 0),
        nextBlockReady: Boolean = false
    ) {
        synchronized(inferLock) {
            if (closed) return
            val blockStartFrame = blockIndex * BLOCK_STRIDE
            if (blockStartFrame >= totalFrames) return

            // Input window starts TRIM samples before the valid region so edge artifacts fall in TRIM
            val windowStart = blockStartFrame - TRIM
            for (i in 0 until CHUNK_SAMPLES) {
                val srcFrame = windowStart + i
                if (srcFrame in 0 until totalFrames) {
                    val idx = srcFrame * 2
                    inLeft[i] = origInterleaved[idx] / 32768f
                    inRight[i] = origInterleaved[idx + 1] / 32768f
                } else {
                    inLeft[i] = 0f
                    inRight[i] = 0f
                }
            }

            separateChunk(inLeft, inRight, outLeft, outRight)
            if (closed) return

            val validStart = TRIM
            val validEnd = CHUNK_SAMPLES - TRIM
            val validCount = validEnd - validStart
            val maxWrite = minOf(validCount, totalFrames - blockStartFrame)

            for (k in 0 until maxWrite) {
                val outFrame = blockStartFrame + k
                val srcIdx = validStart + k
                val lFloat = outLeft[srcIdx]
                val rFloat = outRight[srcIdx]

                val dstIdx = outFrame * 2
                val newL = (lFloat * 32767f).roundToInt().coerceIn(-32768, 32767)
                val newR = (rFloat * 32767f).roundToInt().coerceIn(-32768, 32767)

                if (blockIndex > 0 && prevBlockReady && k < CROSSFADE_SAMPLES) {
                    val alpha = k.toFloat() / CROSSFADE_SAMPLES.toFloat()
                    val prevL = instInterleaved[dstIdx].toInt()
                    val prevR = instInterleaved[dstIdx + 1].toInt()
                    instInterleaved[dstIdx] = (prevL * (1f - alpha) + newL * alpha).roundToInt().coerceIn(-32768, 32767).toShort()
                    instInterleaved[dstIdx + 1] = (prevR * (1f - alpha) + newR * alpha).roundToInt().coerceIn(-32768, 32767).toShort()
                } else if (nextBlockReady && k >= BLOCK_STRIDE && k < BLOCK_STRIDE + CROSSFADE_SAMPLES) {
                    val alpha = (k - BLOCK_STRIDE).toFloat() / CROSSFADE_SAMPLES.toFloat()
                    val nextL = instInterleaved[dstIdx].toInt()
                    val nextR = instInterleaved[dstIdx + 1].toInt()
                    instInterleaved[dstIdx] = (newL * (1f - alpha) + nextL * alpha).roundToInt().coerceIn(-32768, 32767).toShort()
                    instInterleaved[dstIdx + 1] = (newR * (1f - alpha) + nextR * alpha).roundToInt().coerceIn(-32768, 32767).toShort()
                } else {
                    instInterleaved[dstIdx] = newL.toShort()
                    instInterleaved[dstIdx + 1] = newR.toShort()
                }
            }
        }
    }

    override fun close() {
        closed = true
        synchronized(inferLock) {
            runCatching { session.close() }
        }
    }

    companion object {
        const val SAMPLE_RATE = 44100
        const val N_FFT = 6144
        const val HOP_LENGTH = 1024
        const val DIM_F = 3072
        const val DIM_T = 256
        const val TRIM = N_FFT / 2 // 3072
        const val CHUNK_SAMPLES = HOP_LENGTH * (DIM_T - 1) // 261,120 (~5.92s)
        const val GEN_SIZE = CHUNK_SAMPLES - 2 * TRIM // 254,976 (~5.78s)
        const val CROSSFADE_SAMPLES = 2048 // ~46 ms smooth seam blend
        const val BLOCK_STRIDE = GEN_SIZE - CROSSFADE_SAMPLES // 252,928 (~5.73s per block)
        const val COMPENSATE = 1.022f

        private const val MODEL_RESOURCE = "/models/UVR-MDX-NET-Inst_HQ_3.onnx"
        private const val MODEL_FILENAME = "UVR-MDX-NET-Inst_HQ_3.onnx"
        private const val STEM_MAGIC = 0x4B545631 // "KTV1"
        private val activeTempFiles = ConcurrentHashMap.newKeySet<Path>()

        fun blockCountFor(totalFrames: Int): Int {
            if (totalFrames <= 0) return 0
            return (totalFrames + BLOCK_STRIDE - 1) / BLOCK_STRIDE
        }

        fun blockIndexForFrame(frame: Int): Int {
            return (frame.coerceAtLeast(0)) / BLOCK_STRIDE
        }

        fun appDataRoot(): Path {
            val localAppData = System.getenv("LOCALAPPDATA")
            val base = if (!localAppData.isNullOrBlank()) Path.of(localAppData) else Path.of(System.getProperty("user.home"), "AppData", "Local")
            return base.resolve("SaltKTV")
        }

        fun createOrNull(): Result<MdxVocalSeparator> = runCatching {
            val modelPath = ensureModelExtracted()
            val env = OrtEnvironment.getEnvironment()
            val session = OrtSession.SessionOptions().use { opts ->
                val cores = (Runtime.getRuntime().availableProcessors() / 3).coerceIn(2, 4)
                opts.setIntraOpNumThreads(cores)
                opts.setInterOpNumThreads(1)
                opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                runCatching { opts.addConfigEntry("session.intra_op.allow_spinning", "0") }
                runCatching { opts.addConfigEntry("session.inter_op.allow_spinning", "0") }
                env.createSession(modelPath.toAbsolutePath().toString(), opts)
            }
            val inputName = session.inputNames.first()
            MdxVocalSeparator(env, session, inputName)
        }

        private fun ensureModelExtracted(): Path {
            val modelDir = appDataRoot().resolve("models")
            Files.createDirectories(modelDir)
            val target = modelDir.resolve(MODEL_FILENAME)

            val stream = MdxVocalSeparator::class.java.getResourceAsStream(MODEL_RESOURCE)
            if (stream != null) {
                stream.use { input ->
                    val availableSize = runCatching { input.available() }.getOrDefault(0)
                    if (Files.isRegularFile(target) && Files.size(target) > 50_000_000L && (availableSize <= 0 || Files.size(target) >= availableSize)) {
                        return target
                    }
                    val tmp = modelDir.resolve("$MODEL_FILENAME.tmp")
                    Files.newOutputStream(tmp).use { out ->
                        input.copyTo(out, 65536)
                    }
                    Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    return target
                }
            }

            if (Files.isRegularFile(target) && Files.size(target) > 50_000_000L) {
                return target
            }
            // Also check local dev cache when running tests directly from project tree
            val devCache = Path.of("model-cache", MODEL_FILENAME)
            if (Files.isRegularFile(devCache)) {
                return devCache
            }
            error("Embedded AI model $MODEL_RESOURCE not found")
        }

        // --- Compact Stem Cache (%LOCALAPPDATA%\SaltKTV\stems) ---

        fun stemCachePath(audioPath: Path): Path {
            val size = runCatching { Files.size(audioPath) }.getOrDefault(0L)
            val mtime = runCatching { Files.getLastModifiedTime(audioPath).toMillis() }.getOrDefault(0L)
            val key = "${audioPath.toAbsolutePath().normalize()}|$size|$mtime|hq3"
            val hash = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
            ).take(24)
            return appDataRoot().resolve("stems").resolve("$hash.ktvinst")
        }

        fun hasCachedInstrumental(audioPath: Path): Boolean {
            val file = stemCachePath(audioPath)
            if (!Files.isRegularFile(file)) return false
            val valid = runCatching {
                DataInputStream(BufferedInputStream(InflaterInputStream(Files.newInputStream(file)), 4096)).use { dis ->
                    val magic = dis.readInt()
                    val frames = dis.readInt()
                    magic == STEM_MAGIC && frames > 0
                }
            }.getOrDefault(false)
            if (!valid) {
                runCatching { Files.deleteIfExists(file) }
            }
            return valid
        }

        fun tryLoadCachedInstrumental(audioPath: Path, expectedFrames: Int): ShortArray? {
            val file = stemCachePath(audioPath)
            if (!Files.isRegularFile(file)) return null
            var deleteCorrupt = false
            val result = runCatching {
                DataInputStream(BufferedInputStream(InflaterInputStream(Files.newInputStream(file)), 65536)).use { dis ->
                    val magic = dis.readInt()
                    if (magic != STEM_MAGIC) {
                        deleteCorrupt = true
                        return@runCatching null
                    }
                    val frames = dis.readInt()
                    if (frames <= 0 || frames != expectedFrames) {
                        deleteCorrupt = true
                        return@runCatching null
                    }
                    val totalShorts = frames * 2
                    val out = ShortArray(totalShorts)
                    val chunkBytes = ByteArray(65536)
                    val chunkBuf = ByteBuffer.wrap(chunkBytes)
                    var offset = 0
                    while (offset < totalShorts) {
                        val batchShorts = minOf(32768, totalShorts - offset)
                        dis.readFully(chunkBytes, 0, batchShorts * 2)
                        chunkBuf.clear()
                        chunkBuf.asShortBuffer().get(out, offset, batchShorts)
                        offset += batchShorts
                    }
                    out
                }
            }.onFailure {
                deleteCorrupt = true
            }.getOrNull()

            if (result != null) {
                runCatching { Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis())) }
                return result
            }
            if (deleteCorrupt) {
                runCatching { Files.deleteIfExists(file) }
            }
            return null
        }

        fun saveCachedInstrumentalSync(audioPath: Path, totalFrames: Int, instInterleaved: ShortArray) {
            saveCachedInstrumentalAsync(audioPath, totalFrames, instInterleaved)
        }

        fun saveCachedInstrumentalAsync(audioPath: Path, totalFrames: Int, instInterleaved: ShortArray) {
            if (totalFrames <= 0) return
            val stemsDir = appDataRoot().resolve("stems")
            runCatching {
                Files.createDirectories(stemsDir)
                val target = stemCachePath(audioPath)
                val tmp = stemsDir.resolve("${target.fileName}.tmp.${UUID.randomUUID()}")
                activeTempFiles.add(tmp)
                try {
                    BufferedOutputStream(DeflaterOutputStream(Files.newOutputStream(tmp), Deflater(1)), 65536).use { out ->
                        val header = ByteBuffer.allocate(8)
                        header.putInt(STEM_MAGIC)
                        header.putInt(totalFrames)
                        out.write(header.array())

                        val count = minOf(totalFrames * 2, instInterleaved.size)
                        val chunkBytes = ByteArray(65536)
                        val chunkBuf = ByteBuffer.wrap(chunkBytes)
                        var offset = 0
                        while (offset < count) {
                            val batchShorts = minOf(32768, count - offset)
                            chunkBuf.clear()
                            val sb = chunkBuf.asShortBuffer()
                            sb.put(instInterleaved, offset, batchShorts)
                            out.write(chunkBytes, 0, batchShorts * 2)
                            offset += batchShorts
                        }
                        if (count < totalFrames * 2) {
                            val remainingShorts = totalFrames * 2 - count
                            chunkBytes.fill(0)
                            var rem = remainingShorts
                            while (rem > 0) {
                                val batchShorts = minOf(32768, rem)
                                out.write(chunkBytes, 0, batchShorts * 2)
                                rem -= batchShorts
                            }
                        }
                    }
                    Files.move(tmp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    evictOldStems(stemsDir, maxBytes = 2L * 1024L * 1024L * 1024L)
                } finally {
                    activeTempFiles.remove(tmp)
                    runCatching { Files.deleteIfExists(tmp) }
                }
            }
        }

        private fun evictOldStems(dir: Path, maxBytes: Long) {
            val allFiles = Files.list(dir).use { s ->
                s.filter { Files.isRegularFile(it) }.toList()
            }
            for (p in allFiles) {
                val name = p.fileName.toString()
                if (name.contains(".tmp") && p !in activeTempFiles) {
                    runCatching { Files.deleteIfExists(p) }
                }
            }
            val files = allFiles
                .filter { it.fileName.toString().endsWith(".ktvinst") }
                .map { it to (runCatching { Files.getLastModifiedTime(it).toMillis() }.getOrDefault(0L)) }
            var total = files.sumOf { (p, _) -> runCatching { Files.size(p) }.getOrDefault(0L) }
            if (total <= maxBytes) return
            for ((p, _) in files.sortedBy { it.second }) {
                val sz = runCatching { Files.size(p) }.getOrDefault(0L)
                if (Files.deleteIfExists(p)) {
                    total -= sz
                    if (total <= maxBytes) break
                }
            }
        }
    }
}
