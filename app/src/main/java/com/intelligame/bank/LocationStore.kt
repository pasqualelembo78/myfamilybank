package com.intelligame.bank

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Stato locale del rilevamento GPS: consenso esplicito, coda offline e ultimo fix.
 * Nessuna posizione viene inventata: i dati qui sono solo quelli ricevuti dalle API Android.
 */
object LocationStore {
    private const val PREFS = "mfb_location_prefs"
    private const val KEY_ENABLED = "sharing_enabled"           // consenso di Melissa
    private const val KEY_QUEUE = "pending_pings"
    private const val KEY_LAST_PING = "last_ping_json"
    private const val KEY_FAST_UNTIL = "fast_mode_until_ms"
    private const val KEY_LAST_NOTIFIED = "last_notified_state"
    private const val KEY_LAST_STATUS = "last_status_json"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isSharingEnabled(c: Context): Boolean = prefs(c).getBoolean(KEY_ENABLED, false)

    fun setSharingEnabled(c: Context, enabled: Boolean) {
        prefs(c).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun queuePing(c: Context, payload: JSONObject) {
        val p = prefs(c)
        val arr = try { JSONArray(p.getString(KEY_QUEUE, "[]")) } catch (_: Exception) { JSONArray() }
        // Limite di memoria: al massimo 300 rilevamenti in attesa di sincronizzazione.
        if (arr.length() >= 300) arr.remove(0)
        arr.put(payload.toString())
        p.edit().putString(KEY_QUEUE, arr.toString()).apply()
    }

    fun pendingCount(c: Context): Int = try {
        JSONArray(prefs(c).getString(KEY_QUEUE, "[]")).length()
    } catch (_: Exception) { 0 }

    fun syncPending(c: Context): Int {
        var sent = 0
        val p = prefs(c)
        val arr = try { JSONArray(p.getString(KEY_QUEUE, "[]")) } catch (_: Exception) { JSONArray() }
        val keep = JSONArray()
        for (i in 0 until arr.length()) {
            val raw = arr.optString(i)
            val payload = try { JSONObject(raw) } catch (_: Exception) { continue }
            payload.put("source", "offline_sync")
            val result = ApiClient.postJson(c.applicationContext, "/locations", payload)
            if (!result.ok) keep.put(raw) else sent++
        }
        p.edit().putString(KEY_QUEUE, keep.toString()).apply()
        return sent
    }

    fun saveLastFix(c: Context, payload: JSONObject) {
        prefs(c).edit().putString(KEY_LAST_PING, payload.toString()).apply()
    }

    fun lastFix(c: Context): JSONObject? {
        return try {
            val raw = prefs(c).getString(KEY_LAST_PING, null) ?: return null
            JSONObject(raw)
        } catch (_: Exception) { null }
    }

    fun enableFastMode(c: Context, durationMs: Long = 5 * 60 * 1000L) {
        prefs(c).edit().putLong(KEY_FAST_UNTIL, System.currentTimeMillis() + durationMs).apply()
    }

    fun isFastMode(c: Context): Boolean =
        prefs(c).getLong(KEY_FAST_UNTIL, 0L) > System.currentTimeMillis()

    fun saveStatus(c: Context, status: JSONObject) {
        prefs(c).edit().putString(KEY_LAST_STATUS, status.toString()).apply()
    }

    fun lastStatus(c: Context): JSONObject? {
        return try {
            val raw = prefs(c).getString(KEY_LAST_STATUS, null) ?: return null
            JSONObject(raw)
        } catch (_: Exception) { null }
    }

    fun setLastNotified(c: Context, key: String) {
        prefs(c).edit().putString(KEY_LAST_NOTIFIED, key).apply()
    }

    fun lastNotified(c: Context): String = prefs(c).getString(KEY_LAST_NOTIFIED, "") ?: ""

    fun isoNow(): String {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return f.format(Date())
    }

    fun iso(millis: Long): String {
        val f = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US)
        f.timeZone = TimeZone.getTimeZone("UTC")
        return f.format(Date(millis))
    }
}
