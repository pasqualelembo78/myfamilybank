package com.intelligame.bank

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.appcompat.widget.SwitchCompat
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject

/** Trasparenza e controllo: Melissa vede e decide se condividere la posizione. */
class LocationSharingActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"

    private lateinit var root: LinearLayout
    private lateinit var switch: SwitchCompat
    private lateinit var statusBox: LinearLayout
    private lateinit var zonesBox: LinearLayout
    private var childId = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        if (SessionManager.isAdmin()) { finish(); return }
        childId = SessionManager.childId(this)

        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.title(this, "Condivisione della posizione", "📍"))
        root.addView(UiKit.subtitle(this, "La posizione viene condivisa solo con il tuo consenso esplicito. Puoi sospenderla in qualsiasi momento."))

        val toggleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        toggleRow.addView(TextView(this).apply { text = "Condividi la mia posizione"; textSize = 14f; setTextColor(Color.WHITE); layoutParams = LinearLayout.LayoutParams(0, -2, 1f) })
        switch = SwitchCompat(this).apply { isChecked = LocationStore.isSharingEnabled(this@LocationSharingActivity) }
        toggleRow.addView(switch)
        root.addView(UiKit.card(this, toggleRow))
        switch.setOnCheckedChangeListener { _, checked -> onToggle(checked) }

        root.addView(UiKit.button(this, "Concedi permessi posizione", "#1565C0") { requestPerms() })
        if (Build.VERSION.SDK_INT >= 29) {
            root.addView(UiKit.button(this, "Consenti posizione in background (impostazioni Android)", "#455A64") {
                try { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
                catch (_: Exception) { toast("Apri le impostazioni Android dell'app") }
            })
        }
        root.addView(UiKit.section(this, "Stato del servizio"))
        statusBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, statusBox))
        root.addView(UiKit.button(this, "Vedi la cronologia dei miei spostamenti", "#00897B") {
            startActivity(Intent(this, LocationHistoryActivity::class.java))
        })
        root.addView(UiKit.section(this, "Zone configurate dai genitori"))
        zonesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, zonesBox))
        root.addView(UiKit.section(this, "Cosa viene condiviso"))
        root.addView(UiKit.card(this,
            UiKit.row(this, "Coordinate", "Latitudine e longitudine dei rilevamenti"),
            UiKit.row(this, "Precisione", "Precisione GPS approssimativa in metri"),
            UiKit.row(this, "Velocità", "Solo quando disponibile"),
            UiKit.row(this, "Orario", "Data e ora di ciascun rilevamento"),
            UiKit.row(this, "Non condiviso", "Microfono, video, contatti, pubblicità")
        ))
        root.addView(UiKit.section(this, "Permessi Android necessari"))
        root.addView(UiKit.card(this,
            UiKit.row(this, "ACCESS_FINE_LOCATION / COARSE", "Richiesti per il fix GPS"),
            UiKit.row(this, "ACCESS_BACKGROUND_LOCATION", "Android 10+: solo se accetti il rilevamento a app chiusa"),
            UiKit.row(this, "POST_NOTIFICATIONS", "Android 13+: notifica permanente informativa"),
            UiKit.row(this, "Servizio primo piano", "Di tipo location, sempre visibile")
        ))
        root.addView(UiKit.button(this, "Aggiorna stato") { refresh() })
        setContentView(UiKit.scroll(this, root))
        refresh()
    }

    override fun onResume() { super.onResume(); refresh() }

    private fun onToggle(enabled: Boolean) {
        if (enabled) {
            val missing = mutableListOf<String>()
            if (!LocationTrackingService.hasLocationPermission(this)) {
                missing.add(Manifest.permission.ACCESS_FINE_LOCATION)
                missing.add(Manifest.permission.ACCESS_COARSE_LOCATION)
            }
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                missing.add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (missing.isNotEmpty()) {
                switch.isChecked = false
                ActivityCompat.requestPermissions(this, missing.toTypedArray(), 201)
                toast("Concedi i permessi, poi attiva di nuovo la condivisione")
                return
            }
            LocationStore.setSharingEnabled(this, true)
            LocationTrackingService.start(this)
            toast("Condivisione attivata: notifica visibile")
        } else {
            LocationStore.setSharingEnabled(this, false)
            LocationTrackingService.stop(this)
            sendState()
            toast("Condivisione sospesa")
        }
        refresh()
    }

    private fun requestPerms() {
        val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        ActivityCompat.requestPermissions(this, perms.toTypedArray(), 202)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val ok = grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        toast(if (ok) "Permessi aggiornati" else "Permessi non concessi: la condivisione resta disattivata")
        if (!ok) LocationStore.setSharingEnabled(this, false)
        if (requestCode == 201 && ok) {
            LocationStore.setSharingEnabled(this, true)
            LocationTrackingService.start(this)
        }
        sendState()
        refresh()
    }

    private fun sendState() {
        if (childId <= 0) return
        val p = JSONObject().put("child_id", childId)
            .put("enabled", LocationStore.isSharingEnabled(this))
            .put("permission", when {
                LocationTrackingService.hasLocationPermission(this) && LocationTrackingService.hasBackgroundPermission(this) -> "granted"
                LocationTrackingService.hasLocationPermission(this) -> "restricted"
                else -> "denied"
            })
            .put("gps_enabled", LocationTrackingService.gpsEnabled(this))
            .put("service_running", LocationStore.isSharingEnabled(this) && LocationTrackingService.hasLocationPermission(this))
            .put("last_error", if (!LocationTrackingService.gpsEnabled(this)) "GPS disattivato" else "")
        Thread { ApiClient.postJson(applicationContext, "/location/sharing", p) }.start()
    }

    private fun refresh() {
        if (childId <= 0) return
        statusBox.removeAllViews()
        val enabled = LocationStore.isSharingEnabled(this)
        statusBox.addView(UiKit.row(this, "Condivisione", if (enabled) "✅ Attiva" else "⏸ Sospesa"))
        statusBox.addView(UiKit.row(this, "Servizio", if (enabled && LocationTrackingService.hasLocationPermission(this)) "✅ Attivo (notifica visibile)" else "❌ Non attivo"))
        statusBox.addView(UiKit.row(this, "Permesso posizione", if (LocationTrackingService.hasLocationPermission(this)) "✅ Concesso" else "❌ Negato"))
        statusBox.addView(UiKit.row(this, "Permesso background", if (LocationTrackingService.hasBackgroundPermission(this)) "✅ Concesso" else "⚠️ Da concedere nelle impostazioni Android"))
        statusBox.addView(UiKit.row(this, "GPS", if (LocationTrackingService.gpsEnabled(this)) "✅ Attivo" else "❌ Disattivato"))
        statusBox.addView(UiKit.row(this, "Rilevamenti in coda", "${LocationStore.pendingCount(this)} (inviati quando torna la rete)"))
        val last = LocationStore.lastFix(this)
        statusBox.addView(UiKit.row(this, "Ultimo rilevamento", if (last != null) fmt(last.optString("recorded_at")) else "Nessuno"))
        if (last != null) {
            statusBox.addView(UiKit.row(this, "Coordinate", "${fmtNum(last.optString("lat"))}, ${fmtNum(last.optString("lon"))}"))
            statusBox.addView(UiKit.row(this, "Precisione", "${last.optString("accuracy")} m"))
        }
        doAsync({ ApiClient.get(this, "/location/state") }) { r ->
            if (r.ok) {
                val o = r.json()
                statusBox.addView(UiKit.row(this, "Ultima sincronizzazione", fmt(o.optString("updated_at"))))
            }
        }
        doAsync({ ApiClient.get(this, "/admin/zones/$childId") }) { r ->
            zonesBox.removeAllViews()
            if (!r.ok) { zonesBox.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) { zonesBox.addView(UiKit.row(this, "Nessuna zona configurata")); return@doAsync }
            for (i in 0 until a.length()) {
                val z = a.getJSONObject(i)
                zonesBox.addView(UiKit.row(this, z.optString("name"),
                    "${z.optInt("radius_m")} m · ${if (z.optBoolean("enabled")) "attiva" else "disattivata"}"))
            }
        }
        sendState()
    }

    private fun fmt(iso: String?): String {
        if (iso.isNullOrBlank()) return "—"
        return try {
            val s = iso.replace("T", " ").substring(0, minOf(16, iso.length))
            s.replace('-', '/')
        } catch (_: Exception) { iso }
    }

    private fun fmtNum(v: String): String = v.toDoubleOrNull()?.let { String.format(java.util.Locale.ITALY, "%.6f", it) } ?: "—"

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
