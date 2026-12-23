package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import kotlin.concurrent.thread

class AccountsActivity : BaseNavActivity() {
    override fun activeTab() = "Conti"
    private lateinit var container: LinearLayout
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        container = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply { setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize = 12f }
        container.addView(UiKit.title(this, if (SessionManager.isAdmin()) "Portafogli" else "Il mio portafoglio", "💳"))
        container.addView(UiKit.subtitle(this, "Saldo reale dal backend famiglia"))
        container.addView(status)
        setContentView(UiKit.scroll(this, container))
        load()
    }

    private fun load() {
        status.text = "Caricamento..."
        thread {
            val wr = ApiClient.get(this, "/wallets")
            val mr = ApiClient.get(this, "/transactions?limit=10")
            val fr = if (SessionManager.isAdmin()) ApiClient.get(this, "/family/members") else null
            runOnUiThread {
                if (!wr.ok) { status.text = "Errore: ${wr.message()}"; return@runOnUiThread }
                status.text = ""
                // remove old cards except first 3 views
                while (container.childCount > 3) container.removeViewAt(3)
                val members = mutableMapOf<Int, String>()
                if (fr != null && fr.ok) {
                    val a = fr.arr(); for (i in 0 until a.length()) { val o=a.getJSONObject(i); members[o.optInt("id")] = o.optString("name") }
                }
                val arr = wr.arr()
                for (i in 0 until arr.length()) {
                    val w = arr.getJSONObject(i)
                    val childId = w.optInt("child_id")
                    val name = members[childId] ?: SessionManager.userName(this)
                    val bal = w.optInt("balance_cents", 0)
                    val withh = w.optInt("withholding_cents", 0)
                    val card = UiKit.card(this,
                        UiKit.row(this, "Titolare", name),
                        UiKit.row(this, "Saldo disponibile", SessionManager.fmtAmount(bal)),
                        UiKit.row(this, "Trattenute future", SessionManager.fmtAmount(withh)),
                        UiKit.row(this, "Stato", "Attivo")
                    )
                    if (SessionManager.isAdmin()) {
                        card.addView(UiKit.button(this, "💰 Accredita / Penalità") {
                            startActivity(Intent(this, FamilyActivity::class.java).putExtra("childId", childId))
                        })
                    }
                    container.addView(card)
                }
                container.addView(UiKit.section(this, "Ultimi movimenti"))
                if (mr.ok) {
                    val ma = mr.arr()
                    if (ma.length() == 0) container.addView(UiKit.row(this, "Nessun movimento"))
                    for (i in 0 until minOf(ma.length(), 10)) {
                        val m = ma.getJSONObject(i)
                        val amt = m.optInt("amount_cents", 0)
                        val sign = if (amt >= 0) "+" else "-"
                        container.addView(UiKit.card(this,
                            UiKit.row(this, m.optString("reason", "Movimento"), "$sign${SessionManager.fmtAmount(kotlin.math.abs(amt))}"),
                            UiKit.row(this, "Data", m.optString("date", ""))
                        ))
                    }
                }
                container.addView(UiKit.button(this, "📈 Apri storico completo") {
                    startActivity(Intent(this, MovementsActivity::class.java))
                })
                loadExternalPayments()
            }
        }
    }

    private fun loadExternalPayments() {
        val path = if (SessionManager.isAdmin()) "/admin/payments/external-records?limit=20" else "/payments/external-records?limit=20"
        thread {
            val r = ApiClient.get(this, path)
            runOnUiThread {
                container.addView(UiKit.section(this, "Pagamenti reali ricevuti (dichiarati)"))
                container.addView(TextView(this).apply {
                    text = "Registrazioni manuali del genitore: NON verificate automaticamente e NON muovono i saldi MVC."
                    textSize = 11f; setTextColor(Color.parseColor("#B45309"))
                })
                if (!r.ok) { container.addView(UiKit.row(this, "Errore", r.message())); return@runOnUiThread }
                val a = r.arr()
                if (a.length() == 0) {
                    container.addView(UiKit.row(this, "Nessuna registrazione", ""))
                    return@runOnUiThread
                }
                for (i in 0 until a.length()) {
                    val o = a.getJSONObject(i)
                    val card = UiKit.card(this,
                        UiKit.row(this, "Importo reale", "${o.optString("amount_eur")} EUR"),
                        UiKit.row(this, "Equivalente", "${o.optString("mvc_equivalent")} MVC"),
                        UiKit.row(this, "Stato", "Dichiarato dal genitore · NON verificato"),
                        UiKit.row(this, "Data", o.optString("date", ""))
                    )
                    val ref = o.optString("reference", "")
                    if (ref.isNotEmpty()) card.addView(UiKit.row(this, "Riferimento", ref))
                    val note = o.optString("note", "")
                    if (note.isNotEmpty()) card.addView(UiKit.row(this, "Nota", note))
                    container.addView(card)
                }
            }
        }
    }
}
