package com.intelligame.bank

import android.graphics.Color
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.concurrent.thread
import kotlin.math.abs

class MovementsActivity : BaseNavActivity() {
    override fun activeTab() = "Movimenti"
    private lateinit var list: LinearLayout
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply { setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize = 12f }
        list.addView(UiKit.title(this, "Storico movimenti", "📈"))
        list.addView(UiKit.subtitle(this, "Registro transazioni della famiglia"))
        list.addView(status)
        setContentView(UiKit.scroll(this, list))
        load()
    }

    private fun load() {
        status.text = "Caricamento..."
        thread {
            val r = ApiClient.get(this, "/transactions?limit=200")
            runOnUiThread {
                while (list.childCount > 3) list.removeViewAt(3)
                if (!r.ok) { status.text = "Errore: ${r.message()}"; return@runOnUiThread }
                val arr = r.arr()
                status.text = if (arr.length() == 0) "Nessun movimento registrato." else "${arr.length()} movimenti"
                for (i in 0 until arr.length()) {
                    val m = arr.getJSONObject(i)
                    val amt = m.optInt("amount_cents", 0)
                    val sign = if (amt >= 0) "+" else "-"
                    val color = if (amt >= 0) "#00C853" else "#FF5252"
                    val card = UiKit.card(this,
                        UiKit.row(this, m.optString("reason", "Movimento"), "$sign${SessionManager.fmtAmount(abs(amt))}"),
                        UiKit.row(this, "Tipo", m.optString("kind", "")),
                        UiKit.row(this, "Data", m.optString("date", ""))
                    )
                    // tint the amount row
                    (card.getChildAt(0) as? LinearLayout)?.let { row ->
                        (row.getChildAt(1) as? TextView)?.setTextColor(Color.parseColor(color))
                    }
                    list.addView(card)
                }
            }
        }
    }
}
