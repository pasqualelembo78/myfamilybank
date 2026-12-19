package com.intelligame.bank

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.PackageManager.PackageInfoFlags
import android.os.Build
import android.os.Build.VERSION_CODES
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import java.util.Calendar
import androidx.core.content.ContextCompat
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Servizio di raccolta dati di utilizzo (Digital Wellbeing) sul dispositivo figlio.
 *
 * Raccoglie, con l'API ufficiale UsageStatsManager (richiede la permission
 * PACKAGE_USAGE_STATS, concessa manualmente nelle impostazioni di utilizzo):
 * - le app installate (PackageManager);
 * - il tempo di utilizzo giornaliero di ogni app (queryAndAggregateUsageStats per il giorno corrente).
 *
 * I dati vengono inviati al backend (/usage e /wb/installed). Le app bloccate
 * dal genitore (stato /wb/state) non vengono più reportate.
 *
 * Nota: Android non permette di bloccare arbitrary le app senza essere
 * device admin; i blocchi sono applicati come policy (il servizio non
 * segnala più l'uso delle app bloccate) e il genitore gestisce i comandi
 * remoti dal proprio dispositivo.
 */
class UsageCollectorService : Service() {

    companion object {
        const val CHANNEL_ID = "mfb_usage_collector"
        const val ACTION_START = "mfb.wb.START"
        const val ACTION_STOP = "mfb.wb.STOP"
        private const val INTERVAL_MS = 30 * 60 * 1000L

        fun start(c: Context) {
            val i = Intent(c, UsageCollectorService::class.java).setAction(ACTION_START)
            if (Build.VERSION.SDK_INT >= VERSION_CODES.O) c.startForegroundService(i) else c.startService(i)
        }

        fun stop(c: Context) {
            c.stopService(Intent(c, UsageCollectorService::class.java))
        }

        fun hasUsageStatsPermission(c: Context): Boolean =
            ContextCompat.checkSelfPermission(c, Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED

        fun dayStartMs(): Long {
            val cal = Calendar.getInstance()
            cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0)
            cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
            return cal.timeInMillis
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private var running = false

    override fun onCreate() {
        super.onCreate()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
        }
        if (!hasUsageStatsPermission(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running) return START_STICKY
        running = true
        startForeground(1002, buildNotification("Rilevamento utilizzo attivo"))
        collectOnce()
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (running) {
                    collectOnce()
                    handler.postDelayed(this, INTERVAL_MS)
                }
            }
        }, INTERVAL_MS)
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun collectOnce() {
        val childId = SessionManager.childId(this)
        if (childId <= 0) return
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(java.util.Date())
        val installed = installedPackages()
        // Registra le app installate (endpoint idempotente lato backend).
        postInstalled(installed)
        // Le app bloccate dal genitore non vengono più reportate.
        val blocked = blockedPackages()
        for (pkg in installed) {
            if (pkg in blocked) continue
            val minutes = todayMinutes(pkg)
            if (minutes > 0) postUsage(pkg, minutes, day, childId)
        }
    }

    private fun installedPackages(): List<String> {
        val pm = packageManager
        val pkgs = try {
            pm.getInstalledPackages(PackageInfoFlags.of(0))
        } catch (_: Exception) { emptyList<PackageInfo>() }
        return pkgs.map { it.packageName }
    }

    private fun todayMinutes(packageName: String): Int {
        return try {
            val usm = getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
            val start = dayStartMs()
            val end = start + TimeUnit.DAYS.toMillis(1)
            val map = usm.queryAndAggregateUsageStats(start, end)
            val st = map[packageName] ?: return 0
            val seconds = (st.totalTimeInForeground + st.totalTimeVisible).coerceAtLeast(0L)
            (seconds / 60).toInt()
        } catch (_: Exception) { 0 }
    }

    private fun blockedPackages(): Set<String> {
        val r = ApiClient.get(this, "/wb/state")
        if (!r.ok) return emptySet()
        val arr = r.json().optJSONArray("blocked_now") ?: return emptySet()
        val res = mutableSetOf<String>()
        for (i in 0 until arr.length()) res.add(arr.getString(i))
        return res
    }

    private fun postInstalled(packages: List<String>) {
        val p = JSONObject().put("child_id", SessionManager.childId(this)).put("packages", packages)
        submit { ApiClient.postJson(this, "/wb/installed", p) }
    }

    private fun postUsage(packageName: String, minutes: Int, day: String, childId: Int) {
        val p = JSONObject()
            .put("child_id", childId)
            .put("day", day)
            .put("package_name", packageName)
            .put("minutes", minutes)
        submit { ApiClient.postJson(this, "/usage", p) }
    }

    private fun submit(block: () -> ApiClient.ApiResult) {
        val res = try { block() } catch (e: Exception) { ApiClient.ApiResult(false, 0, e.message ?: "Errore") }
        val handler = Handler(Looper.getMainLooper())
        handler.post {
            if (!res.ok) AppLog.e("UsageCollector", "invio fallito: ${res.message()}")
        }
    }

    private fun buildNotification(text: String): Notification {
        val ch = NotificationChannel(CHANNEL_ID, "Digital Wellbeing", android.app.NotificationManager.IMPORTANCE_LOW)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(ch)
        return Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Digital Wellbeing")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .build()
    }
}
