package com.intelligame.bank

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.File
import java.io.FileOutputStream
import org.json.JSONObject
import kotlin.concurrent.thread

/** Thread WhatsApp-style: bolle, orari, stato di lettura, immagini e allegati. */
class ChatConversationActivity : BaseNavActivity() {
    override fun activeTab() = "Chat"

    private var conversationId = 0
    private lateinit var scroll: ScrollView
    private lateinit var bubbles: LinearLayout
    private lateinit var input: EditText
    private lateinit var titleView: TextView
    private val checkViews = mutableMapOf<Int, TextView>()
    private val visibleIds = mutableSetOf<Int>()
    private var oldestId = 0
    private var hasMore = true
    private var loading = false

    private val listener: (JSONObject) -> Unit = { event ->
        runOnUiThread { handleEvent(event) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        conversationId = intent.getIntExtra("conversation_id", 0)
        if (conversationId <= 0) { finish(); return }

        val refresh = TextView(this).apply {
            text = "🔄"; textSize = 18f; setPadding(dp(8), dp(4), dp(4), dp(4))
            isClickable = true
            setOnClickListener { reload() }
        }
        val bar = UiKit.topBar(this, "Chat 💬", { finish() }, refresh)
        titleView = bar.getChildAt(if (bar.childCount > 2) 1 else 0) as TextView

        bubbles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#FAF6FF"))
            addView(bubbles)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        input = EditText(this).apply {
            hint = "Scrivi un messaggio..."
            // Il tema è scuro: senza colore esplicito il testo resta bianco su bianco.
            setTextColor(Color.parseColor("#303047"))
            setHintTextColor(Color.parseColor("#77758B"))
            maxLines = 4
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat(); setColor(Color.WHITE)
                setStroke(dp(1), Color.parseColor("#D9C7E8"))
            }
            setPadding(dp(14), dp(11), dp(14), dp(11))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val send = TextView(this).apply {
            text = "➤"; textSize = 20f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL; setColor(Color.parseColor(UiKit.ACCENT))
            }
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
            setOnClickListener { sendText() }
        }
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(10))
            setBackgroundColor(Color.WHITE)
            addView(emojiButton())
            addView(attachButton())
            addView(input)
            addView(send)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(bar)
            addView(scroll)
            addView(bottom)
        }
        setContentView(root)
        // Quando compare la tastiera, porta in fondo le ultime bolle così il
        // testo appena scritto non finisce nascosto sotto la tastiera.
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            if (insets.getInsets(WindowInsetsCompat.Type.ime()).bottom > 0) {
                scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
            }
            insets
        }
        input.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
        }
        loadConversation()
        reload()
    }

    private fun emojiButton(): TextView = TextView(this).apply {
        text = "😊"; textSize = 20f; gravity = Gravity.CENTER
        setPadding(dp(6), dp(8), dp(6), dp(8))
        setOnClickListener {
            val emojis = arrayOf("😀", "😂", "❤️", "👍", "🎉", "🙏", "😊", "😍", "👋", "💜",
                "✨", "🍕", "🐶", "⭐", "😅", "🥰", "🤔", "👏", "😎", "🥳")
            AlertDialog.Builder(this@ChatConversationActivity)
                .setTitle("Emoji")
                .setItems(emojis) { _, i ->
                    val pos = input.selectionStart.coerceAtLeast(0)
                    input.text.insert(pos, emojis[i])
                }
                .setNegativeButton("Chiudi", null).show()
        }
    }

    private fun attachButton(): TextView = TextView(this).apply {
        text = "📎"; textSize = 19f; gravity = Gravity.CENTER
        setPadding(dp(6), dp(8), dp(6), dp(8))
        setOnClickListener { pickImage() }
    }

    override fun onResume() {
        super.onResume()
        ChatRealtime.addListener(listener)
        markRead()
        if (bubbles.childCount == 0) reload()
    }

    override fun onPause() {
        ChatRealtime.removeListener(listener)
        super.onPause()
    }

    private fun loadConversation() {
        doAsync({ ChatApi.conversations(this) }) { result ->
            if (!result.ok || isFinishing) return@doAsync
            val rows = result.arr()
            for (i in 0 until rows.length()) {
                val c = rows.getJSONObject(i)
                if (c.optInt("id") == conversationId) {
                    titleView.text = c.optString("name").ifBlank { "Chat" }
                    break
                }
            }
        }
    }

    private fun reload() {
        doAsync({ ChatApi.messages(this, conversationId, limit = 50) }) { result ->
            if (isFinishing) return@doAsync
            bubbles.removeAllViews()
            visibleIds.clear()
            checkViews.clear()
            if (!result.ok) {
                bubbles.addView(infoRow("Errore: ${result.message()}"))
                return@doAsync
            }
            val rows = result.arr()
            for (i in 0 until rows.length()) addMessage(rows.getJSONObject(i), scrollToBottom = false)
            oldestId = if (rows.length() > 0) rows.getJSONObject(0).optInt("id") else 0
            hasMore = rows.length() == 50
            addOlderButton()
            scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
            markRead()
        }
    }

    private fun addOlderButton() {
        if (!hasMore || oldestId <= 0) return
        bubbles.addView(TextView(this).apply {
            text = "⬆️ Carica messaggi precedenti"
            textSize = 11f
            setTextColor(Color.parseColor(UiKit.ACCENT))
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(8), dp(8), dp(8))
            isClickable = true
            setOnClickListener { loadOlder() }
        }, 0)
    }

    private fun loadOlder() {
        if (loading || !hasMore || oldestId <= 0) return
        loading = true
        bubbles.removeViewAt(0)
        doAsync({ ChatApi.messages(this, conversationId, beforeId = oldestId, limit = 50) }) { result ->
            loading = false
            if (!result.ok || isFinishing) { addOlderButton(); return@doAsync }
            val rows = result.arr()
            val beforeHeight = bubbles.height
            for (i in 0 until rows.length()) {
                addMessage(rows.getJSONObject(i), prepend = true, scrollToBottom = false)
            }
            oldestId = if (rows.length() > 0) rows.getJSONObject(0).optInt("id") else oldestId
            hasMore = rows.length() == 50
            addOlderButton()
            bubbles.post {
                scroll.scrollTo(scroll.scrollX, (scroll.scrollY + bubbles.height - beforeHeight).coerceAtLeast(0))
            }
        }
    }

    private fun addMessage(m: JSONObject, prepend: Boolean = false, scrollToBottom: Boolean = true) {
        val id = m.optInt("id")
        if (id <= 0 || !visibleIds.add(id)) return
        val mine = m.optBoolean("mine")
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = if (mine) Gravity.END else Gravity.START
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(5) }
        }
        if (!mine) {
            row.addView(TextView(this).apply {
                text = m.optString("sender_name").take(1).ifBlank { "👤" }
                textSize = 16f
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL; setColor(Color.parseColor("#E8D8F7"))
                }
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply {
                    rightMargin = dp(5); gravity = Gravity.BOTTOM
                }
            })
        }
        val bubble = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor(if (mine) "#DFC9F5" else "#FFFFFF"))
            }
            setPadding(dp(12), dp(9), dp(12), dp(5))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val body = m.optString("body")
        if (body.isNotBlank()) {
            bubble.addView(TextView(this).apply {
                text = body
                textSize = 14f
                setTextColor(Color.parseColor("#303047"))
                maxWidth = (resources.displayMetrics.widthPixels * 0.70).toInt()
            })
        }
        val attachment = m.optJSONObject("attachment")
        if (attachment != null) addAttachment(bubble, id, attachment)

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        footer.addView(TextView(this).apply {
            text = m.optString("time")
            textSize = 9f
            setTextColor(Color.parseColor(if (mine) "#6B4B7D" else UiKit.TEXT_DIM))
            setPadding(dp(5), dp(2), dp(2), 0)
        })
        if (mine) {
            val readers = m.optJSONArray("read_by")
            val read = readers != null && readers.length() > 0
            val check = TextView(this).apply {
                text = if (read) "✓✓" else "✓"
                textSize = 10f
                setTextColor(Color.parseColor(if (read) "#43A653" else "#6B4B7D"))
                setPadding(dp(2), dp(2), 0, 0)
            }
            checkViews[id] = check
            footer.addView(check)
        }
        bubble.addView(footer)
        row.addView(bubble)
        if (prepend) bubbles.addView(row, 0) else bubbles.addView(row)
        if (scrollToBottom) scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun addAttachment(bubble: LinearLayout, messageId: Int, a: JSONObject) {
        val name = a.optString("name", "allegato")
        val type = a.optString("type")
        val url = a.optString("url")
        if (type.startsWith("image/")) {
            val image = ImageView(this).apply {
                adjustViewBounds = true
                maxWidth = (resources.displayMetrics.widthPixels * 0.68).toInt()
                maxHeight = dp(260)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setBackgroundColor(Color.parseColor("#F0E8F7"))
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }
            bubble.addView(image)
            thread {
                val result = ApiClient.getBytes(this, url)
                val bitmap = result.second?.let { decodeScaled(it) }
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    if (bitmap != null) {
                        image.setImageBitmap(bitmap)
                        image.setOnClickListener { showImage(bitmap) }
                    } else {
                        image.setImageResource(android.R.drawable.ic_dialog_alert)
                    }
                }
            }
        }
        val label = TextView(this).apply {
            text = if (type.startsWith("image/")) "📷 $name" else "📎 $name"
            textSize = 12f
            setTextColor(Color.parseColor(UiKit.ACCENT))
            setPadding(0, dp(4), 0, 0)
            isClickable = true
            setOnClickListener { openAttachment(messageId, name, url, type) }
        }
        bubble.addView(label)
    }

    private fun decodeScaled(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val max = (resources.displayMetrics.widthPixels * 0.68).toInt()
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > max * 2) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun showImage(bitmap: Bitmap) {
        val view = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageBitmap(bitmap)
        }
        AlertDialog.Builder(this).setTitle("immagine").setView(view)
            .setPositiveButton("Chiudi", null).show()
    }

    private fun openAttachment(messageId: Int, name: String, url: String, type: String) {
        thread {
            val result = try {
                ApiClient.getBytes(this, url)
            } catch (e: Exception) {
                AppLog.e("CHAT", "Download allegato: ${e.message}", e)
                false to null
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                val bytes = result.second
                if (!result.first || bytes == null) {
                    toast("Impossibile scaricare l'allegato")
                    return@runOnUiThread
                }
                if (!type.startsWith("image/")) {
                    val dir = File(cacheDir, "chat_files").apply { mkdirs() }
                    val safe = name.replace(Regex("[^\\w.\\- ]"), "_").take(120)
                    val file = File(dir, "${messageId}_$safe")
                    try {
                        FileOutputStream(file).use { out -> out.write(bytes) }
                        val uri: Uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
                        val intent = Intent(Intent.ACTION_VIEW).apply {
                            setDataAndType(uri, type)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        startActivity(intent)
                    } catch (e: Exception) {
                        toast("Nessuna app disponibile per aprire questo file")
                    }
                    return@runOnUiThread
                }
                val bitmap = decodeScaled(bytes)
                if (bitmap != null) showImage(bitmap) else toast("Immagine non valida")
            }
        }
    }

    private fun pickImage() {
        val intent = Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI).apply {
            type = "image/*"
        }
        try {
            startActivityForResult(intent, REQ_PICK_IMAGE)
        } catch (_: Exception) {
            toast("Nessuna galleria disponibile")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK_IMAGE || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val mime = contentResolver.getType(uri) ?: "image/jpeg"
        val ext = when (mime) {
            "image/png" -> "png"; "image/gif" -> "gif"; "image/webp" -> "webp"; else -> "jpg"
        }
        val file = File(cacheDir, "chat_upload_${System.currentTimeMillis()}.$ext")
        try {
            contentResolver.openInputStream(uri).use { input ->
                FileOutputStream(file).use { out -> input?.copyTo(out) }
            }
        } catch (e: Exception) {
            toast("Impossibile leggere l'immagine: ${e.message}")
            file.delete()
            return
        }
        if (file.length() > 10 * 1024 * 1024) {
            toast("L'immagine supera 10 MB")
            file.delete()
            return
        }
        val caption = input.text.toString().trim()
        doAsync({ ChatApi.upload(this, conversationId, caption, file, mime) }) { result ->
            file.delete()
            if (!result.ok) { toast(result.message()); return@doAsync }
            input.text.clear()
            addMessage(result.json())
            markRead()
        }
    }

    private fun sendText() {
        val text = input.text.toString().trim()
        if (text.isBlank()) return
        if (text.length > 2000) { toast("Messaggio troppo lungo"); return }
        doAsync({ ChatApi.send(this, conversationId, text) }) { result ->
            if (!result.ok) { toast(result.message()); return@doAsync }
            input.text.clear()
            addMessage(result.json())
            markRead()
        }
    }

    private fun handleEvent(event: JSONObject) {
        when (event.optString("type")) {
            "message" -> {
                val m = event.optJSONObject("message") ?: return
                if (m.optInt("conversation_id") != conversationId) return
                addMessage(m)
                markRead()
            }
            "receipt" -> {
                val mid = event.optInt("message_id")
                val uid = event.optInt("user_id")
                if (uid == SessionManager.userId(this)) return
                checkViews.forEach { (id, view) ->
                    if (id <= mid) {
                        view.text = "✓✓"
                        view.setTextColor(Color.parseColor(UiKit.GREEN))
                    }
                }
            }
            "conversation_updated" -> loadConversation()
            "conversation_removed" -> {
                toast("Conversazione chiusa")
                finish()
            }
        }
    }

    private fun markRead() {
        doAsync({ ChatApi.markRead(this, conversationId) }) { }
    }

    private fun infoRow(text: String) = TextView(this).apply {
        this.text = text
        textSize = 12f
        gravity = Gravity.CENTER
        setTextColor(Color.parseColor(UiKit.TEXT_DIM))
        setPadding(dp(10), dp(24), dp(10), dp(24))
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val REQ_PICK_IMAGE = 9102
    }
}
