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

/** Friendly family-first dashboard shared by Admin and Kids flavors. */
class HomeActivity : BaseNavActivity() {

    override fun activeTab() = "Home"

    private lateinit var contentRoot: LinearLayout
    private lateinit var balanceValue: TextView
    private var premiumRow: LinearLayout? = null

    private val page = Color.parseColor("#10152B")
    private val ink = Color.parseColor("#FFFFFF")
    private val muted = Color.parseColor("#C4CBE0")
    private val mint = Color.parseColor("#55D6A0")
    private val blue = Color.parseColor("#73B7FF")
    private val coral = Color.parseColor("#FF858F")
    private val yellow = Color.parseColor("#FFD166")
    private val lilac = Color.parseColor("#C49BFF")
    private val aqua = Color.parseColor("#62D5E5")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setBackgroundColor(page)
        }
        contentRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(22))
        }
        scroll.addView(contentRoot)
        setContentView(scroll)
        buildHome()
        refreshBalance()
    }

    override fun onResume() {
        super.onResume()
        if (SessionManager.isLoggedIn(this) && ::balanceValue.isInitialized) {
            refreshBalance()
            if (!SessionManager.isAdmin()) loadPremiumStatus()
        }
    }

    private fun buildHome() {
        contentRoot.removeAllViews()
        val admin = SessionManager.isAdmin()
        val name = SessionManager.userName(this).ifBlank { if (admin) "Genitore" else "campione" }
        val family = SessionManager.familyName(this).ifBlank { "La tua famiglia" }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = matchWrap().apply { bottomMargin = dp(18) }
        }
        val brand = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        brand.addView(text("myfamily", 23f, ink, true))
        brand.addView(text("INSIEME, OGNI GIORNO", 9f, muted, true).apply { letterSpacing = 1.4f })
        header.addView(brand, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(circleButton("🔔", lilac) {
            startActivity(Intent(this, SettingsActivity::class.java).putExtra("tab", "notifications"))
        })
        contentRoot.addView(header)

        contentRoot.addView(text(if (admin) "Ciao, $name! 👋" else "Ciao, $name! 🌟", 25f, ink, true))
        contentRoot.addView(text(
            if (admin) "La tua famiglia, tutto in un unico posto."
            else "Pronto per una nuova giornata piena di cose belle?",
            13f, muted, false
        ).apply { setPadding(0, dp(5), 0, dp(18)) })

        if (admin) buildParentContent(family) else buildChildContent()
        premiumRow?.let { contentRoot.addView(it) }
        contentRoot.addView(text(
            if (admin) "Piccoli gesti, grandi momenti insieme 💜"
            else "Ogni traguardo merita un sorriso! 🎉",
            11f, muted, false
        ).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, dp(5))
        })
    }

    private fun buildParentContent(family: String) {
        // A warm daily-family card, not a financial dashboard.
        val welcome = heroCard(
            intArrayOf(Color.parseColor("#3859A8"), Color.parseColor("#7049A5"))
        )
        welcome.addView(text("🏡  OGGI IN FAMIGLIA", 11f, Color.WHITE, true).apply { letterSpacing = 1f })
        welcome.addView(text(family, 20f, Color.WHITE, true).apply { setPadding(0, dp(8), 0, dp(4)) })
        welcome.addView(text("Organizza, accompagna e festeggia i progressi di tutti.", 12f, Color.WHITE, false))
        contentRoot.addView(welcome)

        section("Da dove vuoi iniziare?", "Tutto quello che ti serve, senza complicazioni")
        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = matchWrap().apply { bottomMargin = dp(11) }
        }
        row1.addView(bigTile("👨‍👩‍👧‍👦", "Famiglia", "Persone e profili", blue) {
            startActivity(Intent(this, FamilyActivity::class.java))
        }, tileParams())
        row1.addView(space(dp(11)))
        row1.addView(bigTile("🧩", "Attività", "Impegni e routine", mint) {
            startActivity(Intent(this, ActivitiesActivity::class.java))
        }, tileParams())
        contentRoot.addView(row1)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = matchWrap().apply { bottomMargin = dp(8) }
        }
        row2.addView(bigTile("🛡️", "Sicurezza", "Protezione e dispositivi", coral) {
            startActivity(Intent(this, ParentalControlActivity::class.java))
        }, tileParams())
        row2.addView(space(dp(11)))
        row2.addView(bigTile("🎁", "Premi", "Piccole grandi gioie", lilac) {
            startActivity(Intent(this, RewardsActivity::class.java))
        }, tileParams())
        contentRoot.addView(row2)

        val balance = slimBalanceCard("💜", "Portafoglio famiglia", yellow)
        balance.addView(actionText("Apri Bank  ›", yellow) {
            startActivity(Intent(this, AdminBankActivity::class.java))
        })
        contentRoot.addView(balance)

        val pending = simpleLink("✅", "Richieste da controllare", "Attività e conferme in attesa", yellow) {
            startActivity(Intent(this, ApprovalsActivity::class.java))
        }
        contentRoot.addView(pending)

        premiumRow = null
    }

    private fun buildChildContent() {
        val hero = heroCard(intArrayOf(Color.parseColor("#247F91"), Color.parseColor("#4656A8")))
        hero.addView(text("✨  IL TUO PICCOLO MONDO", 11f, Color.WHITE, true).apply { letterSpacing = 1f })
        hero.addView(text("Pronto a conquistare nuovi traguardi?", 19f, Color.WHITE, true).apply {
            setPadding(0, dp(8), 0, dp(5))
        })
        hero.addView(text("Completa le attività, divertiti e accumula premi!", 12f, Color.WHITE, false))
        contentRoot.addView(hero)

        section("Cosa vuoi fare oggi?", "Scegli una delle tue avventure")
        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = matchWrap().apply { bottomMargin = dp(11) }
        }
        row1.addView(bigTile("🚀", "Attività", "Le tue missioni", mint) {
            startActivity(Intent(this, ActivitiesActivity::class.java))
        }, tileParams())
        row1.addView(space(dp(11)))
        row1.addView(bigTile("🎁", "Premi", "Scegli una sorpresa", lilac) {
            startActivity(Intent(this, RewardsActivity::class.java))
        }, tileParams())
        contentRoot.addView(row1)

        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = matchWrap().apply { bottomMargin = dp(8) }
        }
        row2.addView(bigTile("🎯", "Obiettivi", "I tuoi sogni", yellow) {
            startActivity(Intent(this, GoalsActivity::class.java))
        }, tileParams())
        row2.addView(space(dp(11)))
        row2.addView(bigTile("🐷", "Portafoglio", "I tuoi MVC", blue) {
            startActivity(Intent(this, AccountsActivity::class.java))
        }, tileParams())
        contentRoot.addView(row2)

        val balance = slimBalanceCard("🪙", "Il tuo saldo", yellow)
        balance.addView(actionText("Vedi i movimenti  ›", yellow) {
            startActivity(Intent(this, MovementsActivity::class.java))
        })
        contentRoot.addView(balance)
        contentRoot.addView(simpleLink("📱", "Il mio dispositivo", "Informazioni sul dispositivo collegato", aqua) {
            startActivity(Intent(this, DeviceStatusActivity::class.java))
        })

        premiumRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        loadPremiumStatus()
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
                    if (response.ok && response.arr().length() > 0)
                        response.arr().getJSONObject(0).optInt("balance_cents", 0) else -1
                }
            } catch (_: Exception) { -1 }
            runOnUiThread {
                if (!isFinishing && ::balanceValue.isInitialized) {
                    balanceValue.text = if (value >= 0) SessionManager.fmtEuro(value) else "—"
                }
            }
        }
    }

    private fun loadPremiumStatus() {
        val box = premiumRow ?: return
        doAsync({ ApiClient.get(this, "/family/premium") }) { response ->
            if (!response.ok || isFinishing) return@doAsync
            val data = response.json()
            box.removeAllViews()
            box.addView(text(
                if (data.optBoolean("active", false))
                    "⭐ Piano ${data.optString("plan", "Premium")} attivo"
                else "⭐ Piano famiglia gratuito",
                11f, muted, false
            ).apply { gravity = Gravity.CENTER; setPadding(0, dp(12), 0, 0) })
        }
    }

    private fun heroCard(colors: IntArray) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
            cornerRadius = dp(23).toFloat()
        }
        setPadding(dp(19), dp(19), dp(19), dp(19))
        layoutParams = matchWrap().apply { bottomMargin = dp(8) }
    }

    private fun bigTile(
        emoji: String, title: String, subtitle: String, color: Int, onClick: () -> Unit
    ): CardView {
        val card = CardView(this).apply {
            radius = dp(20).toFloat()
            cardElevation = dp(4).toFloat()
            setCardBackgroundColor(Color.TRANSPARENT)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(tint(color, 0.18f), tint(color, 0.48f))
            ).apply {
                cornerRadius = dp(20).toFloat()
                setStroke(dp(1), Color.argb(95, Color.red(color), Color.green(color), Color.blue(color)))
            }
            setPadding(dp(8), dp(15), dp(8), dp(14))
        }
        inner.addView(text(emoji, 32f, Color.WHITE, false).apply { gravity = Gravity.CENTER })
        inner.addView(text(title, 15f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(7), 0, dp(3))
        })
        inner.addView(text(subtitle, 10f, Color.WHITE, false).apply { gravity = Gravity.CENTER })
        card.addView(inner)
        return card
    }

    private fun slimBalanceCard(emoji: String, title: String, color: Int): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(17).toFloat()
                setColor(Color.parseColor("#202944"))
                setStroke(dp(1), Color.argb(75, Color.red(color), Color.green(color), Color.blue(color)))
            }
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = matchWrap().apply { topMargin = dp(12); bottomMargin = dp(9) }
        }
        box.addView(text(emoji, 23f, Color.WHITE, false))
        val labels = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, dp(8), 0) }
        labels.addView(text(title, 12f, muted, false))
        balanceValue = text("…", 19f, ink, true)
        labels.addView(balanceValue)
        box.addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
        return box
    }

    private fun simpleLink(emoji: String, title: String, subtitle: String, color: Int, onClick: () -> Unit) =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(15).toFloat()
                setColor(Color.parseColor("#202944"))
            }
            setPadding(dp(13), dp(12), dp(13), dp(12))
            layoutParams = matchWrap().apply { bottomMargin = dp(8) }
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            addView(text(emoji, 22f, Color.WHITE, false))
            val labels = LinearLayout(this@HomeActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(11), 0, dp(5), 0)
            }
            labels.addView(text(title, 13f, ink, true))
            labels.addView(text(subtitle, 10f, muted, false).apply { setPadding(0, dp(3), 0, 0) })
            addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
            addView(text("›", 23f, color, false))
        }

    private fun section(title: String, subtitle: String) {
        contentRoot.addView(text(title, 18f, ink, true).apply { setPadding(0, dp(17), 0, dp(3)) })
        contentRoot.addView(text(subtitle, 11f, muted, false).apply { setPadding(0, 0, 0, dp(12)) })
    }

    private fun actionText(value: String, color: Int, onClick: () -> Unit) = TextView(this).apply {
        text = value
        textSize = 11f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(color)
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(8), dp(8), 0, dp(8))
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun circleButton(value: String, color: Int, onClick: () -> Unit) = TextView(this).apply {
        text = value
        textSize = 18f
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor("#26304B"))
            setStroke(dp(1), Color.argb(100, Color.red(color), Color.green(color), Color.blue(color)))
        }
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun text(value: String, size: Float, color: Int, bold: Boolean) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif", Typeface.BOLD)
    }

    private fun tileParams() = LinearLayout.LayoutParams(0, dp(145), 1f)
    private fun space(width: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(width, 1) }
    private fun matchWrap() = LinearLayout.LayoutParams(-1, -2)

    private fun tint(color: Int, amount: Float): Int {
        val r = (Color.red(color) + (255 - Color.red(color)) * amount).toInt()
        val g = (Color.green(color) + (255 - Color.green(color)) * amount).toInt()
        val b = (Color.blue(color) + (255 - Color.blue(color)) * amount).toInt()
        return Color.rgb(r, g, b)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    protected fun doAsync(work: () -> ApiClient.ApiResult, then: (ApiClient.ApiResult) -> Unit) {
        thread {
            val result = try { work() } catch (e: Exception) {
                ApiClient.ApiResult(false, 0, e.message ?: "Errore")
            }
            runOnUiThread { then(result) }
        }
    }
}
