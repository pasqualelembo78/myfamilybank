package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import kotlin.concurrent.thread

/** Voce di una sezione hub: label, stato e azione opzionale. */
class HubItem(val label: String, val available: Boolean, val open: (() -> Unit)? = null)

private fun buildHub(c: android.content.Context, title: String, emoji: String, subtitle: String, items: List<HubItem>): LinearLayout {
    val dp = { v: Int -> (c.resources.displayMetrics.density * v).toInt() }
    val list = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
    list.addView(UiKit.title(c, title, emoji))
    list.addView(UiKit.subtitle(c, subtitle))
    for (item in items) {
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(Color.WHITE) }
            elevation = dp(3).toFloat()
            setPadding(dp(15), dp(14), dp(15), dp(14))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(11) }
        }
        row.addView(TextView(c).apply { text = item.label; textSize = 15f; setTextColor(Color.parseColor("#303047")); typeface = android.graphics.Typeface.DEFAULT_BOLD })
        row.addView(TextView(c).apply { text = if (item.available) "✓ Disponibile" else "• In preparazione"; textSize = 11f; setTextColor(if (item.available) Color.parseColor("#43A653") else Color.parseColor("#A87926")); setPadding(0, dp(5), 0, dp(8)) })
        item.open?.let { open -> row.addView(UiKit.button(c, "Apri  ›", "#55B7B0") { open() }) }
        list.addView(row)
    }
    return list
}

class AdminSafetyActivity : BaseNavActivity() {
    override fun activeTab() = "Sicurezza"
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        fun mapTab(tab: Int) = startActivity(Intent(this, LocationTrackingActivity::class.java).putExtra("tab", tab))
        val items = listOf(
            HubItem("GPS in tempo reale", true) { mapTab(0) },
            HubItem("Storico posizioni", true) { mapTab(2) },
            HubItem("Dispositivo e stato", true) { startActivity(Intent(this, DeviceStatusActivity::class.java)) },
            HubItem("Registro eventi", true) { startActivity(Intent(this, AppLogActivity::class.java)) },
            HubItem("Sessioni audio/video autorizzate", true) { startActivity(Intent(this, CallRequestActivity::class.java)) },
            HubItem("Messaggi e gruppi familiari", true) { startActivity(Intent(this, ChatAdminActivity::class.java)) },
            HubItem("Luoghi preferiti", true) { mapTab(3) },
            HubItem("Geofencing", true) { mapTab(3) },
            HubItem("Zone sicure", true) { mapTab(3) },
            HubItem("Dispositivo smarrito", true) { startActivity(Intent(this, LostDeviceActivity::class.java)) },
            HubItem("Controllo digitale", true) { startActivity(Intent(this, DigitalWellbeingActivity::class.java)) },
            HubItem("Regole familiari", true) { startActivity(Intent(this, ParentalControlActivity::class.java)) },
            HubItem("Privacy e autorizzazioni", true) { startActivity(Intent(this, AdminPrivacyActivity::class.java)) },
            HubItem("Check-in", true) { startActivity(Intent(this, AdminSafetyAlertsActivity::class.java).putExtra("tab", "checkin")) },
            HubItem("SOS", true) { startActivity(Intent(this, AdminSafetyAlertsActivity::class.java).putExtra("tab", "sos")) },
            HubItem("Contatti emergenza", true) { startActivity(Intent(this, AdminEmergencyContactsActivity::class.java)) }
        )
        setContentView(UiKit.scroll(this, buildHub(this, "Sicurezza (Admin)", "🛡️", "Funzionalità di sicurezza del genitore.", items)))
    }
}

class AdminBankActivity : BaseNavActivity() {
    override fun activeTab() = "Bank"
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        val items = listOf(
            HubItem("Portafogli figli", true) { startActivity(Intent(this, AccountsActivity::class.java)) },
            HubItem("Saldo MVC", true) { startActivity(Intent(this, MvcInfoActivity::class.java)) },
            HubItem("Movimenti", true) { startActivity(Intent(this, MovementsActivity::class.java)) },
            HubItem("Attività", true) { startActivity(Intent(this, ActivitiesActivity::class.java)) },
            HubItem("Premi", true) { startActivity(Intent(this, RewardsActivity::class.java)) },
            HubItem("Recompense pubblicitarie", true) { startActivity(Intent(this, CommercialActivity::class.java)) },
            HubItem("Accrediti e addebiti", true) { startActivity(Intent(this, MovementsActivity::class.java)) },
            HubItem("Configurazione MVC", true) { startActivity(Intent(this, SettingsActivity::class.java)) },
            HubItem("Obiettivi risparmio", true) { startActivity(Intent(this, GoalsActivity::class.java)) },
            HubItem("Paghette automatiche", false)
        )
        setContentView(UiKit.scroll(this, buildHub(this, "Bank (Admin)", "🏦", "Funzionalità di gestione del denaro.", items)))
    }
}

