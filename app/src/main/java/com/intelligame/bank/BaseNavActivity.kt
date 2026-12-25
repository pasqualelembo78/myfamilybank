package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import kotlin.concurrent.thread

open class BaseNavActivity : AppCompatActivity() {

    private var bottomNavView: LinearLayout? = null

    open fun activeTab(): String = ""

    protected fun requireLogin(): Boolean {
        SessionManager.init(this)
        if (!SessionManager.isLoggedIn(this)) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return false
        }
        FcmHelper.ensureNotificationPermission(this)
        FcmHelper.registerToken(this)
        // La chat resta aggiornata anche se l'utente non riapre la schermata.
        ChatRealtime.start(this)
        // Il figlio invia app installate e utilizzo senza dover premere un pulsante:
        // il servizio si ferma da solo se manca il permesso UsageStats.
        if (!SessionManager.isAdmin()) {
            try { UsageCollectorService.start(this) } catch (_: Exception) { }
            val now = System.currentTimeMillis()
            if (now - lastAmbientSyncMs > 5000) {
                lastAmbientSyncMs = now
                val fg = MfbApp.foregroundActivity() ?: this
                thread {
                    try { CallForegroundService.syncAmbientChild(fg) } catch (_: Exception) { }
                }
            }
        }
        return true
    }

    companion object {
        private var lastAmbientSyncMs = 0L
    }

    override fun setContentView(view: View?) {
        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            // Evita che qualsiasi figlio (es. la WebView interna dell'annuncio)
            // venga disegnato fuori dai propri limiti e finisca sopra il contenuto.
            clipChildren = true
            clipToPadding = true
        }

        // Regione dedicate al contenuto: tutto lo spazio che rimane sopra
        // banner e barra di navigazione. Il padding inferiore fa terminare
        // le icone/scroll prima del banner, non sotto di esso.
        val contentWrapper = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            clipChildren = true
            clipToPadding = true
            setBackgroundColor(Color.parseColor(UiKit.BG))
        }
        view?.let { contentWrapper.addView(it) }
        shell.addView(contentWrapper)

        // Banner pubblicitario in fondo (sopra la barra di navigazione),
        // dentro un contenitore con sfondo opaco: nessun contenuto può
        // "affiorare" sotto l'annuncio.
        val bannerHolder = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setBackgroundColor(Color.parseColor(UiKit.BG))
            clipChildren = true
            addView(AdMobBanner.createSmall(this@BaseNavActivity))
        }
        shell.addView(bannerHolder)

        bottomNavView = buildBottomNav()
        shell.addView(bottomNavView)
        super.setContentView(shell)

        WindowCompat.setDecorFitsSystemWindows(window, false)
        ViewCompat.setOnApplyWindowInsetsListener(shell) { _, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val keyboardOpen = ime.bottom > 0
            // Con la tastiera aperta (es. mentre si scrive in chat) banner e
            // barra inferiore si nascondono e lo spazio dell'IME viene riservato
            // in fondo al contenitore: così il campo di scrittura e le ultime
            // bolle restano sempre sopra la tastiera, sia in User sia in Admin.
            bannerHolder.visibility = if (keyboardOpen) View.GONE else View.VISIBLE
            bottomNavView?.visibility = if (keyboardOpen) View.GONE else View.VISIBLE
            shell.setPadding(0, 0, 0, if (keyboardOpen) ime.bottom else 0)
            // 12dp di spazio libero tra la fine del contenuto scrollabile e il banner.
            contentWrapper.setPadding(0, sys.top, 0, dp(12))
            bottomNavView?.setPadding(0, dp(4), 0, dp(6) + sys.bottom)
            insets
        }

        // Diagnosi geometrica: primo controllo subito (banner ancora alto 0)
        // e secondo controllo dopo 6s, quando l'annuncio è stato caricato e
        // il banner ha raggiunto la sua altezza definitiva (~168px).
        shell.post { logLayout("iniziale", contentWrapper, bannerHolder) }
        shell.postDelayed({ logLayout("dopo-annuncio", contentWrapper, bannerHolder) }, 6000L)
    }

    private fun logLayout(fase: String, contentWrapper: FrameLayout, bannerHolder: LinearLayout) {
        val contentBottom = contentWrapper.top + contentWrapper.height - contentWrapper.paddingBottom
        val bannerTop = bannerHolder.top
        val bannerBottom = bannerHolder.bottom
        val navTop = bottomNavView?.top ?: -1
        AppLog.i(
            "LAYOUT",
            "${this.javaClass.simpleName} [$fase]: bannerAltezza=${bannerHolder.height} " +
                "contentBottom=$contentBottom bannerTop=$bannerTop " +
                "bannerBottom=$bannerBottom navTop=$navTop " +
                "gapContenutoBanner=${bannerTop - contentBottom} " +
                "sovrapposizione=${if (contentBottom > bannerTop) "SI" else "NO"}"
        )
    }

    override fun setContentView(layoutResID: Int) {
        setContentView(layoutInflater.inflate(layoutResID, null))
    }

    private fun buildBottomNav(): LinearLayout {
        val active = activeTab()
        val admin = SessionManager.isAdmin()
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            setPadding(0, dp(4), 0, dp(6))
            // Regola: ciò che è già un riquadro della Home non deve ripetersi
            // nella barra bassa. Al suo posto c'è sempre l'accesso rapido alla chat.
            if (admin) {
                addView(navItem("HOME", "\uD83C\uDF90", "#55D6A0", active == "Home") { navigateTo("Home") })
                // Famiglia e Bank (già nella Home) -> Messaggi.
                addView(navItem("MESSAGGI", "\uD83D\uDCAC", "#A322B8", active == "Chat") { navigateTo("Chat") })
                addView(navItem("SICUREZZA", "\uD83D\uDD1F", "#FF8A80", active == "Sicurezza") { navigateTo("Sicurezza") })
                addView(navItem("ALTRO", "\u2699\uFE0F", "#D4A5FF", active == "Altro") { showAltroMenu() })
            } else {
                addView(navItem("HOME", "\uD83C\uDF90", "#55D6A0", active == "Home") { navigateTo("Home") })
                // Attività e Portafoglio (già nella Home) -> Chat.
                addView(navItem("CHAT", "\uD83D\uDCAC", "#A322B8", active == "Chat") { navigateTo("Chat") })
                addView(navItem("SICUREZZA", "\uD83D\uDD1F", "#FF8A80", active == "Sicurezza") { navigateTo("Sicurezza") })
                addView(navItem("PROFILO", "\uD83D\uDC64", "#D4A5FF", active == "Profilo") { navigateTo("Profilo") })
            }
        }
    }

    private fun navItem(label: String, icon: String, colorHex: String, isActive: Boolean, onClick: () -> Unit): LinearLayout {
        val base = Color.parseColor(colorHex)
        // Tab attiva: colore pieno. Tab inattive: stesso colore attenuato, così restano riconoscibili.
        val color = if (isActive) base else Color.argb(150, Color.red(base), Color.green(base), Color.blue(base))
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            isClickable = true; isFocusable = true
            setOnClickListener {
                AppLog.i("UI", "Nav tap: $label")
                onClick()
            }
            addView(TextView(this@BaseNavActivity).apply { text = icon; textSize = 20f; gravity = Gravity.CENTER })
            addView(TextView(this@BaseNavActivity).apply {
                text = label
                textSize = 9f
                gravity = Gravity.CENTER
                setTextColor(color)
                typeface = if (isActive) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            })
            if (isActive) {
                addView(View(this@BaseNavActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(20), dp(3)).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        topMargin = dp(2)
                    }
                    background = GradientDrawable().apply {
                        cornerRadius = dp(2).toFloat()
                        setColor(base)
                    }
                })
            }
        }
    }

    private fun navigateTo(tab: String) {
        if (tab == activeTab()) return
        val targetClass = when (tab) {
            "Home" -> HomeActivity::class.java
            "Chat" -> ChatActivity::class.java
            "Conti" -> AccountsActivity::class.java
            "Famiglia" -> FamilyActivity::class.java
            "Attivita" -> ActivitiesActivity::class.java
            "Movimenti" -> MovementsActivity::class.java
            "Sicurezza" -> if (SessionManager.isAdmin()) AdminSafetyActivity::class.java else KidsSafetyActivity::class.java
            "Bank" -> AdminBankActivity::class.java
            "Profilo" -> KidsProfileActivity::class.java
            else -> return
        }
        startActivity(Intent(this, targetClass).apply { flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP })
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    private fun open(target: Class<*>, vararg extras: Pair<String, Any>) {
        val intent = Intent(this, target)
        for ((key, value) in extras) {
            when (value) {
                is Int -> intent.putExtra(key, value)
                is String -> intent.putExtra(key, value)
                is Boolean -> intent.putExtra(key, value)
            }
        }
        startActivity(intent)
    }

    // Menu ALTRO (solo admin): 7 categorie ordinate.
    private fun showAltroMenu() {
        val wb = DigitalWellbeingActivity::class.java
        val approvals = ApprovalsActivity::class.java
        val calls = CallRequestActivity::class.java
        val map = LocationTrackingActivity::class.java
        val categories: List<Pair<String, List<Pair<String, (() -> Unit)?>>>> = listOf(
            "CONTROLLO DIGITALE" to listOf(
                "App installate" to { open(wb) },
                "Tempo schermo" to { open(wb) },
                "Limiti giornalieri" to { open(wb) },
                "Programmazione orari" to { open(wb) },
                "Modalità scuola" to { open(wb, "mode" to "study") },
                "Modalità sonno" to { open(wb, "mode" to "night") },
                "Modalità vacanza" to { open(wb, "mode" to "free") },
                "App consentite e bloccate" to { open(wb) },
                "Richieste di autorizzazione" to { open(approvals) },
                "Protezione navigazione" to null
            ),
            "COMUNICAZIONI" to listOf(
                "Chat familiare" to { open(ChatActivity::class.java) },
                "Gestione messaggi" to {
                    val target = if (SessionManager.isAdmin()) ChatAdminActivity::class.java else ChatActivity::class.java
                    open(target)
                },
                "Chiamate audio" to { open(calls, "call_type" to "audio") },
                "Videochiamate" to { open(calls, "call_type" to "video") },
                "Richieste di contatto" to null,
                "Cronologia" to { open(calls) },
                "Comunicazioni familiari" to { open(FamilyActivity::class.java) },
                "Ascolto ambientale autorizzato" to { open(calls, "call_type" to "ambient") },
                "Registro consensi e sessioni" to { open(AdminPrivacyActivity::class.java) }
            ),
            "ATTIVITÀ E RICOMPENSE" to listOf(
                "Creazione attività" to { open(ActivitiesActivity::class.java) },
                "Attività ricorrenti" to { open(ActivitiesActivity::class.java) },
                "Assegnazione figli" to { open(ActivitiesActivity::class.java) },
                "Scadenze" to null,
                "Approvazioni" to { open(approvals) },
                "Rifiuti motivati" to null,
                "Premi MVC" to { open(RewardsActivity::class.java) },
                "Classifiche" to null,
                "Storico" to { open(MovementsActivity::class.java) }
            ),
            "REGOLE FAMILIARI" to listOf(
                "Regole generali" to { open(ParentalControlActivity::class.java) },
                "Regole individuali" to { open(ParentalControlActivity::class.java) },
                "Orari" to { open(wb) },
                "Limiti" to { open(SettingsActivity::class.java) },
                "Autorizzazioni" to { open(AdminPrivacyActivity::class.java) },
                "Regole applicazioni" to { open(wb) },
                "Zone e uscite" to { open(map, "tab" to 3) },
                "Eccezioni" to { open(wb) }
            ),
            "REPORT E INTELLIGENCE" to listOf(
                "Report giornaliero" to null,
                "Report settimanale" to null,
                "Report mensile" to null,
                "Tempo schermo" to { open(wb) },
                "Utilizzo applicazioni" to { open(wb) },
                "Andamento MVC" to { open(MvcInfoActivity::class.java) },
                "Attività completate" to { open(approvals) },
                "Eventi sicurezza" to { open(AppLogActivity::class.java) },
                "Suggerimenti intelligenti" to null,
                "Esportazione" to null
            ),
            "NOTIFICHE" to listOf(
                "Richieste figli" to { open(approvals) },
                "Avvisi GPS" to { open(map, "tab" to 4) },
                "Sicurezza" to { open(AppLogActivity::class.java) },
                "Richieste autorizzazione" to { open(approvals) },
                "Attività da approvare" to { open(approvals) },
                "Notifiche finanziarie" to { open(SettingsActivity::class.java, "tab" to "notifications") },
                "Storico e preferenze" to { open(AppLogActivity::class.java) }
            ),
            "IMPOSTAZIONI" to listOf(
                "Account" to { open(SettingsActivity::class.java) },
                "Sicurezza e PIN" to { open(SettingsActivity::class.java) },
                "Dispositivi" to { open(DeviceStatusActivity::class.java) },
                "Privacy" to { open(AdminPrivacyActivity::class.java) },
                "Registro audio e ambiente" to { open(calls) },
                "Abbonamento" to { open(CommercialActivity::class.java, "tab" to "premium") },
                "Affiliazione" to { open(AffiliationActivity::class.java) },
                "Pagamenti" to { open(AdminPaymentsActivity::class.java) },
                "Assistenza" to { open(HelpActivity::class.java) },
                "FAQ" to { open(HelpActivity::class.java) }
            )
        )
        val labels = categories.map { it.first }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("ALTRO")
            .setItems(labels.toTypedArray()) { _, i ->
                val cat = categories[i].first
                val entries = categories.first { it.first == cat }.second
                androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle(cat)
                    .setItems(entries.map { (label, action) ->
                        if (action == null) "$label  ·  In preparazione" else label
                    }.toTypedArray()) { _, j ->
                        val action = entries[j].second
                        if (action != null) {
                            try {
                                action.invoke()
                            } catch (e: Exception) {
                                AppLog.e("NAV", "Errore apertura voce Altro '${entries[j].first}': ${e.message}", e)
                                android.widget.Toast.makeText(this, "Non è stato possibile aprire questa sezione.", android.widget.Toast.LENGTH_LONG).show()
                            }
                        } else {
                            android.widget.Toast.makeText(this, "La funzione '${entries[j].first}' non è ancora disponibile.", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }.setNegativeButton("Annulla", null).show()
            }.show()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        // Le schermate chat sono top-level: il back torna alla rubrica, non salta la Home.
        if (activeTab() !in setOf("Home", "Chat") && activeTab().isNotBlank()) navigateTo("Home") else super.onBackPressed()
    }

    protected fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    protected fun doAsync(work: () -> ApiClient.ApiResult, then: (ApiClient.ApiResult) -> Unit) {
        kotlin.concurrent.thread {
            val res = try { work() } catch (e: Exception) { ApiClient.ApiResult(false, 0, e.message ?: "Errore") }
            runOnUiThread { then(res) }
        }
    }
}
