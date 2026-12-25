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
import kotlin.concurrent.thread

class DeviceStatusActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"
    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private var callsBox: LinearLayout? = null
    private var consentBox: LinearLayout? = null
    private var usageBox: LinearLayout? = null
    private val handler = Handler(Looper.getMainLooper())
    private var polling = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply { setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize = 12f }
        root.addView(UiKit.title(this, "Il mio dispositivo", "📱"))
        root.addView(UiKit.subtitle(this, "I consensi iniziali per chiamate audio, ascolto ambientale e video sono separati. Le sessioni attive restano sempre indicate e interrompibili."))
        root.addView(status)

        root.addView(UiKit.section(this, "Permessi"))
        root.addView(permissionCard("Posizione", Manifest.permission.ACCESS_FINE_LOCATION, 101))
        root.addView(permissionCard("Microfono", Manifest.permission.RECORD_AUDIO, 102))
        root.addView(permissionCard("Fotocamera", Manifest.permission.CAMERA, 103))
        root.addView(UiKit.section(this, "Notifiche"))
        val notifBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        notifBox.addView(UiKit.row(this, "Stato", FcmHelper.debugStatus(this)))
        root.addView(UiKit.card(this, notifBox))
        root.addView(UiKit.button(this, "Attiva / aggiorna notifiche", "#1565C0") {
            FcmHelper.ensureNotificationPermission(this)
            FcmHelper.registerToken(this)
            notifBox.removeAllViews()
            notifBox.addView(UiKit.row(this, "Stato", FcmHelper.debugStatus(this)))
            toast("Registrazione notifiche richiesta")
        })

        root.addView(UiKit.section(this, "Consenso microfono e fotocamera"))
        consentBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, consentBox!!))
        root.addView(UiKit.button(this, "Configura / aggiorna consenso una volta", "#00897B") {
            startActivity(Intent(this, CallConsentActivity::class.java))
        })

        root.addView(UiKit.button(this, "📍 Condivisione della posizione", "#3F51B5") {
            startActivity(Intent(this, LocationSharingActivity::class.java))
        })
        root.addView(UiKit.button(this, "Aggiorna stato dispositivo") { heartbeat() })
        root.addView(UiKit.button(this, "Condividi posizione adesso", "#2E7D32") { shareLocation() })
        root.addView(UiKit.button(this, "Invia uso app (dichiarazione manuale)", "#455A64") { sendUsage() })
        root.addView(UiKit.button(this, "Avvia raccolta utilizzo (UsageStatsManager)", "#2E7D32") {
            UsageCollectorService.start(this)
        })
        root.addView(UiKit.button(this, "Arresta raccolta utilizzo", "#455A64") {
            UsageCollectorService.stop(this)
        })

        root.addView(UiKit.section(this, "Uso e controllo (Digital Wellbeing)"))
        usageBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, usageBox!!))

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
            UiKit.row(this, "Microfono/Camera", "Dopo consenso una volta; indicatore visibile"),
            UiKit.row(this, "Indicatore", "Sempre visibile durante la chiamata"),
            UiKit.row(this, "Registrazione", "Nessuna registrazione salvata"),
            UiKit.row(this, "Interruzione", "Sempre disponibile")
        ))

        setContentView(UiKit.scroll(this, root))
        heartbeat()
        loadConsent()
        loadCalls()
        loadWbState()
        startPolling()
    }

    override fun onResume() {
        super.onResume()
        if (SessionManager.isLoggedIn(this)) { loadConsent(); loadCalls() }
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

    private fun loadWbState() {
        val box = usageBox ?: return
        val cid = SessionManager.childId(this)
        if (cid <= 0) return
        doAsync({ ApiClient.get(this, "/wb/state?child_id=$cid") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val o = r.json()
            box.addView(UiKit.row(this, "Totale uso", "${o.optInt("total_minutes", 0)} min (limite ${o.optInt("total_limit_minutes", 0)} min)"))
            val top = o.optJSONArray("top_apps")
            if (top != null) for (i in 0 until top.length()) {
                val t = top.getJSONObject(i)
                box.addView(UiKit.row(this, t.optString("package_name", "-"), "${t.optInt("minutes", 0)} min"))
            }
            val blocked = o.optJSONArray("blocked_now")
            if (blocked != null && blocked.length() > 0) {
                val names = (0 until blocked.length()).map { blocked.getString(it) }
                box.addView(UiKit.row(this, "App bloccate", names.joinToString(", ")))
            }
            val sched = o.optJSONArray("scheduled_blocks")
            if (sched != null) for (i in 0 until sched.length()) {
                val s = sched.getJSONObject(i)
                box.addView(UiKit.row(this, "Programma", "${s.optString("mode", "")} ${s.optString("start", "")}-${s.optString("end", "")}"))
            }
            val br = o.optJSONArray("breaches")
            if (br != null) for (i in 0 until br.length()) {
                val x = br.getJSONObject(i)
                box.addView(UiKit.row(this, "Superamento limite", "${x.optString("kind", "")} ${x.optString("package_name", "")}"))
            }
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

    private fun loadConsent() {
        val box = consentBox ?: return
        doAsync({ ApiClient.get(this, "/calls/consent") }) { r ->
            box.removeAllViews()
            if (!r.ok) {
                box.addView(UiKit.row(this, "Errore", r.message()))
                return@doAsync
            }
            val o = r.json()
            val active = o.optBoolean("enabled", false)
            val perms = o.optBoolean("permissions_granted", false)
            // Se Android ha revocato i permessi, il backend non deve più auto-accettare.
            if (active && perms && !CallConsentStore.androidPermissionsGranted(this, o.optBoolean("video", true))) {
                val fix = JSONObject().put("child_id", SessionManager.childId(this)).put("enabled", true)
                    .put("audio", o.optBoolean("audio", true)).put("ambient", o.optBoolean("ambient", false))
                    .put("video", o.optBoolean("video", true)).put("permissions_granted", false)
                doAsync({ ApiClient.patchJson(this, "/calls/consent", fix) }) { rr ->
                    if (rr.ok) loadConsent()
                }
                return@doAsync
            }
            box.addView(UiKit.row(this, "Stato", if (active && perms) "✅ Attivo (una volta sola)" else "⏸ Non attivo"))
            box.addView(UiKit.row(this, "Chiamate audio", if (o.optBoolean("audio")) "✅ Consentito" else "❌ Non consentito"))
            box.addView(UiKit.row(this, "Ascolto ambientale", if (o.optBoolean("ambient")) "✅ Consentito" else "❌ Non consentito"))
            box.addView(UiKit.row(this, "Video", if (o.optBoolean("video")) "✅ Consentito" else "❌ Non consentito"))
            box.addView(UiKit.row(this, "Permessi Android", if (perms) "✅ Concessi dal sistema" else "❌ Da concedere"))
            box.addView(UiKit.button(this, if (active) "Revoca consenso" else "Dai consenso una volta", if (active) "#C62828" else "#2E7D32") {
                if (!active) {
                    startActivity(Intent(this, CallConsentActivity::class.java))
                } else {
                    val p = JSONObject().put("child_id", SessionManager.childId(this)).put("enabled", false)
                        .put("audio", o.optBoolean("audio", true)).put("ambient", o.optBoolean("ambient", false))
                        .put("video", o.optBoolean("video", true)).put("permissions_granted", false)
                    doAsync({ ApiClient.patchJson(this, "/calls/consent", p) }) { rr ->
                        if (rr.ok) CallConsentStore.markRevoked(this)
                        toast(if (rr.ok) "Consenso revocato" else rr.message())
                        loadConsent()
                    }
                }
            })
        }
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
            if (!SessionManager.isAdmin() && !LiveKitMediaSession.startedMedia && !CallMediaSession.startedMedia) {
                thread {
                    try { CallForegroundService.syncAmbientChild(this) } catch (_: Exception) { }
                }
            }
            var found = false
            for (i in 0 until a.length()) {
                val c = a.getJSONObject(i)
                val st = c.optString("status")
                if (st !in listOf("pending", "accepted")) continue
                found = true
                val auto = st == "accepted"
                box.addView(UiKit.row(this, when (c.optString("type")) { "video" -> "📹 Videochiamata"; "ambient" -> "👂 Ascolto ambientale"; else -> "🎙️ Chiamata audio" }, st))
                box.addView(UiKit.row(this, "Motivo", c.optString("reason", "Verifica")))
                box.addView(UiKit.row(this, "Da", c.optString("requested_by_name", "Genitore")))
                box.addView(UiKit.row(this, "Durata max", "${c.optInt("max_seconds", 300) / 60} min"))
                if (auto) box.addView(UiKit.row(this, "Consenso", "Consenso iniziale già dato: sessione visibile e interrompibile"))
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(halfButton(if (auto) "APRI SESSIONE" else "ACCETTA", "#1565C0") { openCall(c) })
                if (!auto) row.addView(halfButton("RIFIUTA", "#C62828") { respond(c.optInt("id"), "reject") })
                else row.addView(halfButton("TERMINA", "#C62828") { respond(c.optInt("id"), "end") })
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
