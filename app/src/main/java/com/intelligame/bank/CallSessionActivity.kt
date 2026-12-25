package com.intelligame.bank

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject
import org.webrtc.*
import kotlin.concurrent.thread

class CallSessionActivity : AppCompatActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private var callId = 0
    private var callType = "audio"
    private var role = "admin"
    private var childName = "il figlio"
    private var initialCallStatus = ""
    private var statusText: TextView? = null
    private var timerText: TextView? = null
    private var localContainer: FrameLayout? = null
    private var remoteContainer: FrameLayout? = null
    private var actionBox: LinearLayout? = null
    private var controlsBox: LinearLayout? = null
    private var muteBtn: TextView? = null
    private var videoBtn: TextView? = null
    private var audioMuted = false
    private var videoHidden = false
    // Motore scelto dal backend (/calls/config): "livekit" predefinito,
    // "webrtc" fallback senza ricompilare l'app.
    private var mediaEngine = "webrtc"
    private var livekitUrl = ""

    private var localRenderer: SurfaceViewRenderer? = null
    private var remoteRenderer: SurfaceViewRenderer? = null
    private var sunkRemoteTracks = mutableListOf<VideoTrack>()
    // Renderer del SDK LiveKit (package livekit.org.webrtc, prefissato)
    private var lkEglBase: livekit.org.webrtc.EglBase? = null
    private var lkLocalRenderer: livekit.org.webrtc.SurfaceViewRenderer? = null
    private var lkRemoteRenderer: livekit.org.webrtc.SurfaceViewRenderer? = null
    private var sunkLkRemoteTracks = mutableListOf<io.livekit.android.room.track.VideoTrack>()
    private var startedMedia = false
    private var ended = false
    private var lastSignalId = 0
    private var maxSeconds = 300
    private var startedAtMs = 0L
    // Stato di connessione WebRTC: l'Admin non deve mostrare "Connessa"
    // prima di avere una connessione ICE stabile e, per le sessioni
    // ambientali (solo audio), di ricevere la traccia audio remota.
    private var iceConnected = false
    private var remoteAudioReceived = false

    companion object {
        private var factoryInitialized = false

        @Synchronized
        fun ensureFactoryInitialized(context: android.content.Context) {
            if (factoryInitialized) return
            PeerConnectionFactory.initialize(
                PeerConnectionFactory.InitializationOptions.builder(context)
                    .setEnableInternalTracer(false).createInitializationOptions()
            )
            factoryInitialized = true
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SessionManager.init(this)
        callId = intent.getIntExtra("call_id", 0)
        callType = intent.getStringExtra("call_type") ?: "audio"
        childName = intent.getStringExtra("child_name").takeUnless { it.isNullOrBlank() } ?: "il figlio"
        role = if (SessionManager.isAdmin()) "admin" else "child"
        initialCallStatus = intent.getStringExtra("call_status") ?: ""
        maxSeconds = intent.getIntExtra("max_seconds", 300)

        if (callId <= 0) {
            Toast.makeText(this, "Chiamata non valida", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(UiKit.BG))
            setPadding(dp(14), dp(16), dp(14), dp(16))
        }
        root.addView(TextView(this).apply {
            text = when (callType) { "video" -> "📹 Verifica video"; "ambient" -> if (role == "admin") "👂 Ascolto ambientale" else "🎙️ Microfono condiviso"; else -> "🎙️ Chiamata audio" }
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        })
        statusText = TextView(this).apply {
            text = "Connessione..."
            setTextColor(Color.parseColor(UiKit.ACCENT))
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(8))
        }
        root.addView(statusText)
        timerText = TextView(this).apply { setTextColor(Color.parseColor("#FFCC80")); gravity = Gravity.CENTER }
        root.addView(timerText)

        remoteContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(260))
            setBackgroundColor(Color.parseColor("#111111"))
        }
        localContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(120), dp(160)).apply { topMargin = dp(8); gravity = Gravity.END }
            setBackgroundColor(Color.parseColor("#222222"))
        }
        root.addView(remoteContainer)
        root.addView(localContainer)
        if (callType == "ambient") {
            remoteContainer?.visibility = View.GONE
            localContainer?.visibility = View.GONE
        }

        root.addView(TextView(this).apply {
            text = if (callType == "ambient") "🔴 Ascolto ambientale: il microfono del dispositivo figlio si attiva dopo il consenso iniziale esplicito e solo durante una sessione avviata. Notifica visibile e interruzione sempre disponibile. Nessuna registrazione." else "🔴 Microfono/camera attivi solo durante la chiamata, con indicatore visibile. Usa «Chiudi» per interrompere."
            setTextColor(Color.parseColor("#FFCC80"))
            textSize = 12f
            setPadding(0, dp(8), 0, dp(8))
        })

        actionBox = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        root.addView(actionBox)
        controlsBox = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        if (role == "admin") {
            muteBtn = controlBtn("Muto OFF", "#455A64") { toggleMute() }
            videoBtn = controlBtn("Camera OFF", "#37474F") { toggleVideo() }
            controlsBox?.addView(muteBtn)
            if (callType == "video") controlsBox?.addView(videoBtn)
        }
        root.addView(controlsBox)
        root.addView(UiKit.button(this, "Chiudi / Termina", "#C62828") { endCall("end") })
        setContentView(ScrollView(this).apply { setBackgroundColor(Color.parseColor(UiKit.BG)); addView(root) })

        if (role == "child") {
            if (initialCallStatus == "accepted") {
                status("Verifica autorizzata dal consenso dato una volta. Avvio connessione sicura…")
            } else {
                status("Richiesta ricevuta. Puoi ancora rifiutare questa verifica.")
                actionBox?.addView(actionBtn("ACCETTA", "#2E7D32") { onAccept() })
                actionBox?.addView(actionBtn("RIFIUTA", "#C62828") { respond("reject") })
            }
        } else {
            status("In attesa che $childName accetti...")
        }
        pollLoop()
    }

    private fun onAccept() {
        val missing = missingMediaPermissions()
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 77)
            return
        }
        respond("accept")
    }

    private fun hasMediaPermissions(): Boolean {
        if (callType == "ambient" && role == "admin") return true
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
        if (callType == "video" && ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return false
        return true
    }

    private fun missingMediaPermissions(): List<String> {
        if (callType == "ambient" && role == "admin") return emptyList()
        return listOf(
        Manifest.permission.RECORD_AUDIO,
        if (callType == "video") Manifest.permission.CAMERA else null
    ).filterNotNull().filter {
        ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
    }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (!hasMediaPermissions()) {
            Toast.makeText(this, "Permessi microfono/camera necessari", Toast.LENGTH_LONG).show()
            return
        }
        when (requestCode) {
            77 -> if (missingMediaPermissions().isEmpty()) respond("accept")
            78, 82 -> startMediaAndPeer()
        }
    }

    private fun respond(action: String) {
        thread {
            val r = ApiClient.postJson(this, "/calls/$callId/respond", JSONObject().put("action", action))
            runOnUiThread {
                if (!r.ok) {
                    Toast.makeText(this, r.message(), Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val st = r.json().optString("status")
                if (action == "accept" && st == "accepted") {
                    actionBox?.removeAllViews()
                    status("Consenso registrato. Avvio connessione sicura...")
                    startMediaAndPeer()
                } else if (action == "reject") {
                    status("Richiesta rifiutata.")
                    finishLater()
                }
            }
        }
    }

    private fun pollLoop() {
        if (ended) return
        thread {
            val r = ApiClient.get(this, "/calls/$callId")
            val sig = ApiClient.get(this, "/calls/$callId/signals?after_id=$lastSignalId")
            runOnUiThread {
                if (!r.ok) {
                    status(r.message())
                } else {
                    val call = r.json()
                    maxSeconds = call.optInt("max_seconds", maxSeconds)
                    when (call.optString("status")) {
                        "pending" -> if (role == "admin") status("In attesa che $childName accetti...")
                        "accepted" -> {
                            if (role == "child") actionBox?.removeAllViews()
                            if (startedAtMs == 0L) startedAtMs = System.currentTimeMillis()
                            if (!startedMedia && missingMediaPermissions().isEmpty()) startMediaAndPeer()
                            else if (!startedMedia) {
                                status("Consenso attivo. Concedi i permessi Android per avviare la verifica.")
                                ActivityCompat.requestPermissions(this, missingMediaPermissions().toTypedArray(), 82)
                            }
                        }
                        "rejected", "cancelled", "expired", "ended" -> {
                            status("Chiamata conclusa: ${call.optString("status")}")
                            finishLater()
                            return@runOnUiThread
                        }
                    }
                }
                if (sig.ok) {
                    val arr = sig.arr()
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        lastSignalId = maxOf(lastSignalId, o.optInt("id"))
                        if (o.optString("sender_role") == role) continue
                        if (o.optString("kind") == "hangup") {
                            status("L'altra parte ha chiuso la chiamata.")
                            finishLater()
                            return@runOnUiThread
                        }
                        if (mediaEngine != "livekit") CallMediaSession.handleSignal(o)
                    }
                }
                if (mediaEngine == "livekit") syncLiveKitUI() else syncWebRTUI()
                updateTimer()
            }
        }
        handler.postDelayed({ pollLoop() }, 1500)
    }

    private fun startMediaAndPeer() {
        if (startedMedia || ended) return
        if (!hasMediaPermissions()) return
        startedMedia = true
        status("Preparazione media locale...")
        AppLog.i("CALL", "startMediaAndPeer: role=$role callType=$callType child=$childName")
        thread {
            val cfg = ApiClient.get(this, "/calls/config")
            val engine = if (cfg.ok) cfg.json().optString("media_engine", "webrtc") else "webrtc"
            val url = if (cfg.ok) cfg.json().optString("livekit_url", "") else ""
            runOnUiThread {
                if (ended) return@runOnUiThread
                mediaEngine = if (engine == "livekit" && url.isNotBlank()) "livekit" else "webrtc"
                livekitUrl = url
                AppLog.i("CALL", "media_engine=$mediaEngine livekit_url=$livekitUrl")
                if (callType != "ambient" || role == "child") {
                    AppLog.i("CALL", "avvio CallForegroundService: callId=$callId type=$callType (role=$role)")
                    if (!CallForegroundService.start(this, callId, callType, mediaEngine, livekitUrl)) {
                        status("Servizio non avviato: verifica permessi/notifiche e riprova")
                        return@runOnUiThread
                    }
                } else if (mediaEngine == "livekit") {
                    LiveKitMediaSession.start(this, callId, callType, role, livekitUrl)
                } else {
                    CallMediaSession.start(this, callId, callType, role)
                }
            }
        }
    }

    private fun endCall(action: String) {
        if (ended) {
            finish()
            return
        }
        status("Chiusura sessione...")
        if (mediaEngine != "livekit") CallMediaSession.sendSignal("hangup", "", force = true)
        ended = true
        try { if (BuildConfig.AMBIENT_TEXT_TEST) AmbientTextRecorder.stop("sessione terminata") } catch (_: Exception) {}
        CallMediaSession.dispose()
        LiveKitMediaSession.dispose()
        thread {
            try { ApiClient.postJson(this, "/calls/$callId/respond", JSONObject().put("action", action)) } catch (_: Exception) {}
        }
        cleanup()
        handler.postDelayed({ if (!isFinishing) finish() }, 500)
    }

    private fun cleanup() {
        try { localRenderer?.release() } catch (_: Exception) {}
        try { remoteRenderer?.release() } catch (_: Exception) {}
        try { lkLocalRenderer?.release() } catch (_: Exception) {}
        try { lkRemoteRenderer?.release() } catch (_: Exception) {}
        try { lkEglBase?.release() } catch (_: Exception) {}
        localRenderer = null
        remoteRenderer = null
        lkLocalRenderer = null
        lkRemoteRenderer = null
        lkEglBase = null
        CallForegroundService.stop(this)
    }

    private fun finishLater() {
        if (ended) return
        ended = true
        try { if (BuildConfig.AMBIENT_TEXT_TEST) AmbientTextRecorder.stop("sessione terminata") } catch (_: Exception) {}
        CallMediaSession.dispose()
        LiveKitMediaSession.dispose()
        cleanup()
        handler.postDelayed({ if (!isFinishing) finish() }, 1200)
    }

    private fun updateTimer() {
        if (startedAtMs <= 0) return
        val remain = (maxSeconds - (System.currentTimeMillis() - startedAtMs) / 1000).coerceAtLeast(0)
        timerText?.text = "Tempo rimasto: ${remain / 60}:${"%02d".format(remain % 60)}"
        if (remain <= 0 && !ended) endCall("end")
    }

    private fun status(s: String) { statusText?.text = s }

    /**
     * Aggiorna lo stato mostrato in base alla connessione WebRTC reale:
     * per le sessioni ambientali (solo ascolto del microfono del figlio)
     * "Connessa" viene mostrato solo dopo ICE stabile e ricezione della
     * traccia audio remota.
     */
    private fun updateConnectionStatus() {
        if (ended) return
        if (mediaEngine == "livekit") {
            when {
                !startedMedia -> status("Preparazione media...")
                LiveKitMediaSession.error != null -> status("Errore: ${LiveKitMediaSession.error}")
                LiveKitMediaSession.reconnecting -> status("Riconnessione in corso...")
                !LiveKitMediaSession.connected -> status("Connessione a LiveKit in corso...")
                callType == "ambient" && role == "admin" && !LiveKitMediaSession.remoteAudioReceived ->
                    status("Connessa, attesa traccia audio del figlio")
                callType == "ambient" && role == "child" && !LiveKitMediaSession.localAudioPublished ->
                    status("Connessa, attesa pubblicazione microfono")
                else -> status("Connessa · Microfono attivo")
            }
            return
        }
        when {
            !startedMedia -> status("Preparazione media...")
            !iceConnected -> status("Connessione in corso (ICE...)")
            callType == "ambient" && role == "admin" && !remoteAudioReceived -> status("Connessione stabile, attesa traccia audio del figlio")
            else -> status("Connessa · Microfono attivo")
        }
    }

    /** Sincronizza UI e renderer video con lo stato della sessione LiveKit. */
    private fun syncLiveKitUI() {
        if (startedAtMs == 0L && LiveKitMediaSession.startedMedia) {
            startedAtMs = System.currentTimeMillis()
            controlsBox?.visibility = View.VISIBLE
            refreshControlButtons()
        }
        if (LiveKitMediaSession.startedMedia) updateConnectionStatus()
        if (callType != "video") return

        val egl = lkEglBase ?: livekit.org.webrtc.EglBase.create().also { lkEglBase = it }
        val ctx = egl.eglBaseContext
        // Anteprima video locale
        val lv = LiveKitMediaSession.localVideoTrack
        if (lv != null && lkLocalRenderer == null) {
            lkLocalRenderer = livekit.org.webrtc.SurfaceViewRenderer(this).apply {
                init(ctx, null)
                setMirror(true)
                setZOrderMediaOverlay(true)
            }
            localContainer?.addView(lkLocalRenderer, FrameLayout.LayoutParams(-1, -1))
            lkLocalRenderer?.let { lv.addRenderer(it) }
        }
        // Video remoto
        for (track in LiveKitMediaSession.remoteVideoTracks) {
            if (lkRemoteRenderer == null) {
                lkRemoteRenderer = livekit.org.webrtc.SurfaceViewRenderer(this).apply { init(ctx, null) }
                remoteContainer?.addView(lkRemoteRenderer, FrameLayout.LayoutParams(-1, -1))
            }
            val r = lkRemoteRenderer ?: continue
            if (!sunkLkRemoteTracks.contains(track)) {
                track.addRenderer(r)
                sunkLkRemoteTracks.add(track)
            }
        }
    }
    /**
     * Sincronizza lo stato di connessione UI con la sessione media
     * (CallMediaSession) e adatta i renderer dei video ai track
     * audio/video della sessione.
     */
    private fun syncWebRTUI() {
        iceConnected = CallMediaSession.iceConnected
        remoteAudioReceived = CallMediaSession.remoteAudioReceived
        if (startedAtMs == 0L && CallMediaSession.startedMedia) {
            startedAtMs = System.currentTimeMillis()
            controlsBox?.visibility = View.VISIBLE
            refreshControlButtons()
            updateConnectionStatus()
        }
        // Renderer video locale (i track sono creati da CallMediaSession)
        val lv = CallMediaSession.localVideoTrack
        if (lv != null && localRenderer == null) {
            val ctx = CallMediaSession.eglBase?.eglBaseContext
            if (ctx != null) {
                localRenderer = SurfaceViewRenderer(this).apply {
                    init(ctx, null)
                    setMirror(true)
                    setZOrderMediaOverlay(true)
                }
                localContainer?.addView(localRenderer, FrameLayout.LayoutParams(-1, -1))
                lv.addSink(localRenderer)
            }
        }
        // Renderer video remoto e sink sui track remoti
        for (track in CallMediaSession.remoteVideoTracks) {
            if (remoteRenderer == null) {
                val ctx = CallMediaSession.eglBase?.eglBaseContext
                if (ctx == null) break
                remoteRenderer = SurfaceViewRenderer(this).apply { init(ctx, null) }
                remoteContainer?.addView(remoteRenderer, FrameLayout.LayoutParams(-1, -1))
            }
            val r = remoteRenderer ?: continue
            if (!sunkRemoteTracks.contains(track)) {
                track.addSink(r)
                sunkRemoteTracks.add(track)
            }
        }
        if (CallMediaSession.startedMedia) updateConnectionStatus()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun actionBtn(label: String, color: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 16f
        gravity = Gravity.CENTER
        setPadding(dp(18), dp(14), dp(18), dp(14))
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Color.parseColor(color)) }
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) }
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun controlBtn(label: String, color: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 14f
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(12), dp(14), dp(12))
        tag = color
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Color.parseColor(color)) }
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) }
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun refreshControlButtons() {
        muteBtn?.text = if (audioMuted) "Muto ON" else "Muto OFF"
        (muteBtn?.background as? android.graphics.drawable.GradientDrawable)?.setColor(
            Color.parseColor(if (audioMuted) "#6D4C41" else "#455A64")
        )
        videoBtn?.text = if (videoHidden) "Camera ON" else "Camera OFF"
        (videoBtn?.background as? android.graphics.drawable.GradientDrawable)?.setColor(
            Color.parseColor(if (videoHidden) "#6D4C41" else "#37474F")
        )
    }

    private fun toggleMute() {
        if (mediaEngine == "livekit") {
            if (callType == "ambient" && role == "admin") return
            audioMuted = !audioMuted
            LiveKitMediaSession.updateAudioMuted(audioMuted)
        } else {
            val track = CallMediaSession.localAudioTrack ?: return
            audioMuted = !audioMuted
            track.setEnabled(!audioMuted)
        }
        refreshControlButtons()
        status(if (audioMuted) "Microfono disattivato localmente." else "Microfono riattivato.")
    }

    private fun toggleVideo() {
        if (mediaEngine == "livekit") {
            videoHidden = !videoHidden
            LiveKitMediaSession.updateVideoHidden(videoHidden)
        } else {
            val track = CallMediaSession.localVideoTrack ?: return
            videoHidden = !videoHidden
            track.setEnabled(!videoHidden)
        }
        localContainer?.visibility = if (videoHidden) View.INVISIBLE else View.VISIBLE
        refreshControlButtons()
        status(if (videoHidden) "Camera nascosta localmente." else "Camera riattivata.")
    }

    override fun onDestroy() {
        // La sessione media è posseduta da CallMediaSession e continua
        // dopo la chiusura di questa activity.
        if (ended) cleanup()
        super.onDestroy()
    }

}
