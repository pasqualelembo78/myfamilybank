package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.widget.*
import org.json.JSONObject
import kotlin.concurrent.thread

class FamilyActivity : BaseNavActivity() {
    override fun activeTab() = "Famiglia"
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private val members = mutableListOf<JSONObject>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply { setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize = 12f }
        list.addView(UiKit.title(this, if (SessionManager.isAdmin()) "Figli e portafogli" else "La mia famiglia", "👥"))
        list.addView(UiKit.subtitle(this, "Gestione famiglia: ${SessionManager.familyName(this)}"))
        list.addView(status)

        if (SessionManager.isAdmin()) {
            list.addView(UiKit.button(this, "➕ Aggiungi figlio", "#3F51B5") { showAddChild() })
        }
        setContentView(UiKit.scroll(this, list))
        load()
    }

    private fun load() {
        status.text = "Caricamento..."
        thread {
            val r = ApiClient.get(this, "/family/members")
            runOnUiThread {
                while (list.childCount > 4) list.removeViewAt(4)
                if (!r.ok) { status.text = "Errore: ${r.message()}"; return@runOnUiThread }
                val arr = r.arr()
                members.clear()
                status.text = if (arr.length() == 0) "Nessun figlio. Aggiungi il primo profilo." else "${arr.length()} profili"
                for (i in 0 until arr.length()) {
                    val m = arr.getJSONObject(i); members.add(m)
                    val cid = m.optInt("id")
                    val name = m.optString("name")
                    val card = UiKit.card(this,
                        UiKit.row(this, "${m.optString("avatar", "👦")}  $name", SessionManager.fmtAmount(m.optInt("balance_cents", 0))),
                        UiKit.row(this, "Trattenute future", SessionManager.fmtAmount(m.optInt("withholding_cents", 0)))
                    )
                    if (SessionManager.isAdmin()) {
                        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                        actions.addView(smallBtn("💰 Accredita") { showMoneyDialog(cid, name, "credit") })
                        actions.addView(smallBtn("⚠️ Penalità") { showMoneyDialog(cid, name, "penalty") })
                        actions.addView(smallBtn("⏳ Trattieni") { showMoneyDialog(cid, name, "withholding") })
                        card.addView(actions)
                        val actions2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                        actions2.addView(smallBtn("✉️ Messaggio") { showMessageDialog(cid, name) })
                        actions2.addView(smallBtn("✏️ Modifica") { showEditChild(m) })
                        actions2.addView(smallBtn("🗑️ Rimuovi") { confirmDeleteChild(cid, name) })
                        card.addView(actions2)
                    }
                    card.addView(smallBtn("👤 Profilo") { startActivity(Intent(this, ChildProfileActivity::class.java).putExtra("child_id", cid)) })
                    list.addView(card)
                }
            }
        }
    }

    private fun smallBtn(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 11f; setTextColor(Color.WHITE)
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(Color.parseColor("#332255")) }
        setPadding(dp(8), dp(8), dp(8), dp(8))
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f); lp.marginEnd = dp(4)
        layoutParams = lp; isClickable = true; setOnClickListener { onClick() }
    }

    private fun showAddChild() {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val name = EditText(this).apply { hint = "Nome figlio" }
        val user = EditText(this).apply { hint = "Username (es. marco)" }
        val pin = EditText(this).apply { hint = "PIN"; inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD }
        layout.addView(name); layout.addView(user); layout.addView(pin)
        android.app.AlertDialog.Builder(this).setTitle("Nuovo figlio").setView(layout)
            .setPositiveButton("Crea") { _, _ ->
                val p = JSONObject().put("name", name.text.toString().trim())
                    .put("username", user.text.toString().trim().ifBlank { name.text.toString().trim().lowercase().replace(" ", ".") })
                    .put("pin", pin.text.toString().ifBlank { "1234" })
                if (p.optString("name").isBlank()) { toast("Nome obbligatorio"); return@setPositiveButton }
                doAsync({ ApiClient.postJson(this, "/family/members", p) }) { r ->
                    toast(if (r.ok) "Figlio creato" else r.message()); if (r.ok) load()
                }
            }.setNegativeButton("Annulla", null).show()
    }

    private fun showEditChild(m: JSONObject) {
        val cid = m.optInt("id")
        val name = m.optString("name")
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val nameField = EditText(this).apply { hint = "Nome figlio"; setText(name) }
        val userField = EditText(this).apply { hint = "Username"; setText(m.optString("username")) }
        val pinField = EditText(this).apply {
            hint = "Nuovo PIN (lascia vuoto per mantenere quello attuale)"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        val avatarField = EditText(this).apply { hint = "Avatar (emoji)"; setText(m.optString("avatar", "👦")) }
        layout.addView(nameField); layout.addView(userField); layout.addView(pinField); layout.addView(avatarField)
        android.app.AlertDialog.Builder(this).setTitle("Modifica $name").setView(layout)
            .setPositiveButton("Salva") { _, _ ->
                val newName = nameField.text.toString().trim()
                val newUser = userField.text.toString().trim()
                if (newName.isBlank()) { toast("Nome obbligatorio"); return@setPositiveButton }
                if (newUser.isBlank()) { toast("Username obbligatorio"); return@setPositiveButton }
                val p = JSONObject().put("name", newName).put("username", newUser)
                    .put("avatar", avatarField.text.toString().trim().ifBlank { "👦" })
                val pin = pinField.text.toString()
                if (pin.isNotBlank()) p.put("pin", pin)
                doAsync({ ApiClient.patchJson(this, "/family/members/$cid", p) }) { r ->
                    toast(if (r.ok) "Figlio aggiornato" else r.message()); if (r.ok) load()
                }
            }.setNegativeButton("Annulla", null).show()
    }

    private fun confirmDeleteChild(cid: Int, name: String) {
        android.app.AlertDialog.Builder(this)
            .setTitle("Rimuovi $name?")
            .setMessage("Il profilo, l'account e tutti i dati collegati (movimenti, attività, zone, premi) verranno eliminati. Questa operazione non è reversibile.")
            .setPositiveButton("Rimuovi") { _, _ ->
                doAsync({ ApiClient.delete(this, "/family/members/$cid") }) { r ->
                    toast(if (r.ok) "Figlio rimosso" else r.message()); if (r.ok) load()
                }
            }
            .setNegativeButton("Annulla", null).show()
    }

    private fun showMoneyDialog(childId: Int, name: String, kind: String) {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val amount = EditText(this).apply { hint = "Importo MVC (es. 5)"; inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL }
        val reason = EditText(this).apply { hint = "Motivo" }
        layout.addView(amount); layout.addView(reason)
        val title = when (kind) { "credit" -> "Accredita $name"; "penalty" -> "Penalità $name"; else -> "Trattenuta futura $name" }
        android.app.AlertDialog.Builder(this).setTitle(title).setView(layout)
            .setPositiveButton("Conferma") { _, _ ->
                val eur = amount.text.toString().replace(",", ".").toDoubleOrNull()
                if (eur == null || eur <= 0) { toast("Importo non valido"); return@setPositiveButton }
                val idem = "app:${System.currentTimeMillis()}:${java.util.UUID.randomUUID()}"
                val p = JSONObject().put("child_id", childId).put("amount_eur", eur).put("kind", kind)
                    .put("reason", reason.text.toString().trim().ifBlank { title }).put("idempotency_key", idem)
                doAsync({ ApiClient.postJson(this, "/admin/transactions", p, true) }) { r ->
                    toast(if (r.ok) "Operazione registrata" else r.message()); if (r.ok) load()
                }
            }.setNegativeButton("Annulla", null).show()
    }

    private fun showMessageDialog(childId: Int, name: String) {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val msg = EditText(this).apply { hint = "Messaggio per $name"; minLines = 2 }
        val hours = EditText(this).apply { hint = "Durata ore (es. 24)"; inputType = android.text.InputType.TYPE_CLASS_NUMBER; setText("24") }
        layout.addView(msg); layout.addView(hours)
        android.app.AlertDialog.Builder(this).setTitle("Messaggio a $name").setView(layout)
            .setPositiveButton("Invia") { _, _ ->
                val text = msg.text.toString().trim()
                if (text.isBlank()) { toast("Scrivi un messaggio"); return@setPositiveButton }
                val h = hours.text.toString().toIntOrNull() ?: 24
                val p = JSONObject().put("child_id", childId).put("message", text).put("expires_hours", h)
                doAsync({ ApiClient.postJson(this, "/admin/messages", p) }) { r ->
                    runOnUiThread { toast(if (r.ok) "Messaggio inviato" else r.message()) }
                }
            }.setNegativeButton("Annulla", null).show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
