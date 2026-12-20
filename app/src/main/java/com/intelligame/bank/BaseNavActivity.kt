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
            setBackgroundColor(Color.parseColor("#0A0618"))
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            setPadding(0, dp(4), 0, dp(6))

            addView(navItem("Home", "🏦", active == "Home") { navigateTo("Home") })
            if (admin) {
                addView(navItem("Figli", "👥", active == "Famiglia") { navigateTo("Famiglia") })
                addView(navItem("Attività", "🧹", active == "Attivita") { navigateTo("Attivita") })
                addView(navItem("Premi", "🎁", active == "Premi") { navigateTo("Premi") })
                addView(navItem("Altro", "⚙️", active == "Altro") { showAltroMenu() })
            } else {
                addView(navItem("Portafoglio", "💳", active == "Conti") { navigateTo("Conti") })
                addView(navItem("Attività", "🧹", active == "Attivita") { navigateTo("Attivita") })
                addView(navItem("Premi", "🎁", active == "Premi") { navigateTo("Premi") })
                addView(navItem("Altro", "⚙️", active == "Altro") { showAltroMenu() })
            }
        }
    }

    private fun navItem(label: String, icon: String, isActive: Boolean, onClick: () -> Unit): LinearLayout {
        val color = if (isActive) "#A78BFA" else "#4A3870"
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            isClickable = true; isFocusable = true
            setOnClickListener { onClick() }
            addView(TextView(this@BaseNavActivity).apply { text = icon; textSize = 20f; gravity = Gravity.CENTER })
            addView(TextView(this@BaseNavActivity).apply {
                text = label; textSize = 9f; gravity = Gravity.CENTER
                setTextColor(Color.parseColor(color))
                typeface = if (isActive) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            })
            if (isActive) {
                addView(View(this@BaseNavActivity).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(20), dp(3)).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(2) }
                    background = GradientDrawable().apply { cornerRadius = dp(2).toFloat(); setColor(Color.parseColor("#A78BFA")) }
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
            "Premi" -> RewardsActivity::class.java
            "Movimenti" -> MovementsActivity::class.java
            else -> return
        }
        startActivity(Intent(this, targetClass).apply { flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP })
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    private fun showAltroMenu() {
        val admin = SessionManager.isAdmin()
        val items = if (admin)
            arrayOf("Dashboard/Storico movimenti", "Approvazioni", "Obiettivi", "Controllo parentale", "Centro commerciale", "MVC / Mevacoin", "Log app", "Impostazioni", "Aiuto")
        else
            arrayOf("Storico", "Le mie richieste", "Obiettivi", "Il mio dispositivo", "MVC / Mevacoin", "Log app", "Notifiche", "Impostazioni", "Aiuto")
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Altro")
            .setItems(items) { _, i ->
                if (admin) when (i) {
                    0 -> startActivity(Intent(this, MovementsActivity::class.java))
                    1 -> startActivity(Intent(this, ApprovalsActivity::class.java))
                    2 -> startActivity(Intent(this, GoalsActivity::class.java))
                    3 -> startActivity(Intent(this, ParentalControlActivity::class.java))
                    4 -> startActivity(Intent(this, CommercialActivity::class.java))
                    5 -> startActivity(Intent(this, MvcInfoActivity::class.java))
                    6 -> startActivity(Intent(this, AppLogActivity::class.java))
                    7 -> startActivity(Intent(this, SettingsActivity::class.java))
                    8 -> startActivity(Intent(this, HelpActivity::class.java))
                } else when (i) {
                    0 -> startActivity(Intent(this, MovementsActivity::class.java))
                    1 -> startActivity(Intent(this, ApprovalsActivity::class.java))
                    2 -> startActivity(Intent(this, GoalsActivity::class.java))
                    3 -> startActivity(Intent(this, DeviceStatusActivity::class.java))
                    4 -> startActivity(Intent(this, CommercialActivity::class.java))
                    5 -> startActivity(Intent(this, MvcInfoActivity::class.java))
                    5 -> startActivity(Intent(this, AppLogActivity::class.java))
                    6 -> startActivity(Intent(this, SettingsActivity::class.java).putExtra("tab", "notifications"))
                    7 -> startActivity(Intent(this, SettingsActivity::class.java))
                    8 -> startActivity(Intent(this, HelpActivity::class.java))
                }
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
