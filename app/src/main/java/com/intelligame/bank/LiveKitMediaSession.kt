package com.intelligame.bank

import android.content.Context
import io.livekit.android.LiveKit
import io.livekit.android.LiveKitOverrides
import io.livekit.android.events.RoomEvent
import io.livekit.android.room.Room
import io.livekit.android.room.participant.LocalParticipant
import io.livekit.android.room.track.LocalVideoTrack
import io.livekit.android.room.track.Track
import io.livekit.android.room.track.VideoTrack
import io.livekit.android.util.LoggingLevel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Sessione media LiveKit (SDK ufficiale io.livekit:livekit-android).
 *
 * Motore predefinito (MEDIA_ENGINE=livekit). Il token è emesso
 * esclusivamente dal backend (`POST /media/token`), con scope limitato
 * alla famiglia/chiamata e grant minimi per ruolo/tipo.
 *
 * La connessione, la riconnessione automatica e il trasporto ICE/TURN
 * sono gestiti dall'SDK LiveKit. La sessione è posseduta dal
 * CallForegroundService e sopravvive alla chiusura dell'activity.
 * CallMediaSession (WebRTC) resta intatto per il rollback
 * (MEDIA_ENGINE=webrtc) senza ricompilare le app.
 */
object LiveKitMediaSession {
    var context: Context? = null
    var callId: Int = 0
    var callType: String = "audio"
    var role: String = "admin"
    var serverUrl: String = ""
    var room: Room? = null
    var startedMedia = false
    var ended = false
    var connected = false
    var reconnecting = false
    var localAudioPublished = false
    var remoteAudioReceived = false
    var roomName: String = ""
    var audioMuted = false
    var videoHidden = false
    var error: String? = null
    var localVideoTrack: LocalVideoTrack? = null
    val remoteVideoTracks = mutableListOf<VideoTrack>()

    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var eventsJob: Job? = null
    private var expectedRoom: String = ""

    fun start(context: Context, callId: Int, callType: String, role: String, serverUrl: String) {
        if (startedMedia) return
        this.context = context.applicationContext
        this.callId = callId
        this.callType = callType
        this.role = role
        this.serverUrl = serverUrl.trimEnd('/')
        startedMedia = true
        ended = false
        connected = false
        reconnecting = false
        localAudioPublished = false
        remoteAudioReceived = false
        roomName = ""
        expectedRoom = ""
        error = null
        AppLog.i("LIVEKIT", "start: callId=$callId type=$callType role=$role url=$serverUrl")

        scope.launch {
            try {
                LiveKit.loggingLevel = LoggingLevel.INFO
                LiveKit.logger = LiveKitLogger
                val r = LiveKit.create(
                    context.applicationContext,
                    overrides = LiveKitOverrides(okHttpClient = ResilientHttpClient.client)
                )
                room = r
                eventsJob = scope.launch { collectEvents(r) }

                val kind = if (callType == "ambient") "ambient" else callType
                val tokenResp = withContext(Dispatchers.IO) {
                    ApiClient.postJson(context, "/media/token",
                        JSONObject().put("call_id", callId).put("kind", kind))
                }
                if (!tokenResp.ok) {
                    fail("Token LiveKit negato dal backend: ${tokenResp.message()}")
                    return@launch
                }
                val body = tokenResp.json()
                val token = body.optString("token")
                expectedRoom = body.optString("room")
                AppLog.i("LIVEKIT", "token ricevuto: callId=$callId kind=$kind expectedRoom=$expectedRoom")

                withContext(Dispatchers.IO) {
                    r.connect(this@LiveKitMediaSession.serverUrl, token)
                }
                if (ended) {
                    r.disconnect()
                    return@launch
                }
                connected = true
                reconnecting = false
                roomName = r.name.orEmpty()
                AppLog.i("LIVEKIT", "connesso alla room ${r.name} (attesa=$expectedRoom, local=${r.localParticipant.identity}, remote=${participantList(r)})")
                if (expectedRoom.isNotBlank() && r.name != expectedRoom) {
                    fail("Room LiveKit inattesa: ${r.name} (attesa $expectedRoom)")
                    r.disconnect()
                    return@launch
                }

                val local = r.localParticipant
                // In ascolto ambientale l'admin è solo sottoscrittore (canPublish=false):
                // non apre né pubblica il proprio microfono.
                val adminAmbientListener = (callType == "ambient" && role == "admin")
                if (!adminAmbientListener) {
                    val micEnabled = local.setMicrophoneEnabled(true)
                    val audioPub = local.audioTrackPublications.firstOrNull()?.first
                    localAudioPublished = micEnabled && audioPub != null && audioPub.kind == Track.Kind.AUDIO
                    AppLog.i("LIVEKIT", "setMicrophoneEnabled(true)=$micEnabled audioPub=${audioPub?.sid}/${audioPub?.kind} muted=${audioPub?.muted} confermata=$localAudioPublished")
                    if (!micEnabled) {
                        fail("Microfono LiveKit non abilitato")
                        r.disconnect()
                        return@launch
                    }
                    if (!localAudioPublished) {
                        AppLog.w("LIVEKIT", "pubblicazione microfono in attesa di conferma (room=${r.name})")
                        scope.launch {
                            kotlinx.coroutines.delay(8000)
                            if (!ended && !localAudioPublished && LiveKitMediaSession.callId == callId) {
                                val ap = room?.localParticipant?.audioTrackPublications?.firstOrNull()?.first
                                localAudioPublished = ap != null && ap.kind == Track.Kind.AUDIO
                                if (!localAudioPublished) {
                                    fail("Microfono LiveKit non pubblicato (timeout conferma)")
                                } else {
                                    AppLog.i("LIVEKIT", "pubblicazione microfono confermata in ritardo sid=${ap?.sid}")
                                }
                            }
                        }
                    }
                } else {
                    localAudioPublished = false
                    AppLog.i("LIVEKIT", "adminAmbientListener: pubblicazione microfono non richiesta (canPublish=false)")
                }
                if (callType == "video") {
                    val camEnabled = local.setCameraEnabled(true)
                    AppLog.i("LIVEKIT", "setCameraEnabled(true)=$camEnabled")
                }
                syncLocalVideo()
                AppLog.i("LIVEKIT", "tracce locali pronte: audioPub=$localAudioPublished video=${localVideoTrack?.name} room=${r.name} partecipanti=${participantList(r)}")
            } catch (e: Exception) {
                AppLog.e("LIVEKIT", "connessione fallita: ${e.message}", e)
                fail(e.message ?: "Errore connessione LiveKit")
            }
        }
    }

