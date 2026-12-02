package com.saltktv.spw.ktv.audio

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Direct Windows CoreAudio COM (`IMMDeviceEnumerator` + `IAudioClient` shared event-driven mode)
 * monitor renderer used as a low-latency (~10 ms) fallback when SPW already owns a device inside
 * `basswasapi.dll`, avoiding high-latency DirectSound fallback.
 */
internal class WasapiCoreAudioMonitor private constructor(
    private val endpointId: String?,
    private val onDeviceLost: (() -> Unit)?,
    private val sampleSupplier: (MemorySegment, Int, Int) -> Unit
) : AutoCloseable {

    @Volatile
    var sampleRate: Int = 48000
        private set

    @Volatile
    var channels: Int = 2
        private set

    @Volatile
    var bufferFrames: Int = 480
        private set

    private val running = AtomicBoolean(false)
    private var renderThread: Thread? = null
    private val eventLock = Any()
    @Volatile
    private var activeEventHandle: MemorySegment = MemorySegment.NULL

    fun start(): Boolean {
        val ready = java.util.concurrent.CompletableFuture<Boolean>()
        running.set(true)
        renderThread = thread(isDaemon = true, name = "SaltKTV-CoreAudioMon", priority = Thread.MAX_PRIORITY) {
            runRenderLoop(ready)
        }
        return runCatching { ready.get(1500L, java.util.concurrent.TimeUnit.MILLISECONDS) }.getOrDefault(false)
    }

    private fun runRenderLoop(ready: java.util.concurrent.CompletableFuture<Boolean>) {
        val api = Api.getOrNull()
        if (api == null) {
            ready.complete(false)
            return
        }
        var comInited = false
        var enumerator = MemorySegment.NULL
        var device = MemorySegment.NULL
        var audioClient = MemorySegment.NULL
        var renderClient = MemorySegment.NULL
        var mixFormatPtr = MemorySegment.NULL
        var hEvent = MemorySegment.NULL

        Arena.ofConfined().use { arena ->
            try {
                runCatching {
                    val curThread = api.getCurrentThread.invokeExact() as MemorySegment
                    @Suppress("UNUSED_VARIABLE")
                    val ignored = api.setThreadPriority.invokeExact(curThread, 15) as Int // THREAD_PRIORITY_TIME_CRITICAL
                }

                val hrCom = api.coInitializeEx.invokeExact(MemorySegment.NULL, 0) as Int
                comInited = (hrCom == 0 || hrCom == 1)

                val ppEnum = arena.allocate(ValueLayout.ADDRESS)
                val hrEnum = api.coCreateInstance.invokeExact(
                    api.clsidMmDeviceEnumerator,
                    MemorySegment.NULL,
                    23, // CLSCTX_ALL
                    api.iidImmDeviceEnumerator,
                    ppEnum
                ) as Int
                if (hrEnum < 0) {
                    ready.complete(false)
                    return
                }
                enumerator = ppEnum.get(ValueLayout.ADDRESS, 0L)

                val ppDev = arena.allocate(ValueLayout.ADDRESS)
                var hrDev = -1
                if (!endpointId.isNullOrBlank()) {
                    val wideId = arena.allocateFrom(endpointId, StandardCharsets.UTF_16LE)
                    hrDev = comCallPtrPtr(api, enumerator, 5, wideId, ppDev) // GetDevice
                }
                if (hrDev < 0) {
                    hrDev = comCallIntIntPtr(api, enumerator, 4, 0, 0, ppDev) // GetDefaultAudioEndpoint(eRender, eConsole)
                }
                if (hrDev < 0) {
                    ready.complete(false)
                    return
                }
                device = ppDev.get(ValueLayout.ADDRESS, 0L)

                val ppAc = arena.allocate(ValueLayout.ADDRESS)
                val hrAc = comActivate(api, device, api.iidIAudioClient, ppAc)
                if (hrAc < 0) {
                    ready.complete(false)
                    return
                }
                audioClient = ppAc.get(ValueLayout.ADDRESS, 0L)

                val ppWfx = arena.allocate(ValueLayout.ADDRESS)
                if (comCallPtr(api, audioClient, 8, ppWfx) < 0) { // GetMixFormat
                    ready.complete(false)
                    return
                }
                mixFormatPtr = ppWfx.get(ValueLayout.ADDRESS, 0L)
                val wfx = mixFormatPtr.reinterpret(48L)
                val wFormatTag = wfx.get(ValueLayout.JAVA_SHORT, 0L).toInt() and 0xFFFF
                val chans = (wfx.get(ValueLayout.JAVA_SHORT, 2L).toInt() and 0xFFFF).coerceAtLeast(1)
                val rate = wfx.get(ValueLayout.JAVA_INT, 4L).coerceIn(8000, 384000)
                val bits = wfx.get(ValueLayout.JAVA_SHORT, 14L).toInt() and 0xFFFF
                val subTag = if (wFormatTag == 0xFFFE) wfx.get(ValueLayout.JAVA_INT, 24L) else wFormatTag
                val isFloat32 = (bits == 32 && (subTag == 3 || wFormatTag == 3))
                if (!isFloat32) {
                    ready.complete(false)
                    return
                }
                sampleRate = rate
                channels = chans

                // IAudioClient::Initialize(AUDCLNT_SHAREMODE_SHARED=0, EVENTCALLBACK=0x40000, 0, 0, pwfx, NULL)
                val hrInit = comAudioInitialize(api, audioClient, 0, 0x00040000, 0L, 0L, mixFormatPtr, MemorySegment.NULL)
                if (hrInit < 0) {
                    ready.complete(false)
                    return
                }

                val pBufFrames = arena.allocate(ValueLayout.JAVA_INT)
                if (comCallPtr(api, audioClient, 4, pBufFrames) < 0) { // GetBufferSize
                    ready.complete(false)
                    return
                }
                val totalBufFrames = pBufFrames.get(ValueLayout.JAVA_INT, 0L).coerceAtLeast(1)
                bufferFrames = totalBufFrames

                hEvent = api.createEventW.invokeExact(MemorySegment.NULL, 0, 0, MemorySegment.NULL) as MemorySegment
                if (hEvent.address() == 0L) {
                    ready.complete(false)
                    return
                }
                synchronized(eventLock) {
                    activeEventHandle = hEvent
                }
                if (comCallPtr(api, audioClient, 13, hEvent) < 0) { // SetEventHandle
                    ready.complete(false)
                    return
                }

                val ppRc = arena.allocate(ValueLayout.ADDRESS)
                if (comCallPtrPtr(api, audioClient, 14, api.iidIAudioRenderClient, ppRc) < 0) { // GetService
                    ready.complete(false)
                    return
                }
                renderClient = ppRc.get(ValueLayout.ADDRESS, 0L)

                val pData = arena.allocate(ValueLayout.ADDRESS)
                val pPadding = arena.allocate(ValueLayout.JAVA_INT)

                // Query device period and pre-fill only 1 period with silence before Start()
                val pDefPeriod = arena.allocate(ValueLayout.JAVA_LONG)
                val pMinPeriod = arena.allocate(ValueLayout.JAVA_LONG)
                val periodFrames = if (comCallPtrPtr(api, audioClient, 9, pDefPeriod, pMinPeriod) >= 0) { // GetDevicePeriod
                    val hns = pDefPeriod.get(ValueLayout.JAVA_LONG, 0L)
                    ((hns * rate) / 10_000_000L).toInt().coerceIn(1, totalBufFrames)
                } else {
                    (rate / 100).coerceIn(1, totalBufFrames)
                }
                val preFillFrames = minOf(periodFrames, totalBufFrames)
                if (comGetBuffer(api, renderClient, preFillFrames, pData) >= 0) {
                    val dataPtr = pData.get(ValueLayout.ADDRESS, 0L)
                    if (dataPtr.address() != 0L) {
                        dataPtr.reinterpret(preFillFrames.toLong() * chans * 4L).fill(0)
                    }
                    comReleaseBuffer(api, renderClient, preFillFrames, 0)
                }

                if (comCallNoArg(api, audioClient, 10) < 0) { // Start
                    ready.complete(false)
                    return
                }
                ready.complete(true)

                var deviceLost = false
                while (running.get()) {
                    val waitRes = api.waitForSingleObject.invokeExact(hEvent, 120) as Int
                    if (!running.get()) break
                    if (waitRes != 0 && waitRes != 0x102) {
                        deviceLost = true
                        break
                    }
                    val hrPad = comCallPtr(api, audioClient, 6, pPadding) // GetCurrentPadding
                    if (hrPad < 0) {
                        deviceLost = true
                        break
                    }
                    val padding = pPadding.get(ValueLayout.JAVA_INT, 0L)
                    val avail = totalBufFrames - padding
                    if (avail <= 0) continue
                    val hrGet = comGetBuffer(api, renderClient, avail, pData)
                    if (hrGet < 0) {
                        deviceLost = true
                        break
                    }
                    val dataPtr = pData.get(ValueLayout.ADDRESS, 0L)
                    if (dataPtr.address() != 0L) {
                        sampleSupplier(dataPtr, avail, chans)
                    }
                    val hrRel = comReleaseBuffer(api, renderClient, avail, 0)
                    if (hrRel < 0) {
                        deviceLost = true
                        break
                    }
                }
                runCatching { comCallNoArg(api, audioClient, 11) } // Stop
                if (deviceLost && running.get()) {
                    onDeviceLost?.let { cb ->
                        thread(isDaemon = true, name = "SaltKTV-CoreAudioLost") {
                            runCatching { cb() }
                        }
                    }
                }
            } catch (_: Throwable) {
                if (!ready.isDone) ready.complete(false)
            } finally {
                synchronized(eventLock) {
                    activeEventHandle = MemorySegment.NULL
                }
                if (hEvent.address() != 0L) runCatching {
                    @Suppress("UNUSED_VARIABLE")
                    val closed = api.closeHandle.invokeExact(hEvent) as Int
                }
                if (mixFormatPtr.address() != 0L) runCatching {
                    api.coTaskMemFree.invokeExact(mixFormatPtr)
                    Unit
                }
                releaseCom(api, renderClient)
                releaseCom(api, audioClient)
                releaseCom(api, device)
                releaseCom(api, enumerator)
                if (comInited) runCatching {
                    api.coUninitialize.invokeExact()
                    Unit
                }
            }
        }
    }

    override fun close() {
        running.set(false)
        synchronized(eventLock) {
            val ev = activeEventHandle
            if (ev.address() != 0L) {
                runCatching {
                    val handle = Api.getOrNull()?.setEvent ?: return@runCatching
                    @Suppress("UNUSED_VARIABLE")
                    val signaled = handle.invokeExact(ev) as Int
                }
            }
        }
        renderThread?.join(400L)
        renderThread = null
    }

    private fun releaseCom(api: Api, obj: MemorySegment) {
        if (obj.address() != 0L) {
            runCatching { comCallNoArg(api, obj, 2) }
        }
    }

    private fun vtableEntry(obj: MemorySegment, slot: Int): MemorySegment {
        val vtblPtr = obj.reinterpret(8L).get(ValueLayout.ADDRESS, 0L)
        return vtblPtr.reinterpret(((slot + 1) * 8).toLong()).get(ValueLayout.ADDRESS, (slot * 8).toLong())
    }

    private fun comCallNoArg(api: Api, obj: MemorySegment, slot: Int): Int =
        api.fnNoArg.invokeExact(vtableEntry(obj, slot), obj) as Int

    private fun comCallPtr(api: Api, obj: MemorySegment, slot: Int, p1: MemorySegment): Int =
        api.fnPtr.invokeExact(vtableEntry(obj, slot), obj, p1) as Int

    private fun comCallPtrPtr(api: Api, obj: MemorySegment, slot: Int, p1: MemorySegment, p2: MemorySegment): Int =
        api.fnPtrPtr.invokeExact(vtableEntry(obj, slot), obj, p1, p2) as Int

    private fun comCallIntIntPtr(api: Api, obj: MemorySegment, slot: Int, i1: Int, i2: Int, p1: MemorySegment): Int =
        api.fnIntIntPtr.invokeExact(vtableEntry(obj, slot), obj, i1, i2, p1) as Int

    private fun comActivate(api: Api, obj: MemorySegment, iid: MemorySegment, ppOut: MemorySegment): Int =
        api.fnActivate.invokeExact(vtableEntry(obj, 3), obj, iid, 23, MemorySegment.NULL, ppOut) as Int

    private fun comAudioInitialize(
        api: Api,
        obj: MemorySegment,
        shareMode: Int,
        streamFlags: Int,
        hnsBuffer: Long,
        hnsPeriod: Long,
        pFormat: MemorySegment,
        pGuid: MemorySegment
    ): Int = api.fnAudioInit.invokeExact(
        vtableEntry(obj, 3), obj, shareMode, streamFlags, hnsBuffer, hnsPeriod, pFormat, pGuid
    ) as Int

    private fun comGetBuffer(api: Api, obj: MemorySegment, frames: Int, ppData: MemorySegment): Int =
        api.fnGetBuffer.invokeExact(vtableEntry(obj, 3), obj, frames, ppData) as Int

    private fun comReleaseBuffer(api: Api, obj: MemorySegment, frames: Int, flags: Int): Int =
        api.fnReleaseBuffer.invokeExact(vtableEntry(obj, 4), obj, frames, flags) as Int

    private class Api(
        val coInitializeEx: MethodHandle,
        val coUninitialize: MethodHandle,
        val coCreateInstance: MethodHandle,
        val coTaskMemFree: MethodHandle,
        val createEventW: MethodHandle,
        val setEvent: MethodHandle,
        val waitForSingleObject: MethodHandle,
        val closeHandle: MethodHandle,
        val getCurrentThread: MethodHandle,
        val setThreadPriority: MethodHandle,
        val fnNoArg: MethodHandle,
        val fnPtr: MethodHandle,
        val fnPtrPtr: MethodHandle,
        val fnIntIntPtr: MethodHandle,
        val fnActivate: MethodHandle,
        val fnAudioInit: MethodHandle,
        val fnGetBuffer: MethodHandle,
        val fnReleaseBuffer: MethodHandle,
        val clsidMmDeviceEnumerator: MemorySegment,
        val iidImmDeviceEnumerator: MemorySegment,
        val iidIAudioClient: MemorySegment,
        val iidIAudioRenderClient: MemorySegment
    ) {
        companion object {
            @Volatile
            private var cached: Api? = null

            @Synchronized
            fun getOrNull(): Api? {
                cached?.let { return it }
                return runCatching {
                    val arena = Arena.global()
                    val linker = Linker.nativeLinker()
                    val ole32 = SymbolLookup.libraryLookup("ole32.dll", arena)
                    val kernel32 = SymbolLookup.libraryLookup("kernel32.dll", arena)

                    fun bind(lib: SymbolLookup, name: String, fd: FunctionDescriptor): MethodHandle =
                        linker.downcallHandle(lib.find(name).orElseThrow(), fd)

                    val api = Api(
                        coInitializeEx = bind(ole32, "CoInitializeEx", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)),
                        coUninitialize = bind(ole32, "CoUninitialize", FunctionDescriptor.ofVoid()),
                        coCreateInstance = bind(
                            ole32, "CoCreateInstance",
                            FunctionDescriptor.of(
                                ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.JAVA_INT,
                                ValueLayout.ADDRESS, ValueLayout.ADDRESS
                            )
                        ),
                        coTaskMemFree = bind(ole32, "CoTaskMemFree", FunctionDescriptor.ofVoid(ValueLayout.ADDRESS)),
                        createEventW = bind(
                            kernel32, "CreateEventW",
                            FunctionDescriptor.of(
                                ValueLayout.ADDRESS,
                                ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS
                            )
                        ),
                        setEvent = bind(
                            kernel32, "SetEvent",
                            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS)
                        ),
                        waitForSingleObject = bind(
                            kernel32, "WaitForSingleObject",
                            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)
                        ),
                        closeHandle = bind(kernel32, "CloseHandle", FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS)),
                        getCurrentThread = bind(kernel32, "GetCurrentThread", FunctionDescriptor.of(ValueLayout.ADDRESS)),
                        setThreadPriority = bind(
                            kernel32, "SetThreadPriority",
                            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)
                        ),
                        fnNoArg = linker.downcallHandle(FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS)),
                        fnPtr = linker.downcallHandle(FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS)),
                        fnPtrPtr = linker.downcallHandle(
                            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS)
                        ),
                        fnIntIntPtr = linker.downcallHandle(
                            FunctionDescriptor.of(
                                ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                                ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.ADDRESS
                            )
                        ),
                        fnActivate = linker.downcallHandle(
                            FunctionDescriptor.of(
                                ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                                ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS
                            )
                        ),
                        fnAudioInit = linker.downcallHandle(
                            FunctionDescriptor.of(
                                ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                                ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG,
                                ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.ADDRESS
                            )
                        ),
                        fnGetBuffer = linker.downcallHandle(
                            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS)
                        ),
                        fnReleaseBuffer = linker.downcallHandle(
                            FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)
                        ),
                        clsidMmDeviceEnumerator = allocGuid(arena, "BCDE0395-E52F-467C-8E3D-C4579291692E"),
                        iidImmDeviceEnumerator = allocGuid(arena, "A95664D2-9614-4F35-A746-DE8DB63617E6"),
                        iidIAudioClient = allocGuid(arena, "1CB9AD4C-DBFA-4c32-B178-C2F568A703B2"),
                        iidIAudioRenderClient = allocGuid(arena, "F294ACFC-3146-4483-A7BF-ADDCA7C260E2")
                    )
                    cached = api
                    api
                }.getOrNull()
            }

            private fun allocGuid(arena: Arena, uuidStr: String): MemorySegment {
                val u = UUID.fromString(uuidStr)
                val seg = arena.allocate(16L, 4L)
                val bb = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
                bb.putLong(u.mostSignificantBits)
                bb.putLong(u.leastSignificantBits)
                val bytes = bb.array()
                // Convert first 3 fields from big-endian to Windows little-endian GUID layout
                seg.set(ValueLayout.JAVA_BYTE, 0L, bytes[3])
                seg.set(ValueLayout.JAVA_BYTE, 1L, bytes[2])
                seg.set(ValueLayout.JAVA_BYTE, 2L, bytes[1])
                seg.set(ValueLayout.JAVA_BYTE, 3L, bytes[0])
                seg.set(ValueLayout.JAVA_BYTE, 4L, bytes[5])
                seg.set(ValueLayout.JAVA_BYTE, 5L, bytes[4])
                seg.set(ValueLayout.JAVA_BYTE, 6L, bytes[7])
                seg.set(ValueLayout.JAVA_BYTE, 7L, bytes[6])
                for (i in 8 until 16) {
                    seg.set(ValueLayout.JAVA_BYTE, i.toLong(), bytes[i])
                }
                return seg
            }
        }
    }

    companion object {
        fun tryStart(
            endpointId: String?,
            onDeviceLost: (() -> Unit)? = null,
            sampleSupplier: (MemorySegment, Int, Int) -> Unit
        ): WasapiCoreAudioMonitor? {
            val mon = WasapiCoreAudioMonitor(endpointId, onDeviceLost, sampleSupplier)
            return if (mon.start()) mon else {
                mon.close()
                null
            }
        }
    }
}
