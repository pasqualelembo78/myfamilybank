package com.intelligame.bank

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Dashboard GPS per il genitore: mappa, stato, cronologia, zone, notifiche e impostazioni. */
class LocationTrackingActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"

    private lateinit var tabs: LinearLayout
    private lateinit var content: FrameLayout
    private lateinit var childSpinner: Spinner
    private lateinit var statusText: TextView
    private val children = mutableListOf<JSONObject>()
    private val childIds = mutableListOf<Int>()
    private var selectedChildId = 0
    private var currentTab = 0
    private var selectedDate: String? = null
    private var mapView: GpsMapView? = null
    private val tabLabels = listOf("Mappa", "Posizione", "Cronologia", "Zone", "Notifiche", "Impostazioni")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        if (!SessionManager.isAdmin()) { finish(); return }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.title(this, "Posizione e spostamenti", "📍"))
        root.addView(UiKit.subtitle(this, "Dati GPS reali, con consenso esplicito. Nessuna posizione vecchia viene mostrata come attuale."))
        statusText = TextView(this).apply { textSize = 11f; setTextColor(Color.parseColor(UiKit.TEXT_DIM)) }
        root.addView(statusText)
        childSpinner = Spinner(this)
        root.addView(UiKit.section(this, "Figlio"))
        root.addView(childSpinner)
        tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabLabels.forEachIndexed { i, label ->
            tabs.addView(tabButton(label, i))
        }
        val scroller = HorizontalScrollView(this).apply { addView(tabs) }
        root.addView(scroller)
        content = FrameLayout(this).apply { layoutParams = LinearLayout.LayoutParams(-1, 0, 1f) }
        root.addView(content)
        setContentView(root)
        showTab(intent.getIntExtra("tab", 0).coerceIn(0, tabLabels.lastIndex))
        loadChildren()
    }

    override fun onResume() {
        super.onResume()
        if (SessionManager.isLoggedIn(this) && selectedChildId > 0) refreshCurrent()
    }

    private fun tabButton(label: String, index: Int): TextView = TextView(this).apply {
        text = label; textSize = 11f; gravity = Gravity.CENTER
        setPadding(dp(10), dp(8), dp(10), dp(8))
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(4) }
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(8).toFloat()
            setColor(Color.parseColor(if (index == currentTab) "#3F51B5" else UiKit.BG_CARD))
        }
        setTextColor(Color.WHITE)
        isClickable = true; isFocusable = true
        setOnClickListener { showTab(index) }
    }

    private fun showTab(index: Int) {
        currentTab = index
        for (i in 0 until tabs.childCount) {
            val tv = tabs.getChildAt(i) as TextView
            tv.background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(Color.parseColor(if (i == index) "#3F51B5" else UiKit.BG_CARD))
            }
            tv.typeface = if (i == index) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        content.removeAllViews()
        mapView = null
        when (index) {
            0 -> buildMapTab()
            1 -> buildCurrentTab()
            2 -> buildHistoryTab()
            3 -> buildZonesTab()
            4 -> buildNotificationsTab()
            5 -> buildSettingsTab()
        }
        if (selectedChildId > 0) refreshCurrent()
    }

    private fun buildMapTab() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        mapView = GpsMapView(this).apply { layoutParams = LinearLayout.LayoutParams(-1, dp(360)).also { it.bottomMargin = dp(8) } }
        box.addView(mapView)
        box.addView(UiKit.row(this, "Mappa", "Marcatori = rilevamenti · Linea = percorso · Cerchi = zone"))
        content.addView(box)
    }

    private fun buildCurrentTab() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(UiKit.card(this,
            UiKit.row(this, "Stato", "Caricamento…"),
            UiKit.row(this, "Indirizzo", "Non disponibile dalle coordinate"),
            UiKit.row(this, "Latitudine", "—"), UiKit.row(this, "Longitudine", "—"),
            UiKit.row(this, "Ultimo rilevamento", "—"), UiKit.row(this, "Precisione", "—"),
            UiKit.row(this, "Velocità", "—"), UiKit.row(this, "GPS", "—"),
            UiKit.row(this, "Condivisione", "—"), UiKit.row(this, "Connessione", "—"),
            UiKit.row(this, "Ultima sincronizzazione", "—")
        ).also { it.tag = "statusCard" })
        box.addView(UiKit.button(this, "Aggiorna ora") { refreshCurrent() })
        content.addView(box)
    }

    private fun buildHistoryTab() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(UiKit.row(this, "Data", selectedDate ?: "Oggi"))
        box.addView(UiKit.button(this, "📅 Seleziona data") { showDatePicker() })
        val map = GpsMapView(this).apply { layoutParams = LinearLayout.LayoutParams(-1, dp(260)).also { it.bottomMargin = dp(8) } }
        box.addView(map)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; tag = "historyList" }
        box.addView(UiKit.card(this, list))
        content.addView(box)
        content.tag = map
    }

    private fun buildZonesTab() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; tag = "zoneList" }
        box.addView(UiKit.card(this, list))
        box.addView(UiKit.button(this, "➕ Nuova zona", "#2E7D32") { showZoneDialog(null) })
        content.addView(box)
    }

    private fun buildNotificationsTab() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; tag = "eventList" }
        box.addView(UiKit.card(this, list))
        box.addView(UiKit.button(this, "Aggiorna eventi") { refreshCurrent() })
        content.addView(box)
    }

    private fun buildSettingsTab() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val retention = EditText(this).apply { hint = "Giorni di conservazione (1-365)"; inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        retention.tag = "retentionInput"
        box.addView(UiKit.card(this, UiKit.row(this, "Conservazione cronologia", "I dati scaduti vengono eliminati automaticamente"), retention))
        box.addView(UiKit.button(this, "Salva conservazione") {
            val days = retention.text.toString().toIntOrNull() ?: 90
            doAsync({ ApiClient.patchJson(this, "/location/retention", JSONObject().put("days", days)) }) { r ->
                toast(if (r.ok) "Conservazione aggiornata" else r.message())
            }
        })
        box.addView(UiKit.card(this,
            UiKit.row(this, "Raccolta", "Coordinate, precisione, velocità e orario dei soli rilevamenti GPS"),
            UiKit.row(this, "Condivisione", "Nessuna condivisione con servizi pubblicitari o advertising ID"),
            UiKit.row(this, "Accesso", "Solo i genitori della famiglia autenticati"),
            UiKit.row(this, "Trasferimento", "HTTPS (vedi configurazione reverse proxy)")
        ))
        content.addView(box)
        doAsync({ ApiClient.get(this, "/location/retention") }) { r ->
            if (r.ok) retention.setText(r.json().optInt("days", 90).toString())
        }
    }

    private fun loadChildren() {
        doAsync({ ApiClient.get(this, "/family/members") }) { r ->
            if (!r.ok) { statusText.text = r.message(); return@doAsync }
            children.clear(); childIds.clear()
            val names = mutableListOf<String>()
            val a = r.arr()
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                children.add(o); childIds.add(o.optInt("id"))
                names.add(o.optString("name", "Figlio ${i + 1}"))
            }
            childSpinner.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, names).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            childSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>, v: View?, pos: Int, id: Long) {
                    selectedChildId = childIds.getOrNull(pos) ?: 0
                    refreshCurrent()
                }
                override fun onNothingSelected(p: AdapterView<*>) {}
            }
            if (names.isNotEmpty()) { selectedChildId = childIds[0]; refreshCurrent() }
        }
    }

    private fun refreshCurrent() {
        if (selectedChildId <= 0) return
        when (currentTab) {
            0, 1 -> loadLatest()
            2 -> loadHistory()
            3 -> loadZones()
            4 -> loadEvents()
        }
    }

    private fun loadLatest() {
        doAsync({ ApiClient.get(this, "/location/latest/$selectedChildId") }) { r ->
            if (!r.ok) { statusText.text = r.message(); return@doAsync }
            val o = r.json()
            statusText.text = "Stato sincronizzato: ${fmtTime(o.optString("last_sync"))}"
            val loc = o.optJSONObject("location")
            if (currentTab == 1) fillStatusCard(o, loc)
            if (currentTab == 0) {
                val pts = JSONArray()
                val zones = JSONArray()
                if (loc != null) pts.put(pointOf(loc, "Posizione attuale"))
                doAsync({ ApiClient.get(this, "/admin/zones/$selectedChildId") }) { zr ->
                    if (zr.ok) {
                        val za = zr.arr()
                        for (i in 0 until za.length()) zones.put(za.getJSONObject(i))
                    }
                    if (loc != null) {
                        mapView?.render(pts, zones)
                        mapView?.setView(loc.optDouble("lat"), loc.optDouble("lon"), 15)
                    } else {
                        mapView?.clear()
                        mapView?.setView(41.9, 12.5, 6)
                    }
                }
            }
            // La coda offline non viene mostrata come posizione: solo come stato di sincronizzazione.
            o.optJSONObject("sharing")?.let { sh ->
                if (!sh.optBoolean("enabled", false)) statusText.text = "Condivisione sospesa dall'utente"
            }
        }
    }

    private fun fillStatusCard(o: JSONObject, loc: JSONObject?) {
        val card = findViewWithTag("statusCard") as? LinearLayout ?: return
        fun setRow(index: Int, value: String) {
            val row = card.getChildAt(index) as? LinearLayout ?: return
            if (row.childCount > 1) (row.getChildAt(1) as TextView).text = value
        }
        if (loc == null) {
            setRow(0, "⚠️ Nessun rilevamento disponibile")
            setRow(1, "—"); setRow(2, "—"); setRow(3, "—")
            setRow(4, "—"); setRow(5, "—"); setRow(6, "—")
        } else {
            val fresh = o.optBoolean("fresh", false)
            setRow(0, if (fresh) "✅ Posizione aggiornata" else "⚠️ Posizione non aggiornata")
            setRow(1, "Non disponibile")
            setRow(2, fmtNum(loc.optString("lat")))
            setRow(3, fmtNum(loc.optString("lon")))
            setRow(4, fmtTime(loc.optString("created_at")))
            setRow(5, loc.optString("accuracy").ifBlank { "—" } + " m")
            val speed = optDoubleOrNull(loc, "speed_mps")
            setRow(6, if (speed == null) "—" else String.format(Locale.ITALY, "%.1f km/h", speed * 3.6))
        }
        val gps = when (o.optString("gps_status")) {
            "ok" -> "✅ Attivo"; "stale" -> "⚠️ Regressione/assenza fix"
            "gps_disabled" -> "❌ GPS disattivato"; "permission_denied" -> "❌ Permesso negato"
            else -> "❓ Sconosciuto"
        }
        val sharing = when {
            !o.optJSONObject("sharing")?.optBoolean("enabled", false)!! -> "⏸ Sospesa"
            else -> "✅ Attiva"
        }
        setRow(7, gps); setRow(8, sharing)
        setRow(9, when (o.optString("device_status")) {
            "online" -> "✅ Online"; "offline" -> "❌ Offline"; else -> "❓ Sconosciuto"
        })
        setRow(10, fmtTime(o.optString("last_sync")))
    }

    private fun loadHistory() {
        val q = if (selectedDate != null) "?date=$selectedDate" else ""
        doAsync({ ApiClient.get(this, "/location/history/$selectedChildId$q") }) { r ->
            if (!r.ok) { statusText.text = r.message(); return@doAsync }
            val o = r.json()
            val pts = o.optJSONArray("points") ?: JSONArray()
            val map = content.tag as? GpsMapView
            val zones = JSONArray()
            doAsync({ ApiClient.get(this, "/admin/zones/$selectedChildId") }) { zr ->
                if (zr.ok) for (i in 0 until zr.arr().length()) zones.put(zr.arr().getJSONObject(i))
                val arr = JSONArray()
                for (i in 0 until pts.length()) arr.put(pointOf(pts.getJSONObject(i), "Rilevamento ${i + 1}"))
                map?.render(arr, zones)
            }
            val list = findViewWithTag("historyList") as? LinearLayout ?: return@doAsync
            list.removeAllViews()
            if (pts.length() == 0) {
                list.addView(UiKit.row(this, "Nessun dato", "Nessun rilevamento per la data selezionata"))
                return@doAsync
            }
            list.addView(UiKit.row(this, "Partenza", fmtTime(o.optString("start_time"))))
            list.addView(UiKit.row(this, "Arrivo", fmtTime(o.optString("end_time"))))
            list.addView(UiKit.row(this, "Distanza appross.", "${o.optInt("distance_m")} m"))
            val segs = o.optJSONArray("segments") ?: JSONArray()
            for (i in 0 until segs.length()) {
                val s = segs.getJSONObject(i)
                list.addView(UiKit.row(this, "Tratta ${i + 1}", "${s.optInt("distance_m")} m · ${s.optInt("duration_s")} s"))
            }
            val stops = o.optJSONArray("stops") ?: JSONArray()
            for (i in 0 until stops.length()) {
                val s = stops.getJSONObject(i)
                list.addView(UiKit.row(this, "Sosta rilevata", "${fmtTime(s.optString("start"))} → ${fmtTime(s.optString("end"))}"))
            }
            for (i in 0 until pts.length()) {
                val p = pts.getJSONObject(i)
                list.addView(UiKit.row(this, fmtTime(p.optString("created_at")),
                    "${fmtNum(p.optString("lat"))}, ${fmtNum(p.optString("lon"))}"))
            }
        }
    }

    private fun loadZones() {
        doAsync({ ApiClient.get(this, "/admin/zones/$selectedChildId") }) { r ->
            val list = findViewWithTag("zoneList") as? LinearLayout ?: return@doAsync
            list.removeAllViews()
            if (!r.ok) { list.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) { list.addView(UiKit.row(this, "Nessuna zona configurata")); return@doAsync }
            for (i in 0 until a.length()) {
                val z = a.getJSONObject(i)
                list.addView(UiKit.row(this, z.optString("name"), "${z.optInt("radius_m")} m · ${if (z.optBoolean("enabled")) "attiva" else "disattivata"}"))
                list.addView(UiKit.row(this, "Notifiche", "Ingresso: ${if (z.optBoolean("notify_enter")) "sì" else "no"} · Uscita: ${if (z.optBoolean("notify_exit")) "sì" else "no"}"))
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(halfButton("Modifica", "#1565C0") { showZoneDialog(z) })
                row.addView(halfButton("Elimina", "#C62828") {
                    doAsync({ ApiClient.delete(this, "/admin/zones/${z.optInt("id")}") }) { rr ->
                        toast(if (rr.ok) "Zona eliminata" else rr.message()); loadZones()
                    }
                })
                list.addView(row)
            }
        }
    }

    private fun loadEvents() {
        doAsync({ ApiClient.get(this, "/location/events/$selectedChildId?limit=60") }) { r ->
            val list = findViewWithTag("eventList") as? LinearLayout ?: return@doAsync
            list.removeAllViews()
            if (!r.ok) { list.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) { list.addView(UiKit.row(this, "Nessun evento")); return@doAsync }
            for (i in 0 until a.length()) {
                val e = a.getJSONObject(i)
                val verb = if (e.optString("kind") == "enter") "è arrivata a" else "è uscita da"
                list.addView(UiKit.row(this, e.optString("date"), "${childName()} $verb ${e.optString("zone")}"))
            }
        }
    }

    private fun showZoneDialog(zone: JSONObject?) {
        if (selectedChildId <= 0) { toast("Seleziona un figlio"); return }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(8)) }
        val name = EditText(this).apply { hint = "Nome zona (Casa, Scuola, Nonni…)" }
        val lat = EditText(this).apply { hint = "Latitudine"; inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED }
        val lon = EditText(this).apply { hint = "Longitudine"; inputType = lat.inputType }
        val radius = EditText(this).apply { hint = "Raggio in metri"; inputType = android.text.InputType.TYPE_CLASS_NUMBER; setText("150") }
        val enabled = CheckBox(this).apply { text = "Zona attiva"; isChecked = true }
        val enter = CheckBox(this).apply { text = "Notifica ingresso"; isChecked = true }
        val exit = CheckBox(this).apply { text = "Notifica uscita"; isChecked = true }
        if (zone != null) {
            name.setText(zone.optString("name")); lat.setText(zone.optString("lat")); lon.setText(zone.optString("lon"))
            radius.setText(zone.optInt("radius_m").toString())
            enabled.isChecked = zone.optBoolean("enabled"); enter.isChecked = zone.optBoolean("notify_enter"); exit.isChecked = zone.optBoolean("notify_exit")
        } else {
            LocationStore.lastFix(this)?.let { lat.setText(it.optString("lat")); lon.setText(it.optString("lon")) }
        }
        box.addView(TextView(this).apply { text = "Tocca la mappa per impostare la posizione della zona:"; textSize = 11f; setTextColor(Color.parseColor(UiKit.ACCENT)) })
        val picker = GpsMapView(this).apply { layoutParams = LinearLayout.LayoutParams(-1, dp(200)) }
        picker.onMapClick = { la, lo ->
            lat.setText(String.format(Locale.US, "%.7f", la))
            lon.setText(String.format(Locale.US, "%.7f", lo))
        }
        LocationStore.lastFix(this)?.let { picker.setView(it.optDouble("lat", 41.9), it.optDouble("lon", 12.5), 14) }
        box.addView(picker)
        listOf(name, lat, lon, radius, enabled, enter, exit).forEach { box.addView(it) }
        box.addView(TextView(this).apply { text = "Puoi anche inserire le coordinate manualmente."; textSize = 11f; setTextColor(Color.parseColor(UiKit.TEXT_DIM)) })
        android.app.AlertDialog.Builder(this).setTitle(if (zone == null) "Nuova zona sicura" else "Modifica zona")
            .setView(box)
            .setPositiveButton("Salva") { _, _ ->
                val p = JSONObject().put("child_id", selectedChildId).put("name", name.text.toString())
                    .put("lat", lat.text.toString().toDoubleOrNull() ?: 0.0)
                    .put("lon", lon.text.toString().toDoubleOrNull() ?: 0.0)
                    .put("radius_m", radius.text.toString().toIntOrNull() ?: 150)
                    .put("enabled", enabled.isChecked).put("notify_enter", enter.isChecked).put("notify_exit", exit.isChecked)
                val path = if (zone == null) "/admin/zones" else "/admin/zones/${zone.optInt("id")}"
                val call = { if (zone == null) ApiClient.postJson(this, path, p) else ApiClient.patchJson(this, path, p) }
                doAsync(call) { rr -> toast(if (rr.ok) "Zona salvata" else rr.message()); loadZones() }
            }.setNegativeButton("Annulla", null).show()
    }

    private fun showDatePicker() {
        val now = Date()
        val d = android.app.DatePickerDialog(this, { _, y, m, day ->
            selectedDate = String.format(Locale.US, "%04d-%02d-%02d", y, m + 1, day)
            showTab(2)
        }, now.year + 1900, now.month, now.date)
        d.show()
    }

    private fun pointOf(loc: JSONObject, label: String): JSONObject = JSONObject()
        .put("lat", loc.optString("lat")).put("lon", loc.optString("lon"))
        .put("label", label).put("date", fmtTime(loc.optString("created_at")))

    private fun fmtTime(iso: String?): String {
        if (iso.isNullOrBlank()) return "—"
        return try {
            val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
            val d = f.parse(iso.substring(0, minOf(19, iso.length))) ?: return iso
            SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.ITALY).format(d)
        } catch (_: Exception) { iso }
    }

    private fun fmtNum(v: String): String = v.toDoubleOrNull()?.let { String.format(Locale.ITALY, "%.6f", it) } ?: "—"

    private fun optDoubleOrNull(o: JSONObject, key: String): Double? = try {
        if (o.isNull(key)) null else o.getDouble(key)
    } catch (_: Exception) { null }

    private fun childName(): String = children.firstOrNull { it.optInt("id") == selectedChildId }?.optString("name", "Il figlio") ?: "Il figlio"

    private fun halfButton(label: String, color: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label; textSize = 11f; gravity = Gravity.CENTER; setTextColor(Color.WHITE)
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(Color.parseColor(color)) }
        setPadding(dp(6), dp(10), dp(6), dp(10))
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
        isClickable = true; isFocusable = true; setOnClickListener { onClick() }
    }

    private fun findViewWithTag(tag: String): View? {
        fun find(v: View): View? {
            if (v.tag == tag) return v
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) {
                    val found = find(v.getChildAt(i))
                    if (found != null) return found
                }
            }
            return null
        }
        return find(content)
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