    private suspend fun collectEvents(r: Room) {
        r.events.events.collect { event ->
            if (ended) return@collect
            when (event) {
                is RoomEvent.Connected -> {
                    connected = true
                    reconnecting = false
                    roomName = r.name.orEmpty()
                    AppLog.i("LIVEKIT", "evento Connected: ${r.name} (attesa=$expectedRoom, local=${r.localParticipant.identity}, remote=${participantList(r)})")
                    if (expectedRoom.isNotBlank() && r.name != expectedRoom) {
                        error = "Room LiveKit inattesa: ${r.name} (attesa $expectedRoom)"
                        AppLog.e("LIVEKIT", error ?: "")
                    }
                }
                is RoomEvent.Reconnecting -> {
                    reconnecting = true
                    connected = false
                    AppLog.w("LIVEKIT", "evento Reconnecting")
                }
                is RoomEvent.Reconnected -> {
                    reconnecting = false
                    connected = true
                    AppLog.i("LIVEKIT", "evento Reconnected")
                }
                is RoomEvent.Disconnected -> {
                    connected = false
                    reconnecting = false
                    val reason = event.reason?.name ?: "unknown"
                    AppLog.w("LIVEKIT", "evento Disconnected: $reason ${event.error?.message ?: ""}")
                    if (error == null) error = "Connessione interrotta ($reason)"
                }
                is RoomEvent.FailedToConnect -> {
                    connected = false
                    reconnecting = false
                    AppLog.e("LIVEKIT", "FailedToConnect: ${event.error?.message}")
                    error = event.error?.message ?: "Impossibile connettersi a LiveKit"
                }
                is RoomEvent.TrackSubscribed -> {
                    val track = event.track
                    val pub = event.publication
                    AppLog.i("LIVEKIT", "TrackSubscribed: room=${r.name} da=${event.participant.identity} sid=${track.sid} kind=${track.kind} source=${pub.source} muted=${pub.muted}")
                    if (track.kind == Track.Kind.AUDIO) {
                        remoteAudioReceived = true
                        AppLog.i("LIVEKIT", "traccia audio remota ricevuta da ${event.participant.identity} (sid=${track.sid}, room=${r.name})")
                    } else if (track is VideoTrack && !remoteVideoTracks.contains(track)) {
                        remoteVideoTracks.add(track)
                        AppLog.i("LIVEKIT", "traccia video remota ricevuta da ${event.participant.identity}")
                    }
                }
                is RoomEvent.TrackUnsubscribed -> {
                    val track = event.track
                    AppLog.i("LIVEKIT", "TrackUnsubscribed: room=${r.name} da=${event.participant.identity} sid=${track.sid} kind=${track.kind}")
                    if (track is VideoTrack) remoteVideoTracks.removeAll { it === track || it.sid == track.sid }
                }
                is RoomEvent.TrackPublished -> {
                    val pub = event.publication
                    AppLog.i("LIVEKIT", "TrackPublished: room=${r.name} da=${event.participant.identity} sid=${pub.sid} kind=${pub.kind} source=${pub.source} muted=${pub.muted}")
                    if (event.participant is LocalParticipant && pub.kind == Track.Kind.AUDIO) {
                        localAudioPublished = true
                    }
                    syncLocalVideo()
                }
                is RoomEvent.TrackUnpublished -> {
                    val pub = event.publication
                    AppLog.w("LIVEKIT", "TrackUnpublished: room=${r.name} da=${event.participant.identity} sid=${pub.sid} kind=${pub.kind} source=${pub.source}")
                    if (event.participant is LocalParticipant && pub.kind == Track.Kind.AUDIO) {
                        localAudioPublished = false
                    }
                    syncLocalVideo()
                }
                is RoomEvent.LocalTrackSubscribed -> {
                    val pub = event.publication
                    AppLog.i("LIVEKIT", "LocalTrackSubscribed: room=${r.name} sid=${pub.sid} kind=${pub.kind} source=${pub.source}")
                }
                is RoomEvent.TrackPublicationFailed -> {
                    AppLog.e("LIVEKIT", "pubblicazione traccia fallita: ${event.track.name} da=${event.participant.identity} room=${r.name}")
                    error = "Pubblicazione traccia fallita: ${event.track.name}"
                }
                is RoomEvent.TrackSubscriptionFailed -> {
                    AppLog.e("LIVEKIT", "sottoscrizione traccia fallita: sid=${event.sid} da=${event.participant.identity}: ${event.exception?.message}", event.exception)
                }
                is RoomEvent.ParticipantConnected -> {
                    AppLog.i("LIVEKIT", "partecipante connesso: ${event.participant.identity} room=${r.name} partecipanti=${participantList(r)}")
                }
                is RoomEvent.ParticipantDisconnected -> {
                    AppLog.w("LIVEKIT", "partecipante disconnesso: ${event.participant.identity} room=${r.name} partecipanti=${participantList(r)}")
                }
                else -> {}
            }
        }
    }

