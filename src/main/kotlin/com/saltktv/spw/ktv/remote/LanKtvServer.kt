package com.saltktv.spw.ktv.remote

import com.saltktv.spw.ktv.KtvEngine
import com.saltktv.spw.ktv.audio.AccompanimentMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.roundToInt

data class LanServerState(
    val running: Boolean = false,
    val port: Int = 18668,
    val lanUrls: List<String> = emptyList(),
    val errorMessage: String? = null
)

/**
 * Lightweight zero-dependency HTTP server over ServerSocket (safe inside jlinked SPW JRE without jdk.httpserver).
 * Powers the mobile browser QR-code song ordering and KTV remote control interface.
 */
class LanKtvServer(
    private val engine: KtvEngine
) : AutoCloseable {

    private val lock = Any()
    private val _state = MutableStateFlow(LanServerState())
    val state: StateFlow<LanServerState> = _state.asStateFlow()

    @Volatile
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var workerPool: ExecutorService? = null

    fun start(port: Int = 18668) {
        synchronized(lock) {
            if (serverSocket != null) return
            val targetPort = port.coerceIn(1024, 65535)
            try {
                val ss = ServerSocket()
                ss.reuseAddress = true
                ss.bind(InetSocketAddress("0.0.0.0", targetPort))
                // Bounded pool: prevents unbounded thread growth from stalled mobile clients.
                val pool = Executors.newFixedThreadPool(16) { r ->
                    Thread(r, "SaltKTV-HttpWorker").apply { isDaemon = true }
                }
                serverSocket = ss
                workerPool = pool
                val urls = discoverLanAddresses().map { "http://$it:$targetPort/" }
                _state.value = LanServerState(
                    running = true,
                    port = targetPort,
                    lanUrls = urls,
                    errorMessage = null
                )
                acceptThread = Thread({
                    while (!ss.isClosed) {
                        try {
                            val client = ss.accept()
                            pool.execute { handleClient(client) }
                        } catch (_: Throwable) {
                            if (ss.isClosed) break
                        }
                    }
                }, "SaltKTV-HttpAccept").apply {
                    isDaemon = true
                    start()
                }
            } catch (t: Throwable) {
                _state.value = LanServerState(
                    running = false,
                    port = targetPort,
                    lanUrls = emptyList(),
                    errorMessage = "启动局域网点歌服务失败：${t.message ?: t::class.simpleName}"
                )
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            runCatching { serverSocket?.close() }
            serverSocket = null
            acceptThread = null
            workerPool?.shutdownNow()
            workerPool = null
            _state.value = _state.value.copy(running = false, lanUrls = emptyList())
        }
    }

    /**
     * Applies a new configured port. Restarts the listener cleanly when it is already
     * running on a different port, otherwise just records the port for the next start.
     */
    fun setConfiguredPort(port: Int) {
        val targetPort = port.coerceIn(1024, 65535)
        synchronized(lock) {
            val current = _state.value
            if (current.running && current.port != targetPort) {
                stop()
                start(targetPort)
            } else if (!current.running) {
                _state.value = current.copy(port = targetPort)
            }
        }
    }

    /** Recomputes LAN URLs on demand (e.g. when opening the QR modal after a network change). */
    fun refreshLanUrls() {
        synchronized(lock) {
            val current = _state.value
            if (!current.running) return
            _state.value = current.copy(
                lanUrls = discoverLanAddresses().map { "http://$it:${current.port}/" }
            )
        }
    }

    private fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 8000
            socket.use { sock ->
                val input = BufferedInputStream(sock.getInputStream())
                val output = sock.getOutputStream()
                val req = readHttpRequest(input) ?: return

                val (path, query) = splitPathAndQuery(req.target)
                when {
                    req.method == "OPTIONS" -> writeResponse(output, 204, "text/plain; charset=utf-8", ByteArray(0))
                    req.method == "GET" && (path == "/" || path == "/index.html") -> {
                        writeResponse(output, 200, "text/html; charset=utf-8", remoteAppHtmlBytes())
                    }
                    req.method == "GET" && path == "/api/state" -> {
                        writeResponse(output, 200, "application/json; charset=utf-8", buildStateJson().toByteArray(StandardCharsets.UTF_8))
                    }
                    req.method == "GET" && path == "/api/library" -> {
                        val q = query["q"] ?: ""
                        val fav = query["fav"] == "1" || query["fav"] == "true"
                        val offset = (query["offset"]?.toIntOrNull() ?: 0).coerceIn(0, 100_000)
                        val limit = (query["limit"]?.toIntOrNull() ?: 80).coerceIn(1, 200)
                        writeResponse(
                            output, 200, "application/json; charset=utf-8",
                            buildLibraryJson(q, fav, offset, limit).toByteArray(StandardCharsets.UTF_8)
                        )
                    }
                    req.method == "GET" && path == "/api/history" -> {
                        writeResponse(output, 200, "application/json; charset=utf-8", buildHistoryJson().toByteArray(StandardCharsets.UTF_8))
                    }
                    req.method == "GET" && path == "/api/queue" -> {
                        writeResponse(output, 200, "application/json; charset=utf-8", buildQueueJson().toByteArray(StandardCharsets.UTF_8))
                    }
                    req.method == "POST" && path == "/api/queue/add" -> {
                        val body = parseFlatJsonFields(req.body)
                        val id = body["id"] ?: ""
                        val next = body["next"] == "true"
                        val requestedBy = sanitizeSinger(body["by"])
                            ?: if (next) "手机插播" else "手机点歌"
                        val item = engine.libraryIndex.findById(id)
                        if (item == null) {
                            writeJsonError(output, 404, "未找到歌曲")
                        } else {
                            if (next) {
                                engine.insertNext(item, requestedBy)
                            } else {
                                engine.orderSong(item, requestedBy)
                            }
                            writeResponse(output, 200, "application/json; charset=utf-8", """{"ok":true}""".toByteArray(StandardCharsets.UTF_8))
                        }
                    }
                    req.method == "POST" && path == "/api/queue/clear" -> {
                        engine.queueManager.clearQueue()
                        writeResponse(output, 200, "application/json; charset=utf-8", """{"ok":true}""".toByteArray(StandardCharsets.UTF_8))
                    }
                    req.method == "POST" && path == "/api/queue/top" -> {
                        val body = parseFlatJsonFields(req.body)
                        val queueId = body["queueId"]?.toLongOrNull()
                        if (queueId != null) engine.queueManager.moveToTop(queueId)
                        writeResponse(output, 200, "application/json; charset=utf-8", """{"ok":true}""".toByteArray(StandardCharsets.UTF_8))
                    }
                    req.method == "POST" && path == "/api/queue/remove" -> {
                        val body = parseFlatJsonFields(req.body)
                        val queueId = body["queueId"]?.toLongOrNull()
                        if (queueId != null) engine.queueManager.remove(queueId)
                        writeResponse(output, 200, "application/json; charset=utf-8", """{"ok":true}""".toByteArray(StandardCharsets.UTF_8))
                    }
                    req.method == "POST" && path == "/api/control" -> {
                        val body = parseFlatJsonFields(req.body)
                        val action = body["action"] ?: ""
                        handleControlAction(action)
                        writeResponse(output, 200, "application/json; charset=utf-8", buildStateJson().toByteArray(StandardCharsets.UTF_8))
                    }
                    else -> writeJsonError(output, 404, "Not found")
                }
            }
        } catch (_: Throwable) {
            runCatching { socket.close() }
        }
    }

    private fun sanitizeSinger(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.filter { it.code >= 0x20 && it.code != 0x7F }.trim().take(16)
        return cleaned.takeIf { it.isNotBlank() }
    }

    private fun handleControlAction(action: String) {
        when (action) {
            "toggle" -> engine.togglePlayPause()
            "next" -> engine.nextSong()
            "replay" -> engine.replayCurrent()
            "vocal" -> engine.toggleVocalMode()
            "pitchUp" -> engine.shiftPitch(1f)
            "pitchDown" -> engine.shiftPitch(-1f)
            "pitchReset" -> engine.setPitchSemitones(0f)
            "guideVocal" -> engine.applyVocalPreset(1.0f, 0.25f, "已切换：轻声导唱")
            "masterUp" -> engine.setMasterVolume(engine.stagePlayer.masterVolume + 0.1f)
            "masterDown" -> engine.setMasterVolume(engine.stagePlayer.masterVolume - 0.1f)
            "instUp" -> engine.setAccompanimentVolume(engine.stagePlayer.accompanimentVolume + 0.1f)
            "instDown" -> engine.setAccompanimentVolume(engine.stagePlayer.accompanimentVolume - 0.1f)
            "vocalUp" -> engine.setVocalVolume(engine.stagePlayer.vocalVolume + 0.1f)
            "vocalDown" -> engine.setVocalVolume(engine.stagePlayer.vocalVolume - 0.1f)
            "follow" -> engine.switchToFollowSpw()
            "micToggle" -> engine.scorer.setEnabled(!engine.scorer.state.value.enabled)
            "skipIntro" -> engine.skipIntroOrInterlude()
            "monitorToggle" -> engine.scorer.setMonitorEnabled(!engine.scorer.state.value.monitorEnabled)
            "lyricsOffsetUp" -> engine.setLyricsOffsetMs(engine.uiState.value.lyricsOffsetMs + 100L)
            "lyricsOffsetDown" -> engine.setLyricsOffsetMs(engine.uiState.value.lyricsOffsetMs - 100L)
            "lyricsOffsetReset" -> engine.setLyricsOffsetMs(0L)
        }
    }

    private fun buildStateJson(): String {
        val st = engine.uiState.value
        val score = engine.scoringState.value
        val pos = engine.rawPlaybackTimeMs()
        val lyricPos = engine.effectiveLyricsTimeMs()
        val line = st.lyrics.lines.getOrNull(st.lyrics.activeLineIndexAt(lyricPos))?.mainText ?: ""
        val nextLine = st.lyrics.lines.firstOrNull { it.startMs > lyricPos }?.mainText ?: ""
        val monitorEnabled = engine.scorer.state.value.monitorEnabled
        val queue = engine.queueManager.queue.value
        return buildString {
            append('{')
            append("\"mode\":\"").append(st.mode.name).append("\",")
            append("\"title\":\"").append(jsonEscape(st.activeTrack?.title ?: "未在播放")).append("\",")
            append("\"artist\":\"").append(jsonEscape(st.activeTrack?.artist ?: "")).append("\",")
            append("\"playing\":").append(st.isPlaying).append(',')
            append("\"positionMs\":").append(pos).append(',')
            append("\"durationMs\":").append(st.durationMs).append(',')
            append("\"pitchSemitones\":").append(st.pitchSemitones).append(',')
            append("\"accompanimentMode\":\"").append(st.accompanimentMode.name).append("\",")
            append("\"accompanimentLabel\":\"").append(
                when (st.accompanimentMode) {
                    AccompanimentMode.ORIGINAL -> "原唱"
                    AccompanimentMode.PAIRED_INSTRUMENTAL -> "真伴奏"
                    AccompanimentMode.AI_SEPARATED -> "AI伴奏"
                }
            ).append("\",")
            append("\"masterVolume\":").append((st.masterVolume * 100).roundToInt()).append(',')
            append("\"accompanimentVolume\":").append((st.accompanimentVolume * 100).roundToInt()).append(',')
            append("\"vocalVolume\":").append((st.vocalVolume * 100).roundToInt()).append(',')
            append("\"currentLine\":\"").append(jsonEscape(line)).append("\",")
            append("\"nextLine\":\"").append(jsonEscape(nextLine)).append("\",")
            append("\"canSkipIntro\":").append(st.canSkipIntro).append(',')
            append("\"monitorEnabled\":").append(monitorEnabled).append(',')
            append("\"lyricsOffsetMs\":").append(st.lyricsOffsetMs).append(',')
            append("\"queueCount\":").append(queue.size).append(',')
            append("\"micEnabled\":").append(score.enabled).append(',')
            append("\"score\":").append(score.totalScore)
            append('}')
        }
    }

    private fun buildLibraryJson(query: String, favoritesOnly: Boolean, offset: Int, limit: Int): String {
        val lib = engine.libraryIndex.state.value
        val matches = engine.libraryIndex.search(query, favoritesOnly = favoritesOnly, limit = Int.MAX_VALUE)
        val matchedCount = matches.size
        val page = if (offset >= matchedCount) {
            emptyList()
        } else {
            matches.subList(offset, minOf(offset + limit, matchedCount))
        }
        val hasMore = offset + page.size < matchedCount
        return buildString {
            append('{')
            append("\"loading\":").append(lib.loading).append(',')
            append("\"permissionGranted\":").append(lib.permissionGranted).append(',')
            append("\"totalCount\":").append(lib.tracks.size).append(',')
            append("\"matchedCount\":").append(matchedCount).append(',')
            append("\"offset\":").append(offset).append(',')
            append("\"hasMore\":").append(hasMore).append(',')
            append("\"items\":[")
            page.forEachIndexed { idx, entry ->
                if (idx > 0) append(',')
                val t = entry.item
                append('{')
                append("\"id\":\"").append(jsonEscape(t.id)).append("\",")
                append("\"title\":\"").append(jsonEscape(t.title)).append("\",")
                append("\"artist\":\"").append(jsonEscape(t.artist)).append("\",")
                append("\"album\":\"").append(jsonEscape(t.album)).append("\",")
                append("\"durationMs\":").append(t.duration).append(',')
                append("\"favorite\":").append(t.isFavorite)
                append('}')
            }
            append("]}")
        }
    }

    private fun buildHistoryJson(): String {
        val history = engine.queueManager.history.value.take(50)
        return buildString {
            append("{\"items\":[")
            history.forEachIndexed { idx, record ->
                if (idx > 0) append(',')
                append('{')
                append("\"title\":\"").append(jsonEscape(record.item.title)).append("\",")
                append("\"artist\":\"").append(jsonEscape(record.item.artist)).append("\",")
                append("\"id\":\"").append(jsonEscape(record.item.id)).append("\",")
                append("\"score\":").append(record.score?.finalScore ?: 0).append(',')
                append("\"rank\":\"").append(jsonEscape(record.score?.rank ?: "")).append("\"")
                append('}')
            }
            append("]}")
        }
    }

    private fun buildQueueJson(): String {
        val current = engine.queueManager.current.value
        val queue = engine.queueManager.queue.value
        return buildString {
            append('{')
            append("\"current\":")
            if (current == null) {
                append("null")
            } else {
                append("{\"title\":\"").append(jsonEscape(current.item.title))
                    .append("\",\"artist\":\"").append(jsonEscape(current.item.artist))
                    .append("\",\"by\":\"").append(jsonEscape(current.requestedBy)).append("\"}")
            }
            append(",\"queue\":[")
            queue.forEachIndexed { idx, q ->
                if (idx > 0) append(',')
                append('{')
                append("\"queueId\":").append(q.queueId).append(',')
                append("\"id\":\"").append(jsonEscape(q.item.id)).append("\",")
                append("\"title\":\"").append(jsonEscape(q.item.title)).append("\",")
                append("\"artist\":\"").append(jsonEscape(q.item.artist)).append("\",")
                append("\"by\":\"").append(jsonEscape(q.requestedBy)).append("\"")
                append('}')
            }
            append("]}")
        }
    }

    private fun writeJsonError(output: OutputStream, status: Int, msg: String) {
        val json = """{"ok":false,"error":"${jsonEscape(msg)}"}"""
        writeResponse(output, status, "application/json; charset=utf-8", json.toByteArray(StandardCharsets.UTF_8))
    }

    private fun writeResponse(output: OutputStream, status: Int, contentType: String, body: ByteArray) {
        val statusText = when (status) {
            200 -> "OK"
            204 -> "No Content"
            404 -> "Not Found"
            else -> "Error"
        }
        val headers = buildString {
            append("HTTP/1.1 ").append(status).append(' ').append(statusText).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            append("Access-Control-Allow-Headers: Content-Type\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(headers.toByteArray(StandardCharsets.US_ASCII))
        if (body.isNotEmpty()) output.write(body)
        output.flush()
    }

    private data class HttpRequest(val method: String, val target: String, val body: String)

    private fun readHttpRequest(input: InputStream): HttpRequest? {
        val headerBuf = ByteArrayOutputStream(1024)
        var prev3 = 0
        var prev2 = 0
        var prev1 = 0
        while (true) {
            val b = input.read()
            if (b == -1) return null
            headerBuf.write(b)
            if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) break
            if (headerBuf.size() > 32_768) return null
            prev3 = prev2
            prev2 = prev1
            prev1 = b
        }
        val headerText = headerBuf.toString(StandardCharsets.UTF_8)
        val lines = headerText.split("\r\n")
        val requestLine = lines.firstOrNull()?.split(' ') ?: return null
        if (requestLine.size < 2) return null
        val method = requestLine[0].uppercase()
        val target = requestLine[1]

        var contentLength = 0
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon > 0) {
                val key = line.substring(0, colon).trim()
                if (key.equals("Content-Length", ignoreCase = true)) {
                    contentLength = line.substring(colon + 1).trim().toIntOrNull()?.coerceIn(0, 65_536) ?: 0
                }
            }
        }
        val body = if (contentLength > 0) {
            val bytes = ByteArray(contentLength)
            var offset = 0
            while (offset < contentLength) {
                val read = input.read(bytes, offset, contentLength - offset)
                if (read <= 0) break
                offset += read
            }
            String(bytes, 0, offset, StandardCharsets.UTF_8)
        } else ""

        return HttpRequest(method, target, body)
    }

    private fun splitPathAndQuery(target: String): Pair<String, Map<String, String>> {
        val qIdx = target.indexOf('?')
        if (qIdx < 0) return target to emptyMap()
        val path = target.substring(0, qIdx)
        val rawQuery = target.substring(qIdx + 1)
        val map = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val eq = pair.indexOf('=')
            if (eq > 0) {
                val k = safeUrlDecode(pair.substring(0, eq))
                val v = safeUrlDecode(pair.substring(eq + 1))
                map[k] = v
            }
        }
        return path to map
    }

    private fun safeUrlDecode(value: String): String =
        try {
            URLDecoder.decode(value, StandardCharsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            value
        }

    private fun discoverLanAddresses(): List<String> {
        val candidates = ArrayList<Pair<Int, String>>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                val name = (nif.displayName + " " + nif.name).lowercase()
                if (isVirtualInterfaceName(name)) continue
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val ip = addr.hostAddress
                        if (isVirtualOrCgnatAddress(ip)) continue
                        candidates += addressPriority(ip) to ip
                    }
                }
            }
        }
        return candidates.sortedBy { it.first }.map { it.second }.distinct()
    }

    private fun isVirtualInterfaceName(name: String): Boolean {
        val blocked = listOf(
            "vmware", "virtualbox", "vethernet", "hyper-v", "wintun", "utun", "meta",
            "clash", "mihomo", "sing-box", "singbox", "tailscale", "zerotier", "wireguard",
            "tap", "docker", "wsl", "bluetooth"
        )
        return blocked.any { name.contains(it) }
    }

    private fun isVirtualOrCgnatAddress(ip: String): Boolean {
        if (ip.startsWith("198.18.") || ip.startsWith("198.19.")) return true
        // 100.64.0.0/10 (CGNAT, also used by Tailscale)
        if (ip.startsWith("100.")) {
            val second = ip.split('.').getOrNull(1)?.toIntOrNull() ?: -1
            if (second in 64..127) return true
        }
        return false
    }

    private fun addressPriority(ip: String): Int = when {
        ip.startsWith("192.168.") -> 0
        ip.startsWith("172.") -> {
            val second = ip.split('.').getOrNull(1)?.toIntOrNull() ?: -1
            if (second in 16..31) 1 else 4
        }
        ip.startsWith("10.") -> 2
        else -> 3
    }

    override fun close() {
        stop()
    }

    companion object {
        private val FLAT_JSON_PAIR_REGEX = Regex(""""([^"\\]+)"\s*:\s*(?:"((?:\\.|[^"\\])*)"|([0-9.\-]+|true|false|null))""")

        internal fun parseFlatJsonFields(json: String): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            for (m in FLAT_JSON_PAIR_REGEX.findAll(json)) {
                val key = m.groupValues[1]
                val strVal = m.groupValues[2]
                val litVal = m.groupValues[3]
                out[key] = if (litVal.isNotEmpty()) litVal else unescapeJson(strVal)
            }
            return out
        }

        /** Single-pass JSON string unescape: handles \" \\ \/ \b \f \n \r \t and \uXXXX. */
        private fun unescapeJson(raw: String): String {
            if (raw.indexOf('\\') < 0) return raw
            val sb = StringBuilder(raw.length)
            var i = 0
            while (i < raw.length) {
                val ch = raw[i]
                if (ch != '\\' || i == raw.length - 1) {
                    sb.append(ch)
                    i++
                    continue
                }
                when (val esc = raw[i + 1]) {
                    '"' -> { sb.append('"'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    '/' -> { sb.append('/'); i += 2 }
                    'b' -> { sb.append('\b'); i += 2 }
                    'f' -> { sb.append('\u000C'); i += 2 }
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'u' -> {
                        if (i + 6 <= raw.length) {
                            val code = raw.substring(i + 2, i + 6).toIntOrNull(16)
                            if (code != null) {
                                sb.append(code.toChar())
                                i += 6
                            } else {
                                sb.append(esc)
                                i += 2
                            }
                        } else {
                            sb.append(esc)
                            i += 2
                        }
                    }
                    else -> { sb.append(esc); i += 2 }
                }
            }
            return sb.toString()
        }

        internal fun jsonEscape(text: String): String {
            val sb = StringBuilder(text.length + 8)
            for (ch in text) {
                when (ch) {
                    '"' -> sb.append("\\\"")
                    '\\' -> sb.append("\\\\")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> if (ch.code < 0x20) {
                        sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                    } else {
                        sb.append(ch)
                    }
                }
            }
            return sb.toString()
        }

        private const val REMOTE_APP_RESOURCE = "/ktv/remote_app.html"

        private val REMOTE_APP_HTML_FALLBACK = """
<!DOCTYPE html>
<html lang="zh-CN">
<head><meta charset="UTF-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>SaltKTV 手机点歌台</title></head>
<body style="margin:0;padding:24px;background:#080a11;color:#f8fafc;font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif">
<h1 style="margin:0 0 10px;font-size:20px">SaltKTV</h1>
<p style="margin:0;color:#94a3b8;font-size:14px">点歌页面资源缺失，请重新安装 SaltKTV 插件。</p>
</body>
</html>
""".trimIndent()

        /** Loaded once from plugin resources; falls back to a minimal offline-safe page. */
        private val REMOTE_APP_HTML: ByteArray by lazy {
            val fromResource = runCatching {
                LanKtvServer::class.java.getResourceAsStream(REMOTE_APP_RESOURCE)?.use { it.readBytes() }
            }.getOrNull()
            if (fromResource != null && fromResource.isNotEmpty()) {
                fromResource
            } else {
                REMOTE_APP_HTML_FALLBACK.toByteArray(StandardCharsets.UTF_8)
            }
        }

        private fun remoteAppHtmlBytes(): ByteArray = REMOTE_APP_HTML
    }
}