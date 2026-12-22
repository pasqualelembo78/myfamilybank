package com.intelligame.bank

import android.graphics.Color
import android.os.Bundle
import android.widget.*
import org.json.JSONObject

/**
 * Schermata kid per riscattare un buono regalo tramite codice.
 */
class GiftCardRedeemActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        if (SessionManager.isAdmin()) { finish(); return }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.title(this, "Riscatta buono regalo", "🎟️"))
        root.addView(UiKit.subtitle(this, "Inserisci il codice del buono regalo assegnato dal genitore."))
        val codeInput = EditText(this).apply { hint = "Codice (es. GIFT-ABC-123)" }
        root.addView(codeInput)
        root.addView(UiKit.button(this, "🎟️ Riscatta buono", "#43A653") {
            val code = codeInput.text.toString().trim()
            if (code.isEmpty()) { toast("Inserisci il codice") } else doAsync({
                ApiClient.postJson(this, "/gift-cards/redeem", JSONObject().put("code", code))
            }) { r ->
                if (!r.ok) { toast(r.message()); return@doAsync }
                codeInput.setText("")
                toast("Buono regalo riscattato")
            }
        })
        setContentView(UiKit.scroll(this, root))
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
