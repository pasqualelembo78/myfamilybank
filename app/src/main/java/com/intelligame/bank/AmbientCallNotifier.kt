package com.intelligame.bank

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

object AmbientCallNotifier {
    private const val ACTION_ID_BASE = 4402
    private const val CHANNEL_ID = "mfb_call_alerts"
    @Volatile private var lastCallId: Int = 0

    fun showActivation(context: Context, callId: Int, callType: String, reason: String) {
        val app = context.applicationContext
        CallForegroundService.ensureChannels(app)
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(app, android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED) {
            AppLog.w("CALL", "notifica attivazione non mostrata: POST_NOTIFICATIONS negato callId=$callId")
            return
        }
        val open = Intent(app, CallActivationActivity::class.java)
            .putExtra("call_id", callId)
            .putExtra("call_type", callType)
            .putExtra("source", "activation")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        val pending = PendingIntent.getActivity(app, callId + 9000, open, flags)
        val title = if (callType == "ambient") "Ascolto ambientale: serve la tua azione" else "Verifica live: serve la tua azione"
        val text = reason + ". Tocca per aprire e attivare."
        val n = NotificationCompat.Builder(app, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_call)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .build()
        try {
            NotificationManagerCompat.from(app).notify(ACTION_ID_BASE + callId, n)
            lastCallId = callId
            AppLog.w("CALL", "notifica attivazione mostrata callId=$callId reason=$reason")
        } catch (e: SecurityException) {
            AppLog.e("CALL", "notifica attivazione bloccata: ${e.message}", e)
        } catch (e: Exception) {
            AppLog.e("CALL", "notifica attivazione fallita: ${e.message}", e)
        }
    }

    fun cancelActivation(context: Context, callId: Int) {
        if (callId <= 0) return
        try {
            context.applicationContext.getSystemService(NotificationManager::class.java)
                ?.cancel(ACTION_ID_BASE + callId)
        } catch (_: Exception) {}
    }

    fun cancelAllAmbientActivations(context: Context) {
        val id = lastCallId
        if (id > 0) cancelActivation(context, id)
    }
}
