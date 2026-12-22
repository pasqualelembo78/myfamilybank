package com.intelligame.bank

import android.content.Context
import com.google.firebase.crashlytics.FirebaseCrashlytics

/** Reporting Crashlytics con dati strettamente diagnostici (nessun dato personale). */
object CrashlyticsHelper {
    private const val MAX_LEN = 80
    private val ALLOWED = Regex("^[A-Za-z0-9_.:-]+$")
    private val FORBIDDEN = listOf(
        "password", "pass", "token", "secret", "pin", "email", "chat",
        "message", "msg", "note", "name", "user", "child", "family"
    )

    /** Abilita la raccolta solo nelle build release; debug sempre disabilitata. */
    fun install(ctx: Context) {
        val c = FirebaseCrashlytics.getInstance()
        c.setCrashlyticsCollectionEnabled(!BuildConfig.DEBUG)
        if (BuildConfig.DEBUG) return
        c.setCustomKey("app_flavor", BuildConfig.FLAVOR)
        c.setCustomKey("build_type", BuildConfig.BUILD_TYPE)
        c.setCustomKey("fcm_enabled", BuildConfig.FCM_ENABLED)
    }

    /** Log diagnostico: accetta solo categorie ASCII safe (nessun testo utente). */
    fun log(category: String) {
        val safe = sanitize(category) ?: return
        if (!BuildConfig.DEBUG) FirebaseCrashlytics.getInstance().log("MFB:$safe")
    }

    /**
     * Registra un errore non fatale senza includere messaggi di Eccezione,
     * stack trace originale o dati utente: solo categoria e tipo di eccezione.
     */
    fun recordNonFatal(category: String, tr: Throwable?) {
        if (BuildConfig.DEBUG) return
        val safeCat = sanitize(category) ?: "generic_error"
        val safeType = sanitize(tr?.javaClass?.simpleName ?: "unknown") ?: "unknown"
        val c = FirebaseCrashlytics.getInstance()
        c.log("MFB:nonfatal:$safeCat:$safeType")
        // Eccezione sintetica senza cause né messaggio: nessun dato personale nel report.
        c.recordException(IllegalStateException("$safeCat:$safeType"))
    }

    /** Imposta una chiave personalizzata solo se nome e valore sono safe. */
    fun setKey(key: String, value: String) {
        if (BuildConfig.DEBUG) return
        val k = sanitize(key) ?: return
        val v = sanitize(value) ?: return
        FirebaseCrashlytics.getInstance().setCustomKey(k, v)
    }

    /**
     * Consente solo identificatori tecnici brevi: niente email, URL, token,
     * testi di chat, nomi o messaggi di eccezione.
     */
    private fun sanitize(value: String): String? {
        val v = value.trim().take(MAX_LEN)
        if (v.isEmpty() || !ALLOWED.matches(v)) return null
        val lower = v.lowercase()
        if (FORBIDDEN.any { lower.contains(it) }) return null
        return v
    }
}
