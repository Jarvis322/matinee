package com.tcltv.sahne.system

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom

/**
 * Messages sent to this TV through ntfy (https://ntfy.sh): the TV listens on a random topic, and anything posted to
 * it, from the ntfy app, a phone's browser, iPhone Shortcuts, Home Assistant or a script, shows on screen over
 * whatever is playing. The topic name is the only secret, so it is long and random and can be replaced.
 */
class PhoneNotifications private constructor(context: Context) {

    data class Message(val id: String, val time: Long, val title: String?, val text: String, val urgent: Boolean)

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val adb = LocalAdb(appContext)
    private val banner = NotificationBanner(appContext)
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _topic = MutableStateFlow(prefs.getString(KEY_TOPIC, null) ?: newTopic())
    val topic: StateFlow<String> = _topic.asStateFlow()

    private val _messages = MutableStateFlow<List<Message>>(emptyList())

    /** The latest messages, newest first; kept only while Matinee runs. */
    val messages: StateFlow<List<Message>> = _messages.asStateFlow()

    private var listenJob: Job? = null

    /** The open stream, closed from [stop]: a blocked read doesn't notice coroutine cancellation. */
    @Volatile private var connection: HttpURLConnection? = null

    /** The last message seen, so a reconnect picks up what was sent while the stream was down. */
    @Volatile private var lastId: String? = null

    val address: String get() = "$SERVER/${_topic.value}"

    @Synchronized
    fun start() {
        if (listenJob?.isActive == true) return
        listenJob = scope.launch {
            allowOverlay()
            listen()
        }
    }

    @Synchronized
    fun stop() {
        listenJob?.cancel()
        listenJob = null
        connection?.disconnect()
        main.post { banner.hide() }
    }

    /** Moves to a fresh topic, for when the old address was shared further than meant. */
    fun replaceTopic() {
        _topic.value = newTopic()
        lastId = null
        // Reopens the stream on the new topic if it was running.
        if (listenJob?.isActive == true) {
            stop()
            start()
        }
    }

    /** Posts a message to this TV's own topic, the same way a phone would; false if ntfy couldn't be reached. */
    suspend fun sendTest(title: String, text: String): Boolean = withContext(Dispatchers.IO) {
        try {
            val post = URL("$address?title=${URLEncoder.encode(title, "UTF-8")}").openConnection() as HttpURLConnection
            try {
                post.connectTimeout = CONNECT_TIMEOUT_MS
                post.readTimeout = CONNECT_TIMEOUT_MS
                post.requestMethod = "POST"
                post.doOutput = true
                post.outputStream.use { it.write(text.toByteArray()) }
                post.responseCode == HttpURLConnection.HTTP_OK
            } finally {
                post.disconnect()
            }
        } catch (e: IOException) {
            Log.w(TAG, "Couldn't send a test message: ${e.message}")
            false
        }
    }

    private fun newTopic(): String {
        val random = SecureRandom()
        val topic = "matinee_" + (1..TOPIC_LENGTH).map { TOPIC_ALPHABET[random.nextInt(TOPIC_ALPHABET.length)] }.joinToString("")
        prefs.edit().putString(KEY_TOPIC, topic).apply()
        return topic
    }

    /** Drawing over other apps needs a permission TVs give no screen for; Automatic ADB can grant it. */
    private fun allowOverlay() {
        if (!Settings.canDrawOverlays(appContext) && adb.isSetUp()) {
            adb.runQuietly("appops set ${appContext.packageName} SYSTEM_ALERT_WINDOW allow")
        }
    }

    private suspend fun listen() {
        var backoff = MIN_BACKOFF_MS
        while (currentCoroutineContext().isActive) {
            val opened = try {
                readStream()
            } catch (e: IOException) {
                Log.i(TAG, "ntfy stream dropped: ${e.message}")
                false
            }
            if (!currentCoroutineContext().isActive) return
            backoff = if (opened) MIN_BACKOFF_MS else (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
            delay(backoff)
        }
    }

    /** Reads one stream until it ends; true if the server answered, so the next try needn't wait long. */
    private fun readStream(): Boolean {
        val since = lastId?.let { "?since=$it" } ?: ""
        val stream = URL("$address/json$since").openConnection() as HttpURLConnection
        connection = stream
        try {
            stream.connectTimeout = CONNECT_TIMEOUT_MS
            // ntfy sends a keepalive line every 45 seconds; silence much longer means the connection is gone.
            stream.readTimeout = READ_TIMEOUT_MS
            if (stream.responseCode != HttpURLConnection.HTTP_OK) {
                Log.w(TAG, "ntfy answered ${stream.responseCode}")
                return false
            }
            stream.inputStream.bufferedReader().useLines { lines ->
                lines.forEach { line -> parse(line)?.let(::deliver) }
            }
            return true
        } finally {
            if (connection === stream) connection = null
            stream.disconnect()
        }
    }

    private fun parse(line: String): Message? = try {
        val json = JSONObject(line)
        if (json.optString("event") != "message") {
            null
        } else {
            val id = json.getString("id")
            lastId = id
            Message(
                id = id,
                time = json.optLong("time", System.currentTimeMillis() / 1000) * 1000,
                title = json.optString("title").takeIf { it.isNotBlank() }?.take(MAX_TITLE),
                text = json.optString("message").take(MAX_TEXT),
                urgent = json.optInt("priority", DEFAULT_PRIORITY) > DEFAULT_PRIORITY,
            )
        }
    } catch (e: JSONException) {
        Log.w(TAG, "Unreadable ntfy line: ${e.message}")
        null
    }

    private fun deliver(message: Message) {
        if (_messages.value.any { it.id == message.id }) return
        _messages.value = (listOf(message) + _messages.value).take(MAX_KEPT)
        // Messages caught up after a long gap are left in the bell; popping them up now would be out of date.
        val fresh = System.currentTimeMillis() - message.time < FRESH_MS
        val screenOn = appContext.getSystemService(PowerManager::class.java).isInteractive
        if (!fresh || !screenOn) return
        main.post {
            if (Settings.canDrawOverlays(appContext)) {
                banner.show(message)
            } else {
                val line = listOfNotNull(message.title, message.text).joinToString(": ")
                Toast.makeText(appContext, line, if (message.urgent) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
            }
        }
    }

    companion object {
        private const val TAG = "PhoneNotifications"
        private const val PREFS = "phone_notifications"
        private const val KEY_TOPIC = "topic"
        const val SERVER = "https://ntfy.sh"
        private const val TOPIC_ALPHABET = "abcdefghijkmnpqrstuvwxyz23456789"
        private const val TOPIC_LENGTH = 22
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 120_000
        private const val MIN_BACKOFF_MS = 5_000L
        private const val MAX_BACKOFF_MS = 5 * 60_000L
        private const val FRESH_MS = 2 * 60_000L
        private const val DEFAULT_PRIORITY = 3
        private const val MAX_TITLE = 80
        private const val MAX_TEXT = 400
        private const val MAX_KEPT = 20

        @Volatile private var instance: PhoneNotifications? = null

        fun get(context: Context): PhoneNotifications =
            instance ?: synchronized(this) { instance ?: PhoneNotifications(context).also { instance = it } }
    }
}
