package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.widget.*

/**
 * Shop genitori (solo Admin/Genitore): catalogo nativo di prodotti consigliati
 * per sicurezza famiglia/parental control. I link aprono Amazon.it con il tag
 * affiliato MyFamilyBank, così ogni acquisto genera una commissione.
 *
 * Nota: la sezione è volutamente visibile SOLO all'admin (controllo in onCreate
 * e voce menu rimossa per l'utente/bambino).
 */
class CommercialActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"

    private data class Product(
        val name: String,
        val category: String,
        val priceLabel: String,
        val why: String,
        val emoji: String,
        val amazonQuery: String
    )

    private val affiliateTag = "myfamilybank-21"

    private val products = listOf(
        Product(
            name = "Smartwatch GPS per bambini con SOS",
            category = "Localizzazione",
            priceLabel = "Vedi prezzo su Amazon",
            why = "Chiamate, posizione GPS e tasto SOS: utile insieme alle regole di sicurezza della famiglia.",
            emoji = "⌚",
            amazonQuery = "smartwatch GPS bambini chiamate SOS"
        ),
        Product(
            name = "Localizzatore GPS tascabile per bambino",
            category = "Localizzazione",
            priceLabel = "Vedi prezzo su Amazon",
            why = "Da mettere nello zaino per sapere dov'è in caso di necessità.",
            emoji = "📍",
            amazonQuery = "localizzatore GPS bambino zaino"
        ),
        Product(
            name = "Tablet Amazon Fire HD Kids",
            category = "Tempo schermo",
            priceLabel = "Vedi prezzo su Amazon",
            why = "Tablet per bambini con controllo parentale, profili e limiti di tempo già integrati.",
            emoji = "📱",
            amazonQuery = "Amazon Fire HD Kids tablet bambini controllo parentale"
        ),
        Product(
            name = "Router Wi-Fi con parental control",
            category = "Sicurezza online",
            priceLabel = "Vedi prezzo su Amazon",
            why = "Filtra siti, mette in pausa Internet e gestisce i tempi di connessione di tutta la casa.",
            emoji = "📶",
            amazonQuery = "router WiFi parental control TP-Link HomeShield"
        ),
        Product(
            name = "Sistema Wi-Fi Mesh con controllo famiglia",
            category = "Sicurezza online",
            priceLabel = "Vedi prezzo su Amazon",
            why = "Copertura stabile in tutta la casa e profili con filtri/pausa per ogni dispositivo.",
            emoji = "🛜",
            amazonQuery = "WiFi mesh parental control famiglia"
        ),
        Product(
            name = "Cuffie per bambini con limite volume 85 dB",
            category = "Protezione bambini",
            priceLabel = "Vedi prezzo su Amazon",
            why = "Proteggono l'udito dei più piccoli limitando automaticamente il volume massimo.",
            emoji = "🎧",
            amazonQuery = "cuffie bambini limite volume 85dB"
        ),
        Product(
            name = "Smart tracker per zaino e oggetti",
            category = "Sicurezza",
            priceLabel = "Vedi prezzo su Amazon",
            why = "Utile per ritrovare zaino, chiavi o oggetti importanti dei ragazzi.",
            emoji = "🎒",
            amazonQuery = "smart tracker bluetooth zaino bambini"
        ),
        Product(
            name = "Guida per genitori: educazione digitale",
            category = "Guida genitori",
            priceLabel = "Vedi prezzo su Amazon",
            why = "Consigli pratici su smartphone, social e regole in famiglia: perfetto con MyFamilyBank.",
            emoji = "📚",
            amazonQuery = "libro educazione digitale genitori bambini smartphone"
        ),
        Product(
            name = "Cover antiurto per tablet bambini",
            category = "Protezione dispositivi",
            priceLabel = "Vedi prezzo su Amazon",
            why = "Protegge il tablet da cadute e urti durante l'uso quotidiano.",
            emoji = "🛡️",
            amazonQuery = "cover antiurto tablet bambini"
        ),
        Product(
            name = "Presa smart con timer per tempo schermo",
            category = "Tempo schermo",
            priceLabel = "Vedi prezzo su Amazon",
            why = "Programma accensione/spegnimento di console o TV per rispettare le regole di famiglia.",
            emoji = "⏱️",
            amazonQuery = "presa smart timer wifi programmazione"
        )
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return

        // Solo admin/genitore: i bambini non devono vedere né acquistare.
        if (!SessionManager.isAdmin()) {
            Toast.makeText(this, "Sezione disponibile solo per il genitore.", Toast.LENGTH_LONG).show()
            finish()
            return
        }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        root.addView(UiKit.title(this, "Shop genitori", "🛍️"))
        root.addView(UiKit.subtitle(this, "Prodotti consigliati per proteggere la tua famiglia. Acquisto sicuro su Amazon."))

        // Banner informativo / trust
        val info = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = UiKit.dp(this@CommercialActivity, 14).toFloat()
                setColor(Color.parseColor("#EAF7ED"))
                setStroke(UiKit.dp(this@CommercialActivity, 1), Color.parseColor("#2E7D32"))
            }
            setPadding(UiKit.dp(this@CommercialActivity, 14), UiKit.dp(this@CommercialActivity, 12), UiKit.dp(this@CommercialActivity, 14), UiKit.dp(this@CommercialActivity, 12))
        }
        info.addView(TextView(this).apply {
            text = "🔒  Solo per genitori · Acquisto su Amazon"
            setTextColor(Color.parseColor("#A5D6A7"))
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
        })
        info.addView(TextView(this).apply {
            text = "Scegli un prodotto e tocca \"Vedi su Amazon\": si apre la pagina Amazon corrispondente. " +
                "Pagamento e spedizione sono gestiti da Amazon. Come affiliati Amazon potremmo ricevere una piccola commissione, senza costi per te."
            setTextColor(Color.parseColor("#C8E6C9"))
            textSize = 12f
            setPadding(0, UiKit.dp(this@CommercialActivity, 6), 0, 0)
        })
        root.addView(info)

        // Stato abbonamento, letto dall'endpoint già presente nel backend.
        val premiumAnchor = UiKit.section(this, "Abbonamento famiglia")
        root.addView(premiumAnchor)
        val premiumBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, premiumBox))
        doAsync({ ApiClient.get(this, "/family/premium") }) { r ->
            premiumBox.removeAllViews()
            if (!r.ok) {
                premiumBox.addView(UiKit.row(this, "Stato", r.message()))
                return@doAsync
            }
            val o = r.json()
            if (o.optBoolean("active", false)) {
                val plan = o.optJSONObject("plan")
                val planName = plan?.optString("name", "") ?: o.optString("plan", "")
                premiumBox.addView(UiKit.row(this, "Piano", planName.ifBlank { "Premium" }))
                val features = o.optJSONArray("features")
                if (features != null && features.length() > 0) {
                    val names = (0 until features.length()).map { features.optString(it) }
                    premiumBox.addView(UiKit.row(this, "Funzioni", names.joinToString(", ")))
                }
                if (!o.optString("renews_at", "").isNullOrBlank())
                    premiumBox.addView(UiKit.row(this, "Rinnovo", o.optString("renews_at")))
            } else {
                premiumBox.addView(UiKit.row(this, "Stato", "Piano famiglia gratuito"))
                val plans = o.optJSONArray("plans")
                if (plans != null && plans.length() > 0) {
                    val names = (0 until plans.length()).map { plans.getJSONObject(it).optString("name") }
                    premiumBox.addView(UiKit.row(this, "Piani disponibili", names.joinToString(", ")))
                }
            }
        }

        // Filtro categorie
        val categories = listOf("Tutti") + products.map { it.category }.distinct()
        root.addView(UiKit.section(this, "Categorie"))
        val chipsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val scrollChips = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipsRow)
        }
        root.addView(scrollChips)

        root.addView(UiKit.section(this, "Consigliati per la tua famiglia"))
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(listBox)

        fun render(filter: String) {
            listBox.removeAllViews()
            val shown = if (filter == "Tutti") products else products.filter { it.category == filter }
            shown.forEach { p -> listBox.addView(productCard(p)) }
            AppLog.i("SHOP", "Catalogo mostrato categoria=$filter prodotti=${shown.size}")
        }

        var selected = "Tutti"
        fun refreshChips() {
            chipsRow.removeAllViews()
            categories.forEach { cat ->
                val active = cat == selected
                val chip = TextView(this).apply {
                    text = cat
                    textSize = 12f
                    typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    setTextColor(if (active) Color.WHITE else Color.parseColor(UiKit.ACCENT))
                    background = GradientDrawable().apply {
                        cornerRadius = UiKit.dp(this@CommercialActivity, 20).toFloat()
                        setColor(Color.parseColor(if (active) "#A322B8" else "#F7F0FF"))
                        setStroke(UiKit.dp(this@CommercialActivity, 1), Color.parseColor("#A322B8"))
                    }
                    setPadding(UiKit.dp(this@CommercialActivity, 12), UiKit.dp(this@CommercialActivity, 8), UiKit.dp(this@CommercialActivity, 12), UiKit.dp(this@CommercialActivity, 8))
                    isClickable = true; isFocusable = true
                    setOnClickListener { selected = cat; refreshChips(); render(cat) }
                }
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                lp.marginEnd = UiKit.dp(this, 8)
                lp.bottomMargin = UiKit.dp(this, 4)
                chipsRow.addView(chip, lp)
            }
        }

        refreshChips()
        render("Tutti")

        // Disclaimer finale
        val disclaimer = TextView(this).apply {
            text = "I prezzi e la disponibilità sono quelli indicati su Amazon al momento dell'acquisto. " +
                "MyFamilyBank non vende direttamente questi prodotti: il contratto di acquisto è tra te e Amazon."
            setTextColor(Color.parseColor(UiKit.TEXT_DIM))
            textSize = 11f
            setPadding(0, UiKit.dp(this@CommercialActivity, 8), 0, UiKit.dp(this@CommercialActivity, 8))
        }
        root.addView(disclaimer)

        val scroll = UiKit.scroll(this, root)
        setContentView(scroll)
        if (intent.getStringExtra("tab") == "premium") {
            scroll.post { scroll.smoothScrollTo(0, premiumAnchor.top) }
        }
        AppLog.i("SHOP", "Shop genitori aperto (admin=${SessionManager.isAdmin()}, tag=$affiliateTag, prodotti=${products.size})")
    }

    private fun productCard(p: Product): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = UiKit.dp(this@CommercialActivity, 14).toFloat()
                setColor(Color.parseColor(UiKit.BG_CARD))
                setStroke(UiKit.dp(this@CommercialActivity, 1), Color.parseColor("#FFFFFF"))
            }
            setPadding(UiKit.dp(this@CommercialActivity, 14), UiKit.dp(this@CommercialActivity, 14), UiKit.dp(this@CommercialActivity, 14), UiKit.dp(this@CommercialActivity, 14))
        }
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lp.bottomMargin = UiKit.dp(this, 12)
        card.layoutParams = lp

        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(TextView(this).apply {
            text = p.emoji
            textSize = 28f
            setPadding(0, 0, UiKit.dp(this@CommercialActivity, 10), 0)
        })
        val titleBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleBox.addView(TextView(this).apply {
            text = p.name
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
        })
        titleBox.addView(TextView(this).apply {
            text = p.category
            setTextColor(Color.parseColor(UiKit.ACCENT))
            textSize = 11f
        })
        top.addView(titleBox)
        card.addView(top)

        card.addView(TextView(this).apply {
            text = p.why
            setTextColor(Color.parseColor("#D7CBEF"))
            textSize = 12f
            setPadding(0, UiKit.dp(this@CommercialActivity, 8), 0, UiKit.dp(this@CommercialActivity, 6))
        })

        card.addView(TextView(this).apply {
            text = p.priceLabel
            setTextColor(Color.parseColor("#FFD54F"))
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
        })

        val btn = TextView(this).apply {
            text = "Vedi su Amazon  ↗"
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = UiKit.dp(this@CommercialActivity, 10).toFloat()
                setColor(Color.parseColor("#FF9900")) // Amazon accent
            }
            setPadding(UiKit.dp(this@CommercialActivity, 12), UiKit.dp(this@CommercialActivity, 12), UiKit.dp(this@CommercialActivity, 12), UiKit.dp(this@CommercialActivity, 12))
            isClickable = true; isFocusable = true
            setOnClickListener { openAmazon(p) }
        }
        val btnLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        btnLp.topMargin = UiKit.dp(this, 10)
        card.addView(btn, btnLp)

        return card
    }

    private fun openAmazon(p: Product) {
        val url = amazonUrl(p.amazonQuery)
        AppLog.i("SHOP", "Click prodotto='${p.name}' categoria='${p.category}' url=$url")
        Toast.makeText(this, "Apro Amazon…", Toast.LENGTH_SHORT).show()
        try {
            // ACTION_VIEW: apre il browser (o l'app Amazon se installata).
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            startActivity(intent)
        } catch (e: Exception) {
            AppLog.e("SHOP", "Impossibile aprire Amazon: ${e.message}", e)
            Toast.makeText(this, "Impossibile aprire il link.", Toast.LENGTH_LONG).show()
        }
    }

    private fun amazonUrl(query: String): String {
        val q = Uri.encode(query)
        val tag = Uri.encode(affiliateTag)
        // Link di ricerca Amazon.it con tag affiliato.
        return "https://www.amazon.it/s?k=$q&tag=$tag"
    }
}
