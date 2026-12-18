package com.intelligame.bank

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/** Riavvia il servizio dopo il riavvio del dispositivo solo se il consenso è ancora attivo. */
class LocationBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (!SessionManager.isLoggedIn(context) || !LocationStore.isSharingEnabled(context)) return
        if (!LocationTrackingService.hasLocationPermission(context)) return
        LocationTrackingService.start(context.applicationContext)
    }
}
