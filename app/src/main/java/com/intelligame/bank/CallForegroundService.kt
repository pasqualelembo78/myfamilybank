package com.intelligame.bank

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import org.json.JSONObject

class CallForegroundService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        activeCallId = 0
        activeType = ""
        activeRole = ""
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val callId = intent?.getIntExtra("call_id", 0) ?: 0
        val type = intent?.getStringExtra("call_type") ?: "audio"
        val engine = intent?.getStringExtra("media_engine") ?: "webrtc"
        val livekitUrl = intent?.getStringExtra("livekit_url") ?: ""
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val fgsType = if (type == "video")
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA or android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                else android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                startForeground(NOTIFICATION_ID, buildNotification(callId, type), fgsType)
            } else {
                startForeground(NOTIFICATION_ID, buildNotification(callId, type))
            }
        } catch (e: SecurityException) {
            AppLog.e("CALL", "FGS startForeground negato: ${e.message}; sessione media non avviata", e)
            stopSelf()
            return START_NOT_STICKY
        } catch (e: Exception) {
            AppLog.e("CALL", "FGS avvio fallito: ${e.message}; sessione media non avviata", e)
            stopSelf()
            return START_NOT_STICKY
        }
        activeCallId = callId
        activeType = type
        activeRole = if (SessionManager.isAdmin()) "admin" else "child"
        AppLog.i("CALL", "FGS in primo piano attivo: callId=$callId type=$type engine=$engine")
        // Il service possiede la sessione media: sceglie il motore
        // comunicato dal backend (/calls/config), mantenendo WebRTC
        // come fallback senza ricompilare l'app.
        if (callId > 0) {
            val role = if (SessionManager.isAdmin()) "admin" else "child"
            if (engine == "livekit" && livekitUrl.isNotBlank()) {
                LiveKitMediaSession.start(this, callId, type, role, livekitUrl)
            } else {
                CallMediaSession.start(this, callId, type, role)
            }
        }
        return START_NOT_STICKY
    }

    private fun buildNotification(callId: Int, type: String): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Verifiche live", NotificationManager.IMPORTANCE_HIGH)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val open = Intent(this, CallSessionActivity::class.java)
            .putExtra("call_id", callId)
            .putExtra("call_type", type)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        val pending = PendingIntent.getActivity(this, callId, open, flags)
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(this, CHANNEL_ID)
        else Notification.Builder(this)
        return builder
            .setSmallIcon(android.R.drawable.ic_menu_call)
            .setContentTitle(if (type == "ambient") "MyFamilyBank · ascolto ambientale attivo" else "MyFamilyBank · verifica attiva")
            .setContentText(when (type) { "video" -> "Videochiamata in corso · tocca per interrompere"; "ambient" -> "Ascolto ambientale attivo · tocca per interrompere"; else -> "Chiamata audio in corso · tocca per interrompere" })
            .setContentIntent(pending)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_CALL)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "mfb_call_active"
        private const val NOTIFICATION_ID = 4401
        private const val ACTION_ID = 4402
        @Volatile var activeCallId: Int = 0
        @Volatile var activeType: String = ""
        @Volatile var activeRole: String = ""

        fun start(context: Context, callId: Int, type: String,
                  engine: String = "webrtc", livekitUrl: String = ""): Boolean {
            AppLog.i("CALL", "start FGS: callId=$callId type=$type engine=$engine")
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
                notifyStartBlocked(context, callId, type, e)
                false
            }
        }

        private fun notifyStartBlocked(context: Context, callId: Int, type: String, e: Exception) {
            try {
                val app = context.applicationContext
                val mgr = app.getSystemService(NotificationManager::class.java) ?: return
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val ch = NotificationChannel("mfb_call_alerts", "Verifiche live", NotificationManager.IMPORTANCE_HIGH)
                    mgr.createNotificationChannel(ch)
                }
                val open = Intent(app, CallSessionActivity::class.java)
                    .putExtra("call_id", callId)
                    .putExtra("call_type", type)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
                val pending = PendingIntent.getActivity(app, callId + 9000, open, flags)
                val reason = when (e) {
                    is android.app.ForegroundServiceStartNotAllowedException -> "Android ha bloccato l'avvio automatico in background"
                    is SecurityException -> "Permesso/avvio servizio negato"
                    else -> "Avvio automatico non riuscito"
                }
                val title = if (type == "ambient") "Ascolto ambientale pronto" else "Verifica live pronta"
                val b = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(app, "mfb_call_alerts") else Notification.Builder(app)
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
            context.stopService(Intent(context, CallForegroundService::class.java))
        }

        fun syncAmbientChild(context: Context): Boolean {
            val app = context.applicationContext
            if (SessionManager.isAdmin()) return false
            if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) return false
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
                return false
            }
            val callId = accepted.optInt("id")
            if (activeCallId == callId && activeRole == "child") return true
            if (LiveKitMediaSession.startedMedia || CallMediaSession.startedMedia) return true
            val cfg = ApiClient.get(app, "/calls/config")
            val engine = if (cfg.ok) cfg.json().optString("media_engine", "webrtc") else "webrtc"
            val url = if (cfg.ok) cfg.json().optString("livekit_url", "") else ""
            val chosen = if (engine == "livekit" && url.isNotBlank()) "livekit" else "webrtc"
            AppLog.i("CALL", "syncAmbientChild: auto-avvio callId=$callId engine=$chosen")
            return start(app, callId, "ambient", chosen, url)
        }
    }
}