    private fun participantList(r: Room): String {
        val local = r.localParticipant.identity
        val remotes = r.remoteParticipants.values.joinToString(",") { it.identity?.toString() ?: "?" }
        return "[$local${if (remotes.isBlank()) "" else ", $remotes"}]"
    }

    private fun syncLocalVideo() {
        val pair = room?.localParticipant?.videoTrackPublications?.firstOrNull()
        localVideoTrack = pair?.second as? LocalVideoTrack
    }

    private fun fail(message: String) {
        error = message
        connected = false
        reconnecting = false
        AppLog.e("LIVEKIT", message)
    }

    fun updateAudioMuted(muted: Boolean) {
        val adminAmbientListener = (callType == "ambient" && role == "admin")
        audioMuted = muted
        if (adminAmbientListener) return
        scope.launch {
            try {
                val local = room?.localParticipant
                val enabled = local?.setMicrophoneEnabled(!muted) ?: false
                val audioPub = local?.audioTrackPublications?.firstOrNull()?.first
                localAudioPublished = !muted && enabled && audioPub != null && audioPub.kind == Track.Kind.AUDIO
                AppLog.i("LIVEKIT", "setMicrophoneEnabled($!muted)=$enabled audioPub=${audioPub?.sid} muted=${audioPub?.muted} confermata=$localAudioPublished")
                if (!muted && !localAudioPublished) {
                    AppLog.e("LIVEKIT", "riattivazione microfono senza conferma di pubblicazione (room=${roomName})")
                }
            } catch (e: Exception) {
                AppLog.e("LIVEKIT", "setMicrophoneEnabled fallito: ${e.message}", e)
            }
        }
    }

    fun updateVideoHidden(hidden: Boolean) {
        videoHidden = hidden
        scope.launch {
            try {
                room?.localParticipant?.setCameraEnabled(!hidden)
                AppLog.i("LIVEKIT", "camera ${if (hidden) "nascosta" else "riattivata"}")
            } catch (e: Exception) {
                AppLog.e("LIVEKIT", "setCameraEnabled fallito: ${e.message}", e)
            }
        }
    }

    fun dispose() {
        ended = true
        try { eventsJob?.cancel() } catch (_: Exception) {}
        eventsJob = null
        try { room?.disconnect() } catch (_: Exception) {}
        room = null
        scope.cancel()
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        // reset completo per permettere una nuova sessione
        context = null
        callId = 0
        callType = "audio"
        role = "admin"
        serverUrl = ""
        startedMedia = false
        connected = false
        reconnecting = false
        localAudioPublished = false
        remoteAudioReceived = false
        roomName = ""
        expectedRoom = ""
        audioMuted = false
        videoHidden = false
        error = null
        localVideoTrack = null
        remoteVideoTracks.clear()
    }

    private object LiveKitLogger : io.livekit.android.util.LKLog.Logger {
        override fun log(level: LoggingLevel, throwable: Throwable?, message: String) {
            val tag = "LIVEKIT-SDK"
            when (level) {
                LoggingLevel.ERROR, LoggingLevel.WTF -> AppLog.e(tag, message, throwable)
                LoggingLevel.WARN -> AppLog.w(tag, message)
                LoggingLevel.INFO -> AppLog.i(tag, message)
                else -> AppLog.d(tag, message)
            }
        }
    }
}
