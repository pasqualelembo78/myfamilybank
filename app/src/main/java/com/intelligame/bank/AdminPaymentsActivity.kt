package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.*
import org.json.JSONObject
import java.util.Locale

/**
 * Ricarica reale del conto genitore: l'importo in EUR viene convertito in MVC
 * al cambio configurato e accreditato solo dopo conferma (manuale o provider).
 */
class AdminPaymentsActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"

    private lateinit var status: TextView
    private lateinit var balanceBox: LinearLayout
    private lateinit var providerSpinner: Spinner
    private lateinit var amountInput: EditText
    private lateinit var noteInput: EditText
    private lateinit var listBox: LinearLayout
    private lateinit var transferListBox: LinearLayout
    private lateinit var transferChildSpinner: Spinner
    private lateinit var transferAmountInput: EditText
    private lateinit var grantAmountInput: EditText
    private lateinit var grantReasonInput: EditText
    private lateinit var grantListBox: LinearLayout
    private lateinit var extChildSpinner: Spinner
    private lateinit var extAmountEurInput: EditText
    private lateinit var extPayerInput: EditText
    private lateinit var extRecipientInput: EditText
    private lateinit var extRefInput: EditText
    private lateinit var extNoteInput: EditText
    private lateinit var extListBox: LinearLayout
    private val providerIds = mutableListOf<String>()
    private val providerLabels = mutableListOf<String>()
    private var rate = 100
    private val childIds = mutableListOf<Int>()
    private val childNames = mutableListOf<String>()
    private var selectedChildId = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        if (!SessionManager.isAdmin()) { finish(); return }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.title(this, "Pagamenti e ricarica", "💳"))
        root.addView(UiKit.subtitle(this, "Ricarica il conto famiglia con denaro reale: l'importo viene convertito in MVC al cambio di gioco e accreditato sul saldo genitore."))
        status = TextView(this).apply { setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize = 12f }
        root.addView(status)

        root.addView(UiKit.section(this, "Saldo genitore"))
        balanceBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, balanceBox))

        root.addView(UiKit.section(this, "Nuova ricarica"))
        amountInput = EditText(this).apply { hint = "Importo in EUR (es. 10.00)"; inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL }
        providerSpinner = Spinner(this)
        noteInput = EditText(this).apply { hint = "Nota / riferimento (facoltativa)" }
        root.addView(UiKit.card(this,
            TextView(this).apply { text = "Metodo"; textSize = 12f; setTextColor(Color.parseColor(UiKit.TEXT_DIM)) },
            providerSpinner,
            amountInput,
            noteInput,
            TextView(this).apply { id = 9901; text = "Cambio: 1 EUR = 100 MVC"; textSize = 12f; setTextColor(Color.parseColor(UiKit.TEXT_DIM)) }
        ))
        root.addView(UiKit.button(this, "➕ Crea ricarica", "#43A653") { createTopup() })

        root.addView(UiKit.section(this, "Trasferisci al figlio"))
        transferChildSpinner = Spinner(this)
        transferAmountInput = EditText(this).apply { hint = "Importo in MVC (es. 60)" }
        root.addView(UiKit.card(this,
            TextView(this).apply { text = "Figlio"; textSize = 12f; setTextColor(Color.parseColor(UiKit.TEXT_DIM)) },
            transferChildSpinner,
            transferAmountInput,
            TextView(this).apply { text = "Il saldo genitore è già in fondi reali: il trasferimento sposta MVC nel wallet del figlio, che potrà spenderli." ; textSize = 11f; setTextColor(Color.parseColor(UiKit.TEXT_DIM)) }
        ))
        root.addView(UiKit.button(this, "➡️ Trasferisci al figlio", "#3F51B5") { transferToChild() })

        root.addView(UiKit.section(this, "Storico ricariche"))
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(listBox)

        root.addView(UiKit.section(this, "Trasferimenti al figlio"))
        transferListBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, transferListBox))

        root.addView(UiKit.section(this, "Budget virtuale (MVC)"))
        grantAmountInput = EditText(this).apply { hint = "MVC da aggiungere (es. 100)"; inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        grantReasonInput = EditText(this).apply { hint = "Motivo (facoltativo, es. paghetta settimanale)" }
        root.addView(UiKit.card(this,
            TextView(this).apply { text = "Aggiungi MVC virtuali al saldo genitore. NON è un pagamento reale e non passa da PayPal/banca."; textSize = 11f; setTextColor(Color.parseColor("#B45309")) },
            grantAmountInput,
            grantReasonInput,
            UiKit.button(this, "➕ Aggiungi MVC virtuali", "#8B5CF6") { createGrant() }
        ))
        grantListBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, grantListBox))

        root.addView(UiKit.section(this, "Pagamento reale esterno (registrazione)"))
        extChildSpinner = Spinner(this)
        extAmountEurInput = EditText(this).apply { hint = "Importo EUR (es. 10.00)"; inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL }
        extPayerInput = EditText(this).apply { hint = "PayPal genitore (email/handle, facolt.)" }
        extRecipientInput = EditText(this).apply { hint = "PayPal figlio (email/handle, facolt.)" }
        extRefInput = EditText(this).apply { hint = "Riferimento transazione (facolt.)" }
        extNoteInput = EditText(this).apply { hint = "Nota (facolt.)" }
        root.addView(UiKit.card(this,
            TextView(this).apply { text = "Registra un pagamento PayPal fatto FUORI dall'app (genitore → figlio). Non verificato automaticamente. NON muove i saldi MVC."; textSize = 11f; setTextColor(Color.parseColor("#B45309")) },
            TextView(this).apply { text = "Figlio"; textSize = 12f; setTextColor(Color.parseColor(UiKit.TEXT_DIM)) },
            extChildSpinner,
            extAmountEurInput,
            extPayerInput,
            extRecipientInput,
            extRefInput,
            extNoteInput,
            UiKit.button(this, "📝 Registra pagamento esterno", "#0F766E") { createExternalRecord() }
        ))
        extListBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, extListBox))

        setContentView(UiKit.scroll(this, root))
        loadConfig()
    }

    override fun onResume() {
        super.onResume()
        if (SessionManager.isLoggedIn(this) && SessionManager.isAdmin()) { loadWallet(); loadTopups(); loadTransfers(); loadGrants(); loadExternalRecords() }
    }

    private fun loadConfig() {
        doAsync({ ApiClient.get(this, "/payments/config") }) { r ->
            if (!r.ok) { status.text = r.message(); return@doAsync }
            val o = r.json()
            rate = o.optInt("rate_mvc_per_eur", 100)
            findViewById<TextView>(9901)?.text = "Cambio: ${o.optString("rate_label", "1 EUR = $rate MVC")}" +
                    " · Min ${o.optInt("min_eur_cents", 100) / 100.0} EUR"
            providerIds.clear(); providerLabels.clear()
            val arr = o.optJSONArray("providers")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val p = arr.getJSONObject(i)
                    val enabled = p.optBoolean("enabled", false)
                    val label = p.optString("label") + if (enabled) "" else " (non configurato)"
                    providerIds.add(p.optString("id"))
                    providerLabels.add(label)
                }
            }
            if (providerIds.isEmpty()) {
                providerIds.add("manual_cash"); providerLabels.add("Contanti / tabacchino")
            }
            providerSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, providerLabels).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            loadWallet(); loadTopups(); loadTransferChildren(); loadTransfers(); loadGrants(); loadExternalRecords()
        }
    }

    private fun loadTransferChildren() {
        doAsync({ ApiClient.get(this, "/family/members") }) { r ->
            if (!r.ok) return@doAsync
            childIds.clear(); childNames.clear()
            childIds.add(0); childNames.add("Tutti i figli")
            val a = r.arr()
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                childIds.add(o.optInt("id"))
                childNames.add(o.optString("name", "Figlio"))
            }
            val names = childNames.toList()
            transferChildSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, names).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            if (::extChildSpinner.isInitialized) {
                extChildSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, names).also {
                    it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                }
            }
        }
    }

    private fun transferToChild() {
        val idx = transferChildSpinner.selectedItemPosition
        val cid = childIds.getOrNull(idx) ?: 0
        if (cid <= 0) { toast("Seleziona un figlio"); return }
        val amount = transferAmountInput.text.toString().toIntOrNull()
        if (amount == null || amount <= 0) { toast("Inserisci un importo in MVC"); return }
        val p = JSONObject().put("child_id", cid).put("amount_mvc_cents", amount)
        doAsync({ ApiClient.postJson(this, "/admin/payments/transfer", p) }) { r ->
            if (!r.ok) { toast(r.message()); return@doAsync }
            val already = r.json().optBoolean("already", false)
            toast(if (already) "Trasferimento già applicato" else "Trasferimento completato: il figlio ha ${r.json().optString("amount_mvc_cents", "0")} MVC nel wallet")
            transferAmountInput.setText("")
            loadWallet(); loadTopups(); loadTransferChildren(); loadTransfers()
        }
    }

    private fun loadWallet() {
        doAsync({ ApiClient.get(this, "/admin/payments/wallet") }) { r ->
            balanceBox.removeAllViews()
            if (!r.ok) { balanceBox.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val o = r.json()
            balanceBox.addView(UiKit.row(this, "Saldo MVC", "${o.optString("balance_mvc")} MVC"))
            balanceBox.addView(UiKit.row(this, "Equivalente", "${o.optString("balance_eur_equivalent")} EUR"))
            balanceBox.addView(UiKit.row(this, "Cambio", "1 EUR = ${o.optInt("rate_mvc_per_eur", rate)} MVC"))
        }
    }

    private fun createTopup() {
        val amount = amountInput.text.toString().trim().replace(",", ".").toDoubleOrNull()
        if (amount == null || amount <= 0) { toast("Inserisci un importo valido"); return }
        val provider = providerIds.getOrNull(providerSpinner.selectedItemPosition) ?: "manual_cash"
        val body = JSONObject().put("amount_eur", amount).put("provider", provider)
            .put("note", noteInput.text.toString().trim())
            .put("idempotency_key", "ui-${System.currentTimeMillis()}-${amount}-${provider}")
        doAsync({ ApiClient.postJson(this, "/admin/payments/topups", body) }) { r ->
            if (!r.ok) { toast(r.message()); return@doAsync }
            val o = r.json()
            amountInput.setText(""); noteInput.setText("")
            val url = o.optString("checkout_url")
            if (url.isNotBlank()) {
                toast("Ricarica creata: completa il pagamento")
                openUrl(url)
            } else {
                toast("Ricarica creata (${o.optString("status")})")
            }
            loadTopups(); loadWallet()
        }
    }

    private fun loadTopups() {
        doAsync({ ApiClient.get(this, "/admin/payments/topups?limit=50") }) { r ->
            listBox.removeAllViews()
            if (!r.ok) { listBox.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) {
                listBox.addView(UiKit.card(this, TextView(this).apply {
                    text = "Nessuna ricarica registrata."; textSize = 13f
                    setTextColor(Color.parseColor(UiKit.TEXT_DIM))
                }))
                return@doAsync
            }
            for (i in 0 until a.length()) addTopupCard(a.getJSONObject(i))
        }
    }

    private fun loadTransfers() {
        doAsync({ ApiClient.get(this, "/admin/payments/transfers?limit=50") }) { r ->
            transferListBox.removeAllViews()
            if (!r.ok) {
                transferListBox.addView(UiKit.row(this, "Trasferimenti", r.message()))
                return@doAsync
            }
            val a = r.arr()
            if (a.length() == 0) {
                transferListBox.addView(UiKit.row(this, "Trasferimenti", "Nessuno"))
                return@doAsync
            }
            for (i in 0 until a.length()) addTransferCard(a.getJSONObject(i))
        }
    }

    private fun addTransferCard(o: JSONObject) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(UiKit.row(this, "➡️ ${o.optString("amount_mvc")} MVC", "dal saldo genitore"))
        box.addView(UiKit.row(this, "Figlio", o.optString("child_name", "Figlio")))
        box.addView(UiKit.row(this, "Quando", fmtTime(o.optString("date"))))
        transferListBox.addView(UiKit.card(this, box))
    }

    private fun addTopupCard(o: JSONObject) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val st = o.optString("status")
        val label = when (st) {
            "confirmed" -> "✅ Confermata"
            "awaiting_payment" -> "⏳ In attesa pagamento"
            "canceled" -> "❌ Annullata"
            "failed" -> "⚠️ Fallita"
            else -> "🕐 In attesa"
        }
        box.addView(UiKit.row(this, "${o.optString("amount_eur")} EUR → ${o.optString("mvc")} MVC", label))
        box.addView(UiKit.row(this, "Metodo", providerName(o.optString("provider"))))
        val ref = o.optString("provider_ref")
        if (ref.isNotBlank()) box.addView(UiKit.row(this, "Riferimento", ref))
        val note = o.optString("note")
        if (note.isNotBlank()) box.addView(UiKit.row(this, "Nota", note))
        box.addView(UiKit.row(this, "Creata", fmtTime(o.optString("created_at"))))
        val conf = o.optString("confirmed_at")
        if (conf.isNotBlank() && conf != "null") box.addView(UiKit.row(this, "Confermata", fmtTime(conf)))

        val url = o.optString("checkout_url")
        if (url.isNotBlank() && st != "confirmed" && st != "canceled") {
            box.addView(UiKit.button(this, "🔗 Apri pagamento", "#1565C0") { openUrl(url) })
        }
        val provider = o.optString("provider")
        val manual = provider == "manual_cash" || provider == "bank_transfer"
        if (manual && st == "pending") {
            val refInput = EditText(this).apply { hint = "Riferimento ricevuta/bonifico" }
            box.addView(refInput)
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(actionButton("✅ Conferma accredito", "#2E7D32") {
                val p = JSONObject().put("provider_ref", refInput.text.toString().trim())
                doAsync({ ApiClient.postJson(this, "/admin/payments/topups/${o.optInt("id")}/confirm", p) }) { rr ->
                    toast(if (rr.ok) "Ricarica confermata: MVC accreditati" else rr.message())
                    if (rr.ok) { loadWallet(); loadTopups(); loadTransfers() }
                }
            })
            row.addView(actionButton("Annulla", "#C62828") {
                doAsync({ ApiClient.postJson(this, "/admin/payments/topups/${o.optInt("id")}/cancel", JSONObject()) }) { rr ->
                    toast(if (rr.ok) "Ricarica annullata" else rr.message())
                    if (rr.ok) { loadTopups(); loadTransfers() }
                }
            })
            box.addView(row)
        }
        listBox.addView(UiKit.card(this, box))
    }

    private fun providerName(id: String): String = when (id) {
        "manual_cash" -> "Contanti / tabacchino"
        "bank_transfer" -> "Bonifico bancario"
        "paypal" -> "PayPal"
        "stripe" -> "Carta / checkout"
        else -> id
    }

    private fun openUrl(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        catch (_: Exception) { toast("Impossibile aprire il link di pagamento") }
    }

    private fun fmtTime(iso: String?): String {
        if (iso.isNullOrBlank() || iso == "null") return "—"
        return try {
            val d = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).parse(iso.substring(0, minOf(19, iso.length))) ?: return iso
            java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.ITALY).format(d)
        } catch (_: Exception) { iso }
    }

    private fun createGrant() {
        val amount = grantAmountInput.text.toString().trim().toIntOrNull()
        if (amount == null || amount <= 0) { toast("Inserisci un importo MVC valido"); return }
        val body = JSONObject().put("amount_mvc_cents", amount)
        val reason = grantReasonInput.text.toString().trim()
        if (reason.isNotEmpty()) body.put("reason", reason)
        doAsync({ ApiClient.postJson(this, "/admin/payments/grant", body) }) { r ->
            if (!r.ok) { toast(r.message()); return@doAsync }
            val already = r.json().optBoolean("already", false)
            toast(if (already) "Grant già applicato" else "MVC virtuali aggiunti al saldo genitore")
            grantAmountInput.setText(""); grantReasonInput.setText("")
            loadWallet(); loadGrants()
        }
    }

    private fun loadGrants() {
        doAsync({ ApiClient.get(this, "/admin/payments/grants?limit=20") }) { r ->
            grantListBox.removeAllViews()
            if (!r.ok) { grantListBox.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) { grantListBox.addView(UiKit.row(this, "Grant", "Nessun grant virtuale")); return@doAsync }
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                grantListBox.addView(UiKit.row(this, "+${o.optString("amount_mvc")} MVC (virtuale)", "${o.optString("date")} · ${o.optString("reason", "")}"))
            }
        }
    }

    private fun createExternalRecord() {
        val idx = extChildSpinner.selectedItemPosition
        val cid = childIds.getOrNull(idx) ?: 0
        if (cid <= 0) { toast("Seleziona un figlio"); return }
        val eur = extAmountEurInput.text.toString().trim().replace(",", ".").toDoubleOrNull()
        if (eur == null || eur <= 0) { toast("Inserisci un importo EUR valido"); return }
        val cents = Math.round(eur * 100).toInt()
        val body = JSONObject().put("child_id", cid).put("amount_eur_cents", cents)
        val payer = extPayerInput.text.toString().trim(); if (payer.isNotEmpty()) body.put("payer_label", payer)
        val rec = extRecipientInput.text.toString().trim(); if (rec.isNotEmpty()) body.put("recipient_label", rec)
        val ref = extRefInput.text.toString().trim(); if (ref.isNotEmpty()) body.put("reference", ref)
        val note = extNoteInput.text.toString().trim(); if (note.isNotEmpty()) body.put("note", note)
        doAsync({ ApiClient.postJson(this, "/admin/payments/external-records", body) }) { r ->
            if (!r.ok) { toast(r.message()); return@doAsync }
            toast("Pagamento esterno registrato (non verificato)")
            extAmountEurInput.setText(""); extPayerInput.setText(""); extRecipientInput.setText(""); extRefInput.setText(""); extNoteInput.setText("")
            loadExternalRecords()
        }
    }

    private fun loadExternalRecords() {
        doAsync({ ApiClient.get(this, "/admin/payments/external-records?limit=20") }) { r ->
            extListBox.removeAllViews()
            if (!r.ok) { extListBox.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) { extListBox.addView(UiKit.row(this, "Registrazioni", "Nessuna")); return@doAsync }
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val label = "${o.optString("child_name")} · ${o.optString("amount_eur")} EUR (${o.optString("mvc_equivalent")} MVC eq.)"
                val detail = "${o.optString("date")} · ${o.optString("status")} · NON VERIFICATO"
                extListBox.addView(UiKit.row(this, label, detail))
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun actionButton(label: String, color: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 12f; gravity = android.view.Gravity.CENTER; setTextColor(Color.WHITE)
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(Color.parseColor(color)) }
        setPadding(dp(8), dp(12), dp(8), dp(12))
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(4); rightMargin = dp(4); topMargin = dp(6) }
        isClickable = true; isFocusable = true; setOnClickListener { onClick() }
    }
}
