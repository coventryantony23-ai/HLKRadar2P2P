package com.hlkradar.app.remote

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * The "meeting point": passes small encrypted messages between the phones.
 * Video and sound never go through it; they go directly phone to phone.
 */
abstract class Relay {
    var onMessage: (topic: String, body: String) -> Unit = { _, _ -> }
    val connected = MutableStateFlow(false)
    protected val main = Handler(Looper.getMainLooper())
    @Volatile
    protected var running = false
    @Volatile
    protected var topics: Set<String> = emptySet()

    protected val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .pingInterval(30, TimeUnit.SECONDS)
        .build()

    abstract fun start(topics: Set<String>)
    abstract fun updateTopics(topics: Set<String>)
    abstract fun publish(topic: String, body: String)
    abstract fun stop()

    protected fun deliver(topic: String, body: String) = main.post { onMessage(topic, body) }

    protected fun post(url: String, body: String, contentType: String, retries: Int = 3) {
        val req = Request.Builder().url(url).post(body.toRequestBody(contentType.toMediaType())).build()
        http.newCall(req).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: Call, e: java.io.IOException) {
                if (retries > 0 && running) main.postDelayed({ post(url, body, contentType, retries - 1) }, 3_000)
            }

            override fun onResponse(call: Call, response: Response) {
                val code = response.code
                response.close()
                if (code == 429 && retries > 0 && running) main.postDelayed({ post(url, body, contentType, retries - 1) }, 6_000)
            }
        })
    }
}

/** Free public relay: ntfy.sh (or your own ntfy server). No account needed. */
class NtfyRelay(base: String) : Relay() {
    private val base = base.trimEnd('/').ifBlank { "https://ntfy.sh" }
    private var call: Call? = null
    private var thread: Thread? = null

    override fun start(topics: Set<String>) {
        this.topics = topics
        running = true
        thread = Thread { loop() }.apply { isDaemon = true; start() }
    }

    override fun updateTopics(topics: Set<String>) {
        if (topics == this.topics) return
        this.topics = topics
        call?.cancel() // the loop reconnects with the new topics
    }

    private fun loop() {
        var backoff = 2_000L
        while (running) {
            val t = topics
            if (t.isEmpty()) {
                connected.value = false
                try {
                    Thread.sleep(1_000)
                } catch (_: InterruptedException) {
                    break
                }
                continue
            }
            try {
                val req = Request.Builder().url("$base/${t.joinToString(",")}/json").build()
                val c = http.newCall(req)
                call = c
                c.execute().use { resp ->
                    if (!resp.isSuccessful) throw java.io.IOException("HTTP ${resp.code}")
                    connected.value = true
                    backoff = 2_000L
                    val source = resp.body?.source() ?: throw java.io.IOException("no body")
                    while (running && t == topics) {
                        val line = source.readUtf8Line() ?: break
                        if (line.isBlank()) continue
                        val o = JSONObject(line)
                        if (o.optString("event") == "message") deliver(o.optString("topic"), o.optString("message"))
                    }
                }
            } catch (e: Exception) {
                connected.value = false
                if (!running) break
                try {
                    Thread.sleep(backoff)
                } catch (_: InterruptedException) {
                }
                backoff = (backoff * 2).coerceAtMost(30_000L)
            }
        }
        connected.value = false
    }

    override fun publish(topic: String, body: String) = post("$base/$topic", body, "text/plain")

    override fun stop() {
        running = false
        call?.cancel()
        thread?.interrupt()
        connected.value = false
    }
}

/**
 * Your own Firebase Realtime Database, used through its REST API
 * (no Google services file needed). Database rules must allow read/write on /hlk.
 */
class FirebaseRelay(url: String) : Relay() {
    private val base = url.trimEnd('/')
    private val streams = ConcurrentHashMap<String, Call>()

    override fun start(topics: Set<String>) {
        running = true
        updateTopics(topics)
    }

    override fun updateTopics(topics: Set<String>) {
        this.topics = topics
        streams.keys.filter { it !in topics }.forEach { streams.remove(it)?.cancel() }
        topics.filter { it !in streams.keys }.forEach { listen(it) }
    }

