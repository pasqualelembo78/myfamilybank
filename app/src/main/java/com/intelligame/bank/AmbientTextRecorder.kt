package com.intelligame.bank

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AmbientTextRecorder {
    private val lock = Any()
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    @Volatile private var callId: Int = 0
    @Volatile private var file: File? = null
    @Volatile private var recognizer: SpeechRecognizer? = null
    @Volatile private var appCtx: Context? = null
    @Volatile private var restartCount: Int = 0
    private var lastPartial: String = ""

    fun isRunning(): Boolean = running
    fun currentFile(): File? = file

    fun start(context: Context, callId: Int, childName: String, childId: Int) {
        if (!BuildConfig.AMBIENT_TEXT_TEST) return
        val app = context.applicationContext
        synchronized(lock) {
            if (running && this.callId == callId && file?.exists() == true) {
                append("sessione già in registrazione testuale")
                return
            }
            if (running) stopLocked("nuova sessione $callId")
            if (ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                AppLog.w("AUDIO-TEXT", "permesso RECORD_AUDIO mancante: testo ambientale non avviato")
                return
            }
            this.appCtx = app
            this.callId = callId
            this.restartCount = 0
            this.lastPartial = ""
            val f = createFile(app, childName, childId, callId)
            this.file = f
            this.running = true
            header(f, childName, childId, callId)
            append("registrazione testuale avviata (solo test)")
            AppLog.i("AUDIO-TEXT", "avviato file=${f.absolutePath}")
        }
        startHeartbeat()
        handler.post { startSpeechRecognizer() }
    }

    fun stop(reason: String = "stop") {
        if (!BuildConfig.AMBIENT_TEXT_TEST) return
        synchronized(lock) { stopLocked(reason) }
    }

    fun note(event: String) {
        if (!BuildConfig.AMBIENT_TEXT_TEST) return
        append(event)
    }

    private fun stopLocked(reason: String) {
        if (!running && file == null) return
        val wasRunning = running
        running = false
        handler.removeCallbacks(heartbeat)
        handler.removeCallbacks(restartSpeechRunnable)
        val r = recognizer
        recognizer = null
        if (r != null) {
            try { r.setRecognitionListener(null) } catch (_: Exception) {}
            try { r.cancel() } catch (_: Exception) {}
            try { r.destroy() } catch (_: Exception) {}
        }
        if (wasRunning || file != null) {
            append("registrazione testuale terminata: $reason")
            AppLog.i("AUDIO-TEXT", "terminato callId=$callId reason=$reason file=${file?.absolutePath}")
        }
        callId = 0
        file = null
        lastPartial = ""
    }

    private fun createFile(context: Context, childName: String, childId: Int, callId: Int): File {
        val safeChild = sanitize(childName.ifBlank { "figlio-$childId" }) + if (childId > 0) "_$childId" else ""
        val dateDir = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val dir = File(File(File(context.filesDir, "ambient_text"), safeChild), dateDir)
        dir.mkdirs()
        return File(dir, "ambient_${ts}_call${callId}.txt")
    }

    private fun header(f: File, childName: String, childId: Int, callId: Int) {
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
        val head = buildString {
            appendLine("MYFAMILYBANK - TESTO AMBIENTALE (TEST)")
            appendLine("======================================")
            appendLine("Figlio: ${childName.ifBlank { "?" }} (id=$childId)")
            appendLine("Data: $now")
            appendLine("Call ID: $callId")
            appendLine("Dispositivo: ${Build.MANUFACTURER} ${Build.MODEL} SDK=${Build.VERSION.SDK_INT}")
            appendLine("Nota: file di test per verificare se l'audio arriva. Nessun uso produzione/Play Store.")
            appendLine()
        }
        try { f.appendText(head) } catch (e: Exception) { AppLog.e("AUDIO-TEXT", "scrittura header fallita: ${e.message}", e) }
    }

    private fun append(line: String) {
        val f = file ?: return
        val ts = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
        val row = "[$ts] $line\n"
        synchronized(lock) {
            try { f.appendText(row) } catch (e: Exception) { AppLog.e("AUDIO-TEXT", "append fallito: ${e.message}", e) }
        }
    }

    private val heartbeat = object : Runnable {
        override fun run() {
            if (!running) return
            val fgs = CallForegroundService.activeServiceRunning
            val pub = CallForegroundService.activeAudioPublished
            val lkConn = LiveKitMediaSession.connected
            val lkRec = LiveKitMediaSession.reconnecting
            val err = LiveKitMediaSession.error ?: CallMediaSession.error
            append("stato: servizio=$fgs pubblicato=$pub livekitConnesso=$lkConn riconnessione=$lkRec errore=${err ?: "-"}")
            handler.postDelayed(this, 5000)
        }
    }

    private fun startHeartbeat() {
        handler.removeCallbacks(heartbeat)
        handler.postDelayed(heartbeat, 5000)
    }

    private fun startSpeechRecognizer() {
        if (!running) return
        val ctx = appCtx ?: return
        if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
            append("trascrizione vocale non disponibile su questo dispositivo (SpeechRecognizer assente)")
            AppLog.w("AUDIO-TEXT", "SpeechRecognizer non disponibile")
            return
        }
        try {
            val sr = SpeechRecognizer.createSpeechRecognizer(ctx)
            recognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) { append("ascolto vocale pronto") }
                override fun onBeginningOfSpeech() { append("voce rilevata") }
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { append("fine segmento vocale") }
                override fun onError(error: Int) {
                    val name = speechErrorName(error)
                    append("riconoscimento: $name")
                    scheduleRestart(1200)
                }
                override fun onResults(results: Bundle?) {
                    val text = extractText(results)
                    if (text.isNotBlank() && text != lastPartial) {
                        lastPartial = text
                        append("TESTO: $text")
                    }
                    scheduleRestart(400)
                }
                override fun onPartialResults(partialResults: Bundle?) {
                    val text = extractText(partialResults)
                    if (text.isNotBlank() && text != lastPartial) {
                        lastPartial = text
                        append("PARZIALE: $text")
                    }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, ctx.packageName)
            }
            sr.startListening(intent)
            AppLog.i("AUDIO-TEXT", "SpeechRecognizer startListening callId=$callId")
        } catch (e: Exception) {
            append("errore avvio trascrizione: ${e.message}")
            AppLog.e("AUDIO-TEXT", "startSpeechRecognizer fallito: ${e.message}", e)
            scheduleRestart(2000)
        }
    }

    private val restartSpeechRunnable = Runnable {
        if (!running) return@Runnable
        try { recognizer?.cancel() } catch (_: Exception) {}
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
        startSpeechRecognizer()
    }

    private fun scheduleRestart(delayMs: Long) {
        if (!running) return
        restartCount += 1
        if (restartCount > 5000) restartCount = 0
        handler.removeCallbacks(restartSpeechRunnable)
        handler.postDelayed(restartSpeechRunnable, delayMs)
    }

    private fun extractText(bundle: Bundle?): String {
        if (bundle == null) return ""
        val list = bundle.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
        return list?.firstOrNull()?.trim().orEmpty()
    }

    private fun speechErrorName(code: Int): String = when (code) {
        SpeechRecognizer.ERROR_AUDIO -> "errore audio"
        SpeechRecognizer.ERROR_CLIENT -> "errore client"
        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "permessi insufficienti"
        SpeechRecognizer.ERROR_NETWORK -> "errore rete"
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "timeout rete"
        SpeechRecognizer.ERROR_NO_MATCH -> "nessuna voce riconosciuta"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "riconoscitore occupato"
        SpeechRecognizer.ERROR_SERVER -> "errore server"
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "nessun parlato"
        else -> "errore $code"
    }

    private fun sanitize(s: String): String = s.replace(Regex("[^A-Za-z0-9._-]+"), "_").take(40).ifBlank { "child" }

    fun listFiles(context: Context): List<File> {
        val root = File(context.filesDir, "ambient_text")
        if (!root.exists()) return emptyList()
        return root.walkTopDown().filter { it.isFile && it.extension == "txt" }
            .sortedByDescending { it.lastModified() }
            .toList()
    }
}
