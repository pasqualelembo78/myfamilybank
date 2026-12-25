package com.intelligame.bank

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat
import org.json.JSONObject
import kotlin.concurrent.thread

class CallForegroundService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var stopReceiver: BroadcastReceiver? = null
    @Volatile private var notifiedPublished: Boolean = false
    @Volatile private var notifiedError: String? = null
    @Volatile private var engine: String = "webrtc"
    @Volatile private var livekitUrl: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != ACTION_STOP) return
                val id = intent.getIntExtra("call_id", activeCallId)
                AppLog.i("CALL", "stop action da notifica: callId=$id")
                stopByUser(applicationContext, id)
            }
        }
        stopReceiver = receiver
        val filter = IntentFilter(ACTION_STOP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(receiver, filter)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(statusTick)
        try { stopReceiver?.let { unregisterReceiver(it) } } catch (_: Exception) {}
        stopReceiver = null
        try { if (BuildConfig.AMBIENT_TEXT_TEST) AmbientTextRecorder.stop("servizio terminato") } catch (_: Exception) {}
        val callId = activeCallId
        val role = activeRole
        notifiedPublished = false
        notifiedError = null
        activeCallId = 0
        activeType = ""
        activeRole = ""
        activeAudioPublished = false
        activeServiceRunning = false
        activeEngine = "webrtc"
        activeLivekitUrl = ""
        try {
            if (role != "admin") {
                if (!LiveKitMediaSession.ended) LiveKitMediaSession.dispose()
                if (!CallMediaSession.ended) CallMediaSession.dispose()
            }
        } catch (e: Exception) {
            AppLog.e("CALL", "dispose sessione su destroy servizio: ${e.message}", e)
        }
        if (callId > 0) AmbientCallNotifier.cancelActivation(applicationContext, callId)
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val callId = intent?.getIntExtra("call_id", 0) ?: 0
        val type = intent?.getStringExtra("call_type") ?: "audio"
        engine = intent?.getStringExtra("media_engine") ?: "webrtc"
        livekitUrl = intent?.getStringExtra("livekit_url") ?: ""
        activeEngine = engine
        activeLivekitUrl = livekitUrl

        if (action == ACTION_STOP) {
            stopByUser(applicationContext, callId)
            return START_NOT_STICKY
        }

        val role = if (SessionManager.isAdmin()) "admin" else "child"
        if (!canStartMicForegroundNow(this, role, type)) {
            AppLog.w("CALL", "FGS non avviabile in questo stato: callId=$callId type=$type role=$role; richiesta azione utente")
            AmbientCallNotifier.showActivation(this, callId, type, "Permessi o stato app non idoneo")
            stopSelf()
            return START_NOT_STICKY
        }
        if (activeServiceRunning && activeCallId == callId && activeRole == role) {
            AppLog.i("CALL", "FGS già attivo per callId=$callId, nessun riavvio")
            ensureSessionStarted(callId, type, role)
            return START_NOT_STICKY
        }

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val fgsType = if (type == "video")
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                else android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                startForeground(NOTIFICATION_ID, buildNotification(callId, type, "Connessione in corso"), fgsType)
            } else {
                startForeground(NOTIFICATION_ID, buildNotification(callId, type, "Connessione in corso"))
            }
        } catch (e: SecurityException) {
            AppLog.e("CALL", "FGS startForeground negato: ${e.message}; sessione media non avviata", e)
            AmbientCallNotifier.showActivation(this, callId, type, "Avvio servizio microfono bloccato dal sistema")
            stopSelf()
            return START_NOT_STICKY
        } catch (e: Exception) {
            AppLog.e("CALL", "FGS avvio fallito: ${e.message}; sessione media non avviata", e)
            AmbientCallNotifier.showActivation(this, callId, type, "Avvio servizio non riuscito")
            stopSelf()
            return START_NOT_STICKY
        }

        activeCallId = callId
        activeType = type
        activeRole = role
        activeServiceRunning = true
        activeAudioPublished = false
        notifiedPublished = false
        notifiedError = null
        AmbientCallNotifier.cancelActivation(this, callId)
        AppLog.i("CALL", "FGS in primo piano attivo (non ancora pubblicato): callId=$callId type=$type engine=$engine")
        ensureSessionStarted(callId, type, role)
        handler.removeCallbacks(statusTick)
        handler.post(statusTick)
        return START_NOT_STICKY
    }

    private fun ensureSessionStarted(callId: Int, type: String, role: String) {
        if (callId <= 0) return
        if (engine == "livekit" && livekitUrl.isNotBlank()) {
            if (!LiveKitMediaSession.startedMedia || LiveKitMediaSession.callId != callId) {
                if (LiveKitMediaSession.startedMedia && LiveKitMediaSession.callId != callId) {
                    try { LiveKitMediaSession.dispose() } catch (_: Exception) {}
                }
                LiveKitMediaSession.start(this, callId, type, role, livekitUrl)
            }
        } else {
            if (!CallMediaSession.startedMedia || CallMediaSession.callId != callId) {
                if (CallMediaSession.startedMedia && CallMediaSession.callId != callId) {
                    try { CallMediaSession.dispose() } catch (_: Exception) {}
                }
                CallMediaSession.start(this, callId, type, role)
            }
        }
    }

    private val statusTick = object : Runnable {
        override fun run() {
            if (!activeServiceRunning) return
            updateStateFromSession()
            handler.postDelayed(this, 1000)
        }
    }

    private fun updateStateFromSession() {
        val type = activeType
        val role = activeRole
        val err = sessionError()
        val published = audioPublished()
        activeAudioPublished = published

        if (err != null && err != notifiedError) {
            notifiedError = err
            AppLog.w("CALL", "stato servizio: errore callId=$activeCallId msg=$err")
            notifyUpdate(buildNotification(activeCallId, type, "Errore: $err"))
            return
        }
        if (published && !notifiedPublished) {
            notifiedPublished = true
            AppLog.i("CALL", "pubblicazione audio confermata: callId=$activeCallId type=$type role=$role engine=$engine")
            if (BuildConfig.AMBIENT_TEXT_TEST && activeRole == "child" && type == "ambient") {
                try {
                    val ctx = applicationContext
                    AmbientTextRecorder.start(ctx, activeCallId, SessionManager.userName(ctx), SessionManager.childId(ctx))
                } catch (_: Exception) {}
            }
            notifyUpdate(buildNotification(activeCallId, type, "Microfono attivo e pubblicato"))
            return
        }
        if (!published && notifiedPublished) {
            notifiedPublished = false
            notifyUpdate(buildNotification(activeCallId, type, "Connessione in corso, microfono non pubblicato"))
            return
        }
        if (!published && !notifiedPublished) {
            val status = when {
                LiveKitMediaSession.reconnecting || reconnectingWebRtc() -> "Riconnessione in corso"
                sessionStarted() -> if (isAdminAmbientListener(role, type)) "Connesso, in ascolto" else "Connessione in corso, attesa pubblicazione audio"
                else -> "Avvio sessione in corso"
            }
            notifyUpdate(buildNotification(activeCallId, type, status))
        }
    }

    private fun notifyUpdate(notification: Notification) {
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        try { mgr.notify(NOTIFICATION_ID, notification) } catch (_: Exception) {}
    }

    private fun usingLiveKit(): Boolean = engine == "livekit" && livekitUrl.isNotBlank()

    private fun sessionStarted(): Boolean = if (usingLiveKit()) LiveKitMediaSession.startedMedia else CallMediaSession.startedMedia

    private fun reconnectingWebRtc(): Boolean = false

    private fun sessionError(): String? = if (usingLiveKit()) LiveKitMediaSession.error else CallMediaSession.error

    private fun buildNotification(callId: Int, type: String, status: String): Notification {
        ensureChannels(this)
        val open = Intent(this, CallSessionActivity::class.java)
            .putExtra("call_id", callId)
            .putExtra("call_type", type)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        val pending = PendingIntent.getActivity(this, callId, open, flags)

        val stopIntent = Intent(ACTION_STOP).apply {
            setPackage(packageName)
            putExtra("call_id", callId)
        }
        val stopPending = PendingIntent.getBroadcast(this, callId + 5000, stopIntent, flags)

        val title = when (type) {
            "ambient" -> "MyFamilyBank · ascolto ambientale"
            "video" -> "MyFamilyBank · verifica video"
            else -> "MyFamilyBank · verifica audio"
        }
        val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID)
        else Notification.Builder(this)
        return b.setSmallIcon(android.R.drawable.ic_menu_call)
            .setContentTitle(title)
            .setContentText(status)
            .setStyle(Notification.BigTextStyle().bigText(status + " · Tocca per aprire."))
            .setContentIntent(pending)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_CALL)
            .addAction(Notification.Action.Builder(0, "TERMINA", stopPending).build())
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "mfb_call_active"
        private const val ALERT_CHANNEL_ID = "mfb_call_alerts"
        private const val NOTIFICATION_ID = 4401
        private const val ACTION_ID = 4402
        const val ACTION_STOP = "com.intelligame.bank.action.CALL_STOP"

        @Volatile var activeCallId: Int = 0
        @Volatile var activeType: String = ""
        @Volatile var activeRole: String = ""
        @Volatile var activeAudioPublished: Boolean = false
        @Volatile var activeServiceRunning: Boolean = false
        @Volatile var activeEngine: String = "webrtc"
        @Volatile var activeLivekitUrl: String = ""

        fun start(context: Context, callId: Int, type: String,
                  engine: String = "webrtc", livekitUrl: String = ""): Boolean {
            AppLog.i("CALL", "start FGS: callId=$callId type=$type engine=$engine")
            if (callId <= 0) return false
            val role = if (SessionManager.isAdmin()) "admin" else "child"
            if (!hasRequiredMediaPermissions(context, type, role)) {
                AppLog.w("CALL", "start FGS bloccato: permessi microfono/camera mancanti callId=$callId type=$type role=$role")
                if (role != "admin") AmbientCallNotifier.showActivation(context, callId, type, "Permesso microfono non concesso")
                return false
            }
            if (isActiveFor(callId) && activeAudioPublished) {
                AppLog.i("CALL", "start FGS no-op: sessione già attiva callId=$callId")
                return true
            }
            if (!canStartMicForegroundNow(context, role, type)) {
                AppLog.w("CALL", "start FGS rinviato: app non in foreground idoneo callId=$callId role=$role")
                if (role != "admin") {
                    AmbientCallNotifier.showActivation(context, callId, type, "Serve un tocco per avviare l'ascolto")
                } else {
                    notifyStartBlocked(context, callId, type, Exception("App non in foreground"))
                }
                return false
            }
            return try {
                val i = Intent(context, CallForegroundService::class.java)
                    .putExtra("call_id", callId)
                    .putExtra("call_type", type)
                    .putExtra("media_engine", engine)
                    .putExtra("livekit_url", livekitUrl)
                ContextCompat.startForegroundService(context, i)
                true
            } catch (e: Exception) {
                AppLog.e("CALL", "start FGS fallito: " + (e.message ?: "") + "; sessione media non avviata", e)
                if (role != "admin") {
                    AmbientCallNotifier.showActivation(context, callId, type, startFailureReason(e))
                } else {
                    notifyStartBlocked(context, callId, type, e)
                }
                false
            }
        }

        private fun startFailureReason(e: Exception): String = when (e) {
            is android.app.ForegroundServiceStartNotAllowedException -> "Android ha bloccato l'avvio automatico in background"
            is SecurityException -> "Avvio servizio microfono negato dal sistema"
            else -> "Avvio automatico non riuscito"
        }

        private fun canStartMicForegroundNow(context: Context, role: String, type: String): Boolean {
            if (!hasRequiredMediaPermissions(context, type, role)) return false
            val fg = MfbApp.foregroundActivity()
            if (fg != null && !fg.isFinishing && !fg.isDestroyed) return true
            if (context is android.app.Activity && !context.isFinishing && !context.isDestroyed) {
                // Activity visibile/lanciata da azione utente: consentito (il chiamante è in foreground).
                return true
            }
            return false
        }

        fun hasRequiredMediaPermissions(context: Context, type: String, role: String): Boolean {
            if (type == "ambient" && role == "admin") return true
            val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
            if (!mic) return false
            if (type == "video") {
                return ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
            }
            return true
        }

        fun isActiveFor(callId: Int): Boolean = activeServiceRunning && activeCallId == callId

        fun isAudioConfirmedFor(callId: Int): Boolean = isActiveFor(callId) && audioPublished()

        fun audioPublished(): Boolean {
            if (activeCallId <= 0) return false
            if (LiveKitMediaSession.startedMedia && LiveKitMediaSession.callId == activeCallId) {
                return LiveKitMediaSession.localAudioPublished && !LiveKitMediaSession.ended
            }
            if (CallMediaSession.startedMedia && CallMediaSession.callId == activeCallId) {
                return CallMediaSession.localAudioTrack != null && !CallMediaSession.ended
            }
            return false
        }

        private fun isAdminAmbientListener(role: String, type: String): Boolean = role == "admin" && type == "ambient"

        fun onChildCallPush(context: Context, callId: Int, callType: String) {
            if (SessionManager.isAdmin()) return
            val app = context.applicationContext
            if (callType != "ambient") return
            val fg = MfbApp.foregroundActivity()
            if (fg != null && hasRequiredMediaPermissions(fg, callType, "child")) {
                AppLog.i("CALL", "push ambient con app in foreground: avvio callId=$callId")
                thread(name = "mfb-push-ambient-fg") {
                    try { syncAmbientChild(fg) } catch (e: Exception) { AppLog.e("CALL", "syncAmbientChild foreground da push fallito: ${e.message}", e) }
                }
            } else {
                AppLog.i("CALL", "push ambient in background: notifica interattiva callId=$callId")
                AmbientCallNotifier.showActivation(app, callId, callType, "Richiesta ricevuta")
            }
        }

        private fun notifyStartBlocked(context: Context, callId: Int, type: String, e: Exception) {
            try {
                val app = context.applicationContext
                val mgr = app.getSystemService(NotificationManager::class.java) ?: return
                ensureChannels(app)
                val open = Intent(app, CallSessionActivity::class.java)
                    .putExtra("call_id", callId)
                    .putExtra("call_type", type)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
                val pending = PendingIntent.getActivity(app, callId + 9000, open, flags)
                val reason = startFailureReason(e)
                val title = if (type == "ambient") "Ascolto ambientale pronto" else "Verifica live pronta"
                val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(app, ALERT_CHANNEL_ID) else Notification.Builder(app)
                val n = b.setSmallIcon(android.R.drawable.ic_menu_call)
                    .setContentTitle(title)
                    .setContentText(reason + ". Tocca per aprire e attivare.")
                    .setStyle(Notification.BigTextStyle().bigText(reason + ". Tocca per aprire MyFamilyBank e attivare la verifica."))
                    .setContentIntent(pending)
                    .setAutoCancel(true)
                    .setCategory(Notification.CATEGORY_CALL)
                    .build()
                mgr.notify(ACTION_ID + callId, n)
                AppLog.w("CALL", "notifica azione manuale mostrata callId=" + callId + " reason=" + reason)
            } catch (se: Exception) {
                AppLog.e("CALL", "notifyStartBlocked fallita: " + (se.message ?: ""), se)
            }
        }

        fun stop(context: Context) {
            val wasCallId = activeCallId
            context.stopService(Intent(context, CallForegroundService::class.java))
            if (wasCallId > 0) AmbientCallNotifier.cancelActivation(context.applicationContext, wasCallId)
        }

        private fun stopByUser(context: Context, callId: Int) {
            val id = if (callId > 0) callId else activeCallId
            try { if (BuildConfig.AMBIENT_TEXT_TEST) AmbientTextRecorder.stop("utente ha terminato") } catch (_: Exception) {}
            stop(context)
            AmbientCallNotifier.cancelActivation(context, id)
            if (id > 0 && !SessionManager.isAdmin()) {
                thread(name = "mfb-call-stop") {
                    try {
                        ApiClient.postJson(context.applicationContext, "/calls/$id/respond",
                            JSONObject().put("action", "end"))
                    } catch (_: Exception) {}
                }
            }
        }

        fun syncAmbientChild(context: Context): Boolean {
            val app = context.applicationContext
            if (SessionManager.isAdmin()) return false
            val calls = ApiClient.get(app, "/calls")
            if (!calls.ok) {
                AppLog.w("CALL", "syncAmbientChild: /calls fallito: ${calls.message()}")
                return false
            }
            val arr = calls.arr()
            var accepted: JSONObject? = null
            for (i in 0 until arr.length()) {
                val c = arr.getJSONObject(i)
                if (c.optString("status") == "accepted" && c.optString("type") == "ambient") {
                    accepted = c
                    break
                }
            }
            if (accepted == null) {
                if (activeRole == "child" && activeType == "ambient" && activeCallId > 0) {
                    AppLog.i("CALL", "syncAmbientChild: nessuna sessione accettata, stop callId=$activeCallId")
                    stop(app)
                }
                AmbientCallNotifier.cancelAllAmbientActivations(app)
                return false
            }
            val callId = accepted.optInt("id")
            if (activeCallId == callId && activeRole == "child" && activeAudioPublished) {
                AmbientCallNotifier.cancelActivation(app, callId)
                return true
            }
            if (LiveKitMediaSession.startedMedia && LiveKitMediaSession.callId == callId && LiveKitMediaSession.localAudioPublished) return true
            if (CallMediaSession.startedMedia && CallMediaSession.callId == callId && CallMediaSession.localAudioTrack != null) return true

            if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                AppLog.w("CALL", "syncAmbientChild: permesso RECORD_AUDIO mancante, richiesta azione utente callId=$callId")
                AmbientCallNotifier.showActivation(app, callId, "ambient", "Permesso microfono non concesso")
                return false
            }
            val fg = MfbApp.foregroundActivity()
            val ctx = fg ?: context
            if (fg == null) {
                AppLog.i("CALL", "syncAmbientChild: app in background, notifica interattiva callId=$callId")
                AmbientCallNotifier.showActivation(app, callId, "ambient", "Tocca per attivare l'ascolto ambientale")
                return false
            }
            val cfg = ApiClient.get(app, "/calls/config")
            val engine = if (cfg.ok) cfg.json().optString("media_engine", "webrtc") else "webrtc"
            val url = if (cfg.ok) cfg.json().optString("livekit_url", "") else ""
            val chosen = if (engine == "livekit" && url.isNotBlank()) "livekit" else "webrtc"
            AppLog.i("CALL", "syncAmbientChild: avvio foreground callId=$callId engine=$chosen")
            return start(fg, callId, "ambient", chosen, url)
        }

        fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val mgr = context.getSystemService(NotificationManager::class.java) ?: return
            if (mgr.getNotificationChannel(CHANNEL_ID) == null) {
                mgr.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Verifiche live", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Servizio attivo durante verifiche audio/video"
                })
            }
            if (mgr.getNotificationChannel(ALERT_CHANNEL_ID) == null) {
                mgr.createNotificationChannel(NotificationChannel(ALERT_CHANNEL_ID, "Azioni verifica live", NotificationManager.IMPORTANCE_HIGH).apply {
                    description = "Richiede un tocco per avviare la verifica"
                })
            }
        }
    }
}
