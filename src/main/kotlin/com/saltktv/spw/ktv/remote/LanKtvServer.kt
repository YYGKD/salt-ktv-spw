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
                val pool = Executors.newCachedThreadPool { r ->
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

    private fun handleClient(socket: Socket) {
        socket.soTimeout = 8000
        socket.use { sock ->
            val input = BufferedInputStream(sock.getInputStream())
            val output = sock.getOutputStream()
            val req = readHttpRequest(input) ?: return

            val (path, query) = splitPathAndQuery(req.target)
            when {
                req.method == "OPTIONS" -> writeResponse(output, 204, "text/plain; charset=utf-8", ByteArray(0))
                req.method == "GET" && (path == "/" || path == "/index.html") -> {
                    writeResponse(output, 200, "text/html; charset=utf-8", MOBILE_WEB_HTML.toByteArray(StandardCharsets.UTF_8))
                }
                req.method == "GET" && path == "/api/state" -> {
                    writeResponse(output, 200, "application/json; charset=utf-8", buildStateJson().toByteArray(StandardCharsets.UTF_8))
                }
                req.method == "GET" && path == "/api/library" -> {
                    val q = query["q"] ?: ""
                    val fav = query["fav"] == "1" || query["fav"] == "true"
                    writeResponse(output, 200, "application/json; charset=utf-8", buildLibraryJson(q, fav).toByteArray(StandardCharsets.UTF_8))
                }
                req.method == "GET" && path == "/api/queue" -> {
                    writeResponse(output, 200, "application/json; charset=utf-8", buildQueueJson().toByteArray(StandardCharsets.UTF_8))
                }
                req.method == "POST" && path == "/api/queue/add" -> {
                    val body = parseFlatJsonFields(req.body)
                    val id = body["id"] ?: ""
                    val next = body["next"] == "true"
                    val item = engine.libraryIndex.findById(id)
                    if (item == null) {
                        writeJsonError(output, 404, "未找到歌曲")
                    } else {
                        if (next) {
                            engine.insertNext(item, "手机插播")
                        } else {
                            engine.orderSong(item, "手机点歌")
                        }
                        writeResponse(output, 200, "application/json; charset=utf-8", """{"ok":true}""".toByteArray(StandardCharsets.UTF_8))
                    }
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
        }
    }

    private fun buildStateJson(): String {
        val st = engine.uiState.value
        val score = engine.scoringState.value
        val pos = engine.effectiveLyricsTimeMs()
        val line = st.lyrics.lines.getOrNull(st.lyrics.activeLineIndexAt(pos))?.mainText ?: ""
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
            append("\"masterVolume\":").append((st.masterVolume * 100).toInt()).append(',')
            append("\"accompanimentVolume\":").append((st.accompanimentVolume * 100).toInt()).append(',')
            append("\"vocalVolume\":").append((st.vocalVolume * 100).toInt()).append(',')
            append("\"currentLine\":\"").append(jsonEscape(line)).append("\",")
            append("\"queueCount\":").append(queue.size).append(',')
            append("\"micEnabled\":").append(score.enabled).append(',')
            append("\"score\":").append(score.totalScore)
            append('}')
        }
    }

    private fun buildLibraryJson(query: String, favoritesOnly: Boolean): String {
        val lib = engine.libraryIndex.state.value
        val hits = engine.libraryIndex.search(query, favoritesOnly = favoritesOnly, limit = 80)
        return buildString {
            append('{')
            append("\"loading\":").append(lib.loading).append(',')
            append("\"permissionGranted\":").append(lib.permissionGranted).append(',')
            append("\"totalCount\":").append(lib.tracks.size).append(',')
            append("\"items\":[")
            hits.forEachIndexed { idx, entry ->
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
                val k = URLDecoder.decode(pair.substring(0, eq), StandardCharsets.UTF_8)
                val v = URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8)
                map[k] = v
            }
        }
        return path to map
    }

    private fun discoverLanAddresses(): List<String> {
        val candidates = ArrayList<Pair<Int, String>>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces.hasMoreElements()) {
                val nif = ifaces.nextElement()
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                val name = nif.displayName.lowercase()
                if (name.contains("vmware") || name.contains("virtualbox") || name.contains("vethernet") || name.contains("hyper-v")) {
                    continue
                }
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val ip = addr.hostAddress
                        val priority = when {
                            ip.startsWith("192.168.") -> 0
                            ip.startsWith("10.") -> 1
                            else -> 2
                        }
                        candidates += priority to ip
                    }
                }
            }
        }
        return candidates.sortedBy { it.first }.map { it.second }.distinct()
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

        private fun unescapeJson(raw: String): String {
            return raw.replace("\\\"", "\"")
                .replace("\\\\", "\\")
                .replace("\\n", "\n")
                .replace("\\r", "\r")
                .replace("\\t", "\t")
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

        private val MOBILE_WEB_HTML = """
<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<title>SaltKTV 手机点歌台</title>
<style>
  :root{--bg:#0b0e17;--card:#141928;--accent:#ff3b7f;--cyan:#22d3ee;--text:#f8fafc;--muted:#94a3b8;}
  *{box-sizing:border-box;margin:0;padding:0;font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;}
  body{background:var(--bg);color:var(--text);padding:14px;padding-bottom:84px;}
  .now{background:linear-gradient(135deg,#1d1633,#141928);border:1px solid #2b2745;border-radius:16px;padding:14px;margin-bottom:14px;}
  .title{font-size:18px;font-weight:700;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;}
  .sub{font-size:13px;color:var(--muted);margin-top:3px;}
  .lyric{font-size:14px;color:var(--cyan);margin-top:8px;min-height:20px;}
  .controls{display:grid;grid-template-columns:repeat(4,1fr);gap:8px;margin-top:12px;}
  button{border:none;border-radius:10px;padding:10px 8px;background:#1f273d;color:var(--text);font-size:13px;font-weight:600;cursor:pointer;}
  button.primary{background:linear-gradient(135deg,#ff3b7f,#fb7185);color:#fff;}
  button.active{background:#0e7490;color:#fff;}
  .tabs{display:flex;gap:8px;margin-bottom:10px;}
  .tabs button{flex:1;}
  .search{display:flex;gap:8px;margin-bottom:12px;}
  input{flex:1;padding:11px 14px;border-radius:12px;border:1px solid #2b344d;background:var(--card);color:var(--text);font-size:15px;outline:none;}
  .list{display:flex;flex-direction:column;gap:8px;}
  .row{background:var(--card);border:1px solid #20283e;border-radius:12px;padding:11px 12px;display:flex;align-items:center;justify-content:space-between;gap:10px;}
  .info{min-width:0;flex:1;}
  .s-name{font-size:15px;font-weight:600;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;}
  .s-meta{font-size:12px;color:var(--muted);margin-top:2px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis;}
  .acts{display:flex;gap:6px;flex-shrink:0;}
  .acts button{padding:7px 11px;font-size:12px;}
  .toast{position:fixed;bottom:18px;left:50%;transform:translateX(-50%);background:#1e293b;border:1px solid #38bdf8;color:#fff;padding:8px 16px;border-radius:999px;font-size:13px;display:none;}
</style>
</head>
<body>
<div class="now">
  <div class="title" id="nowTitle">加载中...</div>
  <div class="sub" id="nowSub">SaltKTV 无线遥控台</div>
  <div class="lyric" id="nowLyric"></div>
  <div class="controls">
    <button class="primary" onclick="ctrl('toggle')" id="btnPlay">播放/暂停</button>
    <button onclick="ctrl('next')">切歌</button>
    <button onclick="ctrl('replay')">重唱</button>
    <button onclick="ctrl('vocal')" id="btnVocal">原唱/伴奏</button>
    <button onclick="ctrl('pitchDown')">降调 -1</button>
    <button onclick="ctrl('pitchReset')" id="btnPitch">原调 0</button>
    <button onclick="ctrl('pitchUp')">升调 +1</button>
    <button onclick="ctrl('micToggle')" id="btnMic">麦克风</button>
  </div>
</div>

<div class="tabs">
  <button id="tabLib" class="active" onclick="switchTab('lib')">曲库点歌</button>
  <button id="tabFav" onclick="switchTab('fav')">我的收藏</button>
  <button id="tabQueue" onclick="switchTab('queue')">已点歌单 (<span id="qCount">0</span>)</button>
</div>

<div class="search" id="searchWrap">
  <input id="q" placeholder="搜索歌名 / 歌手 / 拼音首字母 (如 zjl / qhc)" oninput="debouncedSearch()">
</div>

<div class="list" id="list"></div>
<div class="toast" id="toast"></div>

<script>
let mode='lib', timer=null;
function toast(msg){const el=document.getElementById('toast');el.textContent=msg;el.style.display='block';setTimeout(()=>el.style.display='none',1800);}
async function api(url,body){const opt=body?{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(body)}:{};const r=await fetch(url,opt);return r.json();}
async function ctrl(action){await api('/api/control',{action});refreshState();}
function switchTab(t){
  mode=t;
  document.getElementById('tabLib').className=t==='lib'?'active':'';
  document.getElementById('tabFav').className=t==='fav'?'active':'';
  document.getElementById('tabQueue').className=t==='queue'?'active':'';
  document.getElementById('searchWrap').style.display=(t==='queue')?'none':'flex';
  loadList();
}
function debouncedSearch(){clearTimeout(timer);timer=setTimeout(loadList,180);}
async function orderSong(id,next){await api('/api/queue/add',{id,next});toast(next?'已设为下一首':'已加入已点歌单');refreshState();if(mode==='queue')loadList();}
async function pinTop(queueId){await api('/api/queue/top',{queueId});toast('已顶歌到第一位');loadList();}
async function delQueue(queueId){await api('/api/queue/remove',{queueId});loadList();refreshState();}
async function loadList(){
  const box=document.getElementById('list');
  if(mode==='queue'){
    const data=await api('/api/queue');
    if(!data.queue.length){box.innerHTML='<div class="row"><div class="s-meta">已点歌单为空，去曲库点一首吧</div></div>';return;}
    box.innerHTML=data.queue.map((x,i)=>`<div class="row"><div class="info"><div class="s-name">${'$'}{i+1}. ${'$'}{esc(x.title)}</div><div class="s-meta">${'$'}{esc(x.artist)} · ${'$'}{esc(x.by)}</div></div><div class="acts"><button onclick="pinTop(${'$'}{x.queueId})">顶歌</button><button onclick="delQueue(${'$'}{x.queueId})">移除</button></div></div>`).join('');
    return;
  }
  const q=encodeURIComponent(document.getElementById('q').value||'');
  const fav=mode==='fav'?'1':'0';
  const data=await api('/api/library?q='+q+'&fav='+fav);
  if(!data.permissionGranted){box.innerHTML='<div class="row"><div class="s-meta">请在 SPW 授予插件“读取曲库”权限</div></div>';return;}
  if(!data.items.length){box.innerHTML='<div class="row"><div class="s-meta">没有找到匹配的歌曲</div></div>';return;}
  box.innerHTML=data.items.map(s=>`<div class="row"><div class="info"><div class="s-name">${'$'}{esc(s.title)}</div><div class="s-meta">${'$'}{esc(s.artist)}${'$'}{s.album?' · '+esc(s.album):''}</div></div><div class="acts"><button onclick="orderSong('${'$'}{escAttr(s.id)}',true)">插播</button><button class="primary" onclick="orderSong('${'$'}{escAttr(s.id)}',false)">点歌</button></div></div>`).join('');
}
async function refreshState(){
  try{
    const s=await api('/api/state');
    document.getElementById('nowTitle').textContent=s.title||'未在播放';
    document.getElementById('nowSub').textContent=(s.artist?s.artist+' · ':'')+(s.mode==='STAGE_ENGINE'?'KTV 独立舞台':'SPW 跟唱同步')+(s.micEnabled?' · 评分 '+s.score:'');
    document.getElementById('nowLyric').textContent=s.currentLine||'';
    document.getElementById('btnPlay').textContent=s.playing?'暂停':'继续';
    document.getElementById('btnVocal').textContent=s.accompanimentLabel||'原唱';
    document.getElementById('btnPitch').textContent='调性 '+(s.pitchSemitones>0?'+':'')+s.pitchSemitones;
    document.getElementById('btnMic').textContent=s.micEnabled?'麦:开':'麦:关';
    document.getElementById('qCount').textContent=s.queueCount;
  }catch(e){}
}
function esc(v){return String(v||'').replace(/[&<>"]/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;'}[c]));}
function escAttr(v){return String(v||'').replace(/['\\]/g,'\\$&');}
refreshState();loadList();setInterval(refreshState,1200);
</script>
</body>
</html>
""".trimIndent()
    }
}
