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
import kotlin.concurrent.thread

object FcmHelper {
    private const val CHANNEL_ID = "myfamilybank_notifications"
    private const val PERMISSION_REQUEST = 78

    fun ensureNotificationPermission(activity: AppCompatActivity) {
        if (!BuildConfig.FCM_ENABLED) return
        if (Build.VERSION.SDK_INT < 33) return
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        ActivityCompat.requestPermissions(activity, arrayOf(Manifest.permission.POST_NOTIFICATIONS), PERMISSION_REQUEST)
    }

    fun registerToken(context: Context) {
        if (!BuildConfig.FCM_ENABLED || !SessionManager.isLoggedIn(context)) return
        FirebaseMessaging.getInstance().token.addOnSuccessListener { token -> sendToken(context, token) }
    }

    fun sendToken(context: Context, token: String) {
        if (!BuildConfig.FCM_ENABLED || token.isBlank() || !SessionManager.isLoggedIn(context)) return
        thread {
            try {
                ApiClient.postForm(context.applicationContext, "/devices/register", mapOf(
                    "token" to token,
                    "platform" to "android"
                ))
            } catch (_: Exception) {
            }
        }
    }

    fun showNotification(context: Context, title: String, body: String, data: Map<String, String>) {
        if (!BuildConfig.FCM_ENABLED) return
        createChannel(context)
        val kind = data["kind"] ?: ""
        val isCall = kind == "call_request" || kind == "call_status"
        val isCallStarted = isCall && data["call_status"] == "accepted"
        val isLocation = kind == "geofence" || kind == "location_alert"
        val isWbBlock = kind == "wb_block"
        val isChat = kind == "chat_message"
        val conversationId = data["conversation_id"]?.toIntOrNull() ?: 0
        val messageId = data["message_id"]?.toIntOrNull() ?: 0
        val target = when {
            isCallStarted -> CallSessionActivity::class.java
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
        val intent = Intent(context, target).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (callId > 0) putExtra("call_id", callId)
            if (conversationId > 0) putExtra("conversation_id", conversationId)
            data["call_type"]?.let { putExtra("call_type", it) }
            data["call_status"]?.let { putExtra("call_status", it) }
        }
        val flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        val fallbackId = if (isChat && messageId > 0) messageId else callId
        val pending = android.app.PendingIntent.getActivity(context,
            data["notification_id"]?.toIntOrNull() ?: fallbackId, intent, flags)
        val notificationId = data["notification_id"]?.toIntOrNull()
            ?: if (fallbackId > 0) fallbackId else (System.currentTimeMillis() % Int.MAX_VALUE).toInt()
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .setPriority(if (isCall || isChat) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(if (isCall) NotificationCompat.CATEGORY_CALL else NotificationCompat.CATEGORY_MESSAGE)
            .build()
        try {
            NotificationManagerCompat.from(context).notify(notificationId, notification)
        } catch (_: SecurityException) {
        }
    }

    private fun createChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(CHANNEL_ID, "MyFamilyBank", NotificationManager.IMPORTANCE_HIGH)
        channel.description = "Notifiche e richieste di verifica"
        manager.createNotificationChannel(channel)
    }
}
