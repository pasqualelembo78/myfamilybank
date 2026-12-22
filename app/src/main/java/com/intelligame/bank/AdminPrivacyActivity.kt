package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.*
import org.json.JSONObject

/** Panoramica privacy lato genitore: consensi, condivisione GPS e conservazione dati. */
class AdminPrivacyActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"

    private lateinit var status: TextView
    private lateinit var spinner: Spinner
    private var consentBox: LinearLayout? = null
    private var sharingBox: LinearLayout? = null
    private var retentionInput: EditText? = null
    private var notifBox: LinearLayout? = null
    private val children = mutableListOf<JSONObject>()
    private val childIds = mutableListOf<Int>()
    private var selectedChildId = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        if (!SessionManager.isAdmin()) { finish(); return }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply { setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize = 12f }
        root.addView(UiKit.title(this, "Privacy e autorizzazioni", "🔐"))
        root.addView(UiKit.subtitle(this, "Consensi e dati del figlio. Il consenso audio/video si configura sul dispositivo User."))
        root.addView(status)
        root.addView(UiKit.section(this, "Figlio"))
        spinner = Spinner(this)
        root.addView(spinner)

        root.addView(UiKit.section(this, "Consensi audio, video e ascolto ambientale"))
        consentBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, consentBox!!))
        root.addView(UiKit.button(this, "📞 Registro consensi e sessioni", "#455A64") {
            startActivity(Intent(this, CallRequestActivity::class.java))
        })

        root.addView(UiKit.section(this, "Condivisione posizione"))
        sharingBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, sharingBox!!))
        root.addView(UiKit.button(this, "📍 Posizione, zone e notifiche GPS", "#1565C0") {
            startActivity(Intent(this, LocationTrackingActivity::class.java).putExtra("tab", 0))
        })

        root.addView(UiKit.section(this, "Conservazione cronologia GPS"))
        retentionInput = EditText(this).apply {
            hint = "Giorni di conservazione (1-365)"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val retentionCard = UiKit.card(this, retentionInput!!)
        retentionCard.addView(UiKit.button(this, "Salva conservazione", "#00897B") { saveRetention() })
        root.addView(retentionCard)

        root.addView(UiKit.section(this, "Notifiche recenti"))
        notifBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, notifBox!!))

        setContentView(UiKit.scroll(this, root))
        loadChildren()
        loadRetention()
        loadNotifications()
    }

    override fun onResume() {
        super.onResume()
        if (SessionManager.isLoggedIn(this) && selectedChildId > 0) refreshChild()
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
                    refreshChild()
                }
                override fun onNothingSelected(p: AdapterView<*>) {}
            }
            if (names.isNotEmpty()) selectedChildId = childIds[0]
            refreshChild()
        }
    }

    private fun refreshChild() {
        if (selectedChildId <= 0) return
        loadConsent(); loadSharing()
    }

    private fun loadConsent() {
        val box = consentBox ?: return
        doAsync({ ApiClient.get(this, "/calls/consent?child_id=$selectedChildId") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val o = r.json()
            val active = o.optBoolean("enabled", false) && o.optBoolean("permissions_granted", false)
            box.addView(UiKit.row(this, "Stato", if (active) "✅ Consenso attivo" else "⏸ Non attivo"))
            box.addView(UiKit.row(this, "Chiamate audio", yesNo(o.optBoolean("audio", false))))
            box.addView(UiKit.row(this, "Videochiamate", yesNo(o.optBoolean("video", false))))
            box.addView(UiKit.row(this, "Ascolto ambientale", yesNo(o.optBoolean("ambient", false))))
            box.addView(UiKit.row(this, "Permessi Android", yesNo(o.optBoolean("permissions_granted", false))))
            box.addView(TextView(this).apply {
                text = "L'attivazione e la revoca dei consensi avvengono solo sul dispositivo del figlio."
                textSize = 11f; setTextColor(Color.parseColor(UiKit.TEXT_DIM)); setPadding(0, dp(8), 0, 0)
            })
        }
    }

    private fun loadSharing() {
        val box = sharingBox ?: return
        doAsync({ ApiClient.get(this, "/location/latest/$selectedChildId") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val o = r.json()
            val sh = o.optJSONObject("sharing")
            box.addView(UiKit.row(this, "Condivisione", if (sh?.optBoolean("enabled", false) == true) "✅ Attiva" else "⏸ Sospesa dal figlio"))
            box.addView(UiKit.row(this, "Stato GPS", o.optString("gps_status", "—")))
            box.addView(UiKit.row(this, "Ultima sincronizzazione", o.optString("last_sync", "—")))
        }
    }

    private fun loadRetention() {
        doAsync({ ApiClient.get(this, "/location/retention") }) { r ->
            if (r.ok) retentionInput?.setText(r.json().optInt("days", 90).toString())
        }
    }

    private fun saveRetention() {
        val days = retentionInput?.text.toString().toIntOrNull() ?: 90
        doAsync({ ApiClient.patchJson(this, "/location/retention", JSONObject().put("days", days)) }) { r ->
            Toast.makeText(this, if (r.ok) "Conservazione aggiornata a $days giorni" else r.message(), Toast.LENGTH_SHORT).show()
        }
    }

    private fun loadNotifications() {
        val box = notifBox ?: return
        doAsync({ ApiClient.get(this, "/notifications") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) { box.addView(UiKit.row(this, "Nessuna notifica")); return@doAsync }
            for (i in 0 until minOf(a.length(), 10)) {
                val n = a.getJSONObject(i)
                box.addView(UiKit.row(this, n.optString("title"), n.optString("date", "")))
            }
        }
    }

    private fun yesNo(v: Boolean) = if (v) "✅ Sì" else "❌ No"
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
