package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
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
    }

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