    private fun listen(topic: String) {
        Thread {
            var backoff = 2_000L
            while (running && topic in topics) {
                try {
                    val req = Request.Builder().url("$base/hlk/$topic.json").header("Accept", "text/event-stream").build()
                    val c = http.newCall(req)
                    streams[topic] = c
                    c.execute().use { resp ->
                        if (!resp.isSuccessful) throw java.io.IOException("HTTP ${resp.code}")
                        connected.value = true
                        backoff = 2_000L
                        val source = resp.body?.source() ?: throw java.io.IOException("no body")
                        var event = ""
                        var first = true
                        while (running && topic in topics) {
                            val line = source.readUtf8Line() ?: break
                            when {
                                line.startsWith("event:") -> event = line.substringAfter(":").trim()
                                line.startsWith("data:") && (event == "put" || event == "patch") -> {
                                    val d = runCatching { JSONObject(line.substringAfter(":").trim()) }.getOrNull() ?: continue
                                    val path = d.optString("path")
                                    if (path == "/") {
                                        first = false // initial snapshot: old messages, ignore
                                    } else {
                                        val msg = d.optJSONObject("data")
                                        val b = msg?.optString("b")
                                        if (!b.isNullOrBlank()) deliver(topic, b)
                                    }
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    connected.value = false
                    if (!running || topic !in topics) break
                    try {
                        Thread.sleep(backoff)
                    } catch (_: InterruptedException) {
                    }
                    backoff = (backoff * 2).coerceAtMost(30_000L)
                }
            }
        }.apply { isDaemon = true; start() }
    }

    override fun publish(topic: String, body: String) {
        val json = JSONObject().put("b", body).put("ts", JSONObject().put(".sv", "timestamp")).toString()
        post("$base/hlk/$topic.json", json, "application/json")
    }

    /** Deletes old messages of a topic (they are only needed for a moment). */
    fun clear(topic: String) {
        val req = Request.Builder().url("$base/hlk/$topic.json").delete().build()
        http.newCall(req).enqueue(object : okhttp3.Callback {
            override fun onFailure(call: Call, e: java.io.IOException) {}
            override fun onResponse(call: Call, response: Response) = response.close()
        })
    }

    override fun stop() {
        running = false
        streams.values.forEach { it.cancel() }
        streams.clear()
        connected.value = false
    }
}

/** Your own server: a tiny WebSocket relay (see server/relay.js in the repository). */
class WsRelay(url: String) : Relay() {
    private val url = url.trim()
    private var ws: WebSocket? = null
    private val queue = ArrayList<String>()

    override fun start(topics: Set<String>) {
        this.topics = topics
        running = true
        connect()
    }

    private fun connect() {
        if (!running) return
        val req = Request.Builder().url(url).build()
        ws = http.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                connected.value = true
                webSocket.send(JSONObject().put("op", "sub").put("topics", JSONArray(topics.toList())).toString())
                synchronized(queue) {
                    queue.forEach { webSocket.send(it) }
                    queue.clear()
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                val o = runCatching { JSONObject(text) }.getOrNull() ?: return
                if (o.has("topic") && o.has("body")) deliver(o.getString("topic"), o.getString("body"))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = retry()
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = retry()
        })
    }

    private fun retry() {
        connected.value = false
        if (running) main.postDelayed({ connect() }, 5_000)
    }

    override fun updateTopics(topics: Set<String>) {
        this.topics = topics
        ws?.send(JSONObject().put("op", "sub").put("topics", JSONArray(topics.toList())).toString())
    }

    override fun publish(topic: String, body: String) {
        val msg = JSONObject().put("op", "pub").put("topic", topic).put("body", body).toString()
        val sent = connected.value && (ws?.send(msg) == true)
        if (!sent) synchronized(queue) { queue.add(msg) }
    }

    override fun stop() {
        running = false
        ws?.close(1000, "bye")
        ws = null
        connected.value = false
    }
}
