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
    private var headerViews = 0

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
        headerViews = list.childCount
        setContentView(UiKit.scroll(this, list))
        load()
    }

    private fun load() {
        status.text = "Caricamento..."
        thread {
            val rr = ApiClient.get(this, "/rewards")
            val mr = if (SessionManager.isAdmin()) ApiClient.get(this, "/family/members") else null
            runOnUiThread {
                while (list.childCount > headerViews) list.removeViewAt(headerViews)
                if (mr != null && mr.ok) { members.clear(); val a = mr.arr(); for (i in 0 until a.length()) members.add(a.getJSONObject(i)) }
                if (!rr.ok) { status.text = "Errore: ${rr.message()}"; return@runOnUiThread }
                val arr = rr.arr()
                status.text = if (arr.length() == 0) "Nessun premio disponibile." else "${arr.length()} premi"
                for (i in 0 until arr.length()) {
                    val r = arr.getJSONObject(i)
                    val restrictedTo = r.optInt("allowed_child_id", 0)
                    val card = UiKit.card(this,
                        UiKit.row(this, "🎁 ${r.optString("name")}", SessionManager.fmtAmount(r.optInt("price_cents", 0))),
                        UiKit.row(this, "Descrizione", r.optString("description", "-")),
                        UiKit.row(this, "Disponibilità", r.optInt("available", 0).toString()),
                        UiKit.row(this, "Visibile a", if (restrictedTo == 0) "Tutti i figli" else members.firstOrNull { it.optInt("id") == restrictedTo }?.optString("name") ?: "Figlio #$restrictedTo")
                    )
                    if (SessionManager.isAdmin()) {
                        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                        actions.addView(smallBtn("✏️ Modifica") { showEdit(r) })
                        actions.addView(smallBtn("🗑️ Elimina") { confirmDeleteReward(r.optInt("id"), r.optString("name")) })
                        card.addView(actions)
                    } else {
                        card.addView(UiKit.button(this, "Richiedi premio", "#6A1B9A") { requestReward(r.optInt("id")) })
                    }
                    list.addView(card)
                }
            }
        }
    }

    private fun smallBtn(label: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 11f; setTextColor(Color.WHITE)
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(Color.parseColor("#332255")) }
        setPadding(dp(8), dp(8), dp(8), dp(8))
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f); lp.marginEnd = dp(4)
        layoutParams = lp; isClickable = true; setOnClickListener { onClick() }
    }

    private fun showCreate() = showRewardDialog(null)

    private fun showEdit(r: JSONObject) = showRewardDialog(r)

    private fun showRewardDialog(r: JSONObject?) {
        val editing = r != null
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val name = EditText(this).apply { hint = "Nome premio"; if (r != null) setText(r.optString("name")) }
        val desc = EditText(this).apply { hint = "Descrizione"; if (r != null) setText(r.optString("description")) }
        val price = EditText(this).apply {
            hint = "Prezzo MVC (es. 500)"; inputType = android.text.InputType.TYPE_CLASS_NUMBER
            if (r != null) setText(r.optInt("price_cents", 0).toString())
        }
        val avail = EditText(this).apply {
            hint = "Disponibilità (numero)"; inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(r?.optInt("available", 1)?.toString() ?: "10")
        }
        layout.addView(name); layout.addView(desc); layout.addView(price); layout.addView(avail)

        val labels = mutableListOf("Tutti i figli")
        labels.addAll(members.map { it.optString("name") })
        val childSpinner = Spinner(this)
        childSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, labels)
        if (r != null) {
            val restricted = r.optInt("allowed_child_id", 0)
            val idx = members.indexOfFirst { it.optInt("id") == restricted }
            childSpinner.setSelection(if (idx >= 0) idx + 1 else 0)
        }
        layout.addView(TextView(this).apply { text = "Visibile a"; setPadding(0, dp(8), 0, dp(2)) })
        layout.addView(childSpinner)

        android.app.AlertDialog.Builder(this)
            .setTitle(if (editing) "Modifica premio" else "Nuovo premio")
            .setView(layout)
            .setPositiveButton(if (editing) "Salva" else "Crea") { _, _ ->
                val mvc = price.text.toString().toIntOrNull()
                if (name.text.isBlank() || mvc == null || mvc <= 0) { toast("Nome e prezzo validi obbligatori"); return@setPositiveButton }
                val allowedId = if (childSpinner.selectedItemPosition > 0) members[childSpinner.selectedItemPosition - 1].optInt("id") else null
                val p = JSONObject().put("name", name.text.toString().trim()).put("description", desc.text.toString().trim())
                    .put("price_mvc", mvc).put("available", avail.text.toString().toIntOrNull() ?: 1)
                if (editing) {
                    p.put("allowed_child_id_present", true)
                    if (allowedId != null) p.put("allowed_child_id", allowedId)
                } else if (allowedId != null) {
                    p.put("allowed_child_id", allowedId)
                }
                if (editing) {
                    doAsync({ ApiClient.patchJson(this, "/admin/rewards/${r!!.optInt("id")}", p) }) { res ->
                        toast(if (res.ok) "Premio aggiornato" else res.message()); if (res.ok) load()
                    }
                } else {
                    doAsync({ ApiClient.postJson(this, "/rewards", p) }) { res ->
                        toast(if (res.ok) "Premio creato" else res.message()); if (res.ok) load()
                    }
                }
            }.setNegativeButton("Annulla", null).show()
    }

    private fun confirmDeleteReward(id: Int, name: String) {
        android.app.AlertDialog.Builder(this)
            .setTitle("Elimina $name?")
            .setMessage("Il premio non sarà più visibile. Lo storico delle richieste già inviate viene mantenuto.")
            .setPositiveButton("Elimina") { _, _ ->
                doAsync({ ApiClient.delete(this, "/admin/rewards/$id") }) { r ->
                    toast(if (r.ok) "Premio eliminato" else r.message()); if (r.ok) load()
                }
            }
            .setNegativeButton("Annulla", null).show()
    }

    private fun requestReward(rewardId: Int) {
        // "Riscatto di una ricompensa": la richiesta viene inviata
        // solo dopo il premio AdMob confermato da Google.
        AdMobManager.showRewarded(this, this, {
            doAsync({ ApiClient.postForm(this, "/redemptions", mapOf("reward_id" to rewardId.toString())) }) { r ->
                runOnUiThread { toast(if (r.ok) "Richiesta premio inviata" else r.message()) }
            }
        }, {
            toast("Annuncio non disponibile: la richiesta non è stata inviata")
        })
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
