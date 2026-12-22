package com.intelligame.bank

import android.graphics.Color
import android.os.Bundle
import android.widget.*
import org.json.JSONObject

/**
 * Schermata Admin: elenca le richieste di pagamento in negozi convenzionati
 * e permette di approvare o rifiutare.
 */
class PartnerPaymentAdminActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"

    private lateinit var listBox: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        if (!SessionManager.isAdmin()) { finish(); return }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.title(this, "Pagamenti in negozi", "🏪"))
        root.addView(UiKit.subtitle(this, "Approvazioni delle richieste di spesa nei negozi convenzionati."))
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(listBox)
        setContentView(UiKit.scroll(this, root))
        refresh()
    }

    private fun refresh() {
        listBox.removeAllViews()
        doAsync({ ApiClient.get(this, "/partner-payments?limit=50") }) { r ->
            if (!r.ok) {
                listBox.addView(UiKit.row(this, "Errore", r.message())); return@doAsync
            }
            val a = r.arr()
            if (a.length() == 0) {
                listBox.addView(UiKit.row(this, "Richieste", "Nessuna"))
                return@doAsync
            }
            for (i in 0 until a.length()) addCard(a.getJSONObject(i))
        }
    }

    private fun addCard(o: JSONObject) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(UiKit.row(this, "Pagamento in ${o.optString("partner_name", "negozio")}",
            if (o.optString("status") == "pending") "⏳ In attesa" else "✅ ${o.optString("status")}"))
        box.addView(UiKit.row(this, "Figlio", o.optString("child_name", "?")))
        box.addView(UiKit.row(this, "Importo", "${o.optString("amount_mvc")} MVC"))
        box.addView(UiKit.row(this, "Richiesta", o.optString("date")))
        val id = o.optInt("id")
        if (o.optString("status") == "pending") {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(actionButton("Approvare", "#2E7D32") {
                doAsync({ ApiClient.postJson(this, "/admin/partner-payments/$id/approve", JSONObject()) }) { rr ->
                    toast(if (rr.ok) "Approvato" else rr.message())
                    refresh()
                }
            })
            row.addView(actionButton("Rifiuta", "#C62828") {
                doAsync({ ApiClient.postJson(this, "/admin/partner-payments/$id/reject", JSONObject()) }) { rr ->
                    toast(if (rr.ok) "Rifiutato" else rr.message())
                    refresh()
                }
            })
            box.addView(row)
        }
        listBox.addView(UiKit.card(this, box))
    }

    private fun actionButton(label: String, color: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 12f; gravity = android.view.Gravity.CENTER; setTextColor(Color.WHITE)
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(Color.parseColor(color)) }
        setPadding(dp(8), dp(12), dp(8), dp(12))
        layoutParams = android.widget.LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(4); rightMargin = dp(4); topMargin = dp(6) }
        isClickable = true; isFocusable = true; setOnClickListener { onClick() }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
