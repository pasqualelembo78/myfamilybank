package com.intelligame.bank

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import kotlin.concurrent.thread

/** Gestione Admin: autorizzazioni, gruppi, partecipanti e conversazioni. */
class ChatAdminActivity : BaseNavActivity() {
    override fun activeTab() = "Chat"

    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private lateinit var peopleBox: LinearLayout
    private lateinit var conversationsBox: LinearLayout
    private var contactsCache: JSONArray = JSONArray()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        if (!SessionManager.isAdmin()) {
            Toast.makeText(this, "Sezione riservata all'amministratore", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.title(this, "Gestione messaggi", "🛠️"))
        root.addView(UiKit.subtitle(this, "Decidi chi può scrivere e quali gruppi esistono"))
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(UiKit.chip(this, "➕ Nuovo gruppo") { showCreateGroup() })
        actions.addView(UiKit.chip(this, "🔄 Aggiorna") { load() })
        root.addView(actions)
        status = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor(UiKit.TEXT_DIM))
        }
        root.addView(status)
        root.addView(UiKit.section(this, "Persone autorizzate"))
        peopleBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(peopleBox)
        root.addView(UiKit.section(this, "Conversazioni"))
        conversationsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(conversationsBox)
        setContentView(UiKit.scroll(this, root))
        load()
        if (intent.getBooleanExtra("create_group", false)) showCreateGroup()
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    private fun load() {
        status.text = "Caricamento..."
        thread {
            val pair = try {
                ChatApi.permissions(this) to ChatApi.adminConversations(this)
            } catch (e: Exception) {
                AppLog.e("CHAT", "Caricamento gestione chat: ${e.message}", e)
                null
            }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (pair == null) {
                    status.text = "Errore di rete"
                    return@runOnUiThread
                }
                val people = pair.first
                val conversations = pair.second
                if (!people.ok || !conversations.ok) {
                    status.text = "Errore: ${if (!people.ok) people.message() else conversations.message()}"
                    return@runOnUiThread
                }
                status.text = "Le impostazioni si salvano subito"
                renderPeople(people.arr())
                renderConversations(conversations.arr())
                doAsync({ ChatApi.contacts(this) }) { r ->
                    if (r.ok) contactsCache = r.arr()
                }
            }
        }
    }

    private fun renderPeople(rows: JSONArray) {
        peopleBox.removeAllViews()
        for (i in 0 until rows.length()) {
            val p = rows.getJSONObject(i)
            val isAdmin = p.optString("role") == "admin"
            val card = UiKit.card(this,
                TextView(this).apply {
                    text = "${p.optString("avatar")} ${p.optString("name")}${if (isAdmin) " (tu)" else ""}"
                    textSize = 14f
                    setTextColor(Color.parseColor("#303047"))
                    typeface = Typeface.DEFAULT_BOLD
                }
            )
            val checks = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val chat = CheckBox(this).apply {
                text = "Può chattare"
                isChecked = p.optBoolean("can_chat", true)
                isEnabled = !isAdmin
                setOnCheckedChangeListener { _, value ->
                    savePermission(p.optInt("id"), canChat = value, peerChat = null)
                }
            }
            val peer = CheckBox(this).apply {
                text = "Chat tra figli"
                isChecked = p.optBoolean("peer_chat", false)
                isEnabled = !isAdmin
                setOnCheckedChangeListener { _, value ->
                    savePermission(p.optInt("id"), canChat = null, peerChat = value)
                }
            }
            checks.addView(chat, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            checks.addView(peer, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            card.addView(checks)
            peopleBox.addView(card)
        }
    }

    private fun savePermission(userId: Int, canChat: Boolean?, peerChat: Boolean?) {
        doAsync({ ChatApi.setPermission(this, userId, canChat, peerChat) }) { r ->
            if (!r.ok) {
                Toast.makeText(this, r.message(), Toast.LENGTH_SHORT).show()
                load()
            }
        }
    }

    private fun renderConversations(rows: JSONArray) {
        conversationsBox.removeAllViews()
        for (i in 0 until rows.length()) {
            val c = rows.getJSONObject(i)
            val card = UiKit.card(this,
                TextView(this).apply {
                    text = "${if (c.optString("kind") == "group") "👥" else "💬"} " +
                        c.optString("name").ifBlank { "Chat privata" }
                    textSize = 14f
                    setTextColor(Color.parseColor("#303047"))
                    typeface = Typeface.DEFAULT_BOLD
                },
                TextView(this).apply {
                    text = "${c.optInt("message_count")} messaggi · " +
                        if (c.optBoolean("active")) "attiva" else "chiusa"
                    textSize = 11f
                    setTextColor(Color.parseColor(UiKit.TEXT_DIM))
                    setPadding(0, dp(4), 0, dp(8))
                }
            )
            val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            if (c.optString("kind") == "group") {
                buttons.addView(action("👤 Membri") { showMembers(c) })
            }
            buttons.addView(action("🔒 Chiudi") {
                doAsync({ ChatApi.archiveConversation(this, c.optInt("id")) }) { r ->
                    toast(if (r.ok) "Conversazione chiusa" else r.message()); load()
                }
            })
            buttons.addView(action("🗑️ Elimina") {
                androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("Eliminare la conversazione?")
                    .setMessage("La cronologia e gli allegati verranno rimossi per tutti.")
                    .setPositiveButton("Elimina") { _, _ ->
                        doAsync({ ChatApi.deleteConversation(this, c.optInt("id")) }) { r ->
                            toast(if (r.ok) "Conversazione eliminata" else r.message()); load()
                        }
                    }
                    .setNegativeButton("Annulla", null).show()
            })
            card.addView(buttons)
            conversationsBox.addView(card)
        }
    }

    private fun action(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 10f
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(8).toFloat(); setColor(Color.parseColor("#55B7B0"))
        }
        setPadding(dp(8), dp(8), dp(8), dp(8))
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp(4)
        }
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun showMembers(c: JSONObject) {
        val cid = c.optInt("id")
        val names = mutableListOf<String>()
        val ids = mutableListOf<Int>()
        val checked = BooleanArray(contactsCache.length())
        val current = mutableSetOf<Int>()
        val participants = c.optJSONArray("participants")
        if (participants != null) {
            for (i in 0 until participants.length()) current.add(participants.optInt(i))
        }
        for (i in 0 until contactsCache.length()) {
            val p = contactsCache.getJSONObject(i)
            names.add("${p.optString("avatar")} ${p.optString("name")}")
            ids.add(p.optInt("id"))
            checked[i] = current.contains(ids[i])
        }
        if (names.isEmpty()) { toast("Nessun membro disponibile"); return }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Membri del gruppo")
            .setMultiChoiceItems(names.toTypedArray(), checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Salva") { _, _ ->
                val added = mutableListOf<Int>()
                val removed = mutableListOf<Int>()
                for (i in ids.indices) {
                    if (checked[i] && !current.contains(ids[i])) added.add(ids[i])
                    if (!checked[i] && current.contains(ids[i])) removed.add(ids[i])
                }
                if (added.isNotEmpty()) {
                    doAsync({ ChatApi.addParticipants(this, cid, added) }) { r ->
                        if (!r.ok) toast(r.message())
                    }
                }
                removed.forEach { uid ->
                    doAsync({ ChatApi.removeParticipant(this, cid, uid) }) { r ->
                        if (!r.ok) toast(r.message())
                    }
                }
                load()
            }
            .setNegativeButton("Annulla", null).show()
    }

    private fun showCreateGroup() {
        val field = android.widget.EditText(this).apply { hint = "Nome del gruppo" }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Nuovo gruppo familiare")
            .setView(field)
            .setPositiveButton("Continua") { _, _ ->
                val name = field.text.toString().trim()
                if (name.isBlank()) { toast("Nome obbligatorio"); return@setPositiveButton }
                doAsync({ ChatApi.contacts(this) }) { result ->
                    if (!result.ok) { toast(result.message()); return@doAsync }
                    val contacts = result.arr()
                    if (contacts.length() < 2) { toast("Servono almeno due persone"); return@doAsync }
                    val names = Array(contacts.length()) { i ->
                        "${contacts.getJSONObject(i).optString("avatar")} ${contacts.getJSONObject(i).optString("name")}"
                    }
                    val checked = BooleanArray(contacts.length())
                    androidx.appcompat.app.AlertDialog.Builder(this)
                        .setTitle("Scegli i membri")
                        .setMultiChoiceItems(names, checked) { _, which, value -> checked[which] = value }
                        .setPositiveButton("Crea") { _, _ ->
                            val ids = mutableListOf<Int>()
                            for (i in checked.indices) if (checked[i]) ids.add(contacts.getJSONObject(i).optInt("id"))
                            doAsync({ ChatApi.createGroup(this, name, ids) }) { r ->
                                toast(if (r.ok) "Gruppo creato" else r.message())
                                if (r.ok) load()
                            }
                        }
                        .setNegativeButton("Annulla", null).show()
                }
            }
            .setNegativeButton("Annulla", null).show()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
}
