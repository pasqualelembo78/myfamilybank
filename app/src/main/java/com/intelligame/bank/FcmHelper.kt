package com.intelligame.bank

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.appcompat.app.AppCompatActivity
import com.google.firebase.messaging.FirebaseMessaging
import org.json.JSONObject
import kotlin.concurrent.thread

object FcmHelper {
    private const val CHANNEL_ID = "myfamilybank_alerts_v2"
    private const val PERMISSION_REQUEST = 78

    fun ensureNotificationPermission(activity: AppCompatActivity) {
        if (!BuildConfig.FCM_ENABLED) return
        if (Build.VERSION.SDK_INT < 33) return
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.POST_NOTIFICATIONS), PERMISSION_REQUEST)
    }

    fun registerToken(context: Context) {
        if (!BuildConfig.FCM_ENABLED) { AppLog.w("FCM", "registerToken saltato: FCM disabilitato nel build"); return }
        if (!SessionManager.isLoggedIn(context)) return
        runCatching {
            FirebaseMessaging.getInstance().token
                .addOnSuccessListener { token -> sendToken(context, token) }
                .addOnFailureListener { e -> AppLog.e("FCM", "getToken fallito: ${e.message}", e) }
        }.onFailure { e -> AppLog.e("FCM", "FirebaseMessaging non disponibile: ${e.message}", e) }
    }

    fun sendToken(context: Context, token: String) {
        if (!BuildConfig.FCM_ENABLED) return
        if (token.isBlank() || !SessionManager.isLoggedIn(context)) return
        thread {
            try {
                val r = ApiClient.postJson(context.applicationContext, "/devices/register",
                    JSONObject().put("token", token).put("platform", "android"))
                if (r.ok) {
                    AppLog.i("FCM", "token registrato: ${token.take(12)}… code=${r.code}")
                } else {
                    AppLog.w("FCM", "registrazione token fallita: code=${r.code} ${r.body.take(300)}")
                }
            } catch (e: Exception) {
                AppLog.e("FCM", "registrazione token errore: ${e.message}", e)
            }
        }
    }

    fun debugStatus(context: Context): String {
        val notif = if (Build.VERSION.SDK_INT < 33) "n/d (<33)"
        else if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) "OK"
        else "negato"
        return "FCM=${if (BuildConfig.FCM_ENABLED) "on" else "off"} · notif=$notif · user=${SessionManager.userName(context).ifBlank { "?" }}"
    }

    fun showNotification(context: Context, title: String, body: String, data: Map<String, String>) {
        if (!BuildConfig.FCM_ENABLED) return
        createChannel(context)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            AppLog.w("FCM", "notifica saltata: permesso POST_NOTIFICATIONS negato title=")
            return
        }
        val kind = data["kind"] ?: ""
        val isCall = kind == "call_request" || kind == "call_status"
        val isCallStarted = isCall && data["call_status"] == "accepted"
        val isLocation = kind == "geofence" || kind == "location_alert"
        val isWbBlock = kind == "wb_block"
        val isChat = kind == "chat_message"
        val isSos = kind == "sos_alert" || kind == "sos_status"
        val isCheckin = kind == "checkin"
        val conversationId = data["conversation_id"]?.toIntOrNull() ?: 0
        val messageId = data["message_id"]?.toIntOrNull() ?: 0
        val target = when {
            isCallStarted && !SessionManager.isAdmin() && data["call_type"] == "ambient" -> CallActivationActivity::class.java
            isCallStarted -> CallSessionActivity::class.java
            isSos && SessionManager.isAdmin() -> AdminSafetyAlertsActivity::class.java
            isSos -> KidsSafetyCheckActivity::class.java
            isCheckin && SessionManager.isAdmin() -> AdminSafetyAlertsActivity::class.java
            isCheckin -> KidsSafetyCheckActivity::class.java
            isCall && SessionManager.isAdmin() -> CallRequestActivity::class.java
            isCall -> DeviceStatusActivity::class.java
            isChat && conversationId > 0 -> ChatConversationActivity::class.java
            isChat -> ChatActivity::class.java
            isLocation && SessionManager.isAdmin() -> LocationTrackingActivity::class.java
            isLocation -> LocationSharingActivity::class.java
            isWbBlock -> DeviceStatusActivity::class.java
            else -> HomeActivity::class.java
        }
        val callId = data["call_id"]?.toIntOrNull() ?: 0
        val sosId = data["sos_id"]?.toIntOrNull() ?: 0
        val checkinId = data["checkin_id"]?.toIntOrNull() ?: 0
        val intent = Intent(context, target).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (callId > 0) putExtra("call_id", callId)
            if (sosId > 0) putExtra("sos_id", sosId)
            if (checkinId > 0) putExtra("checkin_id", checkinId)
            if (conversationId > 0) putExtra("conversation_id", conversationId)
            data["child_id"]?.let { putExtra("child_id", it.toIntOrNull() ?: 0) }
            data["call_type"]?.let { putExtra("call_type", it) }
            data["call_status"]?.let { putExtra("call_status", it) }
            data["sos_status"]?.let { putExtra("sos_status", it) }
            if (isSos || isCheckin) putExtra("tab", if (isSos) "sos" else "checkin")
        }
        val flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        val fallbackId = if (isChat && messageId > 0) messageId else if (sosId > 0) sosId else if (checkinId > 0) checkinId else callId
        val pending = android.app.PendingIntent.getActivity(context,
            data["notification_id"]?.toIntOrNull() ?: fallbackId, intent, flags)
        val notificationId = data["notification_id"]?.toIntOrNull()
            ?: if (fallbackId > 0) fallbackId else (System.currentTimeMillis() % Int.MAX_VALUE).toInt()
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(if (isSos) android.R.drawable.ic_dialog_alert else android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pending)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(if (isCall || isChat || isSos || isCheckin) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(when {
                isSos -> NotificationCompat.CATEGORY_ALARM
                isCall -> NotificationCompat.CATEGORY_CALL
                else -> NotificationCompat.CATEGORY_MESSAGE
            })
            .build()
        try {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
            AppLog.i("FCM", "notifica mostrata id= kind= title=")
        } catch (e: SecurityException) {
            AppLog.e("FCM", "notifica bloccata da permesso: " + (e.message ?: ""), e)
        } catch (e: Exception) {
            AppLog.e("FCM", "notify fallita: " + (e.message ?: ""), e)
        }
    }

    private fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(CHANNEL_ID, "MyFamilyBank messaggi e avvisi", NotificationManager.IMPORTANCE_HIGH)
        channel.description = "Messaggi chat, sicurezza e richieste"
        channel.enableVibration(true)
        channel.enableLights(true)
        channel.setShowBadge(true)
        manager.createNotificationChannel(channel)
    }
}
