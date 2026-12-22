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
import android.location.Location
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import org.json.JSONObject
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Servizio Android ufficiale (foreground service) per il rilevamento della posizione
 * del dispositivo User. Funziona solo con il consenso esplicito dell'utente.
 * Usa FusedLocationProviderClient (Google Play Services) con frequenza adattiva:
 * - a riposo: intervallo lungo, priorità a basso consumo;
 * - in movimento: finestra temporanea ad alta frequenza (5 minuti);
 * - nessun salvataggio di coordinate ripetute.
 */
class LocationTrackingService : Service() {

    companion object {
        const val CHANNEL_ID = "mfb_location_tracking"
        const val ACTION_START = "mfb.location.START"
        const val ACTION_STOP = "mfb.location.STOP"
        const val ACTION_CHECK = "mfb.location.CHECK"

        private const val INTERVAL_IDLE_MS = 10 * 60 * 1000L
        private const val INTERVAL_FAST_MS = 30 * 1000L
        private const val SIGNIFICANT_MOVE_M = 50.0
        private const val MIN_DISTANCE_M = 25f

        fun start(c: Context) {
            // Come per UsageCollectorService: mai avviare un FGS senza poterlo
            // promuovere subito a foreground (anche al boot o dopo un aggiornamento).
            if (!LocationStore.isSharingEnabled(c) || !hasLocationPermission(c)) return
            val i = Intent(c, LocationTrackingService::class.java).setAction(ACTION_START)
            try {
                ContextCompat.startForegroundService(c, i)
                CrashlyticsHelper.log("location_service_start")
            } catch (e: Exception) {
                CrashlyticsHelper.recordNonFatal("location_service_start_error", e)
            }
        }

        fun stop(c: Context) {
            c.stopService(Intent(c, LocationTrackingService::class.java))
        }

        fun hasLocationPermission(c: Context): Boolean =
            ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

        fun hasBackgroundPermission(c: Context): Boolean =
            Build.VERSION.SDK_INT < 29 ||
            ContextCompat.checkSelfPermission(c, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

        fun gpsEnabled(c: Context): Boolean = try {
            val lm = c.getSystemService(Context.LOCATION_SERVICE) as LocationManager
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        } catch (_: Exception) { false }

        fun isOnline(c: Context): Boolean {
            val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    }

    private lateinit var fused: FusedLocationProviderClient
    private val handler = Handler(Looper.getMainLooper())
    private var currentInterval = 0L
    private var callbackActive = false
    private var statusSentAt = 0L

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            val loc = result.lastLocation ?: return
            onNewLocation(loc)
        }
    }

