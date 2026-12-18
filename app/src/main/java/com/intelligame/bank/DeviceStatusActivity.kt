package com.intelligame.bank

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject

class DeviceStatusActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"
    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private var callsBox: LinearLayout? = null
    private val handler = Handler(Looper.getMainLooper())
    private var polling = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply { setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize = 12f }
        root.addView(UiKit.title(this, "Il mio dispositivo", "📱"))
        root.addView(UiKit.subtitle(this, "Vedi lo stato e decidi tu quando accettare una verifica live."))
        root.addView(status)

        root.addView(UiKit.section(this, "Permessi"))
        root.addView(permissionCard("Posizione", Manifest.permission.ACCESS_FINE_LOCATION, 101))
        root.addView(permissionCard("Microfono", Manifest.permission.RECORD_AUDIO, 102))
        root.addView(permissionCard("Fotocamera", Manifest.permission.CAMERA, 103))

        root.addView(UiKit.button(this, "📍 Condivisione della posizione", "#3F51B5") {
            startActivity(Intent(this, LocationSharingActivity::class.java))
        })
        root.addView(UiKit.button(this, "Aggiorna stato dispositivo") { heartbeat() })
        root.addView(UiKit.button(this, "Condividi posizione adesso", "#2E7D32") { shareLocation() })
        root.addView(UiKit.button(this, "Invia uso app (dichiarazione manuale)", "#455A64") { sendUsage() })

        root.addView(UiKit.section(this, "Regole familiari"))
        val rulesBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, rulesBox))
        loadRules(rulesBox)

        root.addView(UiKit.section(this, "Richieste verifica"))
        callsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, callsBox!!))
        root.addView(UiKit.button(this, "Apri storico richieste", "#1565C0") {
            startActivity(Intent(this, CallRequestActivity::class.java))
        })

        root.addView(UiKit.section(this, "Privacy"))
        root.addView(UiKit.card(this,
            UiKit.row(this, "Microfono/Camera", "Solo dopo ACCETTA"),
            UiKit.row(this, "Indicatore", "Sempre visibile durante la chiamata"),
            UiKit.row(this, "Registrazione", "Nessuna registrazione salvata"),
            UiKit.row(this, "Interruzione", "Sempre disponibile")
        ))

        setContentView(UiKit.scroll(this, root))
        heartbeat()
        loadCalls()
        startPolling()
    }

    override fun onResume() {
        super.onResume()
        if (SessionManager.isLoggedIn(this)) loadCalls()
    }

    private fun permissionCard(label: String, permission: String, code: Int): LinearLayout {
        val granted = ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
        return UiKit.card(this, UiKit.row(this, label, if (granted) "✅ Concesso" else "❌ Non concesso"),
            UiKit.button(this, if (granted) "Permesso già concesso" else "Concedi permesso") {
                if (!granted) ActivityCompat.requestPermissions(this, arrayOf(permission), code)
                else toast("Già concesso")
            })
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val ok = grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        toast(if (ok) "Permesso aggiornato" else "Permesso non concesso")
    }

    private fun heartbeat() {
        doAsync({ ApiClient.postForm(this, "/devices/heartbeat", mapOf("name" to android.os.Build.MODEL, "platform" to "android")) }) { r ->
            status.text = if (r.ok) "Dispositivo sincronizzato" else r.message()
        }
    }

    private fun shareLocation() {
        val fine = Manifest.permission.ACCESS_FINE_LOCATION
        val coarse = Manifest.permission.ACCESS_COARSE_LOCATION
        if (ContextCompat.checkSelfPermission(this, fine) != PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, coarse) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(fine, coarse), 104)
            return
        }
        val lm = getSystemService(Context.LOCATION_SERVICE) as android.location.LocationManager
        val loc = try {
            lm.getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
        } catch (_: SecurityException) { null }
        if (loc == null) {
            toast("Posizione non disponibile: attiva GPS o attendi un fix")
            return
        }
        val p = JSONObject()
            .put("child_id", SessionManager.childId(this))
            .put("lat", loc.latitude.toString())
            .put("lon", loc.longitude.toString())
            .put("accuracy", loc.accuracy.toString())
        doAsync({ ApiClient.postJson(this, "/locations", p) }) { r ->
            toast(if (r.ok) "Posizione condivisa" else r.message())
        }
    }

    private fun sendUsage() {
        val p = JSONObject()
            .put("child_id", SessionManager.childId(this))
            .put("day", java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()))
            .put("package_name", packageName)
            .put("minutes", 1)
        doAsync({ ApiClient.postJson(this, "/usage", p) }) { r ->
            toast(if (r.ok) "Dato uso inviato" else r.message())
        }
    }

    private fun loadRules(box: LinearLayout) {
        doAsync({ ApiClient.get(this, "/rules?child_id=${SessionManager.childId(this)}") }) { r ->
            box.removeAllViews()
            if (!r.ok) {
                box.addView(UiKit.row(this, "Errore", r.message()))
                return@doAsync
            }
            val a = r.arr()
            if (a.length() == 0) {
                box.addView(UiKit.row(this, "Nessuna regola impostata"))
                return@doAsync
            }
            val o = a.getJSONObject(0)
            box.addView(UiKit.row(this, "Limite giornaliero", "${o.optInt("daily_limit_minutes", 0)} min"))
            box.addView(UiKit.row(this, "Riposo", "${o.optString("bedtime_start", "-")} - ${o.optString("bedtime_end", "-")}"))
            box.addView(UiKit.row(this, "Note", o.optString("notes", "-")))
        }
    }

    private fun loadCalls() {
        val box = callsBox ?: return
        doAsync({ ApiClient.get(this, "/calls?status=pending") }) { r ->
            box.removeAllViews()
            if (!r.ok) {
                box.addView(UiKit.row(this, "Errore", r.message()))
                return@doAsync
            }
            val a = r.arr()
            var found = false
            for (i in 0 until a.length()) {
                val c = a.getJSONObject(i)
                if (c.optString("status") != "pending") continue
                found = true
                box.addView(UiKit.row(this, if (c.optString("type") == "video") "📹 Videochiamata" else "🎙️ Chiamata audio", c.optString("reason", "Verifica")))
                box.addView(UiKit.row(this, "Da", c.optString("requested_by_name", "Genitore")))
                box.addView(UiKit.row(this, "Durata max", "${c.optInt("max_seconds", 300) / 60} min"))
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(halfButton("ACCETTA", "#2E7D32") { openCall(c) })
                row.addView(halfButton("RIFIUTA", "#C62828") { respond(c.optInt("id"), "reject") })
                box.addView(row)
            }
            if (!found) box.addView(UiKit.row(this, "Nessuna richiesta in arrivo"))
        }
    }

    private fun respond(callId: Int, action: String) {
        doAsync({ ApiClient.postJson(this, "/calls/$callId/respond", JSONObject().put("action", action)) }) { r ->
            toast(if (r.ok) "Richiesta aggiornata" else r.message())
            loadCalls()
        }
    }

    private fun openCall(c: JSONObject) {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (c.optString("type") == "video") perms.add(Manifest.permission.CAMERA)
        val missing = perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 110)
            toast("Concedi i permessi, poi premi di nuovo ACCETTA")
            return
        }
        startActivity(Intent(this, CallSessionActivity::class.java)
            .putExtra("call_id", c.optInt("id"))
            .putExtra("call_type", c.optString("type"))
            .putExtra("max_seconds", c.optInt("max_seconds", 300))
            .putExtra("child_name", SessionManager.userName(this)))
    }

    private fun startPolling() {
        if (polling) return
        polling = true
        handler.post(object : Runnable {
            override fun run() {
                if (isFinishing || isDestroyed) return
                loadCalls()
                handler.postDelayed(this, 8000)
            }
        })
    }

    private fun halfButton(label: String, color: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 12f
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
