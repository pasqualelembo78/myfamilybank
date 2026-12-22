package com.intelligame.bank

import android.graphics.Color
import android.os.Bundle
import android.widget.*
import org.json.JSONObject

/**
 * Schermata kid: richiede di spendere una somma in MVC in un negozio convenzionato.
 */
class PartnerPaymentActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"

    private lateinit var partnerSpinner: Spinner
    private lateinit var amountInput: EditText
    private val partnerIds = mutableListOf<Int>()
    private val partnerNames = mutableListOf<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        if (SessionManager.isAdmin()) { finish(); return }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.title(this, "Pagamento in negozio", "🏪"))
        root.addView(UiKit.subtitle(this, "Scegli un negozio convenzionato e l'importo in MVC da spendere lì."))
        root.addView(UiKit.section(this, "Negozi convenzionati"))
        partnerSpinner = Spinner(this)
        root.addView(partnerSpinner)
        root.addView(UiKit.section(this, "Importo in MVC"))
        amountInput = EditText(this).apply { hint = "Es. 50" }
        root.addView(amountInput)
        root.addView(UiKit.section(this, "Richiesta"))
        root.addView(UiKit.button(this, "📤 Invia richiesta", "#3F51B5") { submit() })
        setContentView(UiKit.scroll(this, root))
        loadPartners()
    }

    private fun loadPartners() {
        doAsync({ ApiClient.get(this, "/partners") }) { r ->
            if (!r.ok) { toast(r.message()); return@doAsync }
            val a = r.arr()
            partnerIds.clear(); partnerNames.clear()
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                partnerIds.add(o.optInt("id"))
                partnerNames.add(o.optString("name", "Negozio"))
            }
            val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, partnerNames).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            partnerSpinner.adapter = adapter
        }
    }

    private fun submit() {
        val idx = partnerSpinner.selectedItemPosition
        val id = if (idx >= 0 && idx < partnerIds.size) partnerIds[idx] else 0
        if (id <= 0) { toast("Seleziona un negozio"); return }
        val amount = amountInput.text.toString().toIntOrNull()
        if (amount == null || amount <= 0) { toast("Inserisci un importo positivo"); return }
        val p = JSONObject().put("partner_id", id).put("amount_mvc_cents", amount)
        doAsync({ ApiClient.postJson(this, "/partner-payments", p) }) { r ->
            if (!r.ok) { toast(r.message()); return@doAsync }
            toast("Richiesta inviata")
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
