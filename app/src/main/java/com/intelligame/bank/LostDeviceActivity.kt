package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Procedura "Dispositivo smarrito" per il genitore: riusa le funzioni già
 * disponibili (ultimo GPS, blocco remoto del dispositivo, verifica con consenso,
 * eventi GPS) senza raccogliere nuovi dati.
 */
class LostDeviceActivity : BaseNavActivity() {
    override fun activeTab() = "Sicurezza"

    private lateinit var status: TextView
    private lateinit var spinner: Spinner
    private var positionBox: LinearLayout? = null
    private var blocksBox: LinearLayout? = null
    private var eventsBox: LinearLayout? = null
    private var hoursInput: EditText? = null
    private val children = mutableListOf<JSONObject>()
    private val childIds = mutableListOf<Int>()
    private var selectedChildId = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        if (!SessionManager.isAdmin()) { finish(); return }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply { setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize = 12f }
        root.addView(UiKit.title(this, "Dispositivo smarrito", "🚨"))
        root.addView(UiKit.subtitle(this, "Ultima posizione nota, blocco remoto e verifica con consenso del figlio."))
        root.addView(status)
        root.addView(UiKit.section(this, "Figlio"))
        spinner = Spinner(this)
        root.addView(spinner)

        root.addView(UiKit.section(this, "Ultima posizione nota"))
        positionBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, positionBox!!))
        root.addView(UiKit.button(this, "🗺️ Apri mappa e cronologia live", "#1565C0") {
            openMap(0)
        })

        root.addView(UiKit.section(this, "Blocco remoto del dispositivo"))
        hoursInput = EditText(this).apply {
            hint = "Durata del blocco in ore"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText("24")
        }
        root.addView(UiKit.card(this, hoursInput!!))
        root.addView(UiKit.button(this, "🔒 Blocca ora", "#C62828") { createDeviceBlock() })
        blocksBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, blocksBox!!))

        root.addView(UiKit.section(this, "Verifica a distanza (con consenso)"))
        val callRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        callRow.addView(halfButton("🎙️ Audio", "#3F51B5") { requestCall("audio") })
        callRow.addView(halfButton("📹 Video", "#00897B") { requestCall("video") })
        callRow.addView(halfButton("👂 Ambiente", "#A322B8") { requestCall("ambient") })
        root.addView(callRow)
        root.addView(UiKit.button(this, "📞 Cronologia e sessioni", "#455A64") {
            startActivity(Intent(this, CallRequestActivity::class.java))
        })

        root.addView(UiKit.section(this, "Eventi GPS recenti"))
        eventsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, eventsBox!!))
        root.addView(UiKit.button(this, "🔔 Apri notifiche GPS", "#3F51B5") { openMap(4) })

        setContentView(UiKit.scroll(this, root))
        loadChildren()
    }

    override fun onResume() {
        super.onResume()
        if (SessionManager.isLoggedIn(this) && selectedChildId > 0) refreshAll()
    }

    private fun openMap(tab: Int) {
        startActivity(Intent(this, LocationTrackingActivity::class.java).putExtra("tab", tab))
    }

    private fun loadChildren() {
        doAsync({ ApiClient.get(this, "/family/members") }) { r ->
            if (!r.ok) { status.text = r.message(); return@doAsync }
            children.clear(); childIds.clear()
            val names = mutableListOf<String>()
            val a = r.arr()
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                children.add(o); childIds.add(o.optInt("id"))
                names.add(o.optString("name", "Figlio ${i + 1}"))
            }
            spinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, names).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>, v: View?, pos: Int, id: Long) {
                    selectedChildId = childIds.getOrNull(pos) ?: 0
                    refreshAll()
                }
                override fun onNothingSelected(p: AdapterView<*>) {}
            }
            if (names.isNotEmpty()) selectedChildId = childIds[0]
            refreshAll()
        }
    }

    private fun refreshAll() {
        if (selectedChildId <= 0) return
        loadPosition(); loadBlocks(); loadEvents()
    }

    private fun loadPosition() {
        val box = positionBox ?: return
        doAsync({ ApiClient.get(this, "/location/latest/$selectedChildId") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val o = r.json()
            val loc = o.optJSONObject("location")
            val sh = o.optJSONObject("sharing")
            if (loc == null) {
                box.addView(UiKit.row(this, "Stato", "⚠️ Nessun rilevamento disponibile"))
            } else {
                box.addView(UiKit.row(this, "Stato", if (o.optBoolean("fresh", false)) "✅ Recente" else "⚠️ Non aggiornato"))
                box.addView(UiKit.row(this, "Coordinate", "${loc.optString("lat")}, ${loc.optString("lon")}"))
                box.addView(UiKit.row(this, "Rilevato il", fmtTime(loc.optString("created_at"))))
                box.addView(UiKit.row(this, "Precisione", "${loc.optString("accuracy", "—")} m"))
            }
            box.addView(UiKit.row(this, "GPS", o.optString("gps_status", "—")))
            box.addView(UiKit.row(this, "Condivisione", if (sh?.optBoolean("enabled", false) == true) "Attiva" else "Sospesa"))
            box.addView(UiKit.row(this, "Ultima sync", fmtTime(o.optString("last_sync"))))
        }
    }

    private fun createDeviceBlock() {
        if (selectedChildId <= 0) { toast("Seleziona un figlio"); return }
        val hours = hoursInput?.text.toString().toIntOrNull() ?: 24
        if (hours <= 0 || hours > 24 * 30) { toast("Inserisci un numero di ore tra 1 e 720"); return }
        val now = Date()
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val start = fmt.format(now)
        val end = fmt.format(Date(now.time + hours * 3600L * 1000L))
        val p = JSONObject().put("child_id", selectedChildId)
            .put("start", start).put("end", end).put("note", "Dispositivo smarrito")
        doAsync({ ApiClient.postJson(this, "/admin/wb/device-blocks", p) }) { r ->
            toast(if (r.ok) "Blocco dispositivo attivato per $hours ore" else r.message())
            if (r.ok) loadBlocks()
        }
    }

    private fun loadBlocks() {
        val box = blocksBox ?: return
        doAsync({ ApiClient.get(this, "/admin/wb/device-blocks?child_id=$selectedChildId") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) { box.addView(UiKit.row(this, "Nessun blocco attivo")); return@doAsync }
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                box.addView(UiKit.row(this, o.optString("note", "Blocco dispositivo"),
                    "${fmtTime(o.optString("start"))} → ${fmtTime(o.optString("end"))}"))
                box.addView(halfButton("Termina blocco", "#2E7D32") {
                    doAsync({ ApiClient.delete(this, "/admin/wb/device-blocks/${o.optInt("id")}") }) { rr ->
                        toast(if (rr.ok) "Blocco rimosso" else rr.message())
                        if (rr.ok) loadBlocks()
                    }
                })
            }
        }
    }

    private fun requestCall(type: String) {
        if (selectedChildId <= 0) { toast("Seleziona un figlio"); return }
        val p = JSONObject().put("child_id", selectedChildId).put("type", type)
            .put("reason", "Verifica dispositivo smarrito").put("max_minutes", 5)
        doAsync({ ApiClient.postJson(this, "/calls/request", p) }) { r ->
            if (!r.ok) { toast(r.message()); return@doAsync }
            val o = r.json()
            toast(if (o.optString("status") == "accepted") "Verifica avviata (consenso già attivo)" else "Richiesta inviata al figlio")
            startActivity(Intent(this, CallSessionActivity::class.java)
                .putExtra("call_id", o.optInt("id"))
                .putExtra("call_type", type)
                .putExtra("max_seconds", o.optInt("max_seconds", 300))
                .putExtra("child_name", children.firstOrNull { it.optInt("id") == selectedChildId }?.optString("name", "Figlio") ?: "Figlio"))
        }
    }

    private fun loadEvents() {
        val box = eventsBox ?: return
        doAsync({ ApiClient.get(this, "/location/events/$selectedChildId?limit=20") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) { box.addView(UiKit.row(this, "Nessun evento recente")); return@doAsync }
            for (i in 0 until a.length()) {
                val e = a.getJSONObject(i)
                val verb = if (e.optString("kind") == "enter") "ingresso in" else "uscita da"
                box.addView(UiKit.row(this, fmtTime(e.optString("date")), "$verb ${e.optString("zone", "zona")}"))
            }
        }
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
        text = label; textSize = 12f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(Color.parseColor(color)) }
        setPadding(dp(8), dp(12), dp(8), dp(12))
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
        isClickable = true; isFocusable = true; setOnClickListener { onClick() }
    }
}
