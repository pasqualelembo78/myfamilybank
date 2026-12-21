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
        return true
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
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            setPadding(dp(4), dp(0), dp(6), dp(0))
            if (admin) {
                addView(navItem("HOME", "\uD83C\uDF90", active == "Home") { navigateTo("Home") })
                addView(navItem("FAMIGLIA", "\uD83D\uDC65", active == "Famiglia") { navigateTo("Famiglia") })
                addView(navItem("SICUREZZA", "\uD83D\uDD1F", active == "Sicurezza") { navigateTo("Sicurezza") })
                addView(navItem("BANK", "\uD83C\uDF26", active == "Bank") { navigateTo("Bank") })
                addView(navItem("ALTRO", "\u2699\uFE0F", active == "Altro") { showAltroMenu() })
            } else {
                addView(navItem("HOME", "\uD83C\uDF90", active == "Home") { navigateTo("Home") })
                addView(navItem("ATTIVIT\u00C0", "\uD83E\uDD9A", active == "Attivita") { navigateTo("Attivita") })
                addView(navItem("PORTAFOGLIO", "\uD83D\uDCAC", active == "Conti") { navigateTo("Conti") })
                addView(navItem("SICUREZZA", "\uD83D\uDD1F", active == "Sicurezza") { navigateTo("Sicurezza") })
                addView(navItem("PROFILO", "\uD83D\uDC64", active == "Profilo") { navigateTo("Profilo") })
            }
        }
    }

    private fun navItem(label: String, icon: String, isActive: Boolean, onClick: () -> Unit): LinearLayout {
        val color = if (isActive) "#A78BFA" else "#4A3870"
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
                setTextColor(Color.parseColor(color))
                typeface = if (isActive) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            })
            if (isActive) {
                addView(View(this@BaseNavActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(20), dp(3))
                    gravity = Gravity.CENTER_HORIZONTAL
                    background = GradientDrawable().apply { setColor(Color.parseColor(color)); setShape(GradientDrawable.RECTANGLE) }
                })
            }
        }
    }

    private fun navigateTo(tab: String) {
        if (tab == activeTab()) return
        val targetClass = when (tab) {
            "Home" -> HomeActivity::class.java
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

    // Menu ALTRO (solo admin): 7 categorie ordinate.
    private fun showAltroMenu() {
        val categories: List<Pair<String, List<Pair<String, (() -> Unit)?>>>> = listOf(
            "CONTROLLO DIGITALE" to listOf(
                "App installate" to { startActivity(Intent(this, DeviceStatusActivity::class.java)) },
                "Tempo schermo" to { startActivity(Intent(this, DigitalWellbeingActivity::class.java)) },
                "Limiti giornalieri" to { startActivity(Intent(this, SettingsActivity::class.java)) },
                "Programmazione orari" to null,
                "Modalità scuola" to null,
                "Modalità sonno" to null,
                "Modalità vacanza" to null,
                "App consentite e bloccate" to null,
                "Richieste di autorizzazione" to null,
                "Protezione navigazione" to null
            ),
            "COMUNICAZIONI" to listOf(
                "Chiamate audio" to { startActivity(Intent(this, CallRequestActivity::class.java)) },
                "Videochiamate" to { startActivity(Intent(this, CallRequestActivity::class.java)) },
                "Richieste di contatto" to null,
                "Cronologia" to null,
                "Comunicazioni familiari" to { startActivity(Intent(this, FamilyActivity::class.java)) },
                "Ascolto ambientale autorizzato" to { startActivity(Intent(this, CallConsentActivity::class.java)) },
                "Registro consensi e sessioni" to { startActivity(Intent(this, CallConsentActivity::class.java)) }
            ),
            "ATTIVITÀ E RICOMPENSE" to listOf(
                "Creazione attività" to { startActivity(Intent(this, ActivitiesActivity::class.java)) },
                "Attività ricorrenti" to null,
                "Assegnazione figli" to { startActivity(Intent(this, ActivitiesActivity::class.java)) },
                "Scadenze" to null,
                "Approvazioni" to { startActivity(Intent(this, ApprovalsActivity::class.java)) },
                "Rifiuti motivati" to null,
                "Premi MVC" to { startActivity(Intent(this, RewardsActivity::class.java)) },
                "Classifiche" to null,
                "Storico" to { startActivity(Intent(this, MovementsActivity::class.java)) }
            ),
            "REGOLE FAMILIARI" to listOf(
                "Regole generali" to null,
                "Regole individuali" to null,
                "Orari" to null,
                "Limiti" to null,
                "Autorizzioni" to null,
                "Regole applicazioni" to null,
                "Zone e uscite" to null,
                "Eccezioni" to null
            ),
            "REPORT E INTELLIGENCE" to listOf(
                "Report giornaliero" to null,
                "Report settimanale" to null,
                "Report mensile" to null,
                "Tempo schermo" to { startActivity(Intent(this, DigitalWellbeingActivity::class.java)) },
                "Utilizzo applicazioni" to { startActivity(Intent(this, DigitalWellbeingActivity::class.java)) },
                "Andamento MVC" to { startActivity(Intent(this, MvcInfoActivity::class.java)) },
                "Attività completate" to { startActivity(Intent(this, ActivitiesActivity::class.java)) },
                "Eventi sicurezza" to { startActivity(Intent(this, AppLogActivity::class.java)) },
                "Suggerimenti intelligenti" to null,
                "Esportazione" to null
            ),
            "NOTIFICHE" to listOf(
                "Richieste figli" to { startActivity(Intent(this, ApprovalsActivity::class.java)) },
                "Avvisi GPS" to { startActivity(Intent(this, LocationSharingActivity::class.java)) },
                "Sicurezza" to { startActivity(Intent(this, AppLogActivity::class.java)) },
                "Richieste autorizzazione" to null,
                "Attività da approvare" to { startActivity(Intent(this, ApprovalsActivity::class.java)) },
                "Notifiche finanziarie" to null,
                "Storico e preferenze" to { startActivity(Intent(this, AppLogActivity::class.java)) }
            ),
            "IMPOSTAZIONI" to listOf(
                "Account" to null,
                "Sicurezza e PIN" to { startActivity(Intent(this, SettingsActivity::class.java)) },
                "Dispositivi" to { startActivity(Intent(this, DeviceStatusActivity::class.java)) },
                "Privacy" to null,
                "Consensi" to { startActivity(Intent(this, CallConsentActivity::class.java)) },
                "Abbonamento" to null,
                "Pagamenti" to null,
                "Assistenza" to { startActivity(Intent(this, HelpActivity::class.java)) },
                "FAQ" to { startActivity(Intent(this, HelpActivity::class.java)) }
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
                    .setItems(entries.map { it.first }.toTypedArray()) { _, j ->
                        entries[j].second?.invoke()
                    }.setNegativeButton("Annulla", null).show()
            }.show()
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (activeTab() != "Home" && activeTab().isNotBlank()) navigateTo("Home") else super.onBackPressed()
    }

    protected fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    protected fun doAsync(work: () -> ApiClient.ApiResult, then: (ApiClient.ApiResult) -> Unit) {
        kotlin.concurrent.thread {
            val res = try { work() } catch (e: Exception) { ApiClient.ApiResult(false, 0, e.message ?: "Errore") }
            runOnUiThread { then(res) }
        }
    }
}
