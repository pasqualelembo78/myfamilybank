package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject

/** Rubrica e conversazioni della chat familiare (Admin: "Messaggi", User: "Chat"). */
class ChatActivity : BaseNavActivity() {
    override fun activeTab() = "Chat"

    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private var headerCount = 0
    private val listener: (JSONObject) -> Unit = { event ->
        runOnUiThread {
            when (event.optString("type")) {
                "message", "conversation_updated", "conversation_added", "conversation_removed" -> load()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        val admin = SessionManager.isAdmin()
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list.addView(UiKit.title(this, if (admin) "Messaggi" else "Chat", "💬"))
        list.addView(UiKit.subtitle(this,
            if (admin) "Chat private e gruppo della famiglia" else "Scrivi a mamma, papà o alla famiglia"))

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(UiKit.chip(this, "➕ Nuova chat") { showNewChat() })
        actions.addView(UiKit.chip(this, "🔍 Ricerca") { toast("Funzionalità ancora non implementata") })
        actions.addView(UiKit.chip(this, "🔄 Aggiorna") { load() })
        if (admin) actions.addView(UiKit.chip(this, "🛠️ Gestisci") {
            startActivity(Intent(this, ChatAdminActivity::class.java))
        })
        list.addView(actions)
        status = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor(UiKit.TEXT_DIM))
            setPadding(0, 0, 0, dp(6))
        }
        list.addView(status)
        headerCount = list.childCount
        setContentView(UiKit.scroll(this, list))
        load()
    }

    override fun onResume() {
        super.onResume()
        ChatRealtime.addListener(listener)
        load()
    }

    override fun onPause() {
        ChatRealtime.removeListener(listener)
        super.onPause()
    }

    private fun load() {
        status.text = "Caricamento conversazioni..."
        doAsync({
            val ensure = ChatApi.ensure(this)
            if (!ensure.ok) ensure else ChatApi.conversations(this)
        }) { result ->
            if (isFinishing) return@doAsync
            while (list.childCount > headerCount) list.removeViewAt(headerCount)
            if (!result.ok) {
                status.text = "Errore: ${result.message()}"
                return@doAsync
            }
            val rows = result.arr()
            status.text = if (rows.length() == 0) "Nessuna conversazione. Inizia una chat!"
            else "${rows.length()} conversazioni"
            for (i in 0 until rows.length()) {
                list.addView(conversationCard(rows.getJSONObject(i)))
            }
        }
    }

    private fun conversationCard(c: JSONObject): LinearLayout {
        val cid = c.optInt("id")
        val unread = c.optInt("unread")
        val avatar = c.optString("name").take(1).ifBlank { "💬" }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(TextView(this).apply {
            text = avatar
            textSize = 24f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E8D8F7"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(46), dp(46)).apply { rightMargin = dp(12) }
        })
        val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        labels.addView(TextView(this).apply {
            text = c.optString("name").ifBlank { "Conversazione" }
            textSize = 15f
            setTextColor(Color.parseColor("#303047"))
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
        })
        val preview = if (c.optString("last_message").isNotBlank())
            c.optString("last_message") else "Inizia la conversazione 💜"
        labels.addView(TextView(this).apply {
            text = preview
            textSize = 12f
            setTextColor(Color.parseColor(UiKit.TEXT_DIM))
            maxLines = 1
            setPadding(0, dp(3), 0, 0)
        })
        row.addView(labels, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (c.optString("last_message_at").isNotBlank()) {
            row.addView(TextView(this).apply {
                text = c.optString("last_message_at")
                textSize = 10f
                setTextColor(Color.parseColor(UiKit.TEXT_DIM))
                setPadding(dp(6), 0, dp(4), 0)
            })
        }
        if (unread > 0) {
            row.addView(TextView(this).apply {
                text = unread.toString()
                textSize = 11f
                setTextColor(Color.WHITE)
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor(UiKit.ACCENT))
                }
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
            })
        }
        return UiKit.card(this, row).apply {
            isClickable = true
            isFocusable = true
            setOnClickListener { openConversation(cid) }
        }
    }

    private fun showNewChat() {
        doAsync({ ChatApi.contacts(this) }) { result ->
            if (!result.ok) { toast(result.message()); return@doAsync }
            val contacts = result.arr()
            val options = mutableListOf<String>()
            val ids = mutableListOf<Int>()
            for (i in 0 until contacts.length()) {
                val p = contacts.getJSONObject(i)
                options.add("${p.optString("avatar")} ${p.optString("name")}")
                ids.add(p.optInt("id"))
            }
            if (SessionManager.isAdmin()) {
                options.add(0, "👥 Crea un gruppo")
                ids.add(0, 0)
            }
            if (options.isEmpty()) {
                toast("Nessun contatto disponibile")
                return@doAsync
            }
            androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Scegli con chi parlare")
                .setItems(options.toTypedArray()) { _, which ->
                    if (ids[which] == 0) {
                        startActivity(Intent(this, ChatAdminActivity::class.java).putExtra("create_group", true))
                    } else {
                        doAsync({ ChatApi.openDirect(this, ids[which]) }) { r ->
                            if (!r.ok) toast(r.message())
                            else openConversation(r.json().optInt("conversation_id", r.json().optInt("id")))
                        }
                    }
                }
                .setNegativeButton("Annulla", null)
                .show()
        }
    }

    private fun openConversation(id: Int) {
        if (id <= 0) return
        startActivity(Intent(this, ChatConversationActivity::class.java).putExtra("conversation_id", id))
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
