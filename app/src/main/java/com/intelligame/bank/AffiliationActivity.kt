package com.intelligame.bank

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray

/** Area affiliazione: codice personale, link di invito, conteggi e storico. */
class AffiliationActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"

    private lateinit var codeView: TextView
    private lateinit var infoBox: LinearLayout
    private lateinit var historyBox: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.title(this, "Affiliazione", "🤝"))
        root.addView(UiKit.subtitle(this,
            "Codice personale per invitare un nuovo utente e ricevere 20 MVC."))
        val codeCard = UiKit.card(this)
        codeView = TextView(this).apply {
            text = "Caricamento..."; textSize = 14f; setTextColor(Color.parseColor("#303047"))
        }
        codeCard.addView(codeView)
        root.addView(codeCard)
        val info = UiKit.card(this)
        info.addView(TextView(this).apply {
            text = "Caricamento..."; textSize = 13f; setTextColor(Color.parseColor("#303047"))
        })
        infoBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.section(this, "Contenuti"))
        root.addView(info)
        val history = UiKit.card(this)
        history.addView(TextView(this).apply {
            text = "Caricamento..."; textSize = 13f; setTextColor(Color.parseColor("#303047"))
        })
        historyBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.section(this, "Storico reward"))
        root.addView(history)
        setContentView(UiKit.scroll(this, root))

        val path = if (SessionManager.isAdmin()) "/affiliation/admin" else "/affiliation"
        doAsync({ ApiClient.get(this, path) }) { r ->
            if (!r.ok) {
                info.addView(UiKit.row(this, "Errore", r.message()))
                history.addView(UiKit.row(this, "Errore", r.message()))
                return@doAsync
            }
            val j = r.json()
            val isAdmin = SessionManager.isAdmin()
            if (isAdmin) {
                codeView.text = "Vista admin: utenti invitati e operazioni di affiliazione"
                info.removeAllViews()
                info.addView(UiKit.row(this, "Totale Mevacoin distribuiti",
                    "${j.optInt("total_distributed_mvc", 0)} MVC"))
                val people = j.optJSONArray("people") ?: JSONArray()
                for (i in 0 until people.length()) {
                    val x = people.getJSONObject(i)
                    info.addView(UiKit.row(this, "👤 ${x.optString("name", "-")}",
                        "reefer: ${x.optString("referrer_name", "-")}"))
                }
                val ops = j.optJSONArray("operations") ?: JSONArray()
                for (i in 0 until ops.length()) {
                    val x = ops.getJSONObject(i)
                    history.addView(UiKit.row(this, "🎁 ${x.optString("reason", "-")}",
                        "${x.optInt("amount_cents", 0)} MVC · ${x.optString("date", "")}"))
                }
            } else {
                codeView.text = j.optString("code", "-")
                info.removeAllViews()
                info.addView(UiKit.row(this, "Totale persone invitate", "${j.optInt("total_invited", 0)}"))
                info.addView(UiKit.row(this, "Registrazioni completate", "${j.optInt("total_completed", 0)}"))
                info.addView(UiKit.row(this, "Totali Mevacoin guadagnati", "${j.optInt("total_mvc_earned", 0)} MVC"))
                val h = j.optJSONArray("history") ?: JSONArray()
                if (h.length() == 0) history.addView(UiKit.row(this, "Storico", "Nessuna"))
                for (i in 0 until h.length()) {
                    val x = h.getJSONObject(i)
                    history.addView(UiKit.row(this, x.optString("reason", "-"),
                        "${x.optInt("amount_cents", 0)} MVC · ${x.optString("date", "")}"))
                }
            }
            if (!isAdmin) {
                root.addView(UiKit.button(this, "📋 Copia codice", "#00897B") {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("Codice", codeView.text.toString()))
                    Toast.makeText(this, "Codice copiato", Toast.LENGTH_SHORT).show()
                })
                root.addView(UiKit.button(this, "🔗 Condividi invito", "#00897B") {
                    val code = codeView.text.toString()
                    val link = "https://myfamilybank.app/invite?code=$code"
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, "Registrati con il codice affiliato: $code\nLink: $link")
                    }
                    startActivity(intent)
                })
            }
        }
    }
}
