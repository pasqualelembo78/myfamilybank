package com.intelligame.bank

import android.graphics.Color
import android.os.Bundle
import android.widget.*
import org.json.JSONObject
import kotlin.concurrent.thread

class RewardsActivity : BaseNavActivity() {
    override fun activeTab() = "Premi"
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private val members = mutableListOf<JSONObject>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply { setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize = 12f }
        val admin = SessionManager.isAdmin()
        list.addView(UiKit.title(this, if (admin) "Catalogo premi" else "Premi", "🎁"))
        list.addView(UiKit.subtitle(this, if (admin) "Crea e gestisci i premi della famiglia" else "Scegli un premio da richiedere"))
        list.addView(status)
        if (admin) list.addView(UiKit.button(this, "➕ Nuovo premio", "#6A1B9A") { showCreate() })
        setContentView(UiKit.scroll(this, list))
        load()
    }

    private fun load() {
        status.text = "Caricamento..."
        thread {
            val rr = ApiClient.get(this, "/rewards")
            val mr = if (SessionManager.isAdmin()) ApiClient.get(this, "/family/members") else null
            runOnUiThread {
                while (list.childCount > (if (SessionManager.isAdmin()) 4 else 3)) list.removeViewAt(if (SessionManager.isAdmin()) 4 else 3)
                if (mr != null && mr.ok) { members.clear(); val a = mr.arr(); for (i in 0 until a.length()) members.add(a.getJSONObject(i)) }
                if (!rr.ok) { status.text = "Errore: ${rr.message()}"; return@runOnUiThread }
                val arr = rr.arr()
                status.text = if (arr.length() == 0) "Nessun premio disponibile." else "${arr.length()} premi"
                for (i in 0 until arr.length()) {
                    val r = arr.getJSONObject(i)
                    val card = UiKit.card(this,
                        UiKit.row(this, "🎁 ${r.optString("name")}", SessionManager.fmtEuro(r.optInt("price_cents", 0))),
                        UiKit.row(this, "Descrizione", r.optString("description", "-")),
                        UiKit.row(this, "Disponibilità", r.optInt("available", 0).toString())
                    )
                    if (!SessionManager.isAdmin()) {
                        card.addView(UiKit.button(this, "Richiedi premio", "#6A1B9A") { requestReward(r.optInt("id")) })
                    }
                    list.addView(card)
                }
            }
        }
    }

    private fun showCreate() {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val name = EditText(this).apply { hint = "Nome premio" }
        val desc = EditText(this).apply { hint = "Descrizione" }
        val price = EditText(this).apply { hint = "Prezzo euro (es. 5.00)"; inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL }
        val avail = EditText(this).apply { hint = "Disponibilità (numero)"; inputType = android.text.InputType.TYPE_CLASS_NUMBER; setText("10") }
        layout.addView(name); layout.addView(desc); layout.addView(price); layout.addView(avail)
        android.app.AlertDialog.Builder(this).setTitle("Nuovo premio").setView(layout)
            .setPositiveButton("Crea") { _, _ ->
                val eur = price.text.toString().replace(",", ".").toDoubleOrNull()
                if (name.text.isBlank() || eur == null || eur <= 0) { toast("Nome e prezzo validi obbligatori"); return@setPositiveButton }
                val p = JSONObject().put("name", name.text.toString().trim()).put("description", desc.text.toString().trim())
                    .put("price_eur", eur).put("available", avail.text.toString().toIntOrNull() ?: 1)
                doAsync({ ApiClient.postJson(this, "/rewards", p) }) { r ->
                    toast(if (r.ok) "Premio creato" else r.message()); if (r.ok) load()
                }
            }.setNegativeButton("Annulla", null).show()
    }

    private fun requestReward(rewardId: Int) {
        doAsync({ ApiClient.postForm(this, "/redemptions", mapOf("reward_id" to rewardId.toString())) }) { r ->
            runOnUiThread { toast(if (r.ok) "Richiesta premio inviata" else r.message()) }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
