package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import androidx.appcompat.app.AlertDialog
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Schermata Kids per check-in, allarme SOS e contatti emergenza.
 * L'SOS invia un avviso ai genitori tramite backend/FCM: non avvia chiamate
 * automatiche e non richiede permessi aggiuntivi (il dialer viene aperto solo
 * su richiesta esplicita del figlio tramite ACTION_DIAL).
 */
class KidsSafetyCheckActivity : BaseNavActivity() {
    override fun activeTab() = "Sicurezza"

    private lateinit var status: TextView
    private lateinit var tabsRow: LinearLayout
    private lateinit var contentBox: LinearLayout
    private lateinit var messageInput: EditText
    private var childId = 0
    private var tab = "checkin"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        if (SessionManager.isAdmin()) { finish(); return }
        tab = intent.getStringExtra("tab") ?: "checkin"

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.title(this, "Check-in e SOS", "🛡️"))
        root.addView(UiKit.subtitle(this, "Fai sapere ai genitori che stai bene oppure chiedi aiuto in caso di emergenza."))
        status = TextView(this).apply { setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize = 12f }
        root.addView(status)
        tabsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(tabsRow)
        messageInput = EditText(this).apply { hint = "Messaggio facoltativo (es. Sono a casa)" }
        contentBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(contentBox)
        setContentView(UiKit.scroll(this, root))
        loadChild()
    }

    override fun onResume() {
        super.onResume()
        if (SessionManager.isLoggedIn(this) && childId > 0) render()
    }

    private fun loadChild() {
        doAsync({ ApiClient.get(this, "/family/members") }) { r ->
            if (r.ok && r.arr().length() > 0) childId = r.arr().getJSONObject(0).optInt("id")
            if (childId <= 0) status.text = "Nessun profilo figlio associato a questo account."
            buildTabs()
            render()
        }
    }

    private fun buildTabs() {
        tabsRow.removeAllViews()
        tabsRow.addView(halfButton("✅ Check-in", if (tab == "checkin") "#43A653" else "#B0B0BE") {
            tab = "checkin"; buildTabs(); render()
        })
        tabsRow.addView(halfButton("🚨 SOS", if (tab == "sos") "#C62828" else "#B0B0BE") {
            tab = "sos"; buildTabs(); render()
        })
        tabsRow.addView(halfButton("📇 Contatti", if (tab == "contacts") "#3F51B5" else "#B0B0BE") {
            tab = "contacts"; buildTabs(); render()
        })
    }

    private fun render() {
        contentBox.removeAllViews()
        if (childId <= 0) return
        when (tab) {
            "sos" -> renderSos()
            "contacts" -> renderContacts()
            else -> renderCheckIn()
        }
    }

    private fun renderCheckIn() {
        contentBox.addView(UiKit.section(this, "Invia check-in"))
        contentBox.addView(UiKit.card(this, messageInput,
            TextView(this).apply {
                text = "Il messaggio e, se hai già attivo il GPS condiviso, l'ultima posizione nota vengono inviati ai genitori."
                textSize = 11f; setTextColor(Color.parseColor(UiKit.TEXT_DIM))
            }))
        contentBox.addView(UiKit.button(this, "✅ Sono al sicuro — invia check-in", "#43A653") { sendCheckIn() })
        contentBox.addView(UiKit.section(this, "Ultimi check-in"))
        doAsync({ ApiClient.get(this, "/safety/check-ins?limit=10") }) { r ->
            if (!r.ok) { contentBox.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) {
                contentBox.addView(UiKit.card(this, TextView(this).apply {
                    text = "Non hai ancora inviato check-in."; textSize = 13f
                    setTextColor(Color.parseColor(UiKit.TEXT_DIM))
                }))
                return@doAsync
            }
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val lbl = if (o.optString("status") == "acknowledged") "✅ Confermato" else "Inviato"
                contentBox.addView(UiKit.card(this,
                    UiKit.row(this, fmtTime(o.optString("created_at")), lbl),
                    UiKit.row(this, "Messaggio", o.optString("message").ifBlank { "Sono al sicuro" })))
            }
        }
    }

    private fun sendCheckIn() {
        val p = JSONObject().put("child_id", childId)
            .put("message", messageInput.text.toString().trim())
            .put("include_location", true)
        doAsync({ ApiClient.postJson(this, "/safety/check-in", p) }) { r ->
            if (!r.ok) { toast(r.message()); return@doAsync }
            messageInput.setText("")
            val loc = if (r.json().optBoolean("location_included")) " con posizione condivisa" else ""
            toast("Check-in inviato ai genitori$loc")
            renderCheckIn()
        }
    }

    private fun renderSos() {
        contentBox.addView(UiKit.section(this, "Allarme SOS"))
        contentBox.addView(UiKit.card(this, messageInput,
            TextView(this).apply {
                text = "L'SOS avvisa subito tutti i genitori con una notifica prioritaria e l'ultima posizione GPS se è già condivisa. Non compone numeri automaticamente."
                textSize = 12f; setTextColor(Color.parseColor(UiKit.TEXT_DIM))
            }))
        contentBox.addView(UiKit.button(this, "🚨 Invia SOS ai genitori", "#C62828") { confirmSos() })
        contentBox.addView(UiKit.section(this, "Stato degli allarmi"))
        contentBox.addView(UiKit.button(this, "🔄 Aggiorna stato", "#455A64") { renderSos() })
        doAsync({ ApiClient.get(this, "/safety/sos?limit=5") }) { r ->
            if (!r.ok) { contentBox.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) {
                contentBox.addView(UiKit.card(this, TextView(this).apply {
                    text = "Nessun allarme SOS inviato."; textSize = 13f
                    setTextColor(Color.parseColor(UiKit.TEXT_DIM))
                }))
                return@doAsync
            }
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val st = when (o.optString("status")) {
                    "active" -> "🚨 In attesa di presa in carico"
                    "acknowledged" -> "👤 Preso in carico da un genitore"
                    else -> "✅ Risolto"
                }
                contentBox.addView(UiKit.card(this,
                    UiKit.row(this, fmtTime(o.optString("created_at")), st),
                    UiKit.row(this, "Messaggio", o.optString("message").ifBlank { "Richiesta di aiuto" })))
            }
        }
    }

    private fun confirmSos() {
        AlertDialog.Builder(this)
            .setTitle("Inviare un allarme SOS?")
            .setMessage("I genitori riceveranno subito una notifica prioritaria con il tuo messaggio e, se condivisa, l'ultima posizione nota.")
            .setNegativeButton("Annulla", null)
            .setPositiveButton("Sì, invia SOS") { _, _ -> sendSos() }
            .show()
    }

    private fun sendSos() {
        val p = JSONObject().put("child_id", childId)
            .put("message", messageInput.text.toString().trim())
            .put("include_location", true)
        doAsync({ ApiClient.postJson(this, "/safety/sos", p) }) { r ->
            if (!r.ok) { toast(r.message()); return@doAsync }
            messageInput.setText("")
            toast("SOS inviato: i genitori sono stati avvisati")
            renderSos()
        }
    }

    private fun renderContacts() {
        contentBox.addView(UiKit.section(this, "Contatti emergenza"))
        contentBox.addView(UiKit.card(this, TextView(this).apply {
            text = "Tocca \"Apri dialer\" per comporre il numero: l'app non effettua chiamate in automatico."
            textSize = 12f; setTextColor(Color.parseColor(UiKit.TEXT_DIM))
        }))
        doAsync({ ApiClient.get(this, "/safety/contacts") }) { r ->
            if (!r.ok) { contentBox.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) {
                contentBox.addView(UiKit.card(this, TextView(this).apply {
                    text = "Nessun contatto configurato dal genitore."; textSize = 13f
                    setTextColor(Color.parseColor(UiKit.TEXT_DIM))
                }))
                return@doAsync
            }
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                box.addView(UiKit.row(this, o.optString("name"), o.optString("phone")))
                val rel = o.optString("relation")
                if (rel.isNotBlank()) box.addView(UiKit.row(this, "Relazione", rel))
                val notes = o.optString("notes")
                if (notes.isNotBlank()) box.addView(UiKit.row(this, "Note", notes))
                box.addView(UiKit.button(this, "📞 Apri dialer", "#1565C0") {
                    try {
                        val phone = o.optString("phone")
                        startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")))
                    } catch (_: Exception) {
                        toast("Nessuna app telefonica disponibile")
                    }
                })
                contentBox.addView(UiKit.card(this, box))
            }
        }
    }

    private fun fmtTime(iso: String?): String {
        if (iso.isNullOrBlank()) return "—"
        return try {
            val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
            val d = f.parse(iso.substring(0, minOf(19, iso.length))) ?: return iso
            SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.ITALY).format(d)
        } catch (_: Exception) { iso }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun halfButton(label: String, color: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 12f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(Color.parseColor(color)) }
        setPadding(dp(8), dp(12), dp(8), dp(12))
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(4); rightMargin = dp(4); bottomMargin = dp(8) }
        isClickable = true; isFocusable = true; setOnClickListener { onClick() }
    }
}
