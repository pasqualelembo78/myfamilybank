package com.intelligame.bank

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlin.concurrent.thread

class MfbFirebaseMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        super.onNewToken(token)
        FcmHelper.sendToken(applicationContext, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val data = message.data
        val kind = data["kind"] ?: ""
        val callStatus = data["call_status"] ?: ""
        val callType = data["call_type"] ?: ""
        val title = message.notification?.title ?: data["title"] ?: "MyFamilyBank"
        val body = message.notification?.body ?: data["body"] ?: data["reason"] ?: "Nuova notifica"
        AppLog.i("FCM", "message kind= call_status= call_type= dataKeys=" + data.keys)
        FcmHelper.showNotification(applicationContext, title, body, data)

        // Ascolto ambientale auto-accettato: se l'app è in foreground avvia da Activity,
        // altrimenti mostra una notifica interattiva (mai FGS microfono da background).
        if (kind == "call_status" && callStatus == "accepted" && callType == "ambient") {
            val callId = data["call_id"]?.toIntOrNull() ?: 0
            try {
                CallForegroundService.onChildCallPush(applicationContext, callId, callType)
            } catch (e: Exception) {
                AppLog.e("FCM", "gestione push ambient fallita: " + (e.message ?: ""), e)
            }
        }
    }
}
