package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject

class CallRequestActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"
    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private var box: LinearLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply { setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize = 12f }
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.title(this, "Richieste verifica", "📞"))
        root.addView(UiKit.subtitle(this, "Consenso dato una volta sul dispositivo User: le verifiche partono senza nuova conferma. Puoi sempre terminare la sessione."))
        root.addView(status)
        root.addView(box!!)
        root.addView(UiKit.button(this, "Aggiorna", "#455A64") { load() })
        setContentView(UiKit.scroll(this, root))
        load()
        handleCallTypeExtra()
    }

    /** Apre direttamente il flusso di avvio chiamata quando si arriva dalle voci "Chiamate audio/Video/Ascolto". */
    private fun handleCallTypeExtra() {
        val type = intent.getStringExtra("call_type") ?: return
        if (type !in setOf("audio", "video", "ambient")) return
        doAsync({ ApiClient.get(this, "/family/members") }) { r ->
            if (!r.ok) { toast(r.message()); return@doAsync }
            val arr = r.arr()
            val candidates = (0 until arr.length()).map { arr.getJSONObject(it) }
            val requested = intent.getIntExtra("child_id", 0)
            val target = candidates.firstOrNull { it.optInt("id") == requested } ?: candidates.firstOrNull()
            if (target == null) { toast("Nessun figlio associato"); return@doAsync }
            if (candidates.size > 1 && requested == 0) {
                android.app.AlertDialog.Builder(this).setTitle("Scegli il figlio")
                    .setItems(candidates.map { it.optString("name", "Figlio") }.toTypedArray()) { _, i ->
                        startCall(type, candidates[i])
                    }.setNegativeButton("Annulla", null).show()
            } else {
                startCall(type, target)
            }
        }
    }

    private fun startCall(type: String, child: JSONObject) {
        val cid = child.optInt("id")
        doAsync({ ApiClient.get(this, "/calls/consent?child_id=$cid") }) { cr ->
            val consent = if (cr.ok) cr.json() else JSONObject()
            val consentOk = consent.optBoolean("enabled", false) && consent.optBoolean("permissions_granted", false) &&
                when (type) {
                    "video" -> consent.optBoolean("video", false)
                    "ambient" -> consent.optBoolean("ambient", false)
                    else -> consent.optBoolean("audio", false)
                }
            val p = JSONObject().put("child_id", cid).put("type", type)
                .put("reason", if (consentOk) "Verifica genitoriale" else "Richiesta di verifica")
                .put("max_minutes", 5)
            doAsync({ ApiClient.postJson(this, "/calls/request", p) }) callPost@{ r ->
                if (!r.ok) { toast(r.message()); load(); return@callPost }
                val o = r.json()
                toast(if (o.optString("status") == "accepted") "Verifica avviata (consenso già attivo)" else "Richiesta inviata")
                startActivity(Intent(this, CallSessionActivity::class.java)
                    .putExtra("call_id", o.optInt("id"))
                    .putExtra("call_type", type)
                    .putExtra("max_seconds", o.optInt("max_seconds", 300))
                    .putExtra("child_name", child.optString("name", "Figlio")))
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onResume() {
        super.onResume()
        if (SessionManager.isLoggedIn(this)) load()
    }

    private fun load() {
        status.text = "Caricamento..."
        doAsync({ ApiClient.get(this, "/calls") }) { r ->
            box?.removeAllViews()
            if (!r.ok) {
                status.text = r.message()
                return@doAsync
            }
            val arr = r.arr()
            status.text = "${arr.length()} richieste"
            if (arr.length() == 0) {
                box?.addView(UiKit.row(this, "Nessuna richiesta", ""))
                return@doAsync
            }
            for (i in 0 until arr.length()) {
                val c = arr.getJSONObject(i)
                val card = UiKit.card(this,
                    UiKit.row(this, when (c.optString("type")) { "video" -> "📹 Video"; "ambient" -> "👂 Ascolto ambientale"; else -> "🎙️ Audio" }, c.optString("status")),
                    UiKit.row(this, "Figlio", c.optString("child_name", "-")),
                    UiKit.row(this, "Motivo", c.optString("reason", "-")),
                    UiKit.row(this, "Richiesta da", c.optString("requested_by_name", "-")),
                    UiKit.row(this, "Durata max", "${c.optInt("max_seconds", 300) / 60} min")
                )
                val st = c.optString("status")
                if (st in listOf("pending", "accepted")) {
                    card.addView(halfButton("Apri sessione", "#1565C0") { openCall(c) })
                    if (SessionManager.isAdmin()) {
                        card.addView(halfButton(if (st == "pending") "Annulla" else "Termina", "#C62828") {
                            respond(c.optInt("id"), if (st == "pending") "cancel" else "end")
                        })
                    } else {
                        if (st == "pending") card.addView(halfButton("Rifiuta", "#C62828") { respond(c.optInt("id"), "reject") })
                        card.addView(halfButton("Termina", "#C62828") { respond(c.optInt("id"), "end") })
                    }
                }
                box?.addView(card)
            }
        }
    }

    private fun openCall(c: JSONObject) {
        startActivity(Intent(this, CallSessionActivity::class.java)
            .putExtra("call_id", c.optInt("id"))
            .putExtra("call_type", c.optString("type"))
            .putExtra("max_seconds", c.optInt("max_seconds", 300))
            .putExtra("child_name", c.optString("child_name", "il figlio")))
    }

    private fun respond(callId: Int, action: String) {
        doAsync({ ApiClient.postJson(this, "/calls/$callId/respond", JSONObject().put("action", action)) }) { r ->
            if (!r.ok) android.widget.Toast.makeText(this, r.message(), android.widget.Toast.LENGTH_LONG).show()
            load()
        }
    }

    private fun halfButton(label: String, color: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 12f
        gravity = Gravity.CENTER
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(Color.parseColor(color)) }
        setPadding(dp(8), dp(12), dp(8), dp(12))
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }
}
