package com.tcltv.sahne.system

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import com.tcltv.sahne.R
import dadb.Dadb
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore

/**
 * A small page on the local network that turns a phone into the TV's remote: arrows, OK, Back, Home, playback and
 * volume, text pasted into the focused field, and links opened on the TV. The address carries a random key made each
 * time the remote is switched on, and only devices on the local network that know it are answered. Keys and links go
 * through Automatic ADB, since Android lets no ordinary app press keys in other apps.
 */
class PhoneRemote private constructor(context: Context) {

    sealed interface State {
        data object Off : State
        data object NoNetwork : State
        data class On(val url: String) : State
    }

    private val appContext = context.applicationContext
    private val adb = LocalAdb(appContext)
    // A bad request must never take the launcher down with it.
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> Log.w(TAG, "Phone remote request failed", e) },
    )
    private val commands = Executors.newSingleThreadExecutor()
    private val clientSlots = Semaphore(MAX_CLIENTS)

    /** One adb connection kept open while the remote is on; used only on the [commands] thread. */
    private var session: Dadb? = null
    private val main = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow<State>(State.Off)
    val state: StateFlow<State> = _state.asStateFlow()

    private var server: ServerSocket? = null
    private var acceptJob: Job? = null
    private var key = ""

    fun canPressKeys(): Boolean = adb.isSetUp()

    @Synchronized
    fun setEnabled(enabled: Boolean) {
        if (enabled == (server != null)) return
        if (!enabled) {
            stop()
            return
        }
        val address = localAddress() ?: run {
            _state.value = State.NoNetwork
            return
        }
        val socket = try {
            ServerSocket(PORT)
        } catch (e: IOException) {
            // Another app holds the usual port; any free one works, since the address is read from the QR code.
            try {
                ServerSocket(0)
            } catch (e: IOException) {
                Log.w(TAG, "Couldn't open the phone remote: ${e.message}")
                _state.value = State.Off
                return
            }
        }
        key = ByteArray(KEY_BYTES).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
        server = socket
        _state.value = State.On("http://${address.hostAddress}:${socket.localPort}/?k=$key")
        acceptJob = scope.launch {
            while (isActive) {
                val client = try {
                    socket.accept()
                } catch (e: SocketException) {
                    break
                } catch (e: IOException) {
                    continue
                }
                // Each request may wait out the socket timeout; a few at a time is plenty for one phone.
                if (!clientSlots.tryAcquire()) {
                    client.close()
                    continue
                }
                launch {
                    try {
                        client.use { serve(it) }
                    } finally {
                        clientSlots.release()
                    }
                }
            }
        }
    }

    private fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        try {
            server?.close()
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't close the phone remote: ${e.message}")
        }
        server = null
        key = ""
        commands.execute { closeSession() }
        _state.value = State.Off
    }

    private fun serve(socket: Socket) {
        socket.soTimeout = SOCKET_TIMEOUT_MS
        val remote = socket.inetAddress
        val response = try {
            if (!isLocal(remote)) {
                Response(403, "text/plain", "")
            } else {
                handle(readRequest(BufferedInputStream(socket.getInputStream())))
            }
        } catch (e: IOException) {
            Response(400, "text/plain", "")
        } catch (e: RuntimeException) {
            Log.w(TAG, "Bad phone remote request: ${e.message}")
            Response(400, "text/plain", "")
        }
        try {
            val body = response.body.toByteArray()
            val head = "HTTP/1.1 ${response.status} ${reason(response.status)}\r\n" +
                "Content-Type: ${response.type}; charset=utf-8\r\n" +
                "Content-Length: ${body.size}\r\n" +
                "Cache-Control: no-store\r\n" +
                "Referrer-Policy: no-referrer\r\n" +
                "X-Content-Type-Options: nosniff\r\n" +
                "Connection: close\r\n\r\n"
            socket.getOutputStream().apply {
                write(head.toByteArray())
                write(body)
                flush()
            }
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't answer the phone: ${e.message}")
        }
    }

    private fun handle(request: Request): Response {
        // Only origin-form targets ("/key?k=…"); anything else has no query to read the key from.
        if (!request.target.startsWith("/")) return Response(400, "text/plain", "")
        val uri = Uri.parse(request.target)
        if (!keyMatches(uri.getQueryParameter("k"))) return Response(403, "text/plain", "")
        return when {
            request.method == "GET" && uri.path == "/" -> Response(200, "text/html", page())
            request.method != "POST" -> Response(405, "text/plain", "")
            !adb.isSetUp() -> Response(503, "text/plain", "adb")
            uri.path == "/key" -> {
                val code = KEYS[request.body.trim()] ?: return Response(400, "text/plain", "")
                run("input keyevent $code", dropAfterMs = STALE_KEY_MS)
                Response(204, "text/plain", "")
            }
            uri.path == "/text" -> {
                val text = request.body.take(MAX_TEXT).ifBlank { return Response(400, "text/plain", "") }
                // Android's "input text" takes only ASCII; the clipboard and a paste key carry any language.
                main.post {
                    val clipboard = appContext.getSystemService(ClipboardManager::class.java)
                    clipboard.setPrimaryClip(ClipData.newPlainText("Matinee", text))
                    run("input keyevent ${KeyEvent.KEYCODE_PASTE}")
                }
                Response(204, "text/plain", "")
            }
            uri.path == "/open" -> {
                val link = Uri.parse(request.body.trim())
                if (link.scheme !in setOf("http", "https") || link.host.isNullOrBlank()) return Response(400, "text/plain", "")
                // Re-encoded and single-quoted, so the link reaches "am" as one argument with nothing for the shell.
                val safe = link.toString().replace("'", "%27")
                run("am start -a android.intent.action.VIEW -d '$safe'")
                Response(204, "text/plain", "")
            }
            else -> Response(404, "text/plain", "")
        }
    }

    /**
     * Runs [command] on the open adb connection, connecting again once if it dropped. A key still waiting after
     * [dropAfterMs] is skipped, so a burst of presses doesn't keep moving the TV after the phone stopped.
     */
    private fun run(command: String, dropAfterMs: Long = Long.MAX_VALUE) {
        val queuedAt = SystemClock.uptimeMillis()
        commands.execute {
            if (SystemClock.uptimeMillis() - queuedAt > dropAfterMs) return@execute
            repeat(2) {
                val dadb = session ?: try {
                    adb.session().also { session = it }
                } catch (e: IOException) {
                    Log.w(TAG, "Couldn't reach adb: ${e.message}")
                    return@execute
                }
                try {
                    dadb.shell(command)
                    return@execute
                } catch (e: IOException) {
                    closeSession()
                }
            }
        }
    }

    private fun closeSession() {
        try {
            session?.close()
        } catch (e: Exception) {
            // AutoCloseable may throw anything; the connection is dropped either way.
            Log.w(TAG, "Couldn't close adb: ${e.message}")
        }
        session = null
    }

    private fun keyMatches(given: String?): Boolean {
        val expected = key
        if (given == null || expected.isEmpty()) return false
        return MessageDigest.isEqual(given.toByteArray(), expected.toByteArray())
    }

    private fun readRequest(input: InputStream): Request {
        val head = ByteArrayOutputStream()
        var matched = 0
        while (matched < 4) {
            val b = input.read()
            if (b < 0) throw IOException("closed")
            head.write(b)
            if (head.size() > MAX_HEAD) throw IOException("head too large")
            matched = if (b == "\r\n\r\n"[matched].code) matched + 1 else if (b == '\r'.code) 1 else 0
        }
        val lines = head.toString(Charsets.UTF_8.name()).split("\r\n")
        val parts = lines.first().split(" ")
        if (parts.size < 2) throw IOException("bad request line")
        val length = lines.drop(1)
            .firstOrNull { it.startsWith("content-length:", ignoreCase = true) }
            ?.substringAfter(':')?.trim()?.toIntOrNull() ?: 0
        if (length !in 0..MAX_BODY) throw IOException("body too large")
        val body = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(body, read, length - read)
            if (n < 0) throw IOException("closed")
            read += n
        }
        return Request(parts[0], parts[1], String(body, Charsets.UTF_8))
    }

    private fun isLocal(address: InetAddress): Boolean =
        address.isSiteLocalAddress || address.isLinkLocalAddress || address.isLoopbackAddress ||
            // IPv4 clients often arrive mapped into IPv6 on a dual-stack socket.
            (address.address.size == 16 && InetAddress.getByAddress(address.address.copyOfRange(12, 16)).isSiteLocalAddress &&
                address.address.copyOfRange(0, 12).contentEquals(V4_MAPPED_PREFIX))

    private fun localAddress(): InetAddress? {
        val connectivity = appContext.getSystemService(ConnectivityManager::class.java)
        val links = connectivity.getLinkProperties(connectivity.activeNetwork) ?: return null
        return links.linkAddresses.map { it.address }.firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
    }

    private fun page(): String {
        // Labels land in HTML and in single-quoted script strings.
        val t = { id: Int ->
            appContext.getString(id).replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;").replace("'", "\u2019")
        }
        return PAGE
            .replace("{{title}}", t(R.string.phone_remote_page_title))
            .replace("{{text}}", t(R.string.phone_remote_page_text))
            .replace("{{send}}", t(R.string.phone_remote_page_send))
            .replace("{{link}}", t(R.string.phone_remote_page_link))
            .replace("{{open}}", t(R.string.phone_remote_page_open))
            .replace("{{adb}}", t(R.string.phone_remote_page_adb))
            .replace("{{lost}}", t(R.string.phone_remote_page_lost))
    }

    private data class Request(val method: String, val target: String, val body: String)

    private data class Response(val status: Int, val type: String, val body: String)

    private fun reason(status: Int) = when (status) {
        200 -> "OK"
        204 -> "No Content"
        400 -> "Bad Request"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        else -> "Service Unavailable"
    }

    companion object {
        private const val TAG = "PhoneRemote"
        private const val PORT = 8765
        private const val KEY_BYTES = 16
        private const val SOCKET_TIMEOUT_MS = 5_000
        private const val MAX_HEAD = 8 * 1024
        private const val MAX_BODY = 4 * 1024
        private const val MAX_TEXT = 1_000
        private const val MAX_CLIENTS = 8
        private const val STALE_KEY_MS = 700L
        private val V4_MAPPED_PREFIX = byteArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, -1, -1)
        private val KEYS = mapOf(
            "up" to KeyEvent.KEYCODE_DPAD_UP,
            "down" to KeyEvent.KEYCODE_DPAD_DOWN,
            "left" to KeyEvent.KEYCODE_DPAD_LEFT,
            "right" to KeyEvent.KEYCODE_DPAD_RIGHT,
            "ok" to KeyEvent.KEYCODE_DPAD_CENTER,
            "back" to KeyEvent.KEYCODE_BACK,
            "home" to KeyEvent.KEYCODE_HOME,
            "menu" to KeyEvent.KEYCODE_MENU,
            "play" to KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
            "rewind" to KeyEvent.KEYCODE_MEDIA_REWIND,
            "forward" to KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
            "volup" to KeyEvent.KEYCODE_VOLUME_UP,
            "voldown" to KeyEvent.KEYCODE_VOLUME_DOWN,
            "mute" to KeyEvent.KEYCODE_VOLUME_MUTE,
        )

        @Volatile
        private var instance: PhoneRemote? = null

        fun get(context: Context): PhoneRemote =
            instance ?: synchronized(this) { instance ?: PhoneRemote(context).also { instance = it } }

        private val PAGE = """<!doctype html>
<html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1,user-scalable=no">
<meta name="referrer" content="no-referrer"><title>{{title}}</title>
<style>
:root{color-scheme:dark}
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
body{margin:0;min-height:100vh;font-family:-apple-system,system-ui,Roboto,sans-serif;color:#f4f1ee;
background:radial-gradient(120% 80% at 50% 0%,#3a1418 0%,#14090b 55%,#0b0607 100%);display:flex;flex-direction:column;align-items:center;padding:24px 18px 32px}
h1{font-size:15px;font-weight:700;letter-spacing:.02em;opacity:.7;margin:0 0 22px}
.pad{position:relative;width:min(78vw,300px);aspect-ratio:1;border-radius:50%;background:rgba(255,255,255,.06);border:1px solid rgba(255,255,255,.12)}
.pad button{position:absolute;border:0;background:none;color:#f4f1ee;font-size:22px;width:34%;height:34%}
.pad .up{left:33%;top:0}.pad .down{left:33%;bottom:0}.pad .left{left:0;top:33%}.pad .right{right:0;top:33%}
.pad .ok{left:30%;top:30%;width:40%;height:40%;border-radius:50%;background:rgba(255,255,255,.14);border:1px solid rgba(255,255,255,.2);font-size:16px;font-weight:700}
.row{display:flex;gap:12px;margin-top:22px;width:min(88vw,340px);justify-content:space-between}
.row button{flex:1;height:52px;border-radius:16px;border:1px solid rgba(255,255,255,.12);background:rgba(255,255,255,.07);color:#f4f1ee;font-size:18px}
button:active{background:rgba(255,255,255,.24)!important}
form{display:flex;gap:8px;margin-top:18px;width:min(88vw,340px)}
input{flex:1;min-width:0;height:46px;border-radius:14px;border:1px solid rgba(255,255,255,.14);background:rgba(0,0,0,.35);color:#fff;padding:0 14px;font-size:16px}
form button{height:46px;padding:0 16px;border-radius:14px;border:0;background:#fff;color:#111;font-weight:700;font-size:14px}
#note{margin-top:18px;font-size:13px;color:#f7c04a;text-align:center;min-height:18px;max-width:340px}
</style></head><body>
<h1>{{title}}</h1>
<div class="pad">
<button class="up" data-k="up" aria-label="up">&#9650;</button><button class="left" data-k="left" aria-label="left">&#9664;</button>
<button class="ok" data-k="ok">OK</button>
<button class="right" data-k="right" aria-label="right">&#9654;</button><button class="down" data-k="down" aria-label="down">&#9660;</button>
</div>
<div class="row"><button data-k="back" aria-label="back">&#8617;</button><button data-k="home" aria-label="home">&#8962;</button><button data-k="menu" aria-label="menu">&#9776;</button></div>
<div class="row"><button data-k="rewind" aria-label="rewind">&#9194;</button><button data-k="play" aria-label="play">&#9199;</button><button data-k="forward" aria-label="forward">&#9193;</button></div>
<div class="row"><button data-k="voldown" aria-label="volume down">&#8722;</button><button data-k="mute" aria-label="mute">&#128263;</button><button data-k="volup" aria-label="volume up">+</button></div>
<form id="t"><input name="v" placeholder="{{text}}" autocomplete="off"><button>{{send}}</button></form>
<form id="l"><input name="v" type="url" placeholder="{{link}}" autocomplete="off"><button>{{open}}</button></form>
<div id="note"></div>
<script>
const k=new URLSearchParams(location.search).get('k')||'';const note=document.getElementById('note');
async function send(p,b){try{const r=await fetch(p+'?k='+encodeURIComponent(k),{method:'POST',body:b});
note.textContent=r.status==503?'{{adb}}':r.status==403?'{{lost}}':'';return r.ok}catch(e){note.textContent='{{lost}}';return false}}
document.querySelectorAll('[data-k]').forEach(b=>b.addEventListener('click',()=>{send('/key',b.dataset.k);navigator.vibrate&&navigator.vibrate(8)}));
for(const [id,p] of [['t','/text'],['l','/open']]){const f=document.getElementById(id);f.addEventListener('submit',async e=>{e.preventDefault();
const v=f.v.value.trim();if(v&&await send(p,v))f.v.value=''})}
</script></body></html>"""
    }
}
