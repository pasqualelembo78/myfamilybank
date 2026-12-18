package com.intelligame.bank

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

class AppLogActivity : BaseNavActivity() {
    override fun activeTab(): String = "Altro"

    private var logView: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        AppLog.i("UI", "Aperto log app")

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.title(this, "Log app", "📄"))
        root.addView(UiKit.subtitle(this, "Registro errori ed eventi locali (solo su questo dispositivo)."))

        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(action("Aggiorna", "#1565C0") { refresh() })
        actions.addView(action("Copia", "#455A64") { copyLog() })
        actions.addView(action("Condividi", "#2E7D32") { shareLog() })
        actions.addView(action("Svuota", "#C62828") { clearLog() })
        root.addView(actions)

        logView = TextView(this).apply {
            text = ""
            textSize = 11f
            setTextColor(Color.parseColor("#D7D0E8"))
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setBackgroundColor(Color.parseColor("#120B22"))
        }
        root.addView(UiKit.card(this, logView!!))

        setContentView(UiKit.scroll(this, root))
        refresh()
    }

    override fun onResume() {
        super.onResume()
        if (SessionManager.isLoggedIn(this)) refresh()
    }

    private fun refresh() {
        val text = AppLog.read(this)
        logView?.text = text
    }

    private fun copyLog() {
        val text = AppLog.read(this)
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("MyFamilyBank log", text))
        Toast.makeText(this, "Log copiato", Toast.LENGTH_SHORT).show()
    }

    private fun shareLog() {
        val text = AppLog.read(this)
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "MyFamilyBank app log")
            putExtra(Intent.EXTRA_TEXT, text.take(120000))
        }
        startActivity(Intent.createChooser(i, "Condividi log"))
    }

    private fun clearLog() {
        AppLog.clear(this)
        refresh()
        Toast.makeText(this, "Log svuotato", Toast.LENGTH_SHORT).show()
    }

    private fun action(label: String, color: String, onClick: () -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) }
            val b = UiKit.button(this@AppLogActivity, label, color, onClick)
            b.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            addView(b)
        }
    }
}
