package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import org.json.JSONObject

/**
 * Consensi iniziali sul dispositivo User.
 * Le tre funzioni restano distinte: il consenso non avvia mai microfono o camera.
 */
class CallConsentActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var audio: CheckBox
    private lateinit var ambient: CheckBox
    private lateinit var video: CheckBox
    private var saving = false
    private val fromSettings: Boolean by lazy { intent.getBooleanExtra("from_settings", false) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SessionManager.init(this)
        if (!SessionManager.isLoggedIn(this)) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }
        if (SessionManager.isAdmin()) { goHome(); return }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(24))
            setBackgroundColor(Color.parseColor(UiKit.BG))
        }
        root.addView(UiKit.title(this, "Impostazioni privacy", "🔐"))
        root.addView(UiKit.subtitle(
            this,
            "Scegli quali funzioni vuoi autorizzare su questo dispositivo."
        ))

        val info = TextView(this).apply {
            text = "Per le funzioni selezionate, Android chiederà il relativo permesso tecnico. Microfono e fotocamera si attivano solo quando parte una sessione."
            textSize = 12f
            setTextColor(Color.parseColor(UiKit.TEXT_DIM))
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(Color.WHITE)
            }
        }
        root.addView(info)

        audio = CheckBox(this).apply {
            text = "Chiamate audio"
            textSize = 15f
            isChecked = CallConsentStore.audio(this@CallConsentActivity)
        }
        ambient = CheckBox(this).apply {
            text = "Ascolto ambientale"
            textSize = 15f
            isChecked = CallConsentStore.ambient(this@CallConsentActivity)
        }
        video = CheckBox(this).apply {
            text = "Videochiamate"
            textSize = 15f
            isChecked = CallConsentStore.video(this@CallConsentActivity)
        }

        val options = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(Color.WHITE)
            }
        }
        options.addView(option(audio, "Per parlare con il genitore tramite una chiamata."))
        options.addView(separator())
        options.addView(option(ambient, "Condivide l'audio del microfono solo durante una sessione esplicita e visibile."))
        options.addView(separator())
        options.addView(option(video, "Per le chiamate con fotocamera."))
        options.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14) }
        root.addView(options)

        status = TextView(this).apply {
            textSize = 12f
            setTextColor(Color.parseColor(UiKit.TEXT_DIM))
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(10), dp(4), dp(8))
        }
        root.addView(status)

        root.addView(UiKit.button(this, "Salva e continua", "#2E7D32") { confirm() })
        root.addView(TextView(this).apply {
            text = "Puoi lasciare disattivate le funzioni che non vuoi utilizzare."
            textSize = 11f
            setTextColor(Color.parseColor(UiKit.TEXT_DIM))
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(10), dp(8), 0)
        })

        setContentView(UiKit.scroll(this, root))
        loadState()
    }

    private fun option(checkBox: CheckBox, description: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(9), 0, dp(9))
            addView(checkBox)
            addView(TextView(this@CallConsentActivity).apply {
                text = description
                textSize = 11f
                setTextColor(Color.parseColor(UiKit.TEXT_DIM))
                setPadding(dp(34), 0, dp(4), 0)
            })
        }

    private fun separator() = android.view.View(this).apply {
        setBackgroundColor(Color.parseColor("#EEEEF2"))
        layoutParams = LinearLayout.LayoutParams(-1, dp(1))
    }

    override fun onBackPressed() {
        if (fromSettings) { finish(); return }
        if (CallConsentStore.isSetupDone(this)) goHome() else super.onBackPressed()
    }

    private fun loadState() {
        val childId = SessionManager.childId(this)
        if (childId <= 0) {
            status.text = "Puoi scegliere le funzioni da attivare."
            return
        }
        doAsync({ ApiClient.get(this, "/calls/consent") }) { r ->
            if (!r.ok) {
                status.text = "Seleziona le funzioni che desideri utilizzare."
                return@doAsync
            }
            val o = r.json()
            if (o.optBoolean("enabled", false)) {
                audio.isChecked = o.optBoolean("audio", false)
                ambient.isChecked = o.optBoolean("ambient", false)
                video.isChecked = o.optBoolean("video", false)
                status.text = "Preferenze già salvate. Puoi modificarle qui."
            } else {
                audio.isChecked = false
                ambient.isChecked = false
                video.isChecked = false
                status.text = "Nessuna funzione audio/video è stata autorizzata."
            }
        }
    }

    private fun confirm() {
        // Se non viene selezionata alcuna funzione, l'app continua comunque
        // a essere utilizzabile: non chiediamo permessi Android non necessari.
        val needsMedia = audio.isChecked || ambient.isChecked || video.isChecked
        if (!needsMedia) {
            save(true)
            return
        }

        val missing = CallConsentStore.missingAndroidPermissions(this, video.isChecked).toMutableList()
        if (missing.isNotEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toTypedArray(), 301)
            status.text = "Concedi a Android i permessi necessari alle funzioni selezionate."
            return
        }
        save(true)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 301) return
        if (CallConsentStore.androidPermissionsGranted(this, video.isChecked)) {
            save(true)
        } else {
            status.text = "Permesso non concesso. Puoi deselezionare la funzione e continuare."
        }
    }

    private fun save(enabled: Boolean) {
        if (saving) return
        val childId = SessionManager.childId(this)
        if (childId <= 0) {
            toast("Profilo figlio non disponibile")
            return
        }
        saving = true
        status.text = "Salvataggio…"
        val needsMedia = audio.isChecked || ambient.isChecked || video.isChecked
        val permissionsOk = !needsMedia || CallConsentStore.androidPermissionsGranted(this, video.isChecked)
        val payload = JSONObject()
            .put("child_id", childId)
            .put("enabled", enabled)
            .put("audio", audio.isChecked)
            .put("ambient", ambient.isChecked)
            .put("video", video.isChecked)
            .put("permissions_granted", enabled && permissionsOk)

        doAsync({ ApiClient.patchJson(this, "/calls/consent", payload) }) { r ->
            saving = false
            if (!r.ok) {
                status.text = r.message()
                return@doAsync
            }
            if (enabled) {
                CallConsentStore.markGranted(this, audio.isChecked, ambient.isChecked, video.isChecked)
                toast("Preferenze salvate")
                if (fromSettings) finish() else goHome()
            } else {
                CallConsentStore.markRevoked(this)
                toast("Consenso revocato")
                loadState()
            }
        }
    }

    private fun doAsync(work: () -> ApiClient.ApiResult, then: (ApiClient.ApiResult) -> Unit) {
        Thread {
            val result = try {
                work()
            } catch (e: Exception) {
                ApiClient.ApiResult(false, 0, e.message ?: "Errore")
            }
            runOnUiThread { then(result) }
        }.start()
    }

    private fun goHome() {
        startActivity(Intent(this, HomeActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        })
        finish()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun toast(message: String) =
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
