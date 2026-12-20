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

    private var eglBase: EglBase? = null
    private var pcFactory: PeerConnectionFactory? = null
    private var pc: PeerConnection? = null
    private var localVideoTrack: VideoTrack? = null
    private var localAudioTrack: AudioTrack? = null
    private var videoCapturer: CameraVideoCapturer? = null
    private var localRenderer: SurfaceViewRenderer? = null
    private var remoteRenderer: SurfaceViewRenderer? = null
    private var startedMedia = false
    private var ended = false
    private var offerCreated = false
    private var lastSignalId = 0
    private var maxSeconds = 300
    private var startedAtMs = 0L
    private val pendingSignals = mutableListOf<JSONObject>()
    private val pendingIce = mutableListOf<IceCandidate>()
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

        // Riferimenti della sessione media attiva, mantenuti in vita
        // anche se l'activity CallSessionActivity viene distrutta
        // (la sessione deve continuare; la notifica del service resta).
        @Volatile var keptEglBase: EglBase? = null
        @Volatile var keptPcFactory: PeerConnectionFactory? = null
        @Volatile var keptPc: PeerConnection? = null
        @Volatile var keptLocalAudioTrack: AudioTrack? = null
        @Volatile var keptLocalVideoTrack: VideoTrack? = null
        @Volatile var keptVideoCapturer: CameraVideoCapturer? = null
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
                        pendingSignals.add(o)
                    }
                    drainPendingSignals()
                }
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
        if (callType != "ambient" || role == "child") {
            AppLog.i("CALL", "avvio CallForegroundService: callId=$callId type=$callType (role=$role)")
            CallForegroundService.start(this, callId, callType)
        } else {
            AppLog.i("CALL", "sessione ambient: admin non avvia CallForegroundService (solo ascolto)")
        }
        thread {
            try {
                eglBase = EglBase.create()
                ensureFactoryInitialized(applicationContext)
                pcFactory = PeerConnectionFactory.builder()
                    .setOptions(PeerConnectionFactory.Options())
                    .setVideoEncoderFactory(DefaultVideoEncoderFactory(eglBase!!.eglBaseContext, true, true))
                    .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase!!.eglBaseContext))
                    .createPeerConnectionFactory()

                val iceServers = buildIceServers()
                pc = pcFactory!!.createPeerConnection(
                    PeerConnection.RTCConfiguration(iceServers).apply {
                        sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
                    }, pcObserver
                )
                createLocalTracks()
                pc?.let { conn ->
                    if (callType == "ambient" && role == "admin") {
                        // Receiver-only transceiver: the parent never opens or publishes its microphone.
                        conn.addTransceiver(
                            MediaStreamTrack.MediaType.MEDIA_TYPE_AUDIO,
                            RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.RECV_ONLY)
                        )
                    } else {
                        localAudioTrack?.let { conn.addTrack(it, listOf("ARDAMS")) }
                    }
                    localVideoTrack?.let { conn.addTrack(it, listOf("ARDAMS")) }
                }
                runOnUiThread {
                    startedAtMs = System.currentTimeMillis()
                    controlsBox?.visibility = View.VISIBLE
                    refreshControlButtons()
                    updateConnectionStatus()
                }
                if (role == "admin") makeOffer() else sendSignal("ready", "{}")
                runOnUiThread { drainPendingSignals() }
            } catch (e: Exception) {
                runOnUiThread { status("Errore media: ${e.message}") }
            }
        }
    }

    private fun buildIceServers(): List<PeerConnection.IceServer> {
        val out = mutableListOf<PeerConnection.IceServer>()
        val res = ApiClient.get(this, "/calls/config")
        if (res.ok) {
            val arr = res.json().optJSONArray("iceServers")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val rawUrls = o.opt("urls")
                    val builder = if (rawUrls is org.json.JSONArray) {
                        val urls = mutableListOf<String>()
                        for (j in 0 until rawUrls.length()) urls.add(rawUrls.getString(j))
                        PeerConnection.IceServer.builder(urls)
                    } else {
                        PeerConnection.IceServer.builder(listOf(o.optString("urls")))
                    }
                    if (o.has("username")) builder.setUsername(o.optString("username"))
                    if (o.has("credential")) builder.setPassword(o.optString("credential"))
                    out.add(builder.createIceServer())
                }
            }
        }
        if (out.isEmpty()) out.add(PeerConnection.IceServer.builder(listOf("stun:stun.l.google.com:19302")).createIceServer())
        return out
    }

    private fun createLocalTracks() {
        if (!(callType == "ambient" && role == "admin")) {
            val audioSource = pcFactory!!.createAudioSource(MediaConstraints())
            localAudioTrack = pcFactory!!.createAudioTrack("ARDAMSa0", audioSource)
        }
        if (callType == "video") {
            val helper = SurfaceTextureHelper.create("CaptureThread", eglBase!!.eglBaseContext)
            videoCapturer = createCameraCapturer()
            val videoSource = pcFactory!!.createVideoSource(videoCapturer!!.isScreencast)
            videoCapturer!!.initialize(helper, applicationContext, videoSource.capturerObserver)
            videoCapturer!!.startCapture(640, 480, 24)
            localVideoTrack = pcFactory!!.createVideoTrack("ARDAMSv0", videoSource)
            runOnUiThread {
                localRenderer = SurfaceViewRenderer(this).apply {
                    init(eglBase!!.eglBaseContext, null)
                    setMirror(true)
                    setZOrderMediaOverlay(true)
                }
                localContainer?.addView(
                    localRenderer,
                    FrameLayout.LayoutParams(-1, -1)
                )
                localVideoTrack?.addSink(localRenderer)
            }
        }
    }

    private fun createCameraCapturer(): CameraVideoCapturer {
        val enumerator = Camera2Enumerator(applicationContext)
        val names = enumerator.deviceNames
        names.firstOrNull { enumerator.isFrontFacing(it) }?.let { return enumerator.createCapturer(it, null) }
        names.firstOrNull { !enumerator.isFrontFacing(it) }?.let { return enumerator.createCapturer(it, null) }
        throw IllegalStateException("Nessuna fotocamera disponibile")
    }

    private val pcObserver = object : PeerConnection.Observer {
        override fun onSignalingChange(p0: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
            iceConnected = state?.name == "CONNECTED"
            runOnUiThread {
                if (iceConnected) updateConnectionStatus() else status("Connessione in corso: ${state?.name ?: "-"}")
            }
        }
        override fun onIceConnectionReceivingChange(p0: Boolean) {}
        override fun onIceGatheringChange(p0: PeerConnection.IceGatheringState?) {}
        override fun onIceCandidate(candidate: IceCandidate?) {
            if (candidate != null) {
                val p = JSONObject()
                    .put("sdpMid", candidate.sdpMid)
                    .put("sdpMLineIndex", candidate.sdpMLineIndex)
                    .put("candidate", candidate.sdp)
                sendSignal("ice", p.toString())
            }
        }
        override fun onIceCandidatesRemoved(p0: Array<out IceCandidate>?) {}
        override fun onAddStream(p0: MediaStream?) {}
        override fun onRemoveStream(p0: MediaStream?) {}
        override fun onDataChannel(p0: DataChannel?) {}
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {
            val track = receiver?.track() ?: return
            if (track is AudioTrack) {
                remoteAudioReceived = true
                runOnUiThread { updateConnectionStatus() }
            }
            runOnUiThread {
                if (track is VideoTrack) {
                    if (remoteRenderer == null) {
                        remoteRenderer = SurfaceViewRenderer(this@CallSessionActivity).apply { init(eglBase!!.eglBaseContext, null) }
                        remoteContainer?.addView(remoteRenderer, FrameLayout.LayoutParams(-1, -1))
                    }
                    track.addSink(remoteRenderer)
                }
            }
        }
    }

    private fun makeOffer() {
        val conn = pc ?: return
        if (offerCreated) return
        offerCreated = true
        val constraints = MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveAudio", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("OfferToReceiveVideo", if (callType == "video") "true" else "false"))
        }
        conn.createOffer(object : SdpObserverAdapter() {
            override fun onCreateSuccess(desc: SessionDescription?) {
                if (desc == null) return
                conn.setLocalDescription(object : SdpObserverAdapter() {
                    override fun onSetSuccess() {
                        sendSignal("offer", JSONObject().put("type", desc.type.canonicalForm()).put("sdp", desc.description).toString())
                    }
                }, desc)
            }
        }, constraints)
    }

    private fun createAnswer() {
        val conn = pc ?: return
        conn.createAnswer(object : SdpObserverAdapter() {
            override fun onCreateSuccess(desc: SessionDescription?) {
                if (desc == null) return
                conn.setLocalDescription(object : SdpObserverAdapter() {
                    override fun onSetSuccess() {
                        sendSignal("answer", JSONObject().put("type", desc.type.canonicalForm()).put("sdp", desc.description).toString())
                    }
                }, desc)
            }
        }, MediaConstraints())
    }

    private fun drainPendingSignals() {
        val conn = pc ?: return
        val list = pendingSignals.toList()
        pendingSignals.clear()
        for (o in list) {
            try {
                when (o.optString("kind")) {
                    "ready" -> if (role == "admin") makeOffer()
                    "offer" -> {
                        val desc = JSONObject(o.optString("payload"))
                        val sdp = SessionDescription(SessionDescription.Type.fromCanonicalForm(desc.optString("type")), desc.optString("sdp"))
                        conn.setRemoteDescription(object : SdpObserverAdapter() {
                            override fun onSetSuccess() {
                                drainPendingIce()
                                createAnswer()
                            }
                        }, sdp)
                    }
                    "answer" -> {
                        val desc = JSONObject(o.optString("payload"))
                        val sdp = SessionDescription(SessionDescription.Type.fromCanonicalForm(desc.optString("type")), desc.optString("sdp"))
                        conn.setRemoteDescription(object : SdpObserverAdapter() {
                            override fun onSetSuccess() { drainPendingIce() }
                        }, sdp)
                    }
                    "ice" -> {
                        val p = JSONObject(o.optString("payload"))
                        pendingIce.add(IceCandidate(p.optString("sdpMid"), p.optInt("sdpMLineIndex"), p.optString("candidate")))
                        drainPendingIce()
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun drainPendingIce() {
        val conn = pc ?: return
        val list = pendingIce.toList()
        pendingIce.clear()
        for (c in list) try { conn.addIceCandidate(c) } catch (_: Exception) {}
    }

    private fun sendSignal(kind: String, payload: String, force: Boolean = false) {
        if (ended && !force) return
        thread { ApiClient.postJson(this, "/calls/$callId/signal", JSONObject().put("kind", kind).put("payload", payload)) }
    }

    private fun endCall(action: String) {
        if (ended) {
            finish()
            return
        }
        status("Chiusura sessione...")
        sendSignal("hangup", "", force = true)
        ended = true
        thread {
            try { ApiClient.postJson(this, "/calls/$callId/respond", JSONObject().put("action", action)) } catch (_: Exception) {}
        }
        cleanup()
        handler.postDelayed({ if (!isFinishing) finish() }, 500)
    }

    private fun cleanup() {
        try { videoCapturer?.stopCapture() } catch (_: Exception) {}
        try { videoCapturer?.dispose() } catch (_: Exception) {}
        try { localRenderer?.release() } catch (_: Exception) {}
        try { remoteRenderer?.release() } catch (_: Exception) {}
        try { localAudioTrack?.dispose() } catch (_: Exception) {}
        try { localVideoTrack?.dispose() } catch (_: Exception) {}
        try { pc?.close() } catch (_: Exception) {}
        try { pcFactory?.dispose() } catch (_: Exception) {}
        try { eglBase?.release() } catch (_: Exception) {}
        CallForegroundService.stop(this)
    }

    private fun finishLater() {
        if (ended) return
        ended = true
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
        when {
            !startedMedia -> status("Preparazione media...")
            !iceConnected -> status("Connessione in corso (ICE...)")
            callType == "ambient" && role == "admin" && !remoteAudioReceived -> status("Connessione stabile, attesa traccia audio del figlio")
            else -> status("Connessa · Microfono attivo")
        }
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
        val track = localAudioTrack ?: return
        audioMuted = !audioMuted
        track.setEnabled(!audioMuted)
        refreshControlButtons()
        status(if (audioMuted) "Microfono disattivato localmente." else "Microfono riattivato.")
    }

    private fun toggleVideo() {
        val track = localVideoTrack ?: return
        videoHidden = !videoHidden
        track.setEnabled(!videoHidden)
        localContainer?.visibility = if (videoHidden) View.INVISIBLE else View.VISIBLE
        refreshControlButtons()
        status(if (videoHidden) "Camera nascosta localmente." else "Camera riattivata.")
    }

    override fun onDestroy() {
        if (!ended) {
            // La sessione è ancora attiva: trasferiamo i riferimenti
            // (pc, factory, tracce) in una companion object cosi' la
            // connessione WebRTC sopravvive alla chiusura dell'activity.
            CallSessionActivity.Companion.keptEglBase = eglBase
            CallSessionActivity.Companion.keptPcFactory = pcFactory
            CallSessionActivity.Companion.keptPc = pc
            CallSessionActivity.Companion.keptLocalAudioTrack = localAudioTrack
            CallSessionActivity.Companion.keptLocalVideoTrack = localVideoTrack
            CallSessionActivity.Companion.keptVideoCapturer = videoCapturer
        } else {
            cleanup()
        }
        super.onDestroy()
    }

    open class SdpObserverAdapter : SdpObserver {
        override fun onCreateSuccess(p0: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(p0: String?) {}
        override fun onSetFailure(p0: String?) {}
    }
}
