package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.cardview.widget.CardView
import kotlin.concurrent.thread

/**
 * Home dashboard shared by the user/admin product flavors.
 * The layout intentionally uses the existing role and API infrastructure.
 */
class HomeActivity : BaseNavActivity() {

    override fun activeTab() = "Home"

    private lateinit var contentRoot: LinearLayout
    private lateinit var balanceValue: TextView
    private var balanceCents: Int = 0
    private var premiumRow: LinearLayout? = null

    private val pageBg = Color.parseColor("#0B1220")
    private val surface = Color.parseColor("#121E30")
    private val surfaceAlt = Color.parseColor("#18283D")
    private val textMain = Color.parseColor("#F4F7FB")
    private val textMuted = Color.parseColor("#9EADC0")
    private val accent = Color.parseColor("#83A9FF")
    private val green = Color.parseColor("#55D6A0")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setBackgroundColor(pageBg)
        }
        contentRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(24))
        }
        scroll.addView(contentRoot)
        setContentView(scroll)
        buildDashboard()
        refreshBalance()
    }

    override fun onResume() {
        super.onResume()
        if (SessionManager.isLoggedIn(this) && ::balanceValue.isInitialized) {
            refreshBalance()
            if (!SessionManager.isAdmin()) loadPremiumStatus()
        }
    }

    private fun buildDashboard() {
        contentRoot.removeAllViews()
        val admin = SessionManager.isAdmin()
        val owner = SessionManager.userName(this).ifBlank { if (admin) "Genitore" else "Ciao" }
        val family = SessionManager.familyName(this).ifBlank { "La tua famiglia" }

        // Brand header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = matchWrap().apply { bottomMargin = dp(24) }
        }
        val brand = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brand.addView(label("MYFAMILY", 19f, textMain, true))
        brand.addView(label(if (admin) "CONTROLLO FAMILIARE" else "IL TUO SPAZIO", 9f, textMuted, true).apply {
            letterSpacing = 1.3f
            setPadding(0, dp(3), 0, 0)
        })
        header.addView(brand, LinearLayout.LayoutParams(0, -2, 1f))
        val notification = circleAction("N", accent) {
            startActivity(Intent(this, SettingsActivity::class.java).putExtra("tab", "notifications"))
        }
        header.addView(notification)
        contentRoot.addView(header)

        // Greeting
        contentRoot.addView(label(if (admin) "Buongiorno, $owner" else "Ciao, $owner!", 24f, textMain, true))
        contentRoot.addView(label(
            if (admin) "Ecco la situazione della tua famiglia." else "Questo è il tuo spazio. Pronto a fare progressi?",
            13f, textMuted, false
        ).apply { setPadding(0, dp(5), 0, dp(20)) })

        if (admin) buildAdminHome(family) else buildKidsHome()

        // Collegamenti rapidi mantenuti dalla Home precedente.
        sectionHeading("Accesso rapido", "Altri strumenti MyFamily")
        if (admin) {
            actionCard("Approvazioni", "Esamina le richieste in attesa", "R", Color.parseColor("#F2C879")) {
                startActivity(Intent(this, ApprovalsActivity::class.java))
            }
            actionCard("Log applicazione", "Eventi e diagnostica", "L", textMuted) {
                startActivity(Intent(this, AppLogActivity::class.java))
            }
        } else {
            actionCard("Richieste", "Controlla lo stato delle tue richieste", "R", Color.parseColor("#77C8D8")) {
                startActivity(Intent(this, ApprovalsActivity::class.java))
            }
            actionCard("Aiuto", "Guide e supporto", "?", accent) {
                startActivity(Intent(this, HelpActivity::class.java))
            }
        }
        actionCard("Informazioni MVC", "Scopri come funziona la valuta familiare", "M", Color.parseColor("#F2C879")) {
            startActivity(Intent(this, MvcInfoActivity::class.java))
        }
        actionCard("Impostazioni", "Preferenze e notifiche", "I", textMuted) {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        if (!admin) {
            premiumRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            contentRoot.addView(premiumRow)
            loadPremiumStatus()
        }
    }

    private fun buildAdminHome(family: String) {
        // Main financial overview
        val balanceCard = panel(
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#203B61"), Color.parseColor("#172944"))),
            padding = 20
        )
        balanceCard.addView(label("PANORAMICA FAMILIARE", 10f, Color.parseColor("#B8CBE5"), true).apply {
            letterSpacing = 1.1f
        })
        balanceCard.addView(label(family, 17f, textMain, true).apply { setPadding(0, dp(8), 0, dp(16)) })
        balanceCard.addView(label("Saldo complessivo MVC", 12f, Color.parseColor("#C4D2E5"), false))
        balanceValue = label("…", 30f, Color.WHITE, true).apply {
            setPadding(0, dp(3), 0, dp(12))
        }
        balanceCard.addView(balanceValue)
        balanceCard.addView(actionPill("Apri gestione famiglia", true) {
            startActivity(Intent(this, FamilyActivity::class.java))
        })
        contentRoot.addView(balanceCard)

        sectionHeading("La tua famiglia", "Gestisci persone e dispositivi")
        actionCard(
            "Familiari e profili",
            "Profili dei figli, conti e dispositivi collegati",
            "01",
            accent
        ) { startActivity(Intent(this, FamilyActivity::class.java)) }

        sectionHeading("Sicurezza e controllo", "Protezione e gestione digitale")
        actionCard(
            "Controllo parentale",
            "Dispositivi, autorizzazioni e strumenti di protezione",
            "02",
            green
        ) { startActivity(Intent(this, ParentalControlActivity::class.java)) }

        sectionHeading("Attività e ricompense", "Organizza le attività della famiglia")
        val pair = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = matchWrap().apply { bottomMargin = dp(10) }
        }
        pair.addView(compactAction("Attività", "Crea e assegna", "A", green) {
            startActivity(Intent(this, ActivitiesActivity::class.java))
        }, LinearLayout.LayoutParams(0, dp(112), 1f))
        pair.addView(space(dp(10)))
        pair.addView(compactAction("Premi", "Catalogo famiglia", "P", Color.parseColor("#D4A5FF")) {
            startActivity(Intent(this, RewardsActivity::class.java))
        }, LinearLayout.LayoutParams(0, dp(112), 1f))
        contentRoot.addView(pair)

        sectionHeading("Gestione economica", "Movimenti e obiettivi")
        actionCard(
            "Movimenti e storico",
            "Consulta le operazioni dei portafogli",
            "03",
            Color.parseColor("#F2C879")
        ) { startActivity(Intent(this, MovementsActivity::class.java)) }
        actionCard(
            "Obiettivi di risparmio",
            "Visualizza e gestisci gli obiettivi",
            "04",
            Color.parseColor("#77C8D8")
        ) { startActivity(Intent(this, GoalsActivity::class.java)) }

        contentRoot.addView(label(
            "MYFAMILY  •  Tutto quello che conta, in famiglia.",
            10f, textMuted, false
        ).apply { gravity = Gravity.CENTER; setPadding(0, dp(18), 0, dp(4)) })
    }

    private fun buildKidsHome() {
        val balanceCard = panel(
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#354C91"), Color.parseColor("#253667"))),
            padding = 20
        )
        balanceCard.addView(label("IL TUO PORTAFOGLIO", 10f, Color.parseColor("#D3DFFF"), true).apply {
            letterSpacing = 1.2f
        })
        balanceCard.addView(label("Il tuo saldo", 14f, Color.parseColor("#E2E9FF"), false).apply {
            setPadding(0, dp(14), 0, dp(2))
        })
        balanceValue = label("…", 34f, Color.WHITE, true).apply {
            setPadding(0, 0, 0, dp(15))
        }
        balanceCard.addView(balanceValue)
        balanceCard.addView(actionPill("Vai al portafoglio", false) {
            startActivity(Intent(this, AccountsActivity::class.java))
        })
        contentRoot.addView(balanceCard)

        sectionHeading("Cosa vuoi fare oggi?", "Le tue attività e i tuoi traguardi")
        actionCard(
            "Le mie attività",
            "Scopri cosa puoi completare e i premi da guadagnare",
            "A",
            green
        ) { startActivity(Intent(this, ActivitiesActivity::class.java)) }

        val pair = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = matchWrap().apply { bottomMargin = dp(10) }
        }
        pair.addView(compactAction("Premi", "I premi disponibili", "P", Color.parseColor("#D4A5FF")) {
            startActivity(Intent(this, RewardsActivity::class.java))
        }, LinearLayout.LayoutParams(0, dp(112), 1f))
        pair.addView(space(dp(10)))
        pair.addView(compactAction("Obiettivi", "I tuoi risparmi", "O", Color.parseColor("#F2C879")) {
            startActivity(Intent(this, GoalsActivity::class.java))
        }, LinearLayout.LayoutParams(0, dp(112), 1f))
        contentRoot.addView(pair)

        sectionHeading("Tieni tutto sotto controllo", "Le informazioni del tuo account")
        actionCard(
            "I miei movimenti",
            "Controlla entrate, uscite e premi ricevuti",
            "M",
            accent
        ) { startActivity(Intent(this, MovementsActivity::class.java)) }
        actionCard(
            "Il mio dispositivo",
            "Stato e informazioni del dispositivo collegato",
            "D",
            Color.parseColor("#77C8D8")
        ) { startActivity(Intent(this, DeviceStatusActivity::class.java)) }

        contentRoot.addView(label(
            "Ogni piccolo passo è un grande progresso.",
            11f, textMuted, false
        ).apply { gravity = Gravity.CENTER; setPadding(0, dp(18), 0, dp(4)) })
    }

    private fun refreshBalance() {
        val admin = SessionManager.isAdmin()
        thread {
            val value = try {
                if (admin) {
                    val response = ApiClient.get(this, "/admin/stats")
                    if (response.ok) response.json().optInt("total_balance_cents", 0) else -1
                } else {
                    val response = ApiClient.get(this, "/wallets")
                    if (response.ok && response.arr().length() > 0) {
                        response.arr().getJSONObject(0).optInt("balance_cents", 0)
                    } else -1
                }
            } catch (_: Exception) { -1 }

            runOnUiThread {
                if (!isFinishing && ::balanceValue.isInitialized) {
                    if (value >= 0) {
                        balanceCents = value
                        balanceValue.text = SessionManager.fmtEuro(value)
                    } else {
                        balanceValue.text = "Non disponibile"
                    }
                }
            }
        }
    }

    private fun loadPremiumStatus() {
        val box = premiumRow ?: return
        doAsync({ ApiClient.get(this, "/family/premium") }) { response ->
            if (!response.ok) return@doAsync
            val data = response.json()
            box.removeAllViews()
            val active = data.optBoolean("active", false)
            box.addView(UiKit.row(
                this,
                "Abbonamento Premium",
                if (active) "${data.optString("plan", "Premium")} attivo" else "Piano gratuito"
            ))
        }
    }

    private fun sectionHeading(title: String, subtitle: String) {
        val block = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(22), 0, dp(11))
        }
        block.addView(label(title, 17f, textMain, true))
        block.addView(label(subtitle, 11f, textMuted, false).apply { setPadding(0, dp(3), 0, 0) })
        contentRoot.addView(block)
    }

    private fun actionCard(title: String, subtitle: String, marker: String, markerColor: Int, onClick: () -> Unit) {
        val card = CardView(this).apply {
            radius = dp(16).toFloat()
            cardElevation = dp(1).toFloat()
            useCompatPadding = false
            setCardBackgroundColor(Color.TRANSPARENT)
            cardElevation = dp(4).toFloat()
            layoutParams = matchWrap().apply { bottomMargin = dp(9) }
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = gradientSurface(markerColor, 16)
            setPadding(dp(15), dp(15), dp(14), dp(15))
        }
        row.addView(markerCircle(marker, markerColor))
        val text = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
        }
        text.addView(label(title, 14f, textMain, true))
        text.addView(label(subtitle, 11f, textMuted, false).apply { setPadding(0, dp(4), 0, 0) })
        row.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(label("›", 25f, textMuted, false))
        card.addView(row)
        contentRoot.addView(card)
    }

    private fun compactAction(title: String, subtitle: String, marker: String, markerColor: Int, onClick: () -> Unit): CardView {
        val card = CardView(this).apply {
            radius = dp(16).toFloat()
            cardElevation = dp(3).toFloat()
            setCardBackgroundColor(Color.TRANSPARENT)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = gradientSurface(markerColor, 16)
            setPadding(dp(14), dp(13), dp(12), dp(12))
        }
        inner.addView(markerCircle(marker, markerColor))
        inner.addView(label(title, 14f, textMain, true).apply { setPadding(0, dp(9), 0, dp(3)) })
        inner.addView(label(subtitle, 10f, textMuted, false))
        card.addView(inner)
        return card
    }

    private fun panel(background: GradientDrawable, padding: Int): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(padding), dp(padding), dp(padding), dp(padding))
            this.background = background.apply { cornerRadius = dp(22).toFloat() }
            layoutParams = matchWrap().apply { bottomMargin = dp(3) }
        }

    private fun actionPill(text: String, light: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            this.text = "$text   ›"
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(if (light) Color.parseColor("#172944") else Color.parseColor("#253667"))
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setColor(Color.WHITE)
            }
            setPadding(dp(15), dp(10), dp(15), dp(10))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    // Tessere con sfumatura colorata, riprendendo il linguaggio visivo della Home precedente.
    private fun gradientSurface(color: Int, radiusDp: Int): GradientDrawable {
        fun blend(from: Int, to: Int, amount: Float): Int {
            val r = (Color.red(from) * (1f - amount) + Color.red(to) * amount).toInt()
            val g = (Color.green(from) * (1f - amount) + Color.green(to) * amount).toInt()
            val b = (Color.blue(from) * (1f - amount) + Color.blue(to) * amount).toInt()
            return Color.rgb(r, g, b)
        }
        val start = blend(color, pageBg, 0.48f)
        val end = blend(color, Color.BLACK, 0.72f)
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(start, end)).apply {
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(1), Color.argb(75, Color.red(color), Color.green(color), Color.blue(color)))
        }
    }

    private fun markerCircle(marker: String, color: Int): TextView =
        TextView(this).apply {
            text = marker
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(color)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(28, Color.red(color), Color.green(color), Color.blue(color)))
                setStroke(dp(1), Color.argb(65, Color.red(color), Color.green(color), Color.blue(color)))
            }
            layoutParams = LinearLayout.LayoutParams(dp(38), dp(38))
        }

    private fun circleAction(text: String, color: Int, onClick: () -> Unit): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setTextColor(color)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(surfaceAlt)
                setStroke(dp(1), Color.parseColor("#2B3C54"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(42), dp(42))
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    private fun label(text: String, size: Float, color: Int, bold: Boolean): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }

    private fun space(width: Int): View = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(width, 1)
    }

    private fun matchWrap() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    )
}
