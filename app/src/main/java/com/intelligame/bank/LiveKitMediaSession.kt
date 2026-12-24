package com.intelligame.bank

import android.content.Context
import io.livekit.android.LiveKit
import io.livekit.android.LiveKitOverrides
import io.livekit.android.events.RoomEvent
import io.livekit.android.room.Room
import io.livekit.android.room.track.LocalVideoTrack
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
    var remoteAudioReceived = false
    var audioMuted = false
    var videoHidden = false
    var error: String? = null
    var localVideoTrack: LocalVideoTrack? = null
    val remoteVideoTracks = mutableListOf<VideoTrack>()

    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var eventsJob: Job? = null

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
        remoteAudioReceived = false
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
                val token = tokenResp.json().optString("token")

                withContext(Dispatchers.IO) {
                    r.connect(this@LiveKitMediaSession.serverUrl, token)
                }
                if (ended) {
                    r.disconnect()
                    return@launch
                }
                connected = true
                reconnecting = false
                AppLog.i("LIVEKIT", "connesso alla room ${r.name}")

                val local = r.localParticipant
                // In ascolto ambientale l'admin è solo sottoscrittore (canPublish=false):
                // non apre né pubblica il proprio microfono.
                val adminAmbientListener = (callType == "ambient" && role == "admin")
                if (!adminAmbientListener) {
                    local.setMicrophoneEnabled(true)
                }
                if (callType == "video") {
                    local.setCameraEnabled(true)
                }
                syncLocalVideo()
                AppLog.i("LIVEKIT", "tracce locali pubblicate (adminAmbient=$adminAmbientListener)")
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
                    AppLog.i("LIVEKIT", "evento Connected: ${r.name}")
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
                    error = "Connessione interrotta ($reason)"
                }
                is RoomEvent.FailedToConnect -> {
                    connected = false
                    reconnecting = false
                    AppLog.e("LIVEKIT", "FailedToConnect: ${event.error?.message}")
                    error = event.error?.message ?: "Impossibile connettersi a LiveKit"
                }
                is RoomEvent.TrackSubscribed -> {
                    val track = event.track
                    if (track.kind == io.livekit.android.room.track.Track.Kind.AUDIO) {
                        remoteAudioReceived = true
                        AppLog.i("LIVEKIT", "traccia audio remota ricevuta da ${event.participant.identity}")
                    } else if (track is VideoTrack && !remoteVideoTracks.contains(track)) {
                        remoteVideoTracks.add(track)
                        AppLog.i("LIVEKIT", "traccia video remota ricevuta da ${event.participant.identity}")
                    }
                }
                is RoomEvent.TrackUnsubscribed -> {
                    val track = event.track
                    if (track is VideoTrack) remoteVideoTracks.removeAll { it === track || it.sid == track.sid }
                }
                is RoomEvent.TrackPublished -> syncLocalVideo()
                is RoomEvent.TrackPublicationFailed -> {
                    AppLog.e("LIVEKIT", "pubblicazione traccia fallita: ${event.track.name}")
                    error = "Pubblicazione traccia fallita: ${event.track.name}"
                }
                is RoomEvent.TrackSubscriptionFailed -> {
                    AppLog.e("LIVEKIT", "sottoscrizione traccia fallita: ${event.exception?.message}")
                }
                is RoomEvent.ParticipantConnected -> {
                    AppLog.i("LIVEKIT", "partecipante connesso: ${event.participant.identity}")
                }
                else -> {}
            }
        }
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
                room?.localParticipant?.setMicrophoneEnabled(!muted)
                AppLog.i("LIVEKIT", "microfono ${if (muted) "disattivato" else "riattivato"}")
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
        remoteAudioReceived = false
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
