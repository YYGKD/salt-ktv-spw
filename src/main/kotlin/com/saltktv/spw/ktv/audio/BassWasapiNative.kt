package com.saltktv.spw.ktv.audio

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle
import java.lang.invoke.MethodHandles
import java.lang.invoke.MethodType
import java.nio.charset.StandardCharsets

data class WasapiDeviceInfo(
    val index: Int,
    val name: String,
    val id: String?,
    val isInput: Boolean,
    val isDefault: Boolean,
    val isInitialized: Boolean,
    val mixFreq: Int,
    val mixChans: Int
)

data class WasapiActiveInfo(
    val freq: Int,
    val chans: Int,
    val bufLenBytes: Int
)

/**
 * Java 25 FFM bindings to SPW's bundled basswasapi.dll for 10ms event-driven shared WASAPI
 * microphone capture and ultra-low-latency ear-return output.
 */
class BassWasapiNative private constructor(
    lookup: SymbolLookup
) {
    private val getVersion = BassNative.bind(lookup, "BASS_WASAPI_GetVersion", FunctionDescriptor.of(ValueLayout.JAVA_INT))
    private val getDeviceInfo = BassNative.bind(
        lookup, "BASS_WASAPI_GetDeviceInfo",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS)
    )
    private val getDevice = BassNative.bind(lookup, "BASS_WASAPI_GetDevice", FunctionDescriptor.of(ValueLayout.JAVA_INT))
    private val setDevice = BassNative.bind(
        lookup, "BASS_WASAPI_SetDevice",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)
    )
    private val init = BassNative.bind(
        lookup, "BASS_WASAPI_Init",
        FunctionDescriptor.of(
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_INT,
            ValueLayout.JAVA_FLOAT,
            ValueLayout.JAVA_FLOAT,
            ValueLayout.ADDRESS,
            ValueLayout.ADDRESS
        )
    )
    private val free = BassNative.bind(lookup, "BASS_WASAPI_Free", FunctionDescriptor.of(ValueLayout.JAVA_INT))
    private val start = BassNative.bind(lookup, "BASS_WASAPI_Start", FunctionDescriptor.of(ValueLayout.JAVA_INT))
    private val stop = BassNative.bind(
        lookup, "BASS_WASAPI_Stop",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)
    )
    private val getInfo = BassNative.bind(
        lookup, "BASS_WASAPI_GetInfo",
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS)
    )

    fun version(): Int = runCatching { getVersion.invokeExact() as Int }.getOrDefault(0)

    fun listDevices(): List<WasapiDeviceInfo> {
        val result = ArrayList<WasapiDeviceInfo>()
        Arena.ofConfined().use { arena ->
            val info = arena.allocate(40L, 8L)
            var idx = 0
            while ((getDeviceInfo.invokeExact(idx, info) as Int) != 0) {
                val flags = info.get(ValueLayout.JAVA_INT, 20L)
                val enabled = (flags and BASS_DEVICE_ENABLED) != 0
                val isLoopback = (flags and BASS_DEVICE_LOOPBACK) != 0
                if (enabled && !isLoopback) {
                    val namePtr = info.get(ValueLayout.ADDRESS, 0L)
                    val idPtr = info.get(ValueLayout.ADDRESS, 8L)
                    val name = readUtf8(namePtr) ?: "WASAPI #$idx"
                    val id = readUtf8(idPtr)
                    result += WasapiDeviceInfo(
                        index = idx,
                        name = name,
                        id = id,
                        isInput = (flags and BASS_DEVICE_INPUT) != 0,
                        isDefault = (flags and BASS_DEVICE_DEFAULT) != 0,
                        isInitialized = (flags and BASS_DEVICE_INIT) != 0,
                        mixFreq = info.get(ValueLayout.JAVA_INT, 32L),
                        mixChans = info.get(ValueLayout.JAVA_INT, 36L)
                    )
                }
                idx++
            }
        }
        return result
    }

    fun getCurrentDevice(): Int = runCatching { getDevice.invokeExact() as Int }.getOrDefault(-1)

    fun setCurrentDevice(device: Int): Boolean {
        if (device < 0) return false
        return (setDevice.invokeExact(device) as Int) != 0
    }

    fun initEventShared(
        device: Int,
        bufferSec: Float,
        procStub: MemorySegment,
        userData: MemorySegment
    ): Boolean {
        val flags = BASS_WASAPI_EVENT or BASS_WASAPI_AUTOFORMAT
        return (init.invokeExact(device, 0, 0, flags, bufferSec, 0.0f, procStub, userData) as Int) != 0
    }

    fun initSharedNonEvent(
        device: Int,
        bufferSec: Float,
        periodSec: Float,
        procStub: MemorySegment,
        userData: MemorySegment
    ): Boolean {
        val flags = BASS_WASAPI_AUTOFORMAT
        return (init.invokeExact(device, 0, 0, flags, bufferSec, periodSec, procStub, userData) as Int) != 0
    }

    fun getActiveInfo(): WasapiActiveInfo? {
        Arena.ofConfined().use { arena ->
            val info = arena.allocate(32L, 8L)
            if ((getInfo.invokeExact(info) as Int) == 0) return null
            return WasapiActiveInfo(
                freq = info.get(ValueLayout.JAVA_INT, 4L),
                chans = info.get(ValueLayout.JAVA_INT, 8L),
                bufLenBytes = info.get(ValueLayout.JAVA_INT, 16L)
            )
        }
    }

    fun startDevice(device: Int): Boolean {
        if (device >= 0) {
            setCurrentDevice(device)
        }
        return (start.invokeExact() as Int) != 0
    }

    fun stopAndFreeDevice(device: Int) {
        if (device >= 0) {
            runCatching {
                setCurrentDevice(device)
                stop.invokeExact(1) as Int
                free.invokeExact() as Int
            }
        }
    }

    private fun readUtf8(ptr: MemorySegment): String? {
        if (ptr.address() == 0L) return null
        return runCatching {
            ptr.reinterpret(512L).getString(0L, StandardCharsets.UTF_8)
        }.getOrNull()
    }

    companion object {
        const val BASS_DEVICE_ENABLED = 0x1
        const val BASS_DEVICE_DEFAULT = 0x2
        const val BASS_DEVICE_INIT = 0x4
        const val BASS_DEVICE_LOOPBACK = 0x8
        const val BASS_DEVICE_INPUT = 0x10

        const val BASS_WASAPI_AUTOFORMAT = 0x1
        const val BASS_WASAPI_EVENT = 0x10

        private val LINKER: Linker = Linker.nativeLinker()

        fun createWasapiProcUpcallStub(arena: Arena, target: Any, methodName: String): MemorySegment {
            val mt = MethodType.methodType(
                Int::class.javaPrimitiveType,
                MemorySegment::class.java,
                Int::class.javaPrimitiveType,
                MemorySegment::class.java
            )
            val mh = MethodHandles.lookup().findVirtual(target.javaClass, methodName, mt).bindTo(target)
            val fd = FunctionDescriptor.of(
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS,
                ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS
            )
            return LINKER.upcallStub(mh, fd, arena)
        }

        fun loadOrNull(bass: BassNative): Result<BassWasapiNative> = runCatching {
            val resourcesDir = bass.resourcesDir ?: BassNative.findSpwResourcesDir()
            val kernel = SymbolLookup.libraryLookup("kernel32.dll", Arena.global())
            val getModuleHandleW = BassNative.bind(
                kernel, "GetModuleHandleW",
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            )
            val loadLibraryW = BassNative.bind(
                kernel, "LoadLibraryW",
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            )
            val getProcAddress = BassNative.bind(
                kernel, "GetProcAddress",
                FunctionDescriptor.of(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS)
            )
            val mod = BassNative.resolveOrLoadDll(
                getModuleHandleW, loadLibraryW,
                "basswasapi.dll", resourcesDir?.resolve("basswasapi.dll")
            ) ?: error("Unable to locate or load basswasapi.dll")
            val lookup = BassNative.moduleLookup(mod, getProcAddress)
            BassWasapiNative(lookup)
        }
    }
}
