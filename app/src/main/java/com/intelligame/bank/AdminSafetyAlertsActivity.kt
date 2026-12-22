package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.*
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Pannello Admin per check-in e allarmi SOS dei figli.
 * Non raccoglie nuovi permessi: la posizione eventualmente mostrata proviene
 * solo dai rilevamenti GPS già condivisi con consenso.
 */
class AdminSafetyAlertsActivity : BaseNavActivity() {
    override fun activeTab() = "Sicurezza"

    private lateinit var status: TextView
    private lateinit var spinner: Spinner
    private lateinit var tabsRow: LinearLayout
    private lateinit var contentBox: LinearLayout
    private val childIds = mutableListOf<Int>()
    private val childNames = mutableListOf<String>()
    private var selectedChildId = 0
    private var tab = "sos"
    private var highlightSosId = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        if (!SessionManager.isAdmin()) { finish(); return }
        tab = intent.getStringExtra("tab") ?: "sos"
        highlightSosId = intent.getIntExtra("sos_id", 0)
        selectedChildId = intent.getIntExtra("child_id", 0)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.title(this, "Check-in e SOS", "🚨"))
        root.addView(UiKit.subtitle(this, "Segui i check-in dei figli e gestisci gli allarmi SOS. Nessun dato aggiuntivo rispetto al GPS già condiviso."))
        status = TextView(this).apply { setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize = 12f }
        root.addView(status)
        root.addView(UiKit.section(this, "Figlio"))
        spinner = Spinner(this)
        root.addView(spinner)
        tabsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        root.addView(tabsRow)
        contentBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(contentBox)
        setContentView(UiKit.scroll(this, root))
        buildTabs()
        loadChildren()
    }

    override fun onResume() {
        super.onResume()
        if (SessionManager.isLoggedIn(this)) refresh()
    }

    private fun buildTabs() {
        tabsRow.removeAllViews()
        tabsRow.addView(halfButton("✅ Check-in",
            if (tab == "checkin") "#43A653" else "#B0B0BE") { tab = "checkin"; buildTabs(); refresh() })
        tabsRow.addView(halfButton("🚨 SOS", if (tab == "sos") "#C62828" else "#B0B0BE") {
            tab = "sos"; buildTabs(); refresh()
        })
        tabsRow.addView(UiKit.button(this, "📇 Gestisci contatti emergenza", "#3F51B5") {
            startActivity(Intent(this, AdminEmergencyContactsActivity::class.java)
                .putExtra("child_id", selectedChildId))
        })
    }

    private fun loadChildren() {
        doAsync({ ApiClient.get(this, "/family/members") }) { r ->
            if (!r.ok) { status.text = r.message(); return@doAsync }
            childIds.clear(); childNames.clear()
            childIds.add(0); childNames.add("Tutti i figli")
            val a = r.arr()
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                childIds.add(o.optInt("id"))
                childNames.add(o.optString("name", "Figlio"))
            }
            spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, childNames).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>, v: View?, pos: Int, id: Long) {
                    selectedChildId = childIds.getOrNull(pos) ?: 0
                    refresh()
                }
                override fun onNothingSelected(p: AdapterView<*>) {}
            }
            val idx = childIds.indexOf(selectedChildId)
            if (idx >= 0) spinner.setSelection(idx)
            refresh()
        }
    }

    private fun refresh() {
        if (tab == "checkin") loadCheckIns() else loadSos()
    }

    private fun scopeQuery(): String = if (selectedChildId > 0) "?child_id=$selectedChildId&limit=60" else "?limit=60"

    private fun loadCheckIns() {
        doAsync({ ApiClient.get(this, "/safety/check-ins${scopeQuery()}") }) { r ->
            contentBox.removeAllViews()
            if (!r.ok) { contentBox.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) {
                contentBox.addView(UiKit.card(this, TextView(this).apply {
                    text = "Nessun check-in registrato."
                    textSize = 13f; setTextColor(Color.parseColor(UiKit.TEXT_DIM))
                }))
                return@doAsync
            }
            for (i in 0 until a.length()) addCheckInCard(a.getJSONObject(i))
        }
    }

    private fun addCheckInCard(o: JSONObject) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val done = o.optString("status") == "acknowledged"
        box.addView(UiKit.row(this, "Check-in · ${o.optString("child_name", "Figlio")}",
            if (done) "✅ Confermato" else "🕐 Da confermare"))
        box.addView(UiKit.row(this, "Quando", fmtTime(o.optString("created_at"))))
        val msg = o.optString("message")
        if (msg.isNotBlank()) box.addView(UiKit.row(this, "Messaggio", msg))
        val loc = o.optJSONObject("location")
        if (loc != null) {
            box.addView(UiKit.row(this, "Posizione", "${loc.optString("lat")}, ${loc.optString("lon")}"))
            box.addView(UiKit.button(this, "🗺️ Apri mappa", "#1565C0") { openMap() })
        } else {
            box.addView(UiKit.row(this, "Posizione", "Non condivisa"))
        }
        if (!done) {
            box.addView(UiKit.button(this, "✔️ Conferma check-in", "#43A653") {
                doAsync({ ApiClient.patchJson(this, "/safety/check-ins/${o.optInt("id")}/ack", JSONObject()) }) { rr ->
                    toast(if (rr.ok) "Check-in confermato" else rr.message())
                    if (rr.ok) loadCheckIns()
                }
            })
        }
        contentBox.addView(UiKit.card(this, box))
    }

    private fun loadSos() {
        doAsync({ ApiClient.get(this, "/safety/sos${scopeQuery()}") }) { r ->
            contentBox.removeAllViews()
            if (!r.ok) { contentBox.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) {
                contentBox.addView(UiKit.card(this, TextView(this).apply {
                    text = "Nessun allarme SOS registrato."
                    textSize = 13f; setTextColor(Color.parseColor(UiKit.TEXT_DIM))
                }))
                return@doAsync
            }
            for (i in 0 until a.length()) addSosCard(a.getJSONObject(i))
            contentBox.addView(UiKit.button(this, "🔄 Aggiorna", "#455A64") { loadSos() })
        }
    }

    private fun addSosCard(o: JSONObject) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val st = o.optString("status")
        val label = when (st) {
            "active" -> "🚨 Attivo — intervento richiesto"
            "acknowledged" -> "👤 Preso in carico"
            else -> "✅ Risolto"
        }
        box.addView(UiKit.row(this, "SOS · ${o.optString("child_name", "Figlio")}", label))
        box.addView(UiKit.row(this, "Quando", fmtTime(o.optString("created_at"))))
        val msg = o.optString("message")
        if (msg.isNotBlank()) box.addView(UiKit.row(this, "Messaggio", msg))
        val loc = o.optJSONObject("location")
        if (loc != null) {
            box.addView(UiKit.row(this, "Ultima posizione", "${loc.optString("lat")}, ${loc.optString("lon")}"))
            box.addView(UiKit.button(this, "🗺️ Apri mappa GPS", "#1565C0") { openMap() })
        } else {
            box.addView(UiKit.row(this, "Posizione", "Non condivisa"))
        }
        val note = o.optString("resolution_note")
        if (note.isNotBlank()) box.addView(UiKit.row(this, "Nota chiusura", note))
        if (st == "active") {
            box.addView(UiKit.button(this, "👤 Preso in carico", "#EF6C00") {
                updateSos(o.optInt("id"), "acknowledge", "")
            })
        }
        if (st != "resolved") {
            val noteInput = EditText(this).apply { hint = "Nota di chiusura (facoltativa)" }
            box.addView(noteInput)
            box.addView(UiKit.button(this, "✅ Risolvi allarme", "#2E7D32") {
                updateSos(o.optInt("id"), "resolve", noteInput.text.toString())
            })
        }
        if (o.optInt("id") == highlightSosId) {
            box.background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(16).toFloat(); setStroke(dp(2), Color.parseColor("#C62828"))
            }
        }
        contentBox.addView(UiKit.card(this, box))
    }

    private fun updateSos(id: Int, action: String, note: String) {
        val p = JSONObject().put("action", action).put("note", note)
        doAsync({ ApiClient.patchJson(this, "/safety/sos/$id", p) }) { r ->
            toast(if (r.ok) "Stato SOS aggiornato" else r.message())
            if (r.ok) loadSos()
        }
    }

    private fun openMap() {
        startActivity(Intent(this, LocationTrackingActivity::class.java).putExtra("tab", 0))
    }

    private fun fmtTime(iso: String?): String {
        if (iso.isNullOrBlank()) return "—"
        return try {
            val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
            val d = f.parse(iso.substring(0, minOf(19, iso.length))) ?: return iso
            SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.ITALY).format(d)
        } catch (_: Exception) { iso }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun halfButton(label: String, color: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 12f; gravity = android.view.Gravity.CENTER; setTextColor(Color.WHITE)
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(Color.parseColor(color)) }
        setPadding(dp(8), dp(12), dp(8), dp(12))
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(4); rightMargin = dp(4); bottomMargin = dp(8) }
        isClickable = true; isFocusable = true; setOnClickListener { onClick() }
    }
}
