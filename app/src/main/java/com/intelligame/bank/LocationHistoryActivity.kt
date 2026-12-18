package com.intelligame.bank

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.util.Date
import java.util.Locale

/** Cronologia personale, in sola lettura: Melissa può vedere quali dati sono stati condivisi. */
class LocationHistoryActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"
    private lateinit var box: LinearLayout
    private var map: GpsMapView? = null
    private var date: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        if (SessionManager.isAdmin()) { finish(); return }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.title(this, "I miei spostamenti", "🗺️"))
        root.addView(UiKit.subtitle(this, "Solo i rilevamenti effettivamente registrati. Nessun luogo o orario inventato."))
        root.addView(UiKit.button(this, "📅 Seleziona data") { pickDate() })
        map = GpsMapView(this).apply { layoutParams = LinearLayout.LayoutParams(-1, dp(300)).also { it.bottomMargin = dp(8) } }
        root.addView(map)
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, box))
        setContentView(UiKit.scroll(this, root))
        load()
    }

    private fun pickDate() {
        val now = Date()
        android.app.DatePickerDialog(this, { _, y, m, d ->
            date = String.format(Locale.US, "%04d-%02d-%02d", y, m + 1, d)
            load()
        }, now.year + 1900, now.month, now.date).show()
    }

    private fun load() {
        val childId = SessionManager.childId(this)
        if (childId <= 0) return
        val q = if (date != null) "?date=$date" else ""
        doAsync({ ApiClient.get(this, "/location/history/$childId$q") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val o = r.json()
            val pts = o.optJSONArray("points") ?: JSONArray()
            val arr = JSONArray()
            for (i in 0 until pts.length()) {
                val p = pts.getJSONObject(i)
                arr.put(JSONObject().put("lat", p.optString("lat")).put("lon", p.optString("lon"))
                    .put("label", "Rilevamento ${i + 1}").put("date", p.optString("created_at")))
            }
            map?.render(arr, JSONArray())
            if (pts.length() == 0) { box.addView(UiKit.row(this, "Nessun rilevamento", "Per la data selezionata")); return@doAsync }
            box.addView(UiKit.row(this, "Partenza", o.optString("start_time").replace('T', ' ').substring(0, 16)))
            box.addView(UiKit.row(this, "Arrivo", o.optString("end_time").replace('T', ' ').substring(0, 16)))
            box.addView(UiKit.row(this, "Distanza appross.", "${o.optInt("distance_m")} m"))
            for (i in 0 until pts.length()) {
                val p = pts.getJSONObject(i)
                box.addView(UiKit.row(this, p.optString("created_at").replace('T', ' ').substring(0, 16),
                    "${p.optString("lat")}, ${p.optString("lon")}"))
            }
        }
    }
}
