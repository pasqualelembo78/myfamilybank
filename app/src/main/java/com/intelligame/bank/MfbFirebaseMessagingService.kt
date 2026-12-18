package com.intelligame.bank

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage

class MfbFirebaseMessagingService : FirebaseMessagingService() {
    override fun onNewToken(token: String) {
        super.onNewToken(token)
        FcmHelper.sendToken(applicationContext, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val data = message.data
        val title = message.notification?.title ?: data["title"] ?: "MyFamilyBank"
        val body = message.notification?.body ?: data["body"] ?: data["reason"] ?: "Nuova notifica"
        FcmHelper.showNotification(applicationContext, title, body, data)
    }
}
