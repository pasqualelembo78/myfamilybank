package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.cardview.widget.CardView
import org.json.JSONObject
import kotlin.concurrent.thread

class HomeActivity : BaseNavActivity() {

    override fun activeTab() = "Home"
    private var balanceCents = 0
    private var pendingApprovals = 0
    private lateinit var balanceChip: TextView
    private lateinit var contentRoot: LinearLayout
    private var premiumRow: LinearLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return

        val scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor(UiKit.BG)) }
        contentRoot = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(8), dp(14), dp(16))
        }
        scroll.addView(contentRoot)
        setContentView(scroll)
        buildUi()
        refresh()
    }

    override fun onResume() { super.onResume(); if (SessionManager.isLoggedIn(this)) { refresh(); if (!SessionManager.isAdmin()) loadPremiumStatus() } }

    private fun buildUi() {
        contentRoot.removeAllViews()
        val admin = SessionManager.isAdmin()
        val owner = SessionManager.userName(this).ifBlank { "Famiglia" }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = dp(8) }
        }
        header.addView(resourceChip("👤", owner, UiKit.ACCENT))
        header.addView(spacer())
        balanceChip = chipValue("💶", "…", UiKit.GREEN)
        header.addView(balanceChip.parent as View)
        header.addView(spacer())
        header.addView(resourceChip(if (admin) "🛡️" else "🏠", if (admin) "Admin" else "User", if (admin) "#FFD700" else "#00BCD4"))
        contentRoot.addView(header)

        contentRoot.addView(TextView(this).apply {
            text = if (admin) "📢  MyFamilyBank Admin · supervisione famiglia"
                   else "📢  MyFamilyBank · La banca virtuale della famiglia"
            textSize = 11f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.parseColor("#3F51B5"), Color.parseColor("#00BCD4"))).apply { cornerRadius = dp(8).toFloat() }
            setPadding(dp(12), dp(8), dp(12), dp(8))
            layoutParams = LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = dp(12) }
        })

        // Profile card (keeps original Home structure)
        val avatarCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(dp(16), dp(16), dp(16), dp(16))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#1A0A33"), Color.parseColor("#0D0620"))).apply { cornerRadius = dp(16).toFloat() }
            layoutParams = LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = dp(12) }
            isClickable = true; isFocusable = true
            setOnClickListener { startActivity(Intent(this@HomeActivity, SettingsActivity::class.java)) }
        }
        avatarCard.addView(TextView(this).apply { text = if (admin) "🛡️" else "👤"; textSize = 64f; gravity = Gravity.CENTER })
        avatarCard.addView(TextView(this).apply {
            text = owner; textSize = 20f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
        })
        avatarCard.addView(TextView(this).apply {
            text = SessionManager.familyName(this@HomeActivity).ifBlank { if (admin) "Amministratore" else "Conto famiglia" }
            textSize = 12f; setTextColor(Color.parseColor(UiKit.ACCENT)); gravity = Gravity.CENTER
        })
        contentRoot.addView(avatarCard)

        // Stato abbonamento Premium (solo l'app User)
        if (!admin) {
            premiumRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            contentRoot.addView(premiumRow)
        }

        // 2x2 grid (keeps original structure)
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = dp(10) } }
        val row1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = dp(8) } }
        if (admin) {
            row1.addView(homeTile("👥", "FIGLI", "Profili e conti", "#3F51B5", "#1A237E") { startActivity(Intent(this, FamilyActivity::class.java)) })
            row1.addView(spacerH(dp(8)))
            row1.addView(homeTile("✅", "APPROVAZIONI", "Richieste in attesa", "#D32F2F", "#B71C1C") { startActivity(Intent(this, ApprovalsActivity::class.java)) })
        } else {
            row1.addView(homeTile("💳", "PORTAFOGLIO", "Saldo e movimenti", "#3F51B5", "#1A237E") { startActivity(Intent(this, AccountsActivity::class.java)) })
            row1.addView(spacerH(dp(8)))
            row1.addView(homeTile("🧹", "ATTIVITÀ", "Cosa puoi fare", "#00897B", "#004D40") { openWithInterstitial(Intent(this, ActivitiesActivity::class.java)) })
        }
        grid.addView(row1)
        val row2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        if (admin) {
            row2.addView(homeTile("🧹", "ATTIVITÀ", "Crea e assegna", "#00897B", "#004D40") { openWithInterstitial(Intent(this, ActivitiesActivity::class.java)) })
            row2.addView(spacerH(dp(8)))
            row2.addView(homeTile("🎁", "PREMI", "Catalogo famiglia", "#6A1B9A", "#4A148C") { openWithInterstitial(Intent(this, RewardsActivity::class.java)) })
        } else {
            row2.addView(homeTile("🎁", "PREMI", "Richiedi un premio", "#6A1B9A", "#4A148C") { openWithInterstitial(Intent(this, RewardsActivity::class.java)) })
            row2.addView(spacerH(dp(8)))
            row2.addView(homeTile("🎯", "OBIETTIVI", "Risparmio", "#F57C00", "#E65100") { openWithInterstitial(Intent(this, GoalsActivity::class.java)) })
        }
        grid.addView(row2)
        contentRoot.addView(grid)

        // Quick row
        val quickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = dp(8) } }
        if (admin) {
            quickRow.addView(quickChip("💰", "Accredita", "#00C853") { startActivity(Intent(this, FamilyActivity::class.java).putExtra("action", "credit")) })
            quickRow.addView(spacerH(dp(6)))
            quickRow.addView(quickChip("⚠️", "Penalità", "#D32F2F") { startActivity(Intent(this, FamilyActivity::class.java).putExtra("action", "penalty")) })
            quickRow.addView(spacerH(dp(6)))
            quickRow.addView(quickChip("📈", "Storico", "#7E57C2") { startActivity(Intent(this, MovementsActivity::class.java)) })
            quickRow.addView(spacerH(dp(6)))
            quickRow.addView(quickChip("🎯", "Obiettivi", "#F57C00") { openWithInterstitial(Intent(this, GoalsActivity::class.java)) })
        } else {
            quickRow.addView(quickChip("📋", "Richieste", "#00BCD4") { startActivity(Intent(this, ApprovalsActivity::class.java)) })
            quickRow.addView(spacerH(dp(6)))
            quickRow.addView(quickChip("📈", "Storico", "#7E57C2") { startActivity(Intent(this, MovementsActivity::class.java)) })
            quickRow.addView(spacerH(dp(6)))
            quickRow.addView(quickChip("🔔", "Notifiche", "#FFD700") { startActivity(Intent(this, SettingsActivity::class.java).putExtra("tab", "notifications")) })
            quickRow.addView(spacerH(dp(6)))
            quickRow.addView(quickChip("❓", "Aiuto", "#00BCD4") { startActivity(Intent(this, HelpActivity::class.java)) })
        }
        contentRoot.addView(quickRow)

        val quickRow2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = dp(8) } }
        quickRow2.addView(quickChip("⚙️", "Impost.", "#666666") { startActivity(Intent(this, SettingsActivity::class.java)) })
        quickRow2.addView(spacerH(dp(6)))
        quickRow2.addView(quickChip("👥", "Famiglia", "#3F51B5") { startActivity(Intent(this, FamilyActivity::class.java)) })
        quickRow2.addView(spacerH(dp(6)))
        quickRow2.addView(quickChip(if (admin) "🛡️" else "📱", if (admin) "Controllo" else "Dispositivo", "#6A1B9A") {
            startActivity(Intent(this, if (admin) ParentalControlActivity::class.java else DeviceStatusActivity::class.java))
        })
        quickRow2.addView(spacerH(dp(6)))
        quickRow2.addView(quickChip("🪙", "MVC", "#FFD700") { startActivity(Intent(this, MvcInfoActivity::class.java)) })
        contentRoot.addView(quickRow2)

        val quickRow3 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(-1, -2).also { it.bottomMargin = dp(8) } }
        quickRow3.addView(quickChip("📄", "Log app", "#455A64") { startActivity(Intent(this, AppLogActivity::class.java)) })
        quickRow3.addView(spacerH(dp(6)))
        quickRow3.addView(spacer()); quickRow3.addView(spacer()); quickRow3.addView(spacer())
        contentRoot.addView(quickRow3)
    }

    private fun refresh() {
        val admin = SessionManager.isAdmin()
        thread {
            val bal = try {
                if (admin) {
                    val r = ApiClient.get(this, "/admin/stats")
                    if (r.ok) r.json().optInt("total_balance_cents", 0) else -1
                } else {
                    val r = ApiClient.get(this, "/wallets")
                    if (r.ok && r.arr().length() > 0) r.arr().getJSONObject(0).optInt("balance_cents", 0) else -1
                }
            } catch (_: Exception) { -1 }
            runOnUiThread {
                if (bal >= 0) {
                    balanceCents = bal
                    balanceChip.text = SessionManager.fmtAmount(bal)
                } else {
                    balanceChip.text = "offline"
                }
            }
        }
    }

    private fun loadPremiumStatus() {
        val box = premiumRow ?: return
        doAsync({ ApiClient.get(this, "/family/premium") }) { r ->
            box.removeAllViews()
            if (!r.ok) return@doAsync
            val o = r.json()
            if (o.optBoolean("active", false)) {
                box.addView(UiKit.row(this, "👑 Abbonamento Premium", "${o.optString("plan", "")} attivo"))
            } else {
                box.addView(UiKit.row(this, "👑 Abbonamento Premium", "Piano gratuito"))
            }
        }
    }

    private fun openWithInterstitial(intent: Intent) {
        // Interstitial solo in un passaggio naturale di navigazione.
        AdMobManager.showInterstitial(this, this) { startActivity(intent) }
    }

    // --- UI helpers (kept from original Home style) ---
    private fun homeTile(emoji: String, title: String, subtitle: String, c1: String, c2: String, onClick: () -> Unit): CardView {
        val card = CardView(this).apply { radius = dp(14).toFloat(); cardElevation = dp(4).toFloat(); layoutParams = LinearLayout.LayoutParams(0, dp(110), 1f) }
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Color.parseColor(c1), Color.parseColor(c2)))
            setPadding(dp(10), dp(12), dp(10), dp(12)); isClickable = true; isFocusable = true; setOnClickListener { onClick() }
        }
        inner.addView(TextView(this).apply { text = emoji; textSize = 28f; gravity = Gravity.CENTER })
        inner.addView(TextView(this).apply { text = title; textSize = 12f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; typeface = Typeface.create("sans-serif-black", Typeface.BOLD) })
        inner.addView(TextView(this).apply { text = subtitle; textSize = 10f; setTextColor(Color.argb(180,255,255,255)); gravity = Gravity.CENTER })
        card.addView(inner); return card
    }
    private fun quickChip(emoji: String, label: String, colorHex: String, onClick: () -> Unit): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
        background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Color.parseColor(colorHex)) }
        setPadding(dp(4), dp(10), dp(4), dp(10)); layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        isClickable = true; isFocusable = true; setOnClickListener { onClick() }
        addView(TextView(this@HomeActivity).apply { text = emoji; textSize = 18f; gravity = Gravity.CENTER })
        addView(TextView(this@HomeActivity).apply { text = label; textSize = 10f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD })
    }
    private fun resourceChip(emoji: String, value: String, colorHex: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(Color.parseColor("#1A1030")); setStroke(dp(1), Color.parseColor(colorHex + "44")) }
        setPadding(dp(8), dp(4), dp(10), dp(4))
        addView(TextView(this@HomeActivity).apply { text = emoji; textSize = 12f })
        addView(TextView(this@HomeActivity).apply { text = value; textSize = 11f; setTextColor(Color.parseColor(colorHex)); typeface = Typeface.DEFAULT_BOLD; setPadding(dp(4),0,0,0); tag = "val" })
    }
    private fun chipValue(emoji: String, value: String, colorHex: String): TextView {
        val wrap = resourceChip(emoji, value, colorHex)
        return wrap.getChildAt(1) as TextView
    }
    private fun spacer() = View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) }
    private fun spacerH(w: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(w, 1) }
}