    override fun onCreate() {
        super.onCreate()
        fused = LocationServices.getFusedLocationProviderClient(this)
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Promuove subito a foreground prima di qualsiasi return/stopSelf.
        promoteToForeground()

        when (intent?.action) {
            ACTION_STOP -> {
                stopForeground(true)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_CHECK -> { reportState(); return START_STICKY }
        }
        if (!LocationStore.isSharingEnabled(this) || !hasLocationPermission(this)) {
            stopForeground(true)
            stopSelf()
            return START_NOT_STICKY
        }
        requestUpdates(force = false)
        requestImmediateFix()
        reportState()
        handler.post(syncRunnable)
        return START_STICKY
    }

    private fun promoteToForeground() {
        try {
            val n = buildNotification()
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(1001, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(1001, n)
            }
        } catch (e: Exception) {
            CrashlyticsHelper.recordNonFatal("location_service_fgs_error", e)
            try {
                val fallback = Notification.Builder(this, CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_dialog_map)
                    .build()
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(1001, fallback, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                } else {
                    startForeground(1001, fallback)
                }
            } catch (_: Exception) { }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        try { fused.removeLocationUpdates(locationCallback) } catch (_: Exception) {}
        handler.removeCallbacks(syncRunnable)
        super.onDestroy()
    }

    private val syncRunnable = object : Runnable {
        override fun run() {
            if (isOnline(this@LocationTrackingService) && LocationStore.pendingCount(this@LocationTrackingService) > 0) {
                LocationStore.syncPending(this@LocationTrackingService)
            }
            // Ricontrolla la frequenza: torna a quella riposata quando il movimento cessa.
            requestUpdates(force = false)
            reportState()
            handler.postDelayed(this, 60_000)
        }
    }

    private fun requestImmediateFix() {
        // Ottiene immediatamente l'ultima posizione nota (se presente) senza
        // attendere l'intervallo della richiesta (10 min o 5 min).
        val tokenSource = com.google.android.gms.tasks.CancellationTokenSource()
        try {
            fused.getCurrentLocation(
                com.google.android.gms.location.Priority.PRIORITY_HIGH_ACCURACY,
                tokenSource.token
            ).addOnSuccessListener { loc ->
                loc?.let { onNewLocation(it) }
            }
        } catch (_: Exception) {}
    }

    private fun requestUpdates(force: Boolean) {
        if (!hasLocationPermission(this) || !LocationStore.isSharingEnabled(this)) return
        val fast = LocationStore.isFastMode(this)
        val interval = if (fast) INTERVAL_FAST_MS else INTERVAL_IDLE_MS
        if (!force && interval == currentInterval && callbackActive) return
        try { fused.removeLocationUpdates(locationCallback) } catch (_: Exception) {}
        val priority = if (fast) Priority.PRIORITY_HIGH_ACCURACY else Priority.PRIORITY_BALANCED_POWER_ACCURACY
        val request = LocationRequest.Builder(priority, interval)
            .setMinUpdateIntervalMillis(if (fast) 10_000L else 60_000L)
            .setMinUpdateDistanceMeters(MIN_DISTANCE_M)
            .setWaitForAccurateLocation(fast)
            .build()
        try {
            fused.requestLocationUpdates(request, locationCallback, Looper.getMainLooper())
            currentInterval = interval
            callbackActive = true
        } catch (_: SecurityException) {
            callbackActive = false
            reportState()
        }
    }

    private fun onNewLocation(loc: Location) {
        val childId = SessionManager.childId(this)
        if (childId <= 0 || !LocationStore.isSharingEnabled(this)) return
        val last = LocationStore.lastFix(this)
        var moved = false
        if (last != null) {
            val distance = haversine(last.optDouble("lat"), last.optDouble("lon"), loc.latitude, loc.longitude)
            if (distance < MIN_DISTANCE_M.toDouble()) return
            if (distance >= SIGNIFICANT_MOVE_M) moved = true
        }
        if (moved) LocationStore.enableFastMode(this)
        requestUpdates(force = true)

        val payload = JSONObject()
            .put("child_id", childId)
            .put("lat", loc.latitude.toString())
            .put("lon", loc.longitude.toString())
            .put("accuracy", loc.accuracy.toString())
            .put("recorded_at", LocationStore.iso(loc.time))
            .put("provider", loc.provider ?: "fused")
            .put("speed_mps", loc.speed.toDouble())
            .put("source", "device")
        LocationStore.saveLastFix(this, payload)
        if (isOnline(this)) {
            val r = ApiClient.postJson(applicationContext, "/locations", payload)
            if (!r.ok) LocationStore.queuePing(this, payload)
        } else {
            LocationStore.queuePing(this, payload)
        }
        reportState(force = true)
    }

    private fun reportState(force: Boolean = false) {
        val childId = SessionManager.childId(this)
        if (childId <= 0 || !SessionManager.isLoggedIn(this)) return
        if (!force && System.currentTimeMillis() - statusSentAt < 55_000) return
        statusSentAt = System.currentTimeMillis()
        val enabled = LocationStore.isSharingEnabled(this)
        val permission = when {
            hasLocationPermission(this) && hasBackgroundPermission(this) -> "granted"
            hasLocationPermission(this) -> "restricted"
            else -> "denied"
        }
        val error = when {
            !enabled -> "Condivisione sospesa dall'utente"
            permission == "denied" -> "Permesso posizione negato"
            permission == "restricted" -> "Permesso in background mancante"
            !gpsEnabled(this) -> "GPS disattivato"
            LocationStore.pendingCount(this) > 0 -> "Rilevamenti in attesa di sincronizzazione"
            else -> ""
        }
        val p = JSONObject()
            .put("child_id", childId)
            .put("enabled", enabled)
            .put("permission", permission)
            .put("gps_enabled", gpsEnabled(this))
            .put("service_running", enabled && hasLocationPermission(this))
            .put("last_error", error)
        Thread {
            val r = ApiClient.postJson(applicationContext, "/location/sharing", p)
            if (r.ok) {
                // Verifica lo stato lato server: genera (al più una volta) le notifiche di allerta.
                ApiClient.get(applicationContext, "/location/latest/$childId")
            }
        }.start()
    }

    private fun buildNotification(): Notification {
        val intent = Intent(this, LocationSharingActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val pending = PendingIntent.getActivity(this, 1001, intent, flags)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_map)
            .setContentTitle("Condivisione posizione attiva")
            .setContentText("MyFamilyBank sta rilevando la posizione con il tuo consenso. Puoi sospenderla in qualsiasi momento.")
            .setContentIntent(pending)
            .setOngoing(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(CHANNEL_ID, "Condivisione posizione", NotificationManager.IMPORTANCE_LOW)
        channel.description = "Notifica permanente e informativa del rilevamento GPS"
        manager.createNotificationChannel(channel)
    }

    private fun haversine(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val p1 = Math.toRadians(lat1); val p2 = Math.toRadians(lat2)
        val dp = Math.toRadians(lat2 - lat1); val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }
}
