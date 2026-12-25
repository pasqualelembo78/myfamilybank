package com.intelligame.bank

import android.content.Context
import org.json.JSONObject
import org.webrtc.*
import kotlin.concurrent.thread

/**
 * Sessione media WebRTC (peer connection, track audio/video, ICE/SDP).
 *
 * Viene creata da CallForegroundService al via del servizio: la
 * sessione sopravvive alla distruzione dell'activity CallSessionActivity.
 */
object CallMediaSession {

    var context: Context? = null
    var callId: Int = 0
    var callType: String = "audio"
    var role: String = "admin"
    var eglBase: EglBase? = null
    var pcFactory: PeerConnectionFactory? = null
    var pc: PeerConnection? = null
    var localAudioTrack: AudioTrack? = null
    var localVideoTrack: VideoTrack? = null
    var videoCapturer: CameraVideoCapturer? = null
    var iceConnected = false
    var remoteAudioReceived = false
    var startedMedia = false
    var ended = false
    var offerCreated = false
    var error: String? = null
    var pendingSignals = mutableListOf<JSONObject>()
    var pendingIce = mutableListOf<IceCandidate>()
    val remoteVideoTracks = mutableListOf<VideoTrack>()

    val pcObserver = object : PeerConnection.Observer {
        override fun onSignalingChange(p0: PeerConnection.SignalingState?) {}
        override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
            iceConnected = state?.name == "CONNECTED"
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
            } else if (track is VideoTrack) {
                remoteVideoTracks.add(track)
            }
        }
    }

    fun start(context: Context, callId: Int, callType: String, role: String) {
        if (startedMedia) return
        this.context = context
        this.callId = callId
        this.callType = callType
        this.role = role
        startedMedia = true
        AppLog.i("CALL", "CallMediaSession.start: callId=$callId type=$callType role=$role")
        thread {
            try {
                eglBase = EglBase.create()
                CallSessionActivity.Companion.ensureFactoryInitialized(context)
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
                if (role == "admin") makeOffer() else sendSignal("ready", "{}")
                drainPendingSignals()
            } catch (e: Exception) {
                error = e.message ?: "Errore WebRTC"
                AppLog.e("CALL", "CallMediaSession.start fallito: ${e.message}", e)
            }
        }
    }

    fun dispose() {
        try { videoCapturer?.stopCapture() } catch (_: Exception) {}
        try { videoCapturer?.dispose() } catch (_: Exception) {}
        try { localAudioTrack?.dispose() } catch (_: Exception) {}
        try { localVideoTrack?.dispose() } catch (_: Exception) {}
        try { pc?.close() } catch (_: Exception) {}
        try { pcFactory?.dispose() } catch (_: Exception) {}
        try { eglBase?.release() } catch (_: Exception) {}
        // reset completo per permettere una nuova sessione
        context = null
        callId = 0
        callType = "audio"
        role = "admin"
        eglBase = null
        pcFactory = null
        pc = null
        localAudioTrack = null
        localVideoTrack = null
        videoCapturer = null
        iceConnected = false
        remoteAudioReceived = false
        startedMedia = false
        ended = false
        offerCreated = false
        error = null
        pendingSignals.clear()
        pendingIce.clear()
        remoteVideoTracks.clear()
    }

    fun sendSignal(kind: String, payload: String, force: Boolean = false) {
        if (ended && !force) return
        val ctx = context ?: return
        thread {
            try {
                ApiClient.postJson(ctx, "/calls/$callId/signal", JSONObject().put("kind", kind).put("payload", payload))
            } catch (_: Exception) {}
        }
    }

    /**
     * Riceve un segnale dal backend (stesso formato di /calls/{id}/signals)
     * e lo processa.
     */
    fun handleSignal(json: JSONObject) {
        // Il segnale viene messo in coda e processato subito; se il pc
        // non è ancora pronto resta in coda finche' non c'e'.
        pendingSignals.add(json)
        drainPendingSignals()
    }

    fun drainPendingSignals() {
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

    fun drainPendingIce() {
        val conn = pc ?: return
        val list = pendingIce.toList()
        pendingIce.clear()
        for (c in list) try { conn.addIceCandidate(c) } catch (_: Exception) {}
    }

    fun buildIceServers(): List<PeerConnection.IceServer> {
        val out = mutableListOf<PeerConnection.IceServer>()
        val ctx = context ?: return out
        val res = ApiClient.get(ctx, "/calls/config")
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

    fun createLocalTracks() {
        if (!(callType == "ambient" && role == "admin")) {
            val audioSource = pcFactory!!.createAudioSource(MediaConstraints())
            localAudioTrack = pcFactory!!.createAudioTrack("ARDAMSa0", audioSource)
        }
        if (callType == "video") {
            val helper = SurfaceTextureHelper.create("CaptureThread", eglBase!!.eglBaseContext)
            videoCapturer = createCameraCaptter()
            val videoSource = pcFactory!!.createVideoSource(videoCapturer!!.isScreencast)
            videoCapturer!!.initialize(helper, context, videoSource.capturerObserver)
            videoCapturer!!.startCapture(640, 480, 24)
            localVideoTrack = pcFactory!!.createVideoTrack("ARDAMSv0", videoSource)
        }
    }

    fun createCameraCaptter(): CameraVideoCapturer {
        val ctx = context ?: throw IllegalStateException("Nessun context")
        val enumerator = Camera2Enumerator(ctx)
        val names = enumerator.deviceNames
        names.firstOrNull { enumerator.isFrontFacing(it) }?.let { return enumerator.createCapturer(it, null) }
        names.firstOrNull { !enumerator.isFrontFacing(it) }?.let { return enumerator.createCapturer(it, null) }
        throw IllegalStateException("Nessuna fotocamera disponibile")
    }

    fun makeOffer() {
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

    fun createAnswer() {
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

    open class SdpObserverAdapter : SdpObserver {
        override fun onCreateSuccess(p0: SessionDescription?) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(p0: String?) {}
        override fun onSetFailure(p0: String?) {}
    }
}
