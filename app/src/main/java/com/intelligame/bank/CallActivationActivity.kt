package com.intelligame.bank

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import kotlin.concurrent.thread

class CallActivationActivity : AppCompatActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private var callId = 0
    private var callType = "ambient"
    private var childName = "il figlio"
    private var maxSeconds = 300
    private var starting = false
    private var done = false
    private lateinit var status: TextView
    private lateinit var detail: TextView
    private lateinit var actions: LinearLayout

    private val poll = object : Runnable {
        override fun run() {
            if (done || isFinishing || isDestroyed) return
            checkState()
            handler.postDelayed(this, 1200)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SessionManager.init(this)
        callId = intent.getIntExtra("call_id", 0)
        callType = intent.getStringExtra("call_type") ?: "ambient"
        childName = intent.getStringExtra("child_name") ?: SessionManager.userName(this).ifBlank { "il figlio" }
        maxSeconds = intent.getIntExtra("max_seconds", 300)

        if (SessionManager.isAdmin()) {
            startActivity(Intent(this, CallSessionActivity::class.java).putExtras(intent.extras ?: Bundle()))
            finish()
            return
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(UiKit.BG))
            setPadding(dp(16), dp(20), dp(16), dp(20))
        }
        root.addView(TextView(this).apply {
            text = when (callType) {
                "ambient" -> "Ascolto ambientale"
                "video" -> "Verifica video"
                else -> "Verifica audio"
            }
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        })
        status = TextView(this).apply {
            text = "Preparazione..."
            textSize = 16f
            setTextColor(Color.parseColor(UiKit.ACCENT))
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, dp(8))
        }
        detail = TextView(this).apply {
            text = "Il servizio microfono parte solo dopo un tocco e con permesso concesso. Nessun avvio in background."
            textSize = 13f
            setTextColor(Color.parseColor("#DDDDDD"))
            gravity = Gravity.CENTER
        }
        root.addView(status)
        root.addView(detail)
        actions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(actions)
        setContentView(android.widget.ScrollView(this).apply {
            setBackgroundColor(Color.parseColor(UiKit.BG))
            addView(root)
        })

        renderButtons()
        resolveAndStart()
        handler.postDelayed(poll, 1200)
    }

    private fun renderButtons() {
        actions.removeAllViews()
        actions.addView(UiKit.button(this, "RIPROVA / ATTIVA", "#2E7D32") { resolveAndStart(force = true) })
        actions.addView(UiKit.button(this, "TERMINA SESSIONE", "#C62828") { endCall() })
        actions.addView(UiKit.button(this, "APRI IMPOSTAZIONI APP", "#455A64") { openAppSettings() })
    }

    private fun resolveAndStart(force: Boolean = false) {
        if (starting && !force) return
        if (callId <= 0) {
            status.text = "Ricerca sessione accettata..."
            thread {
                val r = ApiClient.get(this, "/calls")
                runOnUiThread {
                    if (!r.ok) { status.text = r.message(); return@runOnUiThread }
                    val arr = r.arr()
                    var found: JSONObject? = null
                    for (i in 0 until arr.length()) {
                        val c = arr.getJSONObject(i)
                        if (c.optString("status") == "accepted" && c.optString("type") == "ambient") { found = c; break }
                    }
                    if (found == null) {
                        status.text = "Nessuna sessione ambientale attiva"
                        detail.text = "Quando il genitore avvia un ascolto autorizzato, qui puoi attivarlo."
                        return@runOnUiThread
                    }
                    callId = found.optInt("id")
                    callType = found.optString("type", callType)
                    maxSeconds = found.optInt("max_seconds", maxSeconds)
                    resolveAndStart(force = true)
                }
            }
            return
        }
        val missing = missingPermissions()
        if (missing.isNotEmpty()) {
            status.text = "Serve il permesso microfono"
            detail.text = "Concedi il permesso per avviare la sessione. Senza permesso non viene attivato nulla."
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 77)
            return
        }
        if (CallForegroundService.isAudioConfirmedFor(callId)) {
            status.text = "Ascolto ambientale attivo"
            detail.text = "La pubblicazione audio è confermata. Puoi chiudere questa schermata: la notifica resta visibile."
            AmbientCallNotifier.cancelActivation(this, callId)
            maybeStartTestRecorder()
            return
        }
        starting = true
        status.text = "Avvio servizio in corso..."
        detail.text = "Avvio consentito solo in foreground. Attendo conferma pubblicazione audio."
        thread {
            val calls = ApiClient.get(this, "/calls/$callId")
            val callOk = calls.ok
            val callStatus = if (callOk) calls.json().optString("status") else ""
            if (callOk && callStatus != "accepted") {
                runOnUiThread {
                    starting = false
                    status.text = "Sessione non attiva ($callStatus)"
                    detail.text = "La sessione non è più in stato accettato."
                }
                return@thread
            }
            val cfg = ApiClient.get(this, "/calls/config")
            val engine = if (cfg.ok) cfg.json().optString("media_engine", "webrtc") else "webrtc"
            val url = if (cfg.ok) cfg.json().optString("livekit_url", "") else ""
            val chosen = if (engine == "livekit" && url.isNotBlank()) "livekit" else "webrtc"
            runOnUiThread {
                starting = false
                val started = CallForegroundService.start(this, callId, callType, chosen, url)
                if (!started) {
                    status.text = "Avvio non riuscito"
                    detail.text = "Controlla permesso microfono/notifiche e tocca RIPROVA. Se Android blocca l'avvio, questa schermata deve restare in primo piano."
                    AppLog.w("CALL", "CallActivationActivity: start FGS fallito callId=$callId")
                } else {
                    status.text = "Servizio avviato, attesa conferma audio..."
                    detail.text = "La sessione sarà considerata attiva solo dopo conferma pubblicazione microfono."
                    AmbientCallNotifier.cancelActivation(this, callId)
                }
            }
        }
    }

    private fun checkState() {
        if (callId <= 0) return
        if (CallForegroundService.isActiveFor(callId)) {
            if (CallForegroundService.isAudioConfirmedFor(callId)) {
                status.text = "Ascolto ambientale attivo"
                detail.text = "Microfono pubblicato e sessione attiva. Notifica visibile, puoi interrompere in qualsiasi momento."
                AmbientCallNotifier.cancelActivation(this, callId)
                maybeStartTestRecorder()
            } else {
                val err = LiveKitMediaSession.error ?: CallMediaSession.error
                if (err != null) {
                    status.text = "Errore sessione"
                    detail.text = err
                } else {
                    status.text = "Avvio in corso..."
                    detail.text = "In attesa di connessione e pubblicazione microfono."
                }
            }
        } else {
            val err = LiveKitMediaSession.error
            if (err != null && LiveKitMediaSession.callId == callId) {
                status.text = "Sessione non attiva"
                detail.text = err
            }
        }
    }

    private fun maybeStartTestRecorder() {
        if (!BuildConfig.AMBIENT_TEXT_TEST) return
        if (callType != "ambient") return
        try {
            AmbientTextRecorder.start(this, callId, SessionManager.userName(this), SessionManager.childId(this))
        } catch (_: Exception) {}
    }

    private fun missingPermissions(): List<String> {
        if (callType == "ambient") {
            return listOf(Manifest.permission.RECORD_AUDIO).filter {
                ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
            }
        }
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (callType == "video") perms.add(Manifest.permission.CAMERA)
        return perms.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 77) return
        val missing = missingPermissions()
        if (missing.isEmpty()) {
            resolveAndStart(force = true)
        } else {
            status.text = "Permesso necessario"
            detail.text = "Microfono non concesso. L'ascolto non può partire."
        }
    }

    private fun endCall() {
        done = true
        val id = callId
        CallForegroundService.stop(this)
        AmbientCallNotifier.cancelActivation(this, id)
        if (id > 0) {
            thread {
                try { ApiClient.postJson(this, "/calls/$id/respond", JSONObject().put("action", "end")) } catch (_: Exception) {}
            }
        }
        status.text = "Sessione terminata"
        detail.text = "Il servizio è stato interrotto."
        handler.postDelayed({ if (!isFinishing) finish() }, 700)
    }

    private fun openAppSettings() {
        val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
            .setData(Uri.fromParts("package", packageName, null))
        startActivity(i)
    }

    override fun onDestroy() {
        handler.removeCallbacks(poll)
        super.onDestroy()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
