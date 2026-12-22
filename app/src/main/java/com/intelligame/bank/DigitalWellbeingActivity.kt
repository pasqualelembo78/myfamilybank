package com.intelligame.bank

import android.graphics.Color
import android.os.Bundle
import android.content.pm.PackageManager
import android.content.pm.PackageManager.PackageInfoFlags
import android.view.Gravity
import android.view.View
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Dashboard genitore per la Gestione del Tempo Digitale (Digital Wellbeing).
 * Riusa le sezioni già presenti (Figlio, card, bottoni) e si collega agli
 * endpoint del backend: /admin/wb/dashboard, /admin/wb/app-limits,
 * /admin/wb/time-blocks, /admin/wb/remote-blocks, /admin/wb/device-blocks.
 */
class DigitalWellbeingActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"

    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private val children = mutableListOf<JSONObject>()
    private val childIds = mutableListOf<Int>()
    private var selectedChildId = 0

    private var usageBox: LinearLayout? = null
    private var limitsBox: LinearLayout? = null
    private var blocksBox: LinearLayout? = null
    private var remoteBox: LinearLayout? = null
    private var deviceBox: LinearLayout? = null
    private var appsBox: LinearLayout? = null

    private var totalLimitInput: EditText? = null
    private var blockStartInput: EditText? = null
    private var blockEndInput: EditText? = null
    private var blockModeInput: EditText? = null
    private var devStartInput: EditText? = null
    private var devEndInput: EditText? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply { setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize = 12f }
        root.addView(UiKit.title(this, "Digital Wellbeing", "🕒"))
        root.addView(UiKit.subtitle(this, "Monitoraggio utilizzo, limiti per app, fasce orarie e blocchi remoti."))
        root.addView(status)

        root.addView(UiKit.section(this, "Figlio"))
        val spinner = Spinner(this).apply { layoutParams = LinearLayout.LayoutParams(-1, -2) }
        root.addView(spinner)

        root.addView(UiKit.section(this, "Monitoraggio utilizzo"))
        usageBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, usageBox!!))

        root.addView(UiKit.section(this, "App del figlio"))
        appsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, appsBox!!))
        root.addView(UiKit.button(this, "Sincronizza app ora (merge)", "#00897B") { syncInstalledNow() })

        root.addView(UiKit.section(this, "Limiti"))
        totalLimitInput = EditText(this).apply { hint = "Limite giornaliero totale (minuti)"; setText("120") }
        root.addView(totalLimitInput)
        root.addView(UiKit.button(this, "Salva limite totale", "#00897B") { saveTotalLimit() })
        limitsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, limitsBox!!))

        root.addView(UiKit.section(this, "Programmi (fasce orarie)"))
        val presetMode = intent.getStringExtra("mode")?.lowercase()
        blockStartInput = EditText(this).apply {
            hint = "Inizio (HH:MM)"
            setText(if (presetMode == "night") "21:00" else "08:00")
        }
        blockEndInput = EditText(this).apply {
            hint = "Fine (HH:MM, stesso giorno)"
            setText(when (presetMode) {
                "study" -> "13:00"
                "night" -> "23:59"
                else -> "20:00"
            })
        }
        blockModeInput = EditText(this).apply {
            hint = "Modo (study|night|free)"
            setText(presetMode ?: "free")
        }
        root.addView(blockStartInput); root.addView(blockEndInput); root.addView(blockModeInput)
        root.addView(UiKit.button(this, "Aggiungi fascia", "#00897B") { addTimeBlock() })
        blocksBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, blocksBox!!))

        root.addView(UiKit.section(this, "Blocchi remoti"))
        remoteBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, remoteBox!!))

        root.addView(UiKit.section(this, "Blocco temporaneo dispositivo"))
        devStartInput = EditText(this).apply { hint = "Inizio (yyyy-MM-ddTHH:mm:ss)" }
        devEndInput = EditText(this).apply { hint = "Fine (yyyy-MM-ddTHH:mm:ss)" }
        root.addView(devStartInput); root.addView(devEndInput)
        root.addView(UiKit.button(this, "Crea blocco dispositivo", "#C62828") { addDeviceBlock() })
        deviceBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, deviceBox!!))

        setContentView(UiKit.scroll(this, root))
        loadChildren(spinner)
    }

    private fun loadChildren(spinner: Spinner) {
        doAsync({ ApiClient.get(this, "/family/members") }) { r ->
            if (!r.ok) { status.text = r.message(); return@doAsync }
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
                    refreshAll()
                }
                override fun onNothingSelected(parent: AdapterView<*>) {}
            }
            if (names.isNotEmpty()) selectedChildId = childIds[0]
            refreshAll()
        }
    }

    private fun refreshAll() {
        loadTotalLimit(); refreshUsage(); loadAppLimits(); loadTimeBlocks(); loadRemoteBlocks(); loadDeviceBlocks(); loadInstalled()
    }

    private fun syncInstalledNow() {
        val cid = selectedChildId
        if (cid <= 0) { toast("Seleziona un figlio"); return }
        val pm = packageManager
        val installed = try {
            pm.getInstalledPackages(PackageInfoFlags.of(0)).map { it.packageName }
        } catch (_: Exception) { emptyList<String>() }
        val p = JSONObject().put("child_id", cid).put("packages", installed)
        doAsync({ ApiClient.postJson(this, "/wb/installed/sync", p) }) { r ->
            toast(if (r.ok) "Elenco aggiornato (${r.json().optInt("added", 0)} nuove app)" else r.message())
            loadInstalled()
        }
    }

    private fun loadInstalled() {
        val box = appsBox ?: return
        val cid = selectedChildId
        if (cid <= 0) { box.addView(UiKit.row(this, "Seleziona un figlio")); return }
        doAsync({ ApiClient.get(this, "/admin/wb/installed?child_id=$cid") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) { box.addView(UiKit.row(this, "Nessuna app registrata")); return@doAsync }
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val pkg = o.optString("package_name", "-")
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(UiKit.row(this, pkg, "in uso / registrata"))
                // Blocco remoto sul package
                row.addView(halfButton("Blocca", "#C62828") {
                    doAsync({ ApiClient.postJson(this, "/admin/wb/remote-blocks", JSONObject()
                        .put("child_id", cid).put("action", "block").put("package_name", pkg)) }) { rr -> loadInstalled() }
                })
                // Rimuovi dal registro
                row.addView(halfButton("Rimuovi", "#455A64") {
                    doAsync({ ApiClient.delete(this, "/admin/wb/installed/$pkg") }) { rr -> loadInstalled() }
                })
                box.addView(row)
            }
        }
    }

    private fun refreshUsage() {
        val box = usageBox ?: return
        val cid = selectedChildId
        if (cid <= 0) { box.addView(UiKit.row(this, "Seleziona un figlio")); return }
        doAsync({ ApiClient.get(this, "/wb/state?child_id=$cid") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val d = r.json()
            box.addView(UiKit.row(this, "Totale oggi", "${d.optInt("total_minutes", 0)} min (limite ${d.optInt("total_limit_minutes", 0)} min)"))
            val a = d.optJSONArray("apps")
            if (a == null) return@doAsync
            for (i in 0 until a.length()) {
                val x = a.getJSONObject(i)
                val label = "${x.optString("package_name", "-")} · ${x.optInt("minutes", 0)} min (limite ${x.optInt("limit_minutes", 0)})"
                val extra = if (x.optBoolean("blocked", false)) " ❌ bloccata" else ""
                box.addView(UiKit.row(this, label, extra))
            }
        }
    }

    private fun loadTotalLimit() {
        val input = totalLimitInput ?: return
        val cid = selectedChildId
        if (cid <= 0) return
        doAsync({ ApiClient.get(this, "/rules?child_id=$cid") }) { r ->
            if (r.ok) {
                val a = r.arr()
                if (a.length() > 0) input.setText(a.getJSONObject(0).optInt("daily_limit_minutes", 120).toString())
            }
        }
    }

    private fun saveTotalLimit() {
        val cid = selectedChildId
        if (cid <= 0) { toast("Seleziona un figlio"); return }
        val v = totalLimitInput?.text.toString().toIntOrNull() ?: 120
        doAsync({ ApiClient.postJson(this, "/admin/rules", JSONObject()
            .put("child_id", cid).put("daily_limit_minutes", v)) }) { r -> toast(if (r.ok) "Limite totale salvato" else r.message()) }
    }

    private fun loadAppLimits() {
        val box = limitsBox ?: return
        val cid = selectedChildId
        if (cid <= 0) { box.addView(UiKit.row(this, "Seleziona un figlio")); return }
        doAsync({ ApiClient.get(this, "/admin/wb/app-limits?child_id=$cid") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) { box.addView(UiKit.row(this, "Nessun limite per app")); return@doAsync }
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val pkg = o.optString("package_name", "-")
                val lim = o.optInt("limit_minutes", 0)
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                val edit = EditText(this).apply { hint = "min"; setText(lim.toString()); inputType = android.text.InputType.TYPE_CLASS_NUMBER }
                row.addView(edit)
                row.addView(halfButton("Salva", "#00897B") {
                    val v = edit.text.toString().toIntOrNull() ?: lim
                    doAsync({ ApiClient.patchJson(this, "/admin/wb/app-limits/${o.optInt("id")}", JSONObject()
                        .put("child_id", cid).put("package_name", pkg).put("limit_minutes", v)) }) { rr ->
                        toast(if (rr.ok) "Limite salvato" else rr.message())
                        loadAppLimits()
                    }
                })
                box.addView(row)
                val win = if (o.optInt("start_minute") > 0 || o.optInt("end_minute") > 0) {
                    " · finestra ${o.optInt("start_minute")}-${o.optInt("end_minute")}"
                } else ""
                box.addView(UiKit.row(this, pkg, "${lim} min$win"))
            }
        }
    }

    private fun addTimeBlock() {
        val cid = selectedChildId
        if (cid <= 0) { toast("Seleziona un figlio"); return }
        val start = blockStartInput?.text.toString().trim()
        val end = blockEndInput?.text.toString().trim()
        val mode = blockModeInput?.text.toString().trim().lowercase()
        if (start.isNullOrBlank() || end.isNullOrBlank() || mode.isBlank()) { toast("Compila inizio, fine e modo"); return }
        val sm = _hhmm(start)
        val em = _hhmm(end)
        if (sm == null || em == null || sm >= em || em > 1440) {
            toast("Intervallo non valido: stesso giorno, con inizio prima della fine")
            return
        }
        doAsync({ ApiClient.postJson(this, "/admin/wb/time-blocks", JSONObject()
            .put("child_id", cid).put("start_minute", sm).put("end_minute", em).put("mode", mode)) }) { r ->
            toast(if (r.ok) "Fascia creata" else r.message())
            loadTimeBlocks()
        }
    }

    private fun loadTimeBlocks() {
        val box = blocksBox ?: return
        val cid = selectedChildId
        if (cid <= 0) { box.addView(UiKit.row(this, "Seleziona un figlio")); return }
        doAsync({ ApiClient.get(this, "/admin/wb/time-blocks?child_id=$cid") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) { box.addView(UiKit.row(this, "Nessuna fascia")); return@doAsync }
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                val lbl = "${o.optString("mode", "")} ${o.optString("start", "")}-${o.optString("end", "")}"
                row.addView(UiKit.row(this, lbl, if (o.optBoolean("active", true)) "attiva" else "disattiva"))
                val ex = o.optJSONArray("exceptions")
                val exNames = if (ex == null) listOf("") else (0 until ex.length()).map { ex.getString(it) }
                row.addView(UiKit.row(this, "Eccezioni", exNames.joinToString(", ")))
                row.addView(halfButton("Elimina", "#C62828") {
                    doAsync({ ApiClient.delete(this, "/admin/wb/time-blocks/${o.optInt("id")}") }) { rr -> loadTimeBlocks() }
                })
                box.addView(row)
                val inputEx = EditText(this).apply { hint = "package" }
                val addEx = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                addEx.addView(inputEx)
                addEx.addView(halfButton("Aggiungi", "#00897B") {
                    val pkg = inputEx.text.toString().trim()
                    if (pkg.isEmpty()) return@halfButton
                    doAsync({ ApiClient.postJson(this, "/admin/wb/time-blocks/${o.optInt("id")}/exceptions", JSONObject()
                        .put("child_id", cid).put("package_name", pkg)) }) { rr -> loadTimeBlocks() }
                })
                box.addView(addEx)
            }
        }
    }

    private fun loadRemoteBlocks() {
        val box = remoteBox ?: return
        val cid = selectedChildId
        if (cid <= 0) { box.addView(UiKit.row(this, "Seleziona un figlio")); return }
        doAsync({ ApiClient.get(this, "/admin/wb/remote-blocks?child_id=$cid") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) { box.addView(UiKit.row(this, "Nessun blocco remoto")); return@doAsync }
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                val label = "${o.optString("package_name", "-")} (${o.optString("action", "")})"
                row.addView(UiKit.row(this, label, o.optString("note", "")))
                if (o.optString("action") == "block") {
                    row.addView(halfButton("Sblocca", "#2E7D32") {
                        doAsync({ ApiClient.patchJson(this, "/admin/wb/remote-blocks/${o.optInt("id")}", JSONObject()
                            .put("child_id", cid).put("action", "unblock").put("package_name", o.optString("package_name", ""))) }) { rr -> loadRemoteBlocks() }
                    })
                } else {
                    row.addView(halfButton("Blocca", "#C62828") {
                        doAsync({ ApiClient.patchJson(this, "/admin/wb/remote-blocks/${o.optInt("id")}", JSONObject()
                            .put("child_id", cid).put("action", "block").put("package_name", o.optString("package_name", ""))) }) { rr -> loadRemoteBlocks() }
                    })
                }
                row.addView(halfButton("Elimina", "#455A64") {
                    doAsync({ ApiClient.delete(this, "/admin/wb/remote-blocks/${o.optInt("id")}") }) { rr -> loadRemoteBlocks() }
                })
                box.addView(row)
            }
        }
    }

    private fun addDeviceBlock() {
        val cid = selectedChildId
        if (cid <= 0) { toast("Seleziona un figlio"); return }
        val s = devStartInput?.text.toString().trim()
        val e = devEndInput?.text.toString().trim()
        if (s.isNullOrBlank() || e.isNullOrBlank()) { toast("Compila start e fine"); return }
        doAsync({ ApiClient.postJson(this, "/admin/wb/device-blocks", JSONObject()
            .put("child_id", cid).put("start", s).put("end", e)) }) { r ->
            toast(if (r.ok) "Blocco dispositivo creato" else r.message())
            loadDeviceBlocks()
        }
    }

    private fun loadDeviceBlocks() {
        val box = deviceBox ?: return
        val cid = selectedChildId
        if (cid <= 0) { box.addView(UiKit.row(this, "Seleziona un figlio")); return }
        doAsync({ ApiClient.get(this, "/admin/wb/device-blocks?child_id=$cid") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) { box.addView(UiKit.row(this, "Nessun blocco dispositivo")); return@doAsync }
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                box.addView(UiKit.row(this, "Blocco dispositivo", "${o.optString("start", "")} - ${o.optString("end", "")}"))
            }
        }
    }

    private fun _hhmm(s: String): Int? {
        val parts = s.split(":")
        if (parts.size != 2) return null
        return try { parts[0].toInt() * 60 + parts[1].toInt() } catch (_: Exception) { null }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun halfButton(label: String, color: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 11f
        gravity = Gravity.CENTER
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(Color.parseColor(color)) }
        setPadding(dp(8), dp(12), dp(8), dp(12))
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
    }
}
