package com.intelligame.bank

import android.Manifest
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONObject

/**
 * Configurazione una sola volta, sul telefono User: Melissa concede il consenso
 * alle verifiche audio/video e ai permessi Android. Dopo questa conferma non
 * riceve più una richiesta per ogni chiamata; può revocare in qualunque momento.
 */
class CallConsentActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var audio: CheckBox
    private lateinit var ambient: CheckBox
    private lateinit var video: CheckBox
    private var saving = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SessionManager.init(this)
        if (!SessionManager.isLoggedIn(this)) {
            startActivity(Intent(this, LoginActivity::class.java)); finish(); return
        }
        if (SessionManager.isAdmin()) { goHome(); return }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.title(this, "Consenso microfono e fotocamera", "🎙️"))
        root.addView(UiKit.subtitle(this, "Conferma una sola volta. Il consenso al microfono copre chiamate audio e ascolto ambientale; quello alla fotocamera copre le verifiche video."))
        root.addView(UiKit.card(this,
            UiKit.row(this, "Come funziona", "Dopo questa conferma il genitore può avviare le funzioni selezionate senza chiederti ogni volta di accettare."),
            UiKit.row(this, "Visibilità", "Quando microfono o fotocamera sono in uso, Android e l'app mostrano indicatori e notifica visibili. Non vengono effettuate registrazioni."),
            UiKit.row(this, "Controllo", "Puoi terminare la sessione o revocare il consenso in qualsiasi momento.")
        ))

        audio = CheckBox(this).apply { text = "Consenti chiamate audio"; isChecked = CallConsentStore.audio(this@CallConsentActivity) }
        ambient = CheckBox(this).apply { text = "Consenti ascolto ambientale (microfono)"; isChecked = CallConsentStore.ambient(this@CallConsentActivity) }
        video = CheckBox(this).apply { text = "Consenti verifiche video (camera)"; isChecked = CallConsentStore.video(this@CallConsentActivity) }
        status = TextView(this).apply { textSize = 12f; setTextColor(Color.parseColor(UiKit.TEXT_DIM)); gravity = Gravity.CENTER }

        root.addView(UiKit.section(this, "Cosa consenti"))
        root.addView(UiKit.card(this, audio, ambient, video))
        root.addView(UiKit.button(this, "Conferma una volta e continua", "#2E7D32") { confirm() })
        root.addView(UiKit.button(this, "Revoca consenso", "#C62828") { save(false) })
        root.addView(status)
        setContentView(UiKit.scroll(this, root))
        loadState()
    }

    override fun onBackPressed() {
        if (CallConsentStore.isSetupDone(this)) goHome() else super.onBackPressed()
    }

    private fun loadState() {
        val childId = SessionManager.childId(this)
        if (childId <= 0) return
        doAsync({ ApiClient.get(this, "/calls/consent") }) { r ->
            if (!r.ok) {
                status.text = r.message()
                return@doAsync
            }
            val o = r.json()
            if (o.optBoolean("enabled", false)) {
                audio.isChecked = o.optBoolean("audio", true)
                ambient.isChecked = o.optBoolean("ambient", false)
                video.isChecked = o.optBoolean("video", true)
                status.text = "Consenso attivo sul server. Permessi Android: ${if (CallConsentStore.androidPermissionsGranted(this, video.isChecked)) "concessi" else "da concedere"}."
            } else {
                status.text = "Nessun consenso attivo: le richieste continueranno a essere confermate di volta in volta."
            }
        }
    }

    private fun confirm() {
        if (!audio.isChecked && !ambient.isChecked && !video.isChecked) {
            toast("Seleziona almeno audio o video")
            return
        }
        val missing = CallConsentStore.missingAndroidPermissions(this, video.isChecked).toMutableList()
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 301)
            status.text = "Concedi i permessi richiesti dal sistema Android, poi la conferma verrà salvata."
            return
        }
        save(true)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 301) return
        // Il consenso dipende dai permessi media; le notifiche sono utili ma non bloccanti.
        val mediaOk = CallConsentStore.androidPermissionsGranted(this, video.isChecked)
        if (mediaOk) {
            val notificationsOk = Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
            if (!notificationsOk) toast("Notifiche disattivate: apri l'app per vedere le sessioni")
            save(true)
        } else {
            status.text = "Permessi media non concessi: il consenso permanente non è stato attivato."
        }
    }

    private fun save(enabled: Boolean) {
        if (saving) return
        val childId = SessionManager.childId(this)
        if (childId <= 0) { toast("Profilo figlio non disponibile"); return }
        saving = true
        status.text = "Salvataggio…"
        val p = JSONObject()
            .put("child_id", childId)
            .put("enabled", enabled)
            .put("audio", audio.isChecked)
            .put("ambient", ambient.isChecked)
            .put("video", video.isChecked)
            .put("permissions_granted", enabled && CallConsentStore.androidPermissionsGranted(this, video.isChecked))
        doAsync({ ApiClient.patchJson(this, "/calls/consent", p) }) { r ->
            saving = false
            if (!r.ok) {
                status.text = r.message()
                return@doAsync
            }
            if (enabled) {
                CallConsentStore.markGranted(this, audio.isChecked, ambient.isChecked, video.isChecked)
                toast("Consenso salvato una volta sola")
                goHome()
            } else {
                CallConsentStore.markRevoked(this)
                toast("Consenso revocato")
                loadState()
            }
        }
    }

    private fun doAsync(work: () -> ApiClient.ApiResult, then: (ApiClient.ApiResult) -> Unit) {
        Thread {
            val res = try { work() } catch (e: Exception) { ApiClient.ApiResult(false, 0, e.message ?: "Errore") }
            runOnUiThread { then(res) }
        }.start()
    }

    private fun goHome() {
        startActivity(Intent(this, HomeActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP })
        finish()
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