class KidsSafetyActivity : BaseNavActivity() {
    override fun activeTab() = "Sicurezza"
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        val items = listOf(
            HubItem("Stato condivisione GPS", true) { startActivity(Intent(this, LocationSharingActivity::class.java)) },
            HubItem("Posizione condivisa", true) { startActivity(Intent(this, GpsMapView::class.java)) },
            HubItem("Stato dispositivo", true) { startActivity(Intent(this, DeviceStatusActivity::class.java)) },
            HubItem("Sessioni audio/video attive", true) { startActivity(Intent(this, CallRequestActivity::class.java)) },
            HubItem("Registro consensi e sessioni", true) { startActivity(Intent(this, CallConsentActivity::class.java)) },
            HubItem("Check-in", true) { startActivity(Intent(this, KidsSafetyCheckActivity::class.java).putExtra("tab", "checkin")) },
            HubItem("SOS", true) { startActivity(Intent(this, KidsSafetyCheckActivity::class.java).putExtra("tab", "sos")) },
            HubItem("Contatti emergenza", true) { startActivity(Intent(this, KidsSafetyCheckActivity::class.java).putExtra("tab", "contacts")) }
        )
        setContentView(UiKit.scroll(this, buildHub(this, "Sicurezza (Kids)", "🛡️", "Sicurezza del figlio.", items)))
    }
}

class KidsProfileActivity : BaseNavActivity() {
    override fun activeTab() = "Profilo"
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        val items = listOf(
            HubItem("Dati personali", true) { startActivity(Intent(this, FamilyActivity::class.java)) },
            HubItem("Obiettivi risparmio", true) { startActivity(Intent(this, GoalsActivity::class.java)) },
            HubItem("Notifiche", true) { startActivity(Intent(this, AppLogActivity::class.java)) },
            HubItem("Chat familiare", true) { startActivity(Intent(this, ChatActivity::class.java)) },
            HubItem("Impostazioni", true) { startActivity(Intent(this, SettingsActivity::class.java)) },
            HubItem("Dispositivi", true) { startActivity(Intent(this, DeviceStatusActivity::class.java)) },
            HubItem("Assistenza", true) { startActivity(Intent(this, HelpActivity::class.java)) },
            HubItem("Risultati e movimenti", true) { startActivity(Intent(this, MovementsActivity::class.java)) }
        )
        setContentView(UiKit.scroll(this, buildHub(this, "Profilo (Kids)", "👤", "Il profilo del figlio.", items)))
    }
}

class ChildProfileActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"
    private var childId = 0
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        childId = intent.getIntExtra("child_id", 0)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list.addView(UiKit.title(this, "Profilo figlio", "👤"))
        list.addView(UiKit.subtitle(this, "Dashboard individuale del figlio selezionato."))
        val info = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list.addView(info)
        val status = TextView(this).apply { setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize = 12f }
        list.addView(status)
        val items = listOf(
            HubItem("Informazioni personali", true) { startActivity(Intent(this, FamilyActivity::class.java)) },
            HubItem("Stato dispositivo", true) { startActivity(Intent(this, DeviceStatusActivity::class.java)) },
            HubItem("GPS", true) { startActivity(Intent(this, LocationTrackingActivity::class.java).putExtra("tab", 0)) },
            HubItem("Sicurezza", true) { startActivity(Intent(this, KidsSafetyActivity::class.java)) },
            HubItem("Controllo digitale", true) { startActivity(Intent(this, DigitalWellbeingActivity::class.java)) },
            HubItem("Comunicazioni", true) { startActivity(Intent(this, CallRequestActivity::class.java)) },
            HubItem("Chat familiare", true) { startActivity(Intent(this, ChatActivity::class.java)) },
            HubItem("Attività", true) { startActivity(Intent(this, ActivitiesActivity::class.java)) },
            HubItem("Portafoglio", true) { startActivity(Intent(this, AccountsActivity::class.java)) },
            HubItem("Autorizzazioni", true) { startActivity(Intent(this, AdminPrivacyActivity::class.java)) },
            HubItem("Regole individuali", true) { startActivity(Intent(this, ParentalControlActivity::class.java).putExtra("child_id", childId)) },
            HubItem("Report", false)
        )
        thread {
            val r = ApiClient.get(this, "/family/members")
            var name = "Figlio"; var avatar = "👦"
            if (r.ok) {
                val arr = r.arr()
                for (i in 0 until arr.length()) {
                    val m = arr.getJSONObject(i)
                    if (m.optInt("id") == childId) { name = m.optString("name"); avatar = m.optString("avatar", "👦") }
                }
            }
            runOnUiThread {
                info.addView(UiKit.row(this, "${avatar} $name", "Figlio selezionato"))
                for (it in items) {
                    val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    row.addView(TextView(this).apply { text = "• ${it.label}"; textSize = 14f; setTextColor(Color.WHITE) })
                    val st = TextView(this).apply { text = if (it.available) "✅ Disponibile" else "⚠️ Non ancora disponibile"; textSize = 12f; setTextColor(if (it.available) Color.parseColor("#66BB6A") else Color.parseColor("#FFCC80")) }
                    row.addView(st)
                    if (it.open != null) {
                        val open = it.open
                        val btn = TextView(this).apply {
                            text = "Apri"; textSize = 11f; setTextColor(Color.WHITE)
                            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(Color.parseColor("#55B7B0")) }
                            setPadding(dp(8), dp(6), dp(8), dp(6))
                            isClickable = true; setOnClickListener { open!!() }
                        }
                        row.addView(btn)
                    }
                    list.addView(row)
                }
                status.text = ""
            }
        }
        setContentView(UiKit.scroll(this, list))
    }
}
