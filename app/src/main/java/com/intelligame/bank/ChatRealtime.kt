package com.intelligame.bank

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import org.json.JSONObject

/**
 * Tempo reale della chat: WebSocket autenticato con query token e polling
 * periodico su /chat/events come fallback (rete mobile, proxy, ricollegamenti).
 * Nessun token viene mai scritto nei log.
 */
object ChatRealtime {
    private const val PREFS = "myfamilybank_chat"
    private const val REQ_PING_MS = 20_000L
    private const val POLL_MS = 5_000L
    private const val CONNECT_TIMEOUT_MS = 10_000

    private val handler = Handler(Looper.getMainLooper())
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(JSONObject) -> Unit>()
    private val seenMessages = Collections.newSetFromMap(ConcurrentHashMap<Long, Boolean>())
    private val seenReceipts = Collections.newSetFromMap(ConcurrentHashMap<Long, Boolean>())

    @Volatile private var running = false
    @Volatile private var connected = false
    private var appContext: Context? = null
    private var token = ""
    private var wsThread: Thread? = null
    private var pollThread: Thread? = null

    fun isConnected(): Boolean = connected

    fun addListener(listener: (JSONObject) -> Unit) {
        if (!listeners.contains(listener)) listeners.add(listener)
    }

    fun removeListener(listener: (JSONObject) -> Unit) {
        listeners.remove(listener)
    }

    fun start(ctx: Context) {
        val app = ctx.applicationContext
        val currentToken = SessionManager.token(app)
        if (currentToken.isBlank()) return
        if (running && token == currentToken) return
        stop()
        appContext = app
        token = currentToken
        running = true
        seenMessages.clear()
        seenReceipts.clear()
        wsThread = Thread({ websocketLoop() }, "mfb-chat-ws").apply { isDaemon = true; start() }
        pollThread = Thread({ pollingLoop() }, "mfb-chat-poll").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        connected = false
        wsThread?.interrupt()
        pollThread?.interrupt()
        wsThread = null
        pollThread = null
    }

    private fun dispatch(event: JSONObject) {
        handler.post {
            listeners.forEach { listener ->
                try { listener(event) } catch (e: Exception) {
                    AppLog.w("CHAT", "Listener evento: ${e.message}")
                }
            }
        }
    }

    // ── WebSocket ────────────────────────────────────────────────────────────

    private fun websocketLoop() {
        var backoff = 1_000L
        while (running) {
            val ok = try {
                websocketSession()
            } catch (e: Exception) {
                AppLog.w("CHAT", "WS non disponibile: ${e.javaClass.simpleName}")
                false
            }
            connected = false
            if (!running) break
            if (ok) backoff = 1_000L
            try { Thread.sleep(backoff) } catch (_: InterruptedException) { break }
            backoff = minOf(backoff * 2, 30_000L)
        }
    }

    // Apre il socket TCP verso uno degli indirizzi risolti da ResilientDns
    // (resolver di sistema + fallback DoH Google/Cloudflare). Per TLS usa
    // l'hostname per SNI e verifica del certificato.
    private fun openSocket(host: String, port: Int, secure: Boolean): Socket {
        val addresses = ResilientDns.lookup(host)
        var lastError: Exception? = null
        for (addr in addresses) {
            val plain = Socket()
            try {
                plain.connect(InetSocketAddress(addr, port), CONNECT_TIMEOUT_MS)
                if (secure) {
                    return (SSLSocketFactory.getDefault() as SSLSocketFactory)
                        .createSocket(plain, host, port, true) as SSLSocket
                }
                return plain
            } catch (e: Exception) {
                lastError = e
                try { plain.close() } catch (_: Exception) {}
            }
        }
        throw lastError ?: IOException("Nessun indirizzo per $host")
    }

