package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.*
import androidx.appcompat.widget.SwitchCompat
import org.json.JSONObject
import kotlin.concurrent.thread

class SettingsActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return

        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(UiKit.topBar(this, "Impostazioni", { onBackPressedDispatcher.onBackPressed() }))
        body.addView(UiKit.title(this, "Impostazioni", "⚙️"))
        body.addView(UiKit.subtitle(this, "Profilo e connessione"))

        body.addView(UiKit.section(this, "Account"))
        body.addView(UiKit.card(this,
            UiKit.row(this, "Nome", SessionManager.userName(this)),
            UiKit.row(this, "Ruolo", if (SessionManager.isAdmin()) "Amministratore" else "Figlio"),
            UiKit.row(this, "Famiglia", SessionManager.familyName(this)),
            UiKit.row(this, "API", SessionManager.baseUrl(this))
        ))

        // Le preferenze audio/video sono gestite solo dal profilo figlio.
        // Il genitore non riceve qui controlli che appartengono al dispositivo User.
        if (!SessionManager.isAdmin()) {
            body.addView(UiKit.section(this, "Privacy e autorizzazioni"))
            body.addView(UiKit.card(this,
                TextView(this).apply {
                    text = "Gestisci le chiamate audio, l'ascolto ambientale e le videochiamate. Puoi disattivare ogni funzione in qualsiasi momento. I permessi tecnici Android vengono richiesti dal sistema solo quando necessari."
                    textSize = 12f
                    setTextColor(Color.parseColor(UiKit.TEXT_DIM))
                    setPadding(0, 0, 0, UiKit.dp(this@SettingsActivity, 10))
                },
                UiKit.button(this, "Gestisci privacy e autorizzazioni", "#7B4CC2") {
                    startActivity(Intent(this, CallConsentActivity::class.java).putExtra("from_settings", true))
                }
            ))
        }

        if (SessionManager.isAdmin()) {
            body.addView(UiKit.section(this, "Limite giornaliero (Attività)"))
            val limitField = EditText(this).apply {
                hint = "Limite giornaliero in MVC (0 = nessun limite)"
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
            }
            thread {
                val r = ApiClient.get(this, "/activity-limit")
                runOnUiThread {
                    if (r.ok) limitField.setText(r.json().optInt("daily_limit_cents", 0).toString())
                }
            }
            val limitCard = UiKit.card(this, limitField)
            limitCard.addView(UiKit.button(this, "Salva limite", "#F57C00") {
                val v = limitField.text.toString().toIntOrNull() ?: 0
                doAsync({ ApiClient.patchJson(this, "/admin/activity-limit", JSONObject().put("daily_limit_mvc", v)) }) { r ->
                    toast(if (r.ok) "Limite salvato (${r.json().optInt("daily_limit_cents", v)})" else r.message())
                }
            })
            body.addView(limitCard)
        }

        body.addView(UiKit.section(this, "Server"))
        val url = EditText(this).apply {
            setText(SessionManager.baseUrl(this@SettingsActivity))
            setTextColor(Color.parseColor("#303047")); setHintTextColor(Color.parseColor(UiKit.TEXT_DIM))
            hint = "https://..."
        }
        val urlCard = UiKit.card(this, url)
        urlCard.addView(UiKit.button(this, "Salva server") {
            SessionManager.setBaseUrl(this, url.text.toString())
            Toast.makeText(this, "Server salvato", Toast.LENGTH_SHORT).show()
        })
        body.addView(urlCard)

        val notifAnchor = UiKit.section(this, "Notifiche")
        body.addView(notifAnchor)
        val notifBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(UiKit.card(this, notifBox))
        val refresh = UiKit.button(this, "Aggiorna notifiche") { loadNotifications(notifBox) }
        body.addView(refresh)
        loadNotifications(notifBox)

        body.addView(UiKit.section(this, "Elimina account"))
        body.addView(UiKit.card(this,
            TextView(this).apply {
                text = "La cancellazione è definitiva: rimuove l'account e tutti i dati associati. " +
                    "Per un amministratore vengono eliminati anche i profili dei figli e i dati della famiglia."
                setTextColor(Color.parseColor("#FFCDD2")); textSize = 12f
                setPadding(0, 0, 0, UiKit.dp(this@SettingsActivity, 8))
            },
            UiKit.button(this, "Elimina definitivamente il mio account", "#C62828") {
                android.app.AlertDialog.Builder(this)
                    .setTitle("Eliminare l'account?")
                    .setMessage("Questa operazione non può essere annullata. Tutti i dati della famiglia verranno cancellati.")
                    .setPositiveButton("Elimina") { _, _ ->
                        doAsync({ ApiClient.delete(this, "/account") }) { r ->
                            if (r.ok) {
                                toast("Account e dati eliminati")
                                SessionManager.logout(this)
                                startActivity(Intent(this, LoginActivity::class.java).apply {
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                                })
                                finish()
                            } else toast(r.message())
                        }
                    }
                    .setNegativeButton("Annulla", null)
                    .show()
            }
        ))

        body.addView(UiKit.section(this, "Sessione"))
        body.addView(UiKit.button(this, "Esci", "#C62828") {
            SessionManager.logout(this)
            startActivity(Intent(this, LoginActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK })
            finish()
        })

        body.addView(UiKit.section(this, "Diagnosi annunci (solo sviluppo)"))
        val testAdsSwitch = SwitchCompat(this).apply {
            isChecked = AdMobManager.useTestAds(this@SettingsActivity)
        }
        val testAdsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(TextView(this@SettingsActivity).apply {
                text = "Usa annunci di test Google"
                textSize = 13f; setTextColor(Color.parseColor("#303047"))
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            addView(testAdsSwitch)
        }
        body.addView(UiKit.card(this, testAdsRow, TextView(this).apply {
            text = "Attiva per verificare che il banner compaia con le unità di test di Google. Riavvia l'app. Disattiva prima della pubblicazione."
            textSize = 11f; setTextColor(Color.parseColor("#9A6B18"))
            setPadding(0, UiKit.dp(this@SettingsActivity, 6), 0, 0)
        }))
        testAdsSwitch.setOnCheckedChangeListener { _, checked ->
            AdMobManager.setUseTestAds(this, checked)
        }

        body.addView(UiKit.section(this, "Info"))
        body.addView(UiKit.card(this,
            UiKit.row(this, "App", "MyFamilyBank"),
            UiKit.row(this, "Versione", "1.0"),
            UiKit.row(this, "Modalità", if (SessionManager.isAdmin()) "Admin" else "User")
        ))

        val scroll = UiKit.scroll(this, body)
        setContentView(scroll)
        if (intent.getStringExtra("tab") == "notifications") {
            scroll.post { scroll.smoothScrollTo(0, notifAnchor.top) }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun loadNotifications(notifBox: LinearLayout) {
        notifBox.removeAllViews()
        notifBox.addView(TextView(this).apply { text = "Caricamento..."; setTextColor(Color.parseColor(UiKit.TEXT_DIM)) })
        thread {
            val r = ApiClient.get(this, "/notifications")
            runOnUiThread {
                notifBox.removeAllViews()
                if (!r.ok) { notifBox.addView(UiKit.row(this, "Errore", r.message())); return@runOnUiThread }
                val a = r.arr()
                if (a.length() == 0) notifBox.addView(UiKit.row(this, "Nessuna notifica"))
                for (i in 0 until a.length()) {
                    val n = a.getJSONObject(i)
                    val kind = n.optString("kind", "info")
                    val icon = if (kind == "message") "✉️ " else "🔔 "
                    notifBox.addView(UiKit.row(this, icon + n.optString("title"), n.optString("date","")))
                    notifBox.addView(TextView(this).apply { text = n.optString("body"); setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize=12f; setPadding(0,0,0,UiKit.dp(this@SettingsActivity,8)) })
                    val exp = n.optString("expires_at", "")
                    if (exp.isNotBlank()) notifBox.addView(TextView(this).apply { text = "Scade: $exp"; setTextColor(Color.parseColor("#9A6B18")); textSize=10f; setPadding(0,0,0,UiKit.dp(this@SettingsActivity,8)) })
                }
            }
        }
    }
}