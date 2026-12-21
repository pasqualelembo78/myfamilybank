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
    private var headerViews = 0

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
        headerViews = list.childCount
        setContentView(UiKit.scroll(this, list))
        load()
    }

    private fun load() {
        status.text = "Caricamento..."
        thread {
            val gr = ApiClient.get(this, "/savings-goals")
            val mr = if (SessionManager.isAdmin()) ApiClient.get(this, "/family/members") else ApiClient.get(this, "/wallets")
            runOnUiThread {
                while (list.childCount > headerViews) list.removeViewAt(headerViews)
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
                val balInfo = (status.tag as? Int)?.let { " · saldo ${SessionManager.fmtAmount(it)}" } ?: ""
                status.text = if (arr.length() == 0) "Nessun obiettivo. Creane uno!" + balInfo else "${arr.length()} obiettivi" + balInfo
                for (i in 0 until arr.length()) {
                    val g = arr.getJSONObject(i)
                    val pct = g.optInt("percent", 0)
                    val card = UiKit.card(this,
                        UiKit.row(this, "🎯 ${g.optString("name")}", "$pct%"),
                        UiKit.row(this, "Raggiunto", "${SessionManager.fmtAmount(g.optInt("current_cents",0))} / ${SessionManager.fmtAmount(g.optInt("target_cents",0))}")
                    )
                    val barBg = FrameLayout(this).apply {
                        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(10)).apply { topMargin = dp(8) }
                        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(5).toFloat(); setColor(Color.parseColor("#E8DFF2")) }
                    }
                    val fill = android.view.View(this).apply {
                        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(5).toFloat(); setColor(Color.parseColor(UiKit.GREEN)) }
                    }
                    barBg.post { val w = (barBg.width * pct / 100); fill.layoutParams = FrameLayout.LayoutParams(if (w>0) w else 1, FrameLayout.LayoutParams.MATCH_PARENT); barBg.addView(fill) }
                    card.addView(barBg)
                    val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    actions.addView(smallBtn("✏️ Modifica") { showEdit(g) })
                    actions.addView(smallBtn("🗑️ Elimina") { confirmDeleteGoal(g.optInt("id"), g.optString("name")) })
                    card.addView(actions)
                    list.addView(card)
                }
            }
        }
    }

    private fun smallBtn(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 11f; setTextColor(Color.WHITE)
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(Color.parseColor("#55B7B0")) }
        setPadding(dp(8), dp(8), dp(8), dp(8))
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f); lp.marginEnd = dp(4)
        layoutParams = lp; isClickable = true; setOnClickListener { onClick() }
    }

    private fun showCreate() = showGoalDialog(null)

    private fun showEdit(g: JSONObject) = showGoalDialog(g)

    private fun showGoalDialog(g: JSONObject?) {
        val editing = g != null
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val name = EditText(this).apply { hint = "Nome obiettivo (es. Gioco nuovo)"; if (g != null) setText(g.optString("name")) }
        // L'utente puo' scegliere l'unita' del traguardo: MVC oppure EUR.
        var unit = "MVC"
        val units = arrayOf("MVC", "EUR")
        val unitSpinner = Spinner(this)
        unitSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, units)
        unitSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) { unit = units[pos] }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        val unitLabel = TextView(this).apply { text = "Misura"; setTextColor(Color.parseColor(UiKit.TEXT_DIM)) }
        layout.addView(name); layout.addView(unitLabel); layout.addView(unitSpinner)
        val target = EditText(this).apply {
            hint = if (unit == "MVC") "Obiettivo MVC (es. 3000)" else "Obiettivo EUR (es. 30)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            if (g != null) setText(g.optInt("target_cents", 0).toString())
        }
        layout.addView(target)

        var selectedChildId = if (editing) g!!.optInt("child_id", 0) else SessionManager.childId(this)
        if (SessionManager.isAdmin() && members.isNotEmpty()) {
            val names = members.map { it.optString("name") }.toTypedArray()
            val spinner = Spinner(this)
            spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, names)
            spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) { selectedChildId = members[pos].optInt("id") }
                override fun onNothingSelected(p: AdapterView<*>?) {}
            }
            val initial = members.indexOfFirst { it.optInt("id") == selectedChildId }
            if (initial >= 0) spinner.setSelection(initial)
            layout.addView(TextView(this).apply { text = "Per:" }); layout.addView(spinner)
        } else if (!SessionManager.isAdmin() && selectedChildId <= 0) {
            status.text = "Profilo figlio non collegato. Esci e rientra."
            Toast.makeText(this, "Profilo figlio non collegato", Toast.LENGTH_SHORT).show()
            return
        }

        android.app.AlertDialog.Builder(this)
            .setTitle(if (editing) "Modifica obiettivo" else "Nuovo obiettivo")
            .setView(layout)
            .setPositiveButton(if (editing) "Salva" else "Crea") { _, _ ->
                val raw = target.text.toString().trim()
                val mvc = if (unit == "MVC") raw.toIntOrNull() else null
                val eur = if (unit == "EUR") raw.toFloatOrNull() else null
                if (name.text.isBlank() || (mvc == null && eur == null) || (mvc != null && mvc <= 0) || (eur != null && eur <= 0)) { toast("Dati non validi"); return@setPositiveButton }
                if (selectedChildId <= 0) { toast("Nessun profilo figlio selezionato"); return@setPositiveButton }
                val p = JSONObject().put("name", name.text.toString().trim())
                if (mvc != null) p.put("target_mvc", mvc) else p.put("target_eur", eur)
                if (SessionManager.isAdmin()) p.put("child_id", selectedChildId)
                if (editing) {
                    doAsync({ ApiClient.patchJson(this, "/savings-goals/${g!!.optInt("id")}", p) }) { r ->
                        runOnUiThread { toast(if (r.ok) "Obiettivo aggiornato" else r.message()); if (r.ok) load() }
                    }
                } else {
                    p.put("child_id", selectedChildId)
                    doAsync({ ApiClient.postJson(this, "/savings-goals", p) }) { r ->
                        runOnUiThread { toast(if (r.ok) "Obiettivo creato" else r.message()); if (r.ok) load() }
                    }
                }
            }.setNegativeButton("Annulla", null).show()
    }

    private fun confirmDeleteGoal(id: Int, name: String) {
        android.app.AlertDialog.Builder(this)
            .setTitle("Elimina $name?")
            .setMessage("L'obiettivo verrà rimosso. Il saldo del portafoglio non cambia.")
            .setPositiveButton("Elimina") { _, _ ->
                doAsync({ ApiClient.delete(this, "/savings-goals/$id") }) { r ->
                    toast(if (r.ok) "Obiettivo eliminato" else r.message()); if (r.ok) load()
                }
            }
            .setNegativeButton("Annulla", null).show()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