    private fun websocketSession(): Boolean {
        val ctx = appContext ?: return false
        val base = SessionManager.baseUrl(ctx).trim()
        val secure = base.startsWith("https://", true)
        if (!secure && !base.startsWith("http://", true)) return false
        val uri = URI.create(base.trimEnd('/') + "/ws/chat")
        val host = uri.host ?: return false
        val port = if (uri.port > 0) uri.port else if (secure) 443 else 80
        val raw = openSocket(host, port, secure)
        raw.soTimeout = REQ_PING_MS.toInt() + 10_000
        if (secure && raw is SSLSocket) {
            raw.startHandshake()
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, raw.session)) {
                raw.close()
                throw IOException("Certificato non valido per l'host")
            }
        }
        val input = DataInputStream(raw.getInputStream())
        val output = DataOutputStream(raw.getOutputStream())
        try {
            val keyBytes = ByteArray(16)
            SecureRandom().nextBytes(keyBytes)
            val key = Base64.encodeToString(keyBytes, Base64.NO_WRAP)
            val path = uri.path.ifBlank { "/" }
            val request = "GET $path HTTP/1.1\r\n" +
                "Host: $host:$port\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                "Authorization: Bearer $token\r\n" +
                "Sec-WebSocket-Key: $key\r\n" +
                "Sec-WebSocket-Version: 13\r\n\r\n"
            output.write(request.toByteArray(StandardCharsets.UTF_8))
            output.flush()

            val status = readLine(input)
            if (!status.contains(" 101")) throw IOException("Handshake WebSocket rifiutato")
            var accept = ""
            while (true) {
                val line = readLine(input)
                if (line.isEmpty()) break
                if (line.startsWith("Sec-WebSocket-Accept:", true)) {
                    accept = line.substringAfter(':').trim()
                }
            }
            val digest = java.security.MessageDigest.getInstance("SHA-1").digest(
                (key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(StandardCharsets.UTF_8)
            )
            if (accept != Base64.encodeToString(digest, Base64.NO_WRAP)) {
                throw IOException("Handshake WebSocket non valido")
            }

            connected = true
            var lastPing = System.currentTimeMillis()
            val textBuffer = ByteArrayOutputStream()
            while (running) {
                if (System.currentTimeMillis() - lastPing > REQ_PING_MS) {
                    writeFrame(output, "{\"type\":\"ping\"}", 1)
                    lastPing = System.currentTimeMillis()
                }
                val first = input.readByte().toInt()
                val fin = first and 0x80 != 0
                val opcode = first and 0x0F
                val second = input.readByte().toInt()
                val masked = second and 0x80 != 0
                var length = second and 0x7F
                if (length == 126) length = input.readUnsignedShort()
                else if (length == 127) {
                    val long = input.readLong()
                    if (long > Int.MAX_VALUE) throw IOException("Frame troppo grande")
                    length = long.toInt()
                }
                var mask: ByteArray? = null
                if (masked) {
                    mask = ByteArray(4)
                    input.readFully(mask)
                }
                val payload = ByteArray(length)
                input.readFully(payload)
                if (mask != null) {
                    for (i in payload.indices) {
                        payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                    }
                }
                when (opcode) {
                    8 -> return true           // close: il loop tenta la riconnessione
                    9 -> writeFrame(output, String(payload, StandardCharsets.UTF_8), 10)
                    10 -> Unit
                    0, 1, 2 -> {
                        if (opcode == 1 || opcode == 2) textBuffer.reset()
                        textBuffer.write(payload)
                        if (fin && opcode == 1) {
                            val text = String(textBuffer.toByteArray(), StandardCharsets.UTF_8)
                            textBuffer.reset()
                            try {
                                val event = JSONObject(text)
                                handleEvent(event)
                            } catch (_: Exception) {
                                // Ignora payload non JSON invece di chiudere la connessione.
                            }
                        }
                    }
                    else -> return false
                }
            }
            return true
        } finally {
            connected = false
            try { raw.close() } catch (_: Exception) { }
        }
    }

    @Synchronized
    private fun writeFrame(output: DataOutputStream, text: String, opcode: Int) {
        val data = text.toByteArray(StandardCharsets.UTF_8)
        val mask = ByteArray(4)
        SecureRandom().nextBytes(mask)
        output.writeByte(0x80 or opcode)
        when {
            data.size < 126 -> output.writeByte(0x80 or data.size)
            data.size <= 65535 -> {
                output.writeByte(0x80 or 126)
                output.writeShort(data.size)
            }
            else -> {
                output.writeByte(0x80 or 127)
                output.writeLong(data.size.toLong())
            }
        }
        output.write(mask)
        for (i in data.indices) output.write(data[i].toInt() xor mask[i % 4].toInt())
        output.flush()
    }

    private fun readLine(input: InputStream): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0 || b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }

    // ── Fallback polling ─────────────────────────────────────────────────────

    private fun pollingLoop() {
        val ctx = appContext ?: return
        var msgCursor = loadCursor(ctx, "msg")
        var receiptCursor = loadCursor(ctx, "rec")
        while (running) {
            // Con WebSocket attivo il polling è solo una rete di sicurezza.
            val delay = if (connected) POLL_MS * 6 else POLL_MS
            try { Thread.sleep(delay) } catch (_: InterruptedException) { break }
            if (!running) break
            if (!SessionManager.isLoggedIn(ctx)) { stop(); break }
            if (msgCursor < 0 || receiptCursor < 0) {
                val init = ChatApi.events(ctx, -1, -1)
                if (init.ok) {
                    val j = init.json()
                    msgCursor = j.optInt("last_message_id", 0)
                    receiptCursor = j.optInt("last_receipt_id", 0)
                    saveCursor(ctx, "msg", msgCursor)
                    saveCursor(ctx, "rec", receiptCursor)
                }
                continue
            }
            val result = ChatApi.events(ctx, msgCursor, receiptCursor)
            if (!result.ok) continue
            val j = result.json()
            val messages = j.optJSONArray("messages")
            if (messages != null) {
                for (i in 0 until messages.length()) {
                    val m = messages.getJSONObject(i)
                    val id = m.optInt("id")
                    if (id > 0 && seenMessages.add(id.toLong())) {
                        dispatch(JSONObject().put("type", "message").put("message", m))
                    }
                    msgCursor = maxOf(msgCursor, id)
                }
            }
            val receipts = j.optJSONArray("receipts")
            if (receipts != null) {
                for (i in 0 until receipts.length()) {
                    val r = receipts.getJSONObject(i)
                    val id = r.optInt("id")
                    if (id > 0 && seenReceipts.add(id.toLong())) {
                        dispatch(JSONObject().put("type", "receipt")
                            .put("message_id", r.optInt("message_id"))
                            .put("user_id", r.optInt("user_id")))
                    }
                    receiptCursor = maxOf(receiptCursor, id)
                }
            }
            saveCursor(ctx, "msg", msgCursor)
            saveCursor(ctx, "rec", receiptCursor)
        }
    }

    private fun handleEvent(event: JSONObject) {
        when (event.optString("type")) {
            "message" -> {
                val m = event.optJSONObject("message") ?: return
                val id = m.optInt("id")
                if (id > 0 && seenMessages.add(id.toLong())) dispatch(event)
            }
            "read" -> {
                val uid = event.optInt("user_id")
                val mid = event.optInt("message_id")
                dispatch(JSONObject().put("type", "receipt")
                    .put("message_id", mid).put("user_id", uid)
                    .put("conversation_id", event.optInt("conversation_id")))
            }
            "conversation_updated", "conversation_added", "conversation_removed" -> dispatch(event)
        }
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun loadCursor(ctx: Context, suffix: String): Int {
        val uid = SessionManager.userId(ctx)
        return prefs(ctx).getInt("${uid}_$suffix", -1)
    }

    private fun saveCursor(ctx: Context, suffix: String, value: Int) {
        val uid = SessionManager.userId(ctx)
        prefs(ctx).edit().putInt("${uid}_$suffix", value).apply()
    }
}
