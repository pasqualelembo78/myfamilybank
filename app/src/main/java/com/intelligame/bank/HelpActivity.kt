package com.intelligame.bank

import android.os.Bundle
import android.widget.LinearLayout

class HelpActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return

        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(UiKit.topBar(this, "Aiuto", { onBackPressedDispatcher.onBackPressed() }))
        body.addView(UiKit.title(this, "Aiuto", "❓"))
        body.addView(UiKit.subtitle(this, "Guida rapida a MyFamilyBank"))

        val admin = SessionManager.isAdmin()
        body.addView(UiKit.section(this, "Come funziona"))
        if (admin) {
            body.addView(UiKit.card(this,
                UiKit.row(this, "1", "Crea i profili figlio in Famiglia"),
                UiKit.row(this, "2", "Accredita denaro o applica penalità"),
                UiKit.row(this, "3", "Crea attività e assegna ai figli"),
                UiKit.row(this, "4", "Approva richieste e foto"),
                UiKit.row(this, "5", "Crea premi e approva riscatti")
            ))
        } else {
            body.addView(UiKit.card(this,
                UiKit.row(this, "1", "Controlla il tuo portafoglio"),
                UiKit.row(this, "2", "Scegli un'attività e invia richiesta"),
                UiKit.row(this, "3", "Allega foto (facoltativa)"),
                UiKit.row(this, "4", "Attendi approvazione admin"),
                UiKit.row(this, "5", "Richiedi premi e segui obiettivi")
            ))
        }
        body.addView(UiKit.section(this, "Sicurezza"))
        body.addView(UiKit.card(this,
            UiKit.row(this, "Dati", "Ogni famiglia è isolata"),
            UiKit.row(this, "Saldo", "Calcolato dal registro transazioni"),
            UiKit.row(this, "Password/PIN", "Mai salvati in chiaro sul server")
        ))
        setContentView(UiKit.scroll(this, body))
    }
}
