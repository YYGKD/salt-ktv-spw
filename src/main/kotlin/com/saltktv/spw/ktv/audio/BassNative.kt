package com.saltktv.spw.ktv.audio

import com.xuncorp.spw.workshop.api.WorkshopApi
import java.io.ByteArrayOutputStream
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.Optional
import kotlin.math.roundToInt

data class BassOutputDevice(
    val index: Int,
    val name: String,
    val isDefault: Boolean,
    val isInitialized: Boolean,
    val driver: String? = null
)

data class BassRecordDevice(
    val index: Int,
    val name: String,
    val isDefault: Boolean
)

/**
 * Java 25 Foreign Function & Memory (FFM) bindings to Salt Player's bundled BASS, BASS_FX & BASSMIX DLLs.
 */
class BassNative private constructor(
    bassLookup: SymbolLookup,
    fxLookup: SymbolLookup?,
    mixLookup: SymbolLookup?,
    val resourcesDir: Path?
) {
    private val getVersion = bind(bassLookup, "BASS_GetVersion", FunctionDescriptor.of(ValueLayout.JAVA_INT))
    private val setConfig = bind(
        bassLookup, "BASS_SetConfig",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)
    )
    private val getDevice = bind(bassLookup, "BASS_GetDevice", FunctionDescriptor.of(ValueLayout.JAVA_INT))
    private val setDevice = bind(
        bassLookup, "BASS_SetDevice",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)
    )
    private val getDeviceInfo = bind(
        bassLookup, "BASS_GetDeviceInfo",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS)
    )
    private val getBassInfo = bind(
        bassLookup, "BASS_GetInfo",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS)
    )
    private val init = bind(
        bassLookup, "BASS_Init",
        FunctionDescriptor.of(
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS
        )
    )
    private val errorGetCode = bind(bassLookup, "BASS_ErrorGetCode", FunctionDescriptor.of(ValueLayout.JAVA_INT))
    private val pluginLoad = bind(
        bassLookup, "BASS_PluginLoad",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)
    )
    private val streamCreateFile = bind(
        bassLookup, "BASS_StreamCreateFile",
        FunctionDescriptor.of(
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_LONG,
            ValueLayout.JAVA_LONG,
            ValueLayout.JAVA_INT
        )
    )
    private val streamCreate = bind(
        bassLookup, "BASS_StreamCreate",
        FunctionDescriptor.of(
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS
        )
    )
    private val streamFree = bind(bassLookup, "BASS_StreamFree", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT))
    private val channelPlay = bind(
        bassLookup, "BASS_ChannelPlay",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)
    )
    private val channelPause = bind(bassLookup, "BASS_ChannelPause", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT))
    private val channelStop = bind(bassLookup, "BASS_ChannelStop", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT))
    private val channelIsActive = bind(
        bassLookup, "BASS_ChannelIsActive",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)
    )
    private val channelSetDevice = bind(
        bassLookup, "BASS_ChannelSetDevice",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)
    )
    private val channelGetInfo = bind(
        bassLookup, "BASS_ChannelGetInfo",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS)
    )
    private val channelGetLength = bind(
        bassLookup, "BASS_ChannelGetLength",
        FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)
    )
    private val channelGetPosition = bind(
        bassLookup, "BASS_ChannelGetPosition",
        FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)
    )
    private val channelSetPosition = bind(
        bassLookup, "BASS_ChannelSetPosition",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT)
    )
    private val channelBytes2Seconds = bind(
        bassLookup, "BASS_ChannelBytes2Seconds",
        FunctionDescriptor.of(ValueLayout.JAVA_DOUBLE, ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG)
    )
    private val channelSeconds2Bytes = bind(
        bassLookup, "BASS_ChannelSeconds2Bytes",
        FunctionDescriptor.of(ValueLayout.JAVA_LONG, ValueLayout.JAVA_INT, ValueLayout.JAVA_DOUBLE)
    )
    private val channelSetAttribute = bind(
        bassLookup, "BASS_ChannelSetAttribute",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_FLOAT)
    )
    private val channelGetData = bind(
        bassLookup, "BASS_ChannelGetData",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)
    )
    private val channelSetDsp = bind(
        bassLookup, "BASS_ChannelSetDSP",
        FunctionDescriptor.of(
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS,
            ValueLayout.JAVA_INT
        )
    )
    private val channelRemoveDsp = bind(
        bassLookup, "BASS_ChannelRemoveDSP",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)
    )

    // Recording bindings
    private val recordGetDeviceInfo = bind(
        bassLookup, "BASS_RecordGetDeviceInfo",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS)
    )
    private val recordInit = bind(
        bassLookup, "BASS_RecordInit",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)
    )
    private val recordSetDevice = bind(
        bassLookup, "BASS_RecordSetDevice",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)
    )
    private val recordFree = bind(bassLookup, "BASS_RecordFree", FunctionDescriptor.of(ValueLayout.JAVA_INT))
    private val recordStart = bind(
        bassLookup, "BASS_RecordStart",
        FunctionDescriptor.of(
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS
        )
    )

    private val fxTempoCreate: MethodHandle? = fxLookup?.let {
        runCatching {
            bind(
                it, "BASS_FX_TempoCreate",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)
            )
        }.getOrNull()
    }

    private val mixerStreamCreate: MethodHandle? = mixLookup?.let {
        runCatching {
            bind(
                it, "BASS_Mixer_StreamCreate",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)
            )
        }.getOrNull()
    }

    private val mixerAddChannel: MethodHandle? = mixLookup?.let {
        runCatching {
            bind(
                it, "BASS_Mixer_StreamAddChannel",
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)
            )
        }.getOrNull()
    }

    val supportsPitchShift: Boolean
        get() = fxTempoCreate != null

    fun ensureInitialized() {
        runCatching {
            setConfig.invokeExact(BASS_CONFIG_DEV_DEFAULT, 1) as Int
            setConfig.invokeExact(BASS_CONFIG_UNICODE, 1) as Int
            setConfig.invokeExact(BASS_CONFIG_DEV_BUFFER, 10) as Int
            setConfig.invokeExact(BASS_CONFIG_DEV_PERIOD, 5) as Int
        }
        val dev = getDevice.invokeExact() as Int
        if (dev < 0) {
            val ok = init.invokeExact(-1, 48000, 0, MemorySegment.NULL, MemorySegment.NULL) as Int
            if (ok == 0) {
                val err = lastError()
                if (err != 14) {
                    throw IllegalStateException("BASS_Init failed with code $err")
                }
            }
        }
        loadDecoderPlugins()
    }

    fun currentOutputDevice(): Int = runCatching { getDevice.invokeExact() as Int }.getOrDefault(-1)

    fun ensureOutputDevice(deviceIndex: Int): Int {
        runCatching {
            setConfig.invokeExact(BASS_CONFIG_DEV_DEFAULT, 1) as Int
            setConfig.invokeExact(BASS_CONFIG_UNICODE, 1) as Int
            setConfig.invokeExact(BASS_CONFIG_DEV_BUFFER, 10) as Int
            setConfig.invokeExact(BASS_CONFIG_DEV_PERIOD, 5) as Int
        }
        val target = if (deviceIndex <= 0) 1 else deviceIndex
        val okInit = init.invokeExact(target, 48000, 0, MemorySegment.NULL, MemorySegment.NULL) as Int
        if (okInit == 0) {
            val err = lastError()
            if (err != 14) { // 14 = BASS_ERROR_ALREADY
                // Fallback to -1 if explicit index failed
                init.invokeExact(-1, 48000, 0, MemorySegment.NULL, MemorySegment.NULL) as Int
            }
        }
        setDevice.invokeExact(target) as Int
        return currentOutputDevice()
    }

    fun setChannelDevice(channel: Int, deviceIndex: Int): Boolean {
        if (channel == 0 || deviceIndex < 0) return false
        return (channelSetDevice.invokeExact(channel, deviceIndex) as Int) != 0
    }

    fun getHardwareSampleRate(): Int {
        return Arena.ofConfined().use { arena ->
            val info = arena.allocate(56L, 8L)
            if ((getBassInfo.invokeExact(info) as Int) == 0) return@use 48000
            val freq = info.get(ValueLayout.JAVA_INT, 52L)
            if (freq in 8000..384000) freq else 48000
        }
    }

    fun listOutputDevices(): List<BassOutputDevice> {
        runCatching { setConfig.invokeExact(BASS_CONFIG_UNICODE, 1) as Int }
        val result = ArrayList<BassOutputDevice>()
        Arena.ofConfined().use { arena ->
            val info = arena.allocate(24L, 8L)
            var idx = 1
            while ((getDeviceInfo.invokeExact(idx, info) as Int) != 0) {
                val flags = info.get(ValueLayout.JAVA_INT, 16L)
                val enabled = (flags and BASS_DEVICE_ENABLED) != 0
                if (enabled) {
                    val namePtr = info.get(ValueLayout.ADDRESS, 0L)
                    val driverPtr = info.get(ValueLayout.ADDRESS, 8L)
                    val name = readCStringUtf8(namePtr) ?: "设备 #$idx"
                    val driver = readCStringUtf8(driverPtr)
                    val isDefault = (flags and BASS_DEVICE_DEFAULT) != 0
                    val isInit = (flags and BASS_DEVICE_INIT) != 0
                    result += BassOutputDevice(
                        index = idx,
                        name = if (idx == 1 && name.equals("Default", ignoreCase = true)) "跟随系统默认输出" else name,
                        isDefault = isDefault,
                        isInitialized = isInit,
                        driver = driver
                    )
                }
                idx++
            }
        }
        return result
    }

    fun listRecordDevices(): List<BassRecordDevice> {
        runCatching { setConfig.invokeExact(BASS_CONFIG_UNICODE, 1) as Int }
        val result = ArrayList<BassRecordDevice>()
        Arena.ofConfined().use { arena ->
            val info = arena.allocate(24L, 8L)
            var idx = 0
            while ((recordGetDeviceInfo.invokeExact(idx, info) as Int) != 0) {
                val flags = info.get(ValueLayout.JAVA_INT, 16L)
                val enabled = (flags and BASS_DEVICE_ENABLED) != 0
                val isLoopback = (flags and BASS_DEVICE_LOOPBACK) != 0
                if (enabled && !isLoopback) {
                    val namePtr = info.get(ValueLayout.ADDRESS, 0L)
                    val name = readCStringUtf8(namePtr) ?: "麦克风 #$idx"
                    val isDefault = (flags and BASS_DEVICE_DEFAULT) != 0
                    result += BassRecordDevice(
                        index = idx,
                        name = if (idx == 0 && name.equals("Default", ignoreCase = true)) "默认麦克风" else name,
                        isDefault = isDefault
                    )
                }
                idx++
            }
        }
        return result
    }

    fun initRecordDevice(deviceIndex: Int): Boolean {
        val target = if (deviceIndex < 0) -1 else deviceIndex
        val ok = recordInit.invokeExact(target) as Int
        if (ok != 0) return true
        val err = lastError()
        if (err == 14) { // Already initialized
            if (target >= 0) {
                recordSetDevice.invokeExact(target) as Int
            }
            return true
        }
        return false
    }

    fun freeRecordDevice() {
        runCatching { recordFree.invokeExact() as Int }
    }

    fun setConfigOption(option: Int, value: Int): Boolean {
        return runCatching { (setConfig.invokeExact(option, value) as Int) != 0 }.getOrDefault(false)
    }

    fun startRecording(
        freq: Int,
        channels: Int,
        procStub: MemorySegment,
        userData: MemorySegment,
        periodMs: Int = 10
    ): Int {
        val period = periodMs.coerceIn(5, 100)
        val flags = BASS_SAMPLE_FLOAT or (period shl 16)
        return recordStart.invokeExact(freq, channels, flags, procStub, userData) as Int
    }

    private fun readCStringUtf8(ptr: MemorySegment): String? {
        if (ptr.address() == 0L) return null
        return runCatching {
            ptr.reinterpret(512L).getString(0L, StandardCharsets.UTF_8)
        }.getOrNull()
    }

    private fun loadDecoderPlugins() {
        val dir = resourcesDir ?: return
        val plugins = listOf(
            "bassflac.dll", "bassopus.dll", "bassape.dll", "bassalac.dll",
            "bass_dts.dll", "bassdsd.dll", "spwape.dll", "spwdecode.dll"
        )
        Arena.ofConfined().use { arena ->
            for (name in plugins) {
                val dll = dir.resolve(name)
                if (Files.isRegularFile(dll)) {
                    val str = arena.allocateFrom(dll.toAbsolutePath().toString(), StandardCharsets.UTF_16LE)
                    runCatching {
                        pluginLoad.invokeExact(str, BASS_UNICODE) as Int
                    }
                }
            }
        }
    }

    fun version(): Int = getVersion.invokeExact() as Int

    fun lastError(): Int = errorGetCode.invokeExact() as Int

    fun createDecodeFloatStream(filePath: Path): Int {
        Arena.ofConfined().use { arena ->
            val pathSeg = arena.allocateFrom(filePath.toAbsolutePath().toString(), StandardCharsets.UTF_16LE)
            val flags = BASS_STREAM_DECODE or BASS_SAMPLE_FLOAT or BASS_STREAM_PRESCAN or BASS_UNICODE
            return streamCreateFile.invokeExact(0, pathSeg, 0L, 0L, flags) as Int
        }
    }

    fun createPlaybackFloatStream(filePath: Path): Int {
        Arena.ofConfined().use { arena ->
            val pathSeg = arena.allocateFrom(filePath.toAbsolutePath().toString(), StandardCharsets.UTF_16LE)
            val flags = BASS_SAMPLE_FLOAT or BASS_STREAM_PRESCAN or BASS_UNICODE
            return streamCreateFile.invokeExact(0, pathSeg, 0L, 0L, flags) as Int
        }
    }

    fun createCustomStream(
        freq: Int,
        channels: Int,
        decodeOnly: Boolean,
        procStub: MemorySegment,
        userData: MemorySegment
    ): Int {
        val flags = BASS_SAMPLE_FLOAT or (if (decodeOnly) BASS_STREAM_DECODE else 0)
        return streamCreate.invokeExact(freq, channels, flags, procStub, userData) as Int
    }

    fun createTempoStream(decodeChannel: Int): Int {
        val handle = fxTempoCreate ?: return 0
        return handle.invokeExact(decodeChannel, BASS_FX_FREESOURCE) as Int
    }

    fun decodeToStereo44100Int16(filePath: Path): ShortArray {
        val srcChan = createDecodeFloatStream(filePath)
        if (srcChan == 0) {
            throw IllegalStateException("Cannot decode $filePath (BASS error ${lastError()})")
        }
        var mixerChan = 0
        try {
            val info = getInfo(srcChan) ?: ChannelInfo(44100, 2, 0)
            val readChan = if ((info.freq != 44100 || info.channels != 2) && mixerStreamCreate != null && mixerAddChannel != null) {
                val mix = mixerStreamCreate.invokeExact(44100, 2, BASS_SAMPLE_FLOAT or BASS_STREAM_DECODE) as Int
                if (mix != 0 && (mixerAddChannel.invokeExact(mix, srcChan, BASS_MIXER_CHAN_NORAMPIN) as Int) != 0) {
                    mixerChan = mix
                    mix
                } else {
                    if (mix != 0) freeStream(mix)
                    srcChan
                }
            } else {
                srcChan
            }

            val finalInfo = getInfo(readChan) ?: ChannelInfo(44100, 2, 0)
            val ch = finalInfo.channels.coerceAtLeast(1)
            val chunkBytes = 65536 * ch * 4
            val baos = ByteArrayOutputStream(1024 * 1024)

            Arena.ofConfined().use { arena ->
                val nativeBuf = arena.allocate(chunkBytes.toLong(), 8L)
                val outBuf = ByteBuffer.allocate(65536 * 4).order(ByteOrder.LITTLE_ENDIAN)
                while (true) {
                    val readBytes = readData(readChan, nativeBuf, chunkBytes)
                    if (readBytes <= 0) break
                    val frames = readBytes / (ch * 4)
                    if (frames <= 0) break
                    outBuf.clear()
                    var f = 0
                    while (f < frames) {
                        val base = f * ch
                        val l: Float
                        val r: Float
                        if (ch == 1) {
                            val m = nativeBuf.get(ValueLayout.JAVA_FLOAT, base.toLong() * 4L)
                            l = m; r = m
                        } else {
                            l = nativeBuf.get(ValueLayout.JAVA_FLOAT, base.toLong() * 4L)
                            r = nativeBuf.get(ValueLayout.JAVA_FLOAT, (base + 1).toLong() * 4L)
                        }
                        val sl = (l.coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                        val sr = (r.coerceIn(-1f, 1f) * 32767f).roundToInt().coerceIn(-32768, 32767).toShort()
                        outBuf.putShort(sl)
                        outBuf.putShort(sr)
                        f++
                    }
                    baos.write(outBuf.array(), 0, frames * 4)
                }
            }

            val rawBytes = baos.toByteArray()
            val shorts = ShortArray(rawBytes.size / 2)
            ByteBuffer.wrap(rawBytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(shorts)
            return shorts
        } finally {
            if (mixerChan != 0) freeStream(mixerChan)
            freeStream(srcChan)
        }
    }

    fun freeStream(channel: Int) {
        if (channel != 0) {
            streamFree.invokeExact(channel) as Int
        }
    }

    fun play(channel: Int, restart: Boolean = false): Boolean {
        return (channelPlay.invokeExact(channel, if (restart) 1 else 0) as Int) != 0
    }

    fun pause(channel: Int): Boolean {
        return (channelPause.invokeExact(channel) as Int) != 0
    }

    fun stop(channel: Int): Boolean {
        return (channelStop.invokeExact(channel) as Int) != 0
    }

    fun isActive(channel: Int): Int = channelIsActive.invokeExact(channel) as Int

    fun getInfo(channel: Int): ChannelInfo? {
        Arena.ofConfined().use { arena ->
            val info = arena.allocate(40L, 8L)
            if ((channelGetInfo.invokeExact(channel, info) as Int) == 0) return null
            return ChannelInfo(
                freq = info.get(ValueLayout.JAVA_INT, 0L),
                channels = info.get(ValueLayout.JAVA_INT, 4L),
                flags = info.get(ValueLayout.JAVA_INT, 8L)
            )
        }
    }

    fun getDurationMs(channel: Int): Long {
        val lenBytes = channelGetLength.invokeExact(channel, BASS_POS_BYTE) as Long
        if (lenBytes < 0L) return 0L
        val seconds = channelBytes2Seconds.invokeExact(channel, lenBytes) as Double
        return if (seconds > 0.0) (seconds * 1000.0).toLong() else 0L
    }

    fun getPositionMs(channel: Int): Long {
        val posBytes = channelGetPosition.invokeExact(channel, BASS_POS_BYTE) as Long
        if (posBytes < 0L) return 0L
        val seconds = channelBytes2Seconds.invokeExact(channel, posBytes) as Double
        return if (seconds >= 0.0) (seconds * 1000.0).toLong() else 0L
    }

    fun setPositionMs(channel: Int, positionMs: Long): Boolean {
        val targetSec = (positionMs.coerceAtLeast(0L)) / 1000.0
        val bytes = channelSeconds2Bytes.invokeExact(channel, targetSec) as Long
        if (bytes < 0L) return false
        return (channelSetPosition.invokeExact(channel, bytes, BASS_POS_BYTE) as Int) != 0
    }

    fun resetChannelPosition(channel: Int): Boolean {
        return (channelSetPosition.invokeExact(channel, 0L, BASS_POS_BYTE) as Int) != 0
    }

    fun setVolume(channel: Int, volume: Float): Boolean {
        return (channelSetAttribute.invokeExact(channel, BASS_ATTRIB_VOL, volume.coerceIn(0f, 1.5f)) as Int) != 0
    }

    fun setChannelAttribute(channel: Int, attrib: Int, value: Float): Boolean {
        return (channelSetAttribute.invokeExact(channel, attrib, value) as Int) != 0
    }

    fun setPitchSemitones(channel: Int, semitones: Float): Boolean {
        return (channelSetAttribute.invokeExact(channel, BASS_ATTRIB_TEMPO_PITCH, semitones.coerceIn(-12f, 12f)) as Int) != 0
    }

    fun readData(channel: Int, buffer: MemorySegment, byteCount: Int): Int {
        return channelGetData.invokeExact(channel, buffer, byteCount) as Int
    }

    fun addDsp(channel: Int, callbackStub: MemorySegment, userData: MemorySegment, priority: Int = 0): Int {
        return channelSetDsp.invokeExact(channel, callbackStub, userData, priority) as Int
    }

    fun removeDsp(channel: Int, dspHandle: Int) {
        if (channel != 0 && dspHandle != 0) {
            channelRemoveDsp.invokeExact(channel, dspHandle) as Int
        }
    }

    data class ChannelInfo(
        val freq: Int,
        val channels: Int,
        val flags: Int
    )

    companion object {
        const val BASS_SAMPLE_FLOAT = 0x100
        const val BASS_STREAM_PRESCAN = 0x20000
        const val BASS_STREAM_DECODE = 0x200000
        const val BASS_UNICODE = 0x80000000.toInt()
        const val BASS_STREAMPROC_END = 0x80000000.toInt()
        const val BASS_POS_BYTE = 0
        const val BASS_ACTIVE_STOPPED = 0
        const val BASS_ACTIVE_PLAYING = 1
        const val BASS_ACTIVE_STALLED = 2
        const val BASS_ACTIVE_PAUSED = 3
        const val BASS_ATTRIB_VOL = 2
        const val BASS_ATTRIB_NOBUFFER = 5
        const val BASS_ATTRIB_TEMPO_PITCH = 0x10001
        const val BASS_ATTRIB_TEMPO_OPTION_SEQUENCE_MS = 0x10011
        const val BASS_ATTRIB_TEMPO_OPTION_SEEKWINDOW_MS = 0x10012
        const val BASS_ATTRIB_TEMPO_OPTION_OVERLAP_MS = 0x10013
        const val BASS_FX_FREESOURCE = 0x10000
        const val BASS_MIXER_CHAN_NORAMPIN = 0x2000000

        const val BASS_CONFIG_BUFFER = 0
        const val BASS_CONFIG_UPDATEPERIOD = 1
        const val BASS_CONFIG_DEV_BUFFER = 27
        const val BASS_CONFIG_DEV_DEFAULT = 36
        const val BASS_CONFIG_UNICODE = 42
        const val BASS_CONFIG_DEV_PERIOD = 53
        const val BASS_DEVICE_ENABLED = 0x1
        const val BASS_DEVICE_DEFAULT = 0x2
        const val BASS_DEVICE_INIT = 0x4
        const val BASS_DEVICE_LOOPBACK = 0x8

        private val LINKER: Linker = Linker.nativeLinker()

        fun createDspUpcallStub(arena: Arena, target: Any, methodName: String): MemorySegment {
            val mt = MethodType.methodType(
                Void.TYPE,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                MemorySegment::class.java,
                Int::class.javaPrimitiveType,
                MemorySegment::class.java
            )
            val mh = MethodHandles.lookup().findVirtual(target.javaClass, methodName, mt).bindTo(target)
            val fd = FunctionDescriptor.ofVoid(
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS
            )
            return LINKER.upcallStub(mh, fd, arena)
        }

        fun createStreamProcUpcallStub(arena: Arena, target: Any, methodName: String): MemorySegment {
            val mt = MethodType.methodType(
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                MemorySegment::class.java,
                Int::class.javaPrimitiveType,
                MemorySegment::class.java
            )
            val mh = MethodHandles.lookup().findVirtual(target.javaClass, methodName, mt).bindTo(target)
            val fd = FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS
            )
            return LINKER.upcallStub(mh, fd, arena)
        }

        fun createRecordProcUpcallStub(arena: Arena, target: Any, methodName: String): MemorySegment {
            return createStreamProcUpcallStub(arena, target, methodName)
        }

        fun loadOrNull(): Result<BassNative> = runCatching {
            val resourcesDir = findSpwResourcesDir()
            val kernel = SymbolLookup.libraryLookup("kernel32.dll", Arena.global())
            val getModuleHandleW = bind(
                kernel, "GetModuleHandleW",
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            )
            val loadLibraryW = bind(
                kernel, "LoadLibraryW",
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            )
            val getProcAddress = bind(
                kernel, "GetProcAddress",
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            )

            val bassModule = resolveOrLoadDll(
                getModuleHandleW, loadLibraryW,
                "bass.dll", resourcesDir?.resolve("bass.dll")
            ) ?: error("Unable to locate or load bass.dll")

            val fxModule = resolveOrLoadDll(
                getModuleHandleW, loadLibraryW,
                "bass_fx.dll", resourcesDir?.resolve("bass_fx.dll")
            )
            val mixModule = resolveOrLoadDll(
                getModuleHandleW, loadLibraryW,
                "bassmix.dll", resourcesDir?.resolve("bassmix.dll")
            )

            val bassLookup = moduleLookup(bassModule, getProcAddress)
            val fxLookup = fxModule?.let { moduleLookup(it, getProcAddress) }
            val mixLookup = mixModule?.let { moduleLookup(it, getProcAddress) }
            BassNative(bassLookup, fxLookup, mixLookup, resourcesDir).apply {
                ensureInitialized()
            }
        }

        internal fun findSpwResourcesDir(): Path? {
            val candidates = ArrayList<Path>()
            System.getProperty("compose.application.resources.dir")?.let {
                candidates.add(Path.of(it))
            }
            System.getProperty("java.home")?.let { jh ->
                val p = Path.of(jh)
                p.parent?.resolve("app/resources")?.let { candidates.add(it) }
            }
            runCatching {
                WorkshopApi::class.java.protectionDomain?.codeSource?.location?.toURI()?.let { uri ->
                    val jarPath = Path.of(uri)
                    jarPath.parent?.resolve("resources")?.let { candidates.add(it) }
                }
            }
            candidates.add(Path.of("D:\\Program Files (x86)\\Steam\\steamapps\\common\\Salt Player for Windows\\app\\resources"))
            candidates.add(Path.of("C:\\Program Files (x86)\\Steam\\steamapps\\common\\Salt Player for Windows\\app\\resources"))
            return candidates.firstOrNull { Files.isRegularFile(it.resolve("bass.dll")) }
        }

        internal fun resolveOrLoadDll(
            getModuleHandleW: MethodHandle,
            loadLibraryW: MethodHandle,
            moduleName: String,
            explicitPath: Path?
        ): MemorySegment? {
            Arena.ofConfined().use { arena ->
                if (explicitPath != null && Files.isRegularFile(explicitPath)) {
                    val pathSeg = arena.allocateFrom(explicitPath.toAbsolutePath().toString(), StandardCharsets.UTF_16LE)
                    val loaded = getModuleHandleW.invokeExact(pathSeg) as MemorySegment
                    if (loaded.address() != 0L) return loaded
                }
                val nameSeg = arena.allocateFrom(moduleName, StandardCharsets.UTF_16LE)
                val existing = getModuleHandleW.invokeExact(nameSeg) as MemorySegment
                if (existing.address() != 0L) return existing

                if (explicitPath != null && Files.isRegularFile(explicitPath)) {
                    val pathSeg = arena.allocateFrom(explicitPath.toAbsolutePath().toString(), StandardCharsets.UTF_16LE)
                    val loaded = loadLibraryW.invokeExact(pathSeg) as MemorySegment
                    if (loaded.address() != 0L) return loaded
                }
            }
            return null
        }

        internal fun moduleLookup(module: MemorySegment, getProcAddress: MethodHandle): SymbolLookup {
            return SymbolLookup { symbolName ->
                Arena.ofConfined().use { arena ->
                    val symSeg = arena.allocateFrom(symbolName, StandardCharsets.US_ASCII)
                    val ptr = getProcAddress.invokeExact(module, symSeg) as MemorySegment
                    if (ptr.address() == 0L) Optional.empty() else Optional.of(ptr)
                }
            }
        }

        internal fun bind(lookup: SymbolLookup, name: String, descriptor: FunctionDescriptor): MethodHandle {
            val addr = lookup.find(name).orElseThrow {
                UnsatisfiedLinkError("Missing native symbol: $name")
            }
            return LINKER.downcallHandle(addr, descriptor)
        }
    }
}
