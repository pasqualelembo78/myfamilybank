package com.intelligame.bank

import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.concurrent.thread

class MvcInfoActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.title(this, "MVC / Mevacoin", "🪙"))
        root.addView(UiKit.subtitle(this, "La moneta virtuale di MyFamilyBank"))

        val info = UiKit.card(this)
        info.addView(TextView(this).apply {
            text = "Cos'è MVC?\nMVC (Mevacoin) è la moneta virtuale usata nel gioco/famiglia. I bambini guadagnano MVC completando attività e possono spenderli per premi o obiettivi."
            textSize = 14f; setTextColor(Color.parseColor("#303047"))
        })
        info.addView(TextView(this).apply {
            text = "\nValore di riferimento\n1 EUR = 100 MVC\n(1 MVC = 0,01 EUR)"
            textSize = 14f; setTextColor(Color.parseColor("#A87926"))
        })
        info.addView(TextView(this).apply {
            text = "\nEsempio: 80 MVC = 0,80 EUR. Sembra tanto, ma è una piccola ricompensa reale!"
            textSize = 12f; setTextColor(Color.parseColor(UiKit.TEXT_DIM))
        })
        root.addView(info)

        root.addView(UiKit.section(this, "Convertitore"))
        val conv = UiKit.card(this)
        val mvcInput = EditText(this).apply {
            hint = "MVC (es. 100)"; inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText("100")
        }
        val result = TextView(this).apply {
            text = "100 MVC = 1,00 EUR"; textSize = 18f; setTextColor(Color.parseColor("#43A653"))
            setPadding(0, dp(8), 0, 0)
        }
        mvcInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val v = s?.toString()?.replace(",", ".")?.toDoubleOrNull()
                result.text = if (v == null) "Inserisci un valore in MVC" else String.format(Locale.ITALY, "%.0f MVC = %.2f EUR", v, v / 100.0)
            }
        })
        conv.addView(TextView(this).apply { text = "Inserisci MVC per vedere l'equivalente in EUR:"; textSize = 12f; setTextColor(Color.parseColor(UiKit.TEXT_DIM)) })
        conv.addView(mvcInput)
        conv.addView(result)
        root.addView(conv)

        val adminBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(adminBox)

        setContentView(UiKit.scroll(this, root))

        thread {
            val r = ApiClient.get(this, "/mvc/info")
            runOnUiThread {
                if (!r.ok) return@runOnUiThread
                val j = r.json()
                if (SessionManager.isAdmin()) {
                    adminBox.addView(UiKit.section(this, "Budget admin (test)"))
                    val c = UiKit.card(this,
                        UiKit.row(this, "Saldo MVC admin", j.optString("admin_balance_mvc", "-") + " (EUR: " + j.optString("admin_balance_eur", "-") + ")"),
                        UiKit.row(this, "Parental Control", if (j.optBoolean("parental_control_unlocked", false)) "✅ Sbloccato" else "🔒 Bloccato (100 MVC)")
                    )
                    c.addView(TextView(this).apply {
                        text = "In questa versione di test l'admin riceve 100 MVC iniziali per sbloccare funzioni premium (es. Parental Control). In futuro il budget potrà partire da 0."
                        textSize = 12f; setTextColor(Color.parseColor(UiKit.TEXT_DIM)); setPadding(0, dp(8), 0, 0)
                    })
                    adminBox.addView(c)
                    adminBox.addView(UiKit.section(this, "Limite giornaliero attività"))
                    val limCard = UiKit.card(this,
                        UiKit.row(this, "Limite giornaliero", j.optInt("daily_limit_mvc", 0).toString() + " MVC (" + j.optString("daily_earning_limit_eur", "-") + " EUR)"),
                        UiKit.row(this, "Limite in EUR", j.optString("daily_earning_limit_eur", "-"))
                    )
                    adminBox.addView(limCard)
                }
            }
        }
    }
}
