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
    private var chatBadge: TextView? = null
    private var chatSubtitle: TextView? = null

    // Shared pastel visual language for both parent and child editions.
    private val page = Color.parseColor("#F7F0FF")
    private val ink = Color.parseColor("#303047")
    private val muted = Color.parseColor("#77758B")
    private val mint = Color.parseColor("#43A653")
    private val blue = Color.parseColor("#16BDE0")
    private val coral = Color.parseColor("#FF8A00")
    private val yellow = Color.parseColor("#FFD45A")
    private val lilac = Color.parseColor("#A322B8")
    private val aqua = Color.parseColor("#55C6C5")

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
        refreshChatUnread()
        requestStartupPermissionsIfNeeded()
    }

    override fun onResume() {
        super.onResume()
        if (SessionManager.isLoggedIn(this) && ::balanceValue.isInitialized) {
            refreshBalance()
            refreshChatUnread()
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
        brand.addView(text("INSIEME, OGNI GIORNO", 9f, muted, true).apply { letterSpacing = 1.1f })
        header.addView(brand, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(circleButton("🔔", lilac) {
            startActivity(Intent(this, SettingsActivity::class.java).putExtra("tab", "notifications"))
        })
        header.addView(circleButton("📋", blue) {
            startActivity(Intent(this, AppLogActivity::class.java))
        }.apply {
            contentDescription = "Log applicazione"
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { leftMargin = dp(8) }
        })
        contentRoot.addView(header)

        contentRoot.addView(text(if (admin) "Ciao, $name! 👋" else "Ciao, $name! 🌟", 27f, ink, true))
        contentRoot.addView(text(
            if (admin) "La tua famiglia, tutto in un unico posto."
            else "Pronto per una nuova giornata piena di cose belle?",
            13f, muted, false
        ).apply { setPadding(0, dp(5), 0, dp(18)) })

        if (admin) buildParentContent(family) else buildChildContent()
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
        // Same card hierarchy as Kids; only the labels and destinations differ by role.
        val balance = slimBalanceCard("⭐", "Portafoglio famiglia", yellow)
        balance.addView(actionText("Apri  ›", lilac) {
            startActivity(Intent(this, AdminBankActivity::class.java))
        })
        contentRoot.addView(balance)
        contentRoot.addView(chatTile(true))
        contentRoot.addView(logTile())
        if (BuildConfig.AMBIENT_TEXT_TEST) {
            contentRoot.addView(wideTile("📝", "Testo ambientale (test)", "Trascrizioni testuali per figlio/data", blue) {
                startActivity(Intent(this, AmbientTextActivity::class.java))
            })
        }

        section("La tua famiglia", family)
        contentRoot.addView(wideTile("👨‍👩‍👧‍👦", "Famiglia", "Persone e profili", blue) {
            startActivity(Intent(this, FamilyActivity::class.java))
        })
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = matchWrap().apply { topMargin = dp(12); bottomMargin = dp(12) }
        }
        row.addView(bigTile("🧩", "Attività", "Impegni e routine", mint) {
            startActivity(Intent(this, ActivitiesActivity::class.java))
        }, tileParams())
        row.addView(space(dp(12)))
        row.addView(bigTile("🛡️", "Sicurezza", "Protezione", coral) {
            startActivity(Intent(this, ParentalControlActivity::class.java))
        }, tileParams())
        contentRoot.addView(row)
        contentRoot.addView(wideTile("✅", "Richieste", "Controlla e approva", lilac) {
            startActivity(Intent(this, ApprovalsActivity::class.java))
        })
        contentRoot.addView(wideTile("🛍️", "Shop", "Scopri prodotti e offerte per la famiglia", aqua) {
            startActivity(Intent(this, CommercialActivity::class.java))
        })
        premiumRow = null
    }

    private fun buildChildContent() {
        val balance = slimBalanceCard("⭐", "Le tue stelle", yellow)
        balance.addView(actionText("Movimenti  ›", lilac) {
            startActivity(Intent(this, MovementsActivity::class.java))
        })
        contentRoot.addView(balance)
        contentRoot.addView(chatTile(false))
        contentRoot.addView(logTile())
        if (BuildConfig.AMBIENT_TEXT_TEST) {
            contentRoot.addView(wideTile("📝", "Testo ambientale (test)", "Trascrizioni testuali per figlio/data", blue) {
                startActivity(Intent(this, AmbientTextActivity::class.java))
            })
        }

        section("Cosa vuoi fare oggi?", "Ogni piccolo passo è un grande traguardo!")
        contentRoot.addView(wideTile("🚀", "Attività", "Completa le missioni e guadagna MVC!", blue) {
            startActivity(Intent(this, ActivitiesActivity::class.java))
        })
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = matchWrap().apply { topMargin = dp(12); bottomMargin = dp(12) }
        }
        row.addView(bigTile("🎯", "Obiettivi", "I tuoi sogni", mint) {
            startActivity(Intent(this, GoalsActivity::class.java))
        }, tileParams())
        row.addView(space(dp(12)))
        row.addView(bigTile("🎁", "Premi", "Scegli una sorpresa", coral) {
            startActivity(Intent(this, RewardsActivity::class.java))
        }, tileParams())
        contentRoot.addView(row)
        contentRoot.addView(wideTile("🐷", "Portafoglio", "I tuoi MVC e i tuoi risparmi", lilac) {
            startActivity(Intent(this, AccountsActivity::class.java))
        })
        premiumRow = null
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

    private fun logTile(): LinearLayout = wideTile(
        "📋", "Log applicazione", "Eventi e diagnostica · copia o condividi", blue
    ) {
        startActivity(Intent(this, AppLogActivity::class.java))
    }

    private fun requestStartupPermissionsIfNeeded() {
        val prefs = getSharedPreferences("myfamilybank_prefs", MODE_PRIVATE)
        if (prefs.getBoolean("startup_perms_asked_v1", false)) return
        val needed = mutableListOf<String>()
        fun need(p: String) {
            if (androidx.core.content.ContextCompat.checkSelfPermission(this, p) != android.content.pm.PackageManager.PERMISSION_GRANTED) needed.add(p)
        }
        need(android.Manifest.permission.RECORD_AUDIO)
        need(android.Manifest.permission.CAMERA)
        if (android.os.Build.VERSION.SDK_INT >= 33) need(android.Manifest.permission.POST_NOTIFICATIONS)
        if (needed.isEmpty()) {
            prefs.edit().putBoolean("startup_perms_asked_v1", true).apply()
            return
        }
        prefs.edit().putBoolean("startup_perms_asked_v1", true).apply()
        androidx.core.app.ActivityCompat.requestPermissions(this, needed.toTypedArray(), 9101)
    }

    private fun chatTile(admin: Boolean): LinearLayout {
        val tile = wideTile("💬", if (admin) "Messaggi" else "Chat",
            "Scrivi alla tua famiglia", lilac) {
            startActivity(Intent(this, ChatActivity::class.java))
        }
        val labels = tile.getChildAt(0) as LinearLayout
        chatSubtitle = labels.getChildAt(1) as TextView
        chatBadge = TextView(this).apply {
            text = "0"
            textSize = 12f
            setTextColor(lilac)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.WHITE)
            }
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28)).apply { rightMargin = dp(6) }
            visibility = View.GONE
        }
        tile.addView(chatBadge, 1)
        return tile
    }

    private fun refreshChatUnread() {
        doAsync({
            val ready = ChatApi.ensure(this)
            if (!ready.ok) ready else ChatApi.unread(this)
        }) { result ->
            if (!result.ok || isFinishing) return@doAsync
            val total = result.json().optInt("total", 0)
            chatSubtitle?.text = if (total > 0) "$total non letti · tocca per aprire la chat"
            else "Scrivi alla tua famiglia"
            chatBadge?.visibility = if (total > 0) View.VISIBLE else View.GONE
            chatBadge?.text = total.toString()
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

    private fun wideTile(
        emoji: String, title: String, subtitle: String, color: Int, onClick: () -> Unit
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(tint(color, 0.02f), tint(color, 0.12f))
        ).apply { cornerRadius = dp(25).toFloat() }
        setPadding(dp(19), dp(18), dp(18), dp(18))
        layoutParams = matchWrap()
        minimumHeight = dp(126)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }

        val labels = LinearLayout(this@HomeActivity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        labels.addView(text(title, 23f, Color.WHITE, true))
        labels.addView(text(subtitle, 13f, Color.WHITE, false).apply {
            setPadding(0, dp(7), 0, 0)
        })
        addView(labels, LinearLayout.LayoutParams(0, -2, 1f))
        addView(text(emoji, 48f, Color.WHITE, false).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), 0, 0, 0)
        })
    }

    private fun bigTile(
        emoji: String, title: String, subtitle: String, color: Int, onClick: () -> Unit
    ): CardView {
        val card = CardView(this).apply {
            radius = dp(23).toFloat()
            cardElevation = dp(5).toFloat()
            setCardBackgroundColor(color)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(tint(color, 0.02f), tint(color, 0.02f))
            ).apply { cornerRadius = dp(23).toFloat() }
            setPadding(dp(9), dp(17), dp(9), dp(16))
        }
        inner.addView(text(emoji, 35f, Color.WHITE, false).apply { gravity = Gravity.CENTER })
        inner.addView(text(title, 16f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(9), 0, dp(4))
        })
        inner.addView(text(subtitle, 11f, Color.WHITE, false).apply { gravity = Gravity.CENTER })
        card.addView(inner)
        return card
    }

    private fun slimBalanceCard(emoji: String, title: String, color: Int): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(25).toFloat()
                setColor(Color.WHITE)
            }
            elevation = dp(4).toFloat()
            setPadding(dp(18), dp(17), dp(15), dp(17))
            layoutParams = matchWrap().apply { bottomMargin = dp(17) }
        }
        box.addView(text(emoji, 34f, ink, false))
        val labels = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(8), 0)
        }
        labels.addView(text(title, 14f, ink, true))
        balanceValue = text("…", 25f, Color.parseColor("#3E9B62"), true)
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
        contentRoot.addView(text(title, 20f, ink, true).apply { setPadding(0, dp(2), 0, dp(4)) })
        contentRoot.addView(text(subtitle, 12f, muted, false).apply { setPadding(0, 0, 0, dp(13)) })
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
            setColor(Color.WHITE)
            setStroke(dp(1), Color.argb(110, Color.red(color), Color.green(color), Color.blue(color)))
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

}
