package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class SplashActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.install(this)
        SessionManager.init(this)
        // AdMob: inizializzazione SDK una sola volta, tracciata in AppLog
        AdMobManager.ensureInitialized(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor(UiKit.BG))
        }
        root.addView(TextView(this).apply { text = "🏦"; textSize = 72f; gravity = Gravity.CENTER })
        root.addView(TextView(this).apply {
            text = "MYFAMILYBANK"; textSize = 26f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = if (SessionManager.isAdmin()) "Area amministrazione" else "La banca della tua famiglia"
            textSize = 12f; setTextColor(Color.parseColor(UiKit.ACCENT)); gravity = Gravity.CENTER
        })
        setContentView(root)

        Handler(Looper.getMainLooper()).postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            val next = when {
                !SessionManager.isLoggedIn(this) -> LoginActivity::class.java
                !SessionManager.isAdmin() && !CallConsentStore.isSetupDone(this) -> CallConsentActivity::class.java
                else -> HomeActivity::class.java
            }
            startActivity(Intent(this, next))
            finish()
        }, 700)
    }
}
