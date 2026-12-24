package com.intelligame.bank

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AppLog {
    private const val FILE_NAME = "app-log.txt"
    private const val MAX_BYTES = 512 * 1024L
    @Volatile private var appCtx: Context? = null
    @Volatile private var installed = false
    private val lock = Any()
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)

    fun install(ctx: Context) {
        appCtx = ctx.applicationContext
        CrashlyticsHelper.install(ctx)
        if (installed) return
        synchronized(lock) {
            if (installed) return
            val prev = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { t, e ->
                // Crashlytics gestisce il crash fatale; logghiamo solo una categoria safe.
                CrashlyticsHelper.log("fatal_exception")
                this.e("CRASH", "Uncaught exception in thread ${t.name}", e)
                prev?.uncaughtException(t, e)
            }
            installed = true
            i("APP", "Log installato (device=${Build.MANUFACTURER} ${Build.MODEL} sdk=${Build.VERSION.SDK_INT} app=${BuildConfig.VERSION_NAME}/${BuildConfig.VERSION_CODE})")
        }
    }

    fun d(tag: String, msg: String) = append("DEBUG", tag, msg, null)
    fun i(tag: String, msg: String) = append("INFO", tag, msg, null)
    fun w(tag: String, msg: String, tr: Throwable? = null) = append("WARN", tag, msg, tr)
    fun e(tag: String, msg: String, tr: Throwable? = null) = append("ERROR", tag, msg, tr)

    fun read(ctx: Context? = null): String {
        val c = ctx?.applicationContext ?: appCtx ?: return "(log non disponibile)"
        return synchronized(lock) {
            try {
                val f = file(c)
                if (!f.exists()) "(nessun log)" else f.readText().ifBlank { "(nessun log)" }
            } catch (e: Exception) {
                "(errore lettura log: ${e.message})"
            }
        }
    }

    fun clear(ctx: Context? = null) {
        val c = ctx?.applicationContext ?: appCtx ?: return
        synchronized(lock) {
            try { file(c).writeText("") } catch (_: Exception) {}
        }
        i("APP", "Log cancellato")
    }

    fun file(ctx: Context? = null): File {
        val c = ctx?.applicationContext ?: appCtx ?: throw IllegalStateException("AppLog non inizializzato")
        return File(c.filesDir, FILE_NAME)
    }

    private fun append(level: String, tag: String, msg: String, tr: Throwable?) {
        val c = appCtx ?: return
        val ts = synchronized(fmt) { fmt.format(Date()) }
        val text = buildString {
            append(ts).append(" ").append(level).append("/").append(tag).append(": ").append(msg)
            if (tr != null) {
                append('\n')
                val sw = StringWriter()
                tr.printStackTrace(PrintWriter(sw))
                append(sw.toString().trimEnd())
            }
            append('\n')
        }
        synchronized(lock) {
            try {
                val f = file(c)
                if (f.exists() && f.length() > MAX_BYTES) rotate(f)
                f.appendText(text)
            } catch (_: Exception) {
            }
        }
    }

    private fun rotate(f: File) {
        try {
            val old = File(f.parentFile, "$FILE_NAME.old")
            if (old.exists()) old.delete()
            val text = f.readText()
            val keep = if (text.length > 128 * 1024) text.takeLast(128 * 1024) else text
            old.writeText(keep)
            f.writeText("")
            f.appendText("${synchronized(fmt) { fmt.format(Date()) }} INFO/APP: Rotazione log\n")
        } catch (_: Exception) {
            try { f.writeText("") } catch (_: Exception) {}
        }
    }
}
