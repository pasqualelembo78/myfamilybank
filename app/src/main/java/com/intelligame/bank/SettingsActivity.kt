package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.widget.*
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

        body.addView(UiKit.section(this, "Server"))
        val url = EditText(this).apply {
            setText(SessionManager.baseUrl(this@SettingsActivity))
            setTextColor(Color.WHITE); setHintTextColor(Color.parseColor(UiKit.TEXT_DIM))
            hint = "https://..."
        }
        val urlCard = UiKit.card(this, url)
        urlCard.addView(UiKit.button(this, "Salva server") {
            SessionManager.setBaseUrl(this, url.text.toString())
            Toast.makeText(this, "Server salvato", Toast.LENGTH_SHORT).show()
        })
        body.addView(urlCard)

        body.addView(UiKit.section(this, "Notifiche"))
        val notifBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(UiKit.card(this, notifBox))
        val refresh = UiKit.button(this, "Aggiorna notifiche") { loadNotifications(notifBox) }
        body.addView(refresh)
        loadNotifications(notifBox)

        body.addView(UiKit.section(this, "Sessione"))
        body.addView(UiKit.button(this, "Esci", "#C62828") {
            SessionManager.logout(this)
            startActivity(Intent(this, LoginActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK })
            finish()
        })

        body.addView(UiKit.section(this, "Info"))
        body.addView(UiKit.card(this,
            UiKit.row(this, "App", "MyFamilyBank"),
            UiKit.row(this, "Versione", "1.0"),
            UiKit.row(this, "Modalità", if (SessionManager.isAdmin()) "Admin" else "User")
        ))

        setContentView(UiKit.scroll(this, body))
    }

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
                    if (exp.isNotBlank()) notifBox.addView(TextView(this).apply { text = "Scade: $exp"; setTextColor(Color.parseColor("#FFCC80")); textSize=10f; setPadding(0,0,0,UiKit.dp(this@SettingsActivity,8)) })
                }
            }
        }
    }
}
