package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale

class ParentalControlActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"
    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private val children = mutableListOf<JSONObject>()
    private val childIds = mutableListOf<Int>()
    private var selectedChildId = 0
    private var callsBox: LinearLayout? = null
    private var devicesBox: LinearLayout? = null
    private var locationBox: LinearLayout? = null
    private var usageBox: LinearLayout? = null
    private var ruleLimit: EditText? = null
    private var ruleStart: EditText? = null
    private var ruleEnd: EditText? = null
    private var ruleNotes: EditText? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply { setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize = 12f }
        root.addView(UiKit.title(this, "Controllo parentale", "🛡️"))
        root.addView(status)
        setContentView(UiKit.scroll(this, root))
        checkUnlock()
    }

    private fun checkUnlock() {
        status.text = "Verifica accesso..."
        doAsync({ ApiClient.get(this, "/mvc/info") }) { r ->
            if (!r.ok) { status.text = "Errore: ${r.message()}"; return@doAsync }
            val unlocked = r.json().optBoolean("parental_control_unlocked", false)
            val bal = r.json().optInt("admin_balance_cents", 0)
            if (!SessionManager.isAdmin() || unlocked) {
                showParentalUi()
            } else {
                showLockedUi(bal)
            }
        }
    }

    private fun showLockedUi(balanceCents: Int) {
        root.removeAllViews()
        root.addView(UiKit.title(this, "Controllo parentale", "🛡️"))
        root.addView(UiKit.subtitle(this, "Sezione Premium (test)"))
        val card = UiKit.card(this,
            UiKit.row(this, "Stato", "🔒 Bloccato"),
            UiKit.row(this, "Costo sblocco", "100 MVC (1.00 EUR)"),
            UiKit.row(this, "Il tuo saldo MVC", SessionManager.fmtAmount(balanceCents))
        )
        card.addView(TextView(this).apply {
            text = "Il Controllo Parentale è una sezione premium. In questa versione di test puoi sbloccarla usando il budget MVC già disponibile.\n\nIn futuro il budget iniziale potrà essere 0 e lo sblocco potrà avvenire pagando o completando attività."
            textSize = 13f; setTextColor(Color.parseColor(UiKit.TEXT_DIM)); setPadding(0, dp(8), 0, dp(8))
        })
        root.addView(card)
        root.addView(UiKit.button(this, "🔓 Sblocca con 100 MVC (1.00 EUR)", "#2E7D32") { unlockParentalControl() })
        root.addView(UiKit.button(this, "Cos'è MVC?", "#455A64") {
            startActivity(Intent(this, MvcInfoActivity::class.java))
        })
    }

    private fun unlockParentalControl() {
        doAsync({ ApiClient.postJson(this, "/admin/mvc/unlock-parental-control", JSONObject()) }) { r ->
            if (r.ok) {
                Toast.makeText(this, "Parental Control sbloccato!", Toast.LENGTH_SHORT).show()
                showParentalUi()
            } else {
                Toast.makeText(this, r.message(), Toast.LENGTH_LONG).show()
                checkUnlock()
            }
        }
    }

    private fun showParentalUi() {
        root.removeAllViews()
        status = TextView(this).apply { setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize = 12f }
        root.addView(UiKit.title(this, "Controllo parentale", "🛡️"))
        root.addView(UiKit.subtitle(this, "Verifiche live con consenso esplicito. Nessun ascolto nascosto e nessuna registrazione."))
        root.addView(status)

        root.addView(UiKit.section(this, "Figlio"))
        val spinner = Spinner(this).apply { layoutParams = LinearLayout.LayoutParams(-1, -2) }
        root.addView(spinner)

        root.addView(UiKit.section(this, "Verifica live · consenso iniziale per audio, video e ascolto ambientale"))
        val callRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        callRow.addView(halfButton("🎙️ Chiamata audio", "#3F51B5") { showCallDialog("audio") })
        callRow.addView(halfButton("👂 Ascolto ambientale", "#A322B8") { showCallDialog("ambient") })
        callRow.addView(halfButton("📹 Video", "#00897B") { showCallDialog("video") })
        root.addView(callRow)
        root.addView(UiKit.button(this, "Apri richieste / sessioni", "#1565C0") {
            startActivity(Intent(this, CallRequestActivity::class.java))
        })

        root.addView(UiKit.section(this, "Regole dispositivo"))
        ruleLimit = EditText(this).apply { hint = "Limite giornaliero (minuti)"; inputType = android.text.InputType.TYPE_CLASS_NUMBER; setText("120") }
        ruleStart = EditText(this).apply { hint = "Inizio riposo (HH:MM)"; setText("21:00") }
        ruleEnd = EditText(this).apply { hint = "Fine riposo (HH:MM)"; setText("07:00") }
        ruleNotes = EditText(this).apply { hint = "Note (facoltative)" }
        root.addView(ruleLimit); root.addView(ruleStart); root.addView(ruleEnd); root.addView(ruleNotes)
        root.addView(UiKit.button(this, "Salva regole", "#00897B") { saveRules() })

        callsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        devicesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        locationBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        usageBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // Sezioni in ordine logico: chiamate → dispositivi → posizione → uso.
        root.addView(UiKit.section(this, "Chiamate recenti"))
        root.addView(UiKit.card(this, callsBox!!))
        root.addView(UiKit.section(this, "Dispositivi"))
        root.addView(UiKit.card(this, devicesBox!!))
        root.addView(UiKit.section(this, "Posizione e spostamenti"))
        root.addView(UiKit.button(this, "📍 Apri mappa, cronologia, zone e notifiche GPS", "#3F51B5") {
            startActivity(Intent(this, LocationTrackingActivity::class.java))
        })
        root.addView(UiKit.button(this, "Aggiorna posizione", "#455A64") { loadLocations() })
        root.addView(UiKit.card(this, locationBox!!))
        root.addView(UiKit.section(this, "Uso app (dichiarato dal dispositivo)"))
        root.addView(UiKit.card(this, usageBox!!))

        // Azioni extra in fondo.
        root.addView(UiKit.section(this, "Altro"))
        root.addView(UiKit.button(this, "📱 Digital Wellbeing (dashboard genitore)", "#A322B8") {
            startActivity(Intent(this, DigitalWellbeingActivity::class.java))
        })

        loadChildren(spinner)
    }

    override fun onResume() {
        super.onResume()
        if (SessionManager.isLoggedIn(this) && selectedChildId > 0) refreshAll()
    }

    private fun loadChildren(spinner: Spinner) {
        doAsync({ ApiClient.get(this, "/family/members") }) { r ->
            if (!r.ok) {
                status.text = r.message()
                return@doAsync
            }
            children.clear(); childIds.clear()
            val names = mutableListOf<String>()
            val a = r.arr()
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                children.add(o)
                childIds.add(o.optInt("id"))
                names.add(o.optString("name", "Figlio ${i + 1}"))
            }
            val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, names)
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            spinner.adapter = adapter
            spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>, view: View?, pos: Int, id: Long) {
                    selectedChildId = childIds.getOrNull(pos) ?: 0
                    loadRules(); refreshAll()
                }
                override fun onNothingSelected(parent: AdapterView<*>) {}
            }
            val requested = intent.getIntExtra("child_id", 0)
            val initial = childIds.indexOf(requested).takeIf { it >= 0 } ?: 0
            if (names.isNotEmpty()) {
                spinner.setSelection(initial)
                selectedChildId = childIds[initial]
            }
            refreshAll()
        }
    }

    private fun showCallDialog(type: String) {
        if (selectedChildId <= 0) {
            toast("Seleziona un figlio")
            return
        }
        status.text = "Controllo consenso..."
        doAsync({ ApiClient.get(this, "/calls/consent?child_id=$selectedChildId") }) { consentRes ->
            status.text = ""
            val consent = if (consentRes.ok) consentRes.json() else JSONObject()
            // Audio, ascolto ambientale e video hanno consensi distinti, concessi una sola volta.
            val consentOk = consent.optBoolean("enabled", false) && consent.optBoolean("permissions_granted", false) &&
                (when (type) { "video" -> consent.optBoolean("video", false); "ambient" -> consent.optBoolean("ambient", false); else -> consent.optBoolean("audio", false) })
            if (consentOk) {
                // Consenso già dato una volta: avvia direttamente senza richiesta manuale.
                doAsync({
                    ApiClient.postJson(this, "/calls/request", JSONObject().put("child_id", selectedChildId).put("type", type)
                        .put("reason", "Verifica genitoriale").put("max_minutes", 5))
                }) { reqRes ->
                    if (!reqRes.ok) { toast(reqRes.message()); return@doAsync }
                    val o = reqRes.json()
                    toast(if (o.optString("status") == "accepted") "Verifica avviata (consenso già attivo)" else "Richiesta inviata")
                    startActivity(Intent(this, CallSessionActivity::class.java)
                        .putExtra("call_id", o.optInt("id"))
                        .putExtra("call_type", type)
                        .putExtra("max_seconds", o.optInt("max_seconds", 300))
                        .putExtra("child_name", childName(selectedChildId)))
                }
            } else {
                showManualCallDialog(type)
            }
        }
    }

    private fun showManualCallDialog(type: String) {
        val input = EditText(this).apply { hint = "Motivo (facoltativo)" }
        android.app.AlertDialog.Builder(this)
            .setTitle(when (type) { "video" -> "Richiedi videochiamata"; "ambient" -> "Richiedi ascolto ambientale"; else -> "Richiedi chiamata audio" })
            .setMessage(if (type == "ambient") "Il consenso iniziale per questa funzione non risulta attivo. Il figlio dovrà autorizzare la funzione e concedere i permessi Android." else "Il consenso iniziale non risulta attivo su questo dispositivo. Il figlio dovrà accettare la richiesta.")
            .setView(input)
            .setPositiveButton("Invia richiesta") { _, _ ->
                val p = JSONObject().put("child_id", selectedChildId).put("type", type)
                    .put("reason", input.text.toString().ifBlank { "Verifica genitoriale" })
                    .put("max_minutes", 5)
                doAsync({ ApiClient.postJson(this, "/calls/request", p) }) { r ->
                    if (!r.ok) { toast(r.message()); return@doAsync }
                    val o = r.json()
                    startActivity(Intent(this, CallSessionActivity::class.java)
                        .putExtra("call_id", o.optInt("id"))
                        .putExtra("call_type", type)
                        .putExtra("max_seconds", o.optInt("max_seconds", 300))
                        .putExtra("child_name", childName(selectedChildId)))
                }
            }
            .setNegativeButton("Annulla", null)
            .show()
    }

    private fun saveRules() {
        if (selectedChildId <= 0) {
            toast("Seleziona un figlio")
            return
        }
        val p = JSONObject().put("child_id", selectedChildId)
            .put("daily_limit_minutes", ruleLimit?.text.toString().toIntOrNull() ?: 120)
            .put("bedtime_start", ruleStart?.text.toString().ifBlank { "21:00" })
            .put("bedtime_end", ruleEnd?.text.toString().ifBlank { "07:00" })
            .put("notes", ruleNotes?.text.toString().orEmpty())
        doAsync({ ApiClient.postJson(this, "/admin/rules", p) }) { r ->
            toast(if (r.ok) "Regole salvate" else r.message())
            loadRules()
        }
    }

    private fun refreshAll() {
        loadCalls(); loadDevices(); loadRules(); loadLocations(); loadUsage()
    }

    private fun loadCalls() {
        val box = callsBox ?: return
        doAsync({ ApiClient.get(this, "/calls") }) { r ->
            box.removeAllViews()
            if (!r.ok) {
                box.addView(UiKit.row(this, "Errore", r.message()))
                return@doAsync
            }
            val a = r.arr()
            if (a.length() == 0) {
                box.addView(UiKit.row(this, "Nessuna chiamata"))
                return@doAsync
            }
            for (i in 0 until minOf(a.length(), 12)) {
                val c = a.getJSONObject(i)
                box.addView(UiKit.row(this, c.optString("child_name", childName(c.optInt("child_id"))), c.optString("status")))
                box.addView(UiKit.row(this, "Tipo", c.optString("type").uppercase()))
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(halfButton("Apri", "#1565C0") {
                    startActivity(Intent(this, CallSessionActivity::class.java)
                        .putExtra("call_id", c.optInt("id"))
                        .putExtra("call_type", c.optString("type"))
                        .putExtra("max_seconds", c.optInt("max_seconds", 300))
                        .putExtra("child_name", c.optString("child_name", childName(c.optInt("child_id")))))
                })
                if (c.optString("status") in listOf("pending", "accepted")) {
                    val pending = c.optString("status") == "pending"
                    row.addView(halfButton(if (pending) "Annulla" else "Termina", "#C62828") {
                        doAsync({
                            ApiClient.postJson(this, "/calls/${c.optInt("id")}/respond",
                                JSONObject().put("action", if (pending) "cancel" else "end"))
                        }) { rr ->
                            toast(if (rr.ok) "Aggiornato" else rr.message())
                            loadCalls()
                        }
                    })
                }
                box.addView(row)
            }
        }
    }

    private fun loadDevices() {
        val box = devicesBox ?: return
        doAsync({ ApiClient.get(this, "/admin/devices") }) { r ->
            box.removeAllViews()
            if (!r.ok) {
                box.addView(UiKit.row(this, "Errore", r.message()))
                return@doAsync
            }
            val a = r.arr()
            if (a.length() == 0) {
                box.addView(UiKit.row(this, "Nessun dispositivo registrato"))
                return@doAsync
            }
            for (i in 0 until a.length()) {
                val d = a.getJSONObject(i)
                box.addView(UiKit.row(this, d.optString("child", "-"), d.optString("status", "-")))
                box.addView(UiKit.row(this, d.optString("name", "Dispositivo"), d.optString("last_seen", "")))
            }
        }
    }

    private fun loadRules() {
        if (selectedChildId <= 0) return
        doAsync({ ApiClient.get(this, "/rules?child_id=$selectedChildId") }) { r ->
            if (!r.ok) return@doAsync
            val a = r.arr()
            if (a.length() == 0) return@doAsync
            val o = a.getJSONObject(0)
            ruleLimit?.setText(o.optInt("daily_limit_minutes", 120).toString())
            ruleStart?.setText(o.optString("bedtime_start", "21:00"))
            ruleEnd?.setText(o.optString("bedtime_end", "07:00"))
            ruleNotes?.setText(o.optString("notes", ""))
        }
    }

    private fun loadLocations() {
        val box = locationBox ?: return
        if (selectedChildId <= 0) return
        doAsync({ ApiClient.get(this, "/admin/locations/$selectedChildId?limit=5") }) { r ->
            box.removeAllViews()
            if (!r.ok) {
                box.addView(UiKit.row(this, "Errore", r.message()))
                return@doAsync
            }
            val a = r.arr()
            if (a.length() == 0) {
                box.addView(UiKit.row(this, "Nessuna posizione condivisa"))
                return@doAsync
            }
            for (i in 0 until a.length()) {
                val l = a.getJSONObject(i)
                box.addView(UiKit.row(this, l.optString("date", ""), "${l.optString("lat")}, ${l.optString("lon")}"))
            }
        }
    }

    private fun loadUsage() {
        val box = usageBox ?: return
        if (selectedChildId <= 0) return
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(java.util.Date())
        doAsync({ ApiClient.get(this, "/admin/usage/$selectedChildId?day=$day") }) { r ->
            box.removeAllViews()
            if (!r.ok) {
                box.addView(UiKit.row(this, "Errore", r.message()))
                return@doAsync
            }
            val a = r.arr()
            if (a.length() == 0) {
                box.addView(UiKit.row(this, "Nessun dato uso"))
                return@doAsync
            }
            for (i in 0 until minOf(a.length(), 10)) {
                val u = a.getJSONObject(i)
                box.addView(UiKit.row(this, u.optString("package_name", "-"), "${u.optInt("minutes", 0)} min"))
            }
        }
    }

    private fun childName(id: Int): String =
        children.firstOrNull { it.optInt("id") == id }?.optString("name", "Figlio") ?: "Figlio"

    private fun halfButton(label: String, color: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 11f
        gravity = Gravity.CENTER
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(Color.parseColor(color)) }
        setPadding(dp(8), dp(12), dp(8), dp(12))
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
