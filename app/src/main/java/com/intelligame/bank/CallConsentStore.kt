package com.intelligame.bank

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat

/**
 * Consensi una-tantum dati sul dispositivo User. Non attivano microfono/camera:
 * registra solo che l'utente ha accettato una volta e che Android ha concesso i permessi.
 */
object CallConsentStore {
    private const val PREFS = "mfb_call_consent_prefs"
    private const val KEY_SETUP_DONE = "setup_done"
    private const val KEY_AUDIO = "audio"
    private const val KEY_AMBIENT = "ambient"
    private const val KEY_VIDEO = "video"
    private const val KEY_AT = "granted_at"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isSetupDone(c: Context): Boolean = prefs(c).getBoolean(KEY_SETUP_DONE, false) && prefs(c).contains(KEY_AMBIENT)

    fun markGranted(c: Context, audio: Boolean, ambient: Boolean, video: Boolean) {
        prefs(c).edit()
            .putBoolean(KEY_SETUP_DONE, true)
            .putBoolean(KEY_AUDIO, audio)
            .putBoolean(KEY_AMBIENT, ambient)
            .putBoolean(KEY_VIDEO, video)
            .putLong(KEY_AT, System.currentTimeMillis())
            .apply()
    }

    fun markRevoked(c: Context) {
        prefs(c).edit().putBoolean(KEY_SETUP_DONE, false).apply()
    }

    fun audio(c: Context): Boolean = prefs(c).getBoolean(KEY_AUDIO, false)
    fun ambient(c: Context): Boolean = prefs(c).getBoolean(KEY_AMBIENT, false)
    fun video(c: Context): Boolean = prefs(c).getBoolean(KEY_VIDEO, false)

    fun androidPermissionsGranted(c: Context, needCamera: Boolean = true): Boolean {
        if (ContextCompat.checkSelfPermission(c, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            return false
        return !needCamera || ContextCompat.checkSelfPermission(c, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    }

    fun missingAndroidPermissions(c: Context, needCamera: Boolean = true): Array<String> {
        val missing = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(c, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            missing.add(Manifest.permission.RECORD_AUDIO)
        if (needCamera && ContextCompat.checkSelfPermission(c, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED)
            missing.add(Manifest.permission.CAMERA)
        return missing.toTypedArray()
    }
}
