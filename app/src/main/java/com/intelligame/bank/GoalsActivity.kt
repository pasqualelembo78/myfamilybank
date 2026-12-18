package com.intelligame.bank

import android.graphics.Color
import android.os.Bundle
import android.widget.*
import org.json.JSONObject
import kotlin.concurrent.thread

class GoalsActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private val members = mutableListOf<JSONObject>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply { setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize = 12f }
        list.addView(UiKit.title(this, "Obiettivi di risparmio", "🎯"))
        list.addView(UiKit.subtitle(this, "Scegli un traguardo (es. bici/gioco) e segui quanto manca: la barra usa il saldo attuale del portafoglio."))
        if (!SessionManager.isAdmin()) {
            list.addView(UiKit.card(this, UiKit.row(this, "Come funziona", "Crea un obiettivo, poi risparmia con attività/premi: quando il saldo raggiunge l'importo, sei al 100%.")))
        }
        list.addView(status)
        list.addView(UiKit.button(this, "➕ Nuovo obiettivo", "#F57C00") { showCreate() })
        setContentView(UiKit.scroll(this, list))
        load()
    }

    private fun load() {
        status.text = "Caricamento..."
        thread {
            val gr = ApiClient.get(this, "/savings-goals")
            val mr = if (SessionManager.isAdmin()) ApiClient.get(this, "/family/members") else ApiClient.get(this, "/wallets")
            runOnUiThread {
                while (list.childCount > (if (SessionManager.isAdmin()) 4 else 5)) list.removeViewAt(if (SessionManager.isAdmin()) 4 else 5)
                if (SessionManager.isAdmin()) {
                    if (mr.ok) { members.clear(); val a = mr.arr(); for (i in 0 until a.length()) members.add(a.getJSONObject(i)) }
                } else {
                    if (mr.ok && mr.arr().length() > 0) {
                        val bal = mr.arr().getJSONObject(0).optInt("balance_cents", 0)
                        status.tag = bal
                    }
                }
                if (!gr.ok) { status.text = "Errore: ${gr.message()}"; return@runOnUiThread }
                val arr = gr.arr()
                val balInfo = (status.tag as? Int)?.let { " · saldo ${SessionManager.fmtEuro(it)}" } ?: ""
                status.text = if (arr.length() == 0) "Nessun obiettivo. Creane uno!" + balInfo else "${arr.length()} obiettivi" + balInfo
                for (i in 0 until arr.length()) {
                    val g = arr.getJSONObject(i)
                    val pct = g.optInt("percent", 0)
                    val card = UiKit.card(this,
                        UiKit.row(this, "🎯 ${g.optString("name")}", "$pct%"),
                        UiKit.row(this, "Raggiunto", "${SessionManager.fmtEuro(g.optInt("current_cents",0))} / ${SessionManager.fmtEuro(g.optInt("target_cents",0))}")
                    )
                    val barBg = FrameLayout(this).apply {
                        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(10)).apply { topMargin = dp(8) }
                        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(5).toFloat(); setColor(Color.parseColor("#2A1A4A")) }
                    }
                    val fill = android.view.View(this).apply {
                        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(5).toFloat(); setColor(Color.parseColor(UiKit.GREEN)) }
                    }
                    barBg.post { val w = (barBg.width * pct / 100); fill.layoutParams = FrameLayout.LayoutParams(if (w>0) w else 1, FrameLayout.LayoutParams.MATCH_PARENT); barBg.addView(fill) }
                    card.addView(barBg)
                    list.addView(card)
                }
            }
        }
    }

    private fun showCreate() {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val name = EditText(this).apply { hint = "Nome obiettivo (es. Gioco nuovo)" }
        val target = EditText(this).apply { hint = "Importo obiettivo euro (es. 30.00)"; inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL }
        layout.addView(name); layout.addView(target)

        var selectedChildId = SessionManager.childId(this)
        if (SessionManager.isAdmin() && members.isNotEmpty()) {
            val names = members.map { it.optString("name") }.toTypedArray()
            val spinner = Spinner(this)
            spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
            spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) { selectedChildId = members[pos].optInt("id") }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
            layout.addView(TextView(this).apply { text = "Per:" }); layout.addView(spinner)
        } else if (!SessionManager.isAdmin() && selectedChildId <= 0) {
            status.text = "Profilo figlio non collegato. Esci e rientra."
            Toast.makeText(this, "Profilo figlio non collegato", Toast.LENGTH_SHORT).show()
            return
        }

        android.app.AlertDialog.Builder(this).setTitle("Nuovo obiettivo").setView(layout)
            .setPositiveButton("Crea") { _, _ ->
                val eur = target.text.toString().replace(",", ".").toDoubleOrNull()
                if (name.text.isBlank() || eur == null || eur <= 0) { toast("Dati non validi"); return@setPositiveButton }
                if (selectedChildId <= 0) { toast("Nessun profilo figlio selezionato"); return@setPositiveButton }
                val p = JSONObject().put("child_id", selectedChildId).put("name", name.text.toString().trim()).put("target_eur", eur)
                doAsync({ ApiClient.postJson(this, "/savings-goals", p) }) { r ->
                    runOnUiThread { toast(if (r.ok) "Obiettivo creato" else r.message()); if (r.ok) load() }
                }
            }.setNegativeButton("Annulla", null).show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
