package com.intelligame.bank

import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject

/**
 * Centro commerciale (Admin): campagne pubblicitarie, sponsor, Family Shop,
 * Family Deals (coupon), Family Premium (piani + verifica abbonamento),
 * Gift Card, Partner locali, posizioni pubblicitarie e statistiche/ricavi.
 * Tutte le sezioni sono collegate agli endpoint del backend
 * (endpoint /admin/commercial e /ad/events, statistiche).
 */
class CommercialActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"

    private lateinit var root: LinearLayout
    private lateinit var status: TextView
    private var campaignsBox: LinearLayout? = null
    private var sponsorsBox: LinearLayout? = null
    private var productsBox: LinearLayout? = null
    private var couponsBox: LinearLayout? = null
    private var plansBox: LinearLayout? = null
    private var giftcardsBox: LinearLayout? = null
    private var partnersBox: LinearLayout? = null
    private var placementsBox: LinearLayout? = null
    private var statsBox: LinearLayout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply { setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize = 12f }
        root.addView(UiKit.title(this, "Centro commerciale", "💼"))
        root.addView(UiKit.subtitle(this, "Pubblicità e sponsor, shop, coupon, premium, gift card, partner, statistiche."))
        root.addView(status)

        root.addView(UiKit.section(this, "Pubblicità e sponsor"))
        campaignsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, campaignsBox!!))
        sponsorsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, sponsorsBox!!))
        root.addView(UiKit.button(this, "➕ Nuova campagna", "#6A1B9A") { showCampaignDialog() })
        root.addView(UiKit.button(this, "➕ Nuovo sponsor", "#6A1B9A") { showSponsorDialog() })

        root.addView(UiKit.section(this, "Family Shop"))
        productsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, productsBox!!))
        root.addView(UiKit.button(this, "➕ Nuovo prodotto", "#00897B") { showProductDialog() })

        root.addView(UiKit.section(this, "Family Deals (coupon)"))
        couponsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, couponsBox!!))
        root.addView(UiKit.button(this, "➕ Nuovo coupon", "#00897B") { showCouponDialog() })

        root.addView(UiKit.section(this, "Family Premium (piani mensili/annuali)"))
        plansBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, plansBox!!))
        root.addView(UiKit.button(this, "➕ Nuovo piano", "#F57C00") { showPlanDialog() })
        root.addView(UiKit.button(this, "Verifica abbonamento (Billing/Google Play)", "#F57C00") { showVerifySubscription() })

        root.addView(UiKit.section(this, "Gift Card"))
        giftcardsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, giftcardsBox!!))
        root.addView(UiKit.button(this, "➕ Nuova gift card", "#D32F2F") { showGiftCardDialog() })

        root.addView(UiKit.section(this, "Partner locali"))
        partnersBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, partnersBox!!))
        root.addView(UiKit.button(this, "➕ Nuovo partner", "#D32F2F") { showPartnerDialog() })

        root.addView(UiKit.section(this, "Statistiche e ricavi"))
        placementsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, placementsBox!!))
        statsBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.card(this, statsBox!!))

        setContentView(UiKit.scroll(this, root))
        loadAll()
    }

    private fun loadAll() {
        loadCampaigns(); loadSponsors(); loadProducts(); loadCoupons(); loadPlans(); loadGiftCards(); loadPartners(); loadPlacements(); loadStats()
    }

    private fun loadCampaigns() {
        val box = campaignsBox ?: return
        doAsync({ ApiClient.get(this, "/admin/commercial/campaigns") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) { box.addView(UiKit.row(this, "Nessuna campagna")); return@doAsync }
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(UiKit.row(this, "${o.optString("name", "")}", "${o.optString("status", "")} · com. ${o.optInt("commission_percent", 0)}%"))
                row.addView(halfButton(if (o.optString("status") == "active") "Pausa" else "Attiva", "#2E7D32") {
                    doAsync({ ApiClient.patchJson(this, "/admin/commercial/campaigns/${o.optInt("id")}", JSONObject()
                        .put("name", o.optString("name")).put("status", if (o.optString("status") == "active") "paused" else "active")) }) { rr -> if (rr.ok) loadCampaigns() }
                })
                row.addView(halfButton("🗑️", "#C62828") {
                    doAsync({ ApiClient.delete(this, "/admin/commercial/campaigns/${o.optInt("id")}") }) { rr -> if (rr.ok) loadCampaigns() }
                })
                box.addView(row)
            }
        }
    }

    private fun loadSponsors() {
        val box = sponsorsBox ?: return
        doAsync({ ApiClient.get(this, "/admin/commercial/sponsors") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) { box.addView(UiKit.row(this, "Nessun sponsor")); return@doAsync }
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                box.addView(UiKit.row(this, o.optString("name", "-"), "${o.optString("contact", "")} · ${o.optString("website", "")}"))
            }
        }
    }

    private fun loadProducts() {
        val box = productsBox ?: return
        doAsync({ ApiClient.get(this, "/admin/commercial/products") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) { box.addView(UiKit.row(this, "Nessun prodotto")); return@doAsync }
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                box.addView(UiKit.row(this, o.optString("name", "-"), "${o.optInt("price_cents", 0)} cent · ${o.optString("category", "")}"))
            }
        }
    }

    private fun loadCoupons() {
        val box = couponsBox ?: return
        doAsync({ ApiClient.get(this, "/admin/commercial/coupons") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) { box.addView(UiKit.row(this, "Nessun coupon")); return@doAsync }
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                box.addView(UiKit.row(this, o.optString("code", "-"), "Sconto ${o.optInt("discount_percent", 0)}%"))
            }
        }
    }

    private fun loadPlans() {
        val box = plansBox ?: return
        doAsync({ ApiClient.get(this, "/admin/commercial/plans") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) { box.addView(UiKit.row(this, "Nessun piano")); return@doAsync }
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                box.addView(UiKit.row(this, o.optString("name", "-"), "${o.optInt("price_cents", 0)} cent · ${o.optString("interval", "")} · ${o.optInt("features", 0)} funz."))
            }
        }
    }

    private fun loadGiftCards() {
        val box = giftcardsBox ?: return
        doAsync({ ApiClient.get(this, "/admin/commercial/giftcards") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) { box.addView(UiKit.row(this, "Nessuna gift card")); return@doAsync }
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                box.addView(UiKit.row(this, o.optString("name", "-"), "Valore ${o.optInt("value_cents", 0)} cent · ${o.optString("provider", "")}"))
            }
        }
    }

    private fun loadPartners() {
        val box = partnersBox ?: return
        doAsync({ ApiClient.get(this, "/admin/commercial/partners") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) { box.addView(UiKit.row(this, "Nessun partner")); return@doAsync }
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                box.addView(UiKit.row(this, o.optString("name", "-"), o.optString("category", "")))
            }
        }
    }

    private fun loadPlacements() {
        val box = placementsBox ?: return
        doAsync({ ApiClient.get(this, "/admin/commercial/placements") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) { box.addView(UiKit.row(this, "Nessuna posizione pubblicità")); return@doAsync }
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                box.addView(UiKit.row(this, "Posizione ${o.optString("position", "")}", "campagna=${o.optInt("campaign_id", 0)}"))
            }
        }
    }

    private fun loadStats() {
        val box = statsBox ?: return
        doAsync({ ApiClient.get(this, "/admin/commercial/stats") }) { r ->
            box.removeAllViews()
            if (!r.ok) { box.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val s = r.json()
            box.addView(UiKit.row(this, "Impressioni", s.optInt("impressions", 0).toString()))
            box.addView(UiKit.row(this, "Click", s.optInt("clicks", 0).toString()))
            box.addView(UiKit.row(this, "Conversioni", s.optInt("conversions", 0).toString()))
            box.addView(UiKit.row(this, "Ricavi (cent)", s.optInt("revenue_cents", 0).toString()))
            box.addView(UiKit.row(this, "Commissioni (cent)", s.optInt("commission_cents", 0).toString()))
        }
    }

    // Dialoghi di aggiunta (sintetici ma collegati agli endpoint reali)

    private fun showCampaignDialog() {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val name = EditText(this).apply { hint = "Nome campagna" }
        val link = EditText(this).apply { hint = "Link (opzionale)" }
        val desc = EditText(this).apply { hint = "Descrizione (opzionale)" }
        layout.addView(name); layout.addView(link); layout.addView(desc)
        android.app.AlertDialog.Builder(this)
            .setTitle("Nuova campagna")
            .setView(layout)
            .setPositiveButton("Crea") { _, _ ->
                val p = JSONObject().put("name", name.text.toString().trim()).put("description", desc.text.toString())
                if (link.text.isNotBlank()) p.put("link", link.text.toString().trim())
                doAsync({ ApiClient.postJson(this, "/admin/commercial/campaigns", p) }) { r ->
                    toast(if (r.ok) "Campagna creata" else r.message()); if (r.ok) loadCampaigns()
                }
            }.setNegativeButton("Annulla", null).show()
    }

    private fun showSponsorDialog() {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val name = EditText(this).apply { hint = "Nome sponsor" }
        val contact = EditText(this).apply { hint = "Contatto (opzionale)" }
        layout.addView(name); layout.addView(contact)
        android.app.AlertDialog.Builder(this)
            .setTitle("Nuovo sponsor")
            .setView(layout)
            .setPositiveButton("Crea") { _, _ ->
                val p = JSONObject().put("name", name.text.toString().trim())
                if (contact.text.isNotBlank()) p.put("contact", contact.text.toString().trim())
                doAsync({ ApiClient.postJson(this, "/admin/commercial/sponsors", p) }) { r ->
                    toast(if (r.ok) "Sponsor creato" else r.message()); if (r.ok) loadSponsors()
                }
            }.setNegativeButton("Annulla", null).show()
    }

    private fun showProductDialog() {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val name = EditText(this).apply { hint = "Nome prodotto" }
        val category = EditText(this).apply { hint = "Categoria (opzionale)" }
        val price = EditText(this).apply { hint = "Prezzo (cent)" }
        layout.addView(name); layout.addView(category); layout.addView(price)
        android.app.AlertDialog.Builder(this)
            .setTitle("Nuovo prodotto")
            .setView(layout)
            .setPositiveButton("Crea") { _, _ ->
                val pr = price.text.toString().toIntOrNull()
                if (name.text.toString().isBlank() || pr == null || pr < 0) { toast("Dati non validi"); return@setPositiveButton }
                val p = JSONObject().put("name", name.text.toString().trim()).put("category", category.text.toString()).put("price_cents", pr)
                doAsync({ ApiClient.postJson(this, "/admin/commercial/products", p) }) { r ->
                    toast(if (r.ok) "Prodotto creato" else r.message()); if (r.ok) loadProducts()
                }
            }.setNegativeButton("Annulla", null).show()
    }

    private fun showCouponDialog() {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val code = EditText(this).apply { hint = "Codice" }
        val disc = EditText(this).apply { hint = "Sconto %" }
        layout.addView(code); layout.addView(disc)
        android.app.AlertDialog.Builder(this)
            .setTitle("Nuovo coupon")
            .setView(layout)
            .setPositiveButton("Crea") { _, _ ->
                val d = disc.text.toString().toIntOrNull()
                if (code.text.toString().isBlank() || d == null || d <= 0 || d > 100) { toast("Dati non validi"); return@setPositiveButton }
                val p = JSONObject().put("code", code.text.toString().trim()).put("discount_percent", d)
                doAsync({ ApiClient.postJson(this, "/admin/commercial/coupons", p) }) { r ->
                    toast(if (r.ok) "Coupon creato" else r.message()); if (r.ok) loadCoupons()
                }
            }.setNegativeButton("Annulla", null).show()
    }

    private fun showPlanDialog() {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val name = EditText(this).apply { hint = "Nome piano" }
        val price = EditText(this).apply { hint = "Prezzo (cent)" }
        val interval = EditText(this).apply { hint = "Intervallo (mensile|annuale)"; setText("mensile") }
        layout.addView(name); layout.addView(price); layout.addView(interval)
        android.app.AlertDialog.Builder(this)
            .setTitle("Nuovo piano")
            .setView(layout)
            .setPositiveButton("Crea") { _, _ ->
                val pr = price.text.toString().toIntOrNull()
                val iv = interval.text.toString().trim().lowercase()
                if (name.text.toString().isBlank() || pr == null || pr < 0 || iv !in listOf("mensile", "annuale")) { toast("Dati non validi"); return@setPositiveButton }
                val p = JSONObject().put("name", name.text.toString().trim()).put("price_cents", pr).put("interval", iv)
                doAsync({ ApiClient.postJson(this, "/admin/commercial/plans", p) }) { r ->
                    toast(if (r.ok) "Piano creato" else r.message()); if (r.ok) loadPlans()
                }
            }.setNegativeButton("Annulla", null).show()
    }

    private fun showGiftCardDialog() {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val name = EditText(this).apply { hint = "Nome gift card" }
        val provider = EditText(this).apply { hint = "Provider (opzionale)" }
        val value = EditText(this).apply { hint = "Valore (cent)" }
        layout.addView(name); layout.addView(provider); layout.addView(value)
        android.app.AlertDialog.Builder(this)
            .setTitle("Nuova gift card")
            .setView(layout)
            .setPositiveButton("Crea") { _, _ ->
                val v = value.text.toString().toIntOrNull()
                if (name.text.toString().isBlank() || v == null || v < 0) { toast("Dati non validi"); return@setPositiveButton }
                val p = JSONObject().put("name", name.text.toString().trim()).put("value_cents", v)
                if (provider.text.isNotBlank()) p.put("provider", provider.text.toString().trim())
                doAsync({ ApiClient.postJson(this, "/admin/commercial/giftcards", p) }) { r ->
                    toast(if (r.ok) "Gift card creata" else r.message()); if (r.ok) loadGiftCards()
                }
            }.setNegativeButton("Annulla", null).show()
    }

    private fun showPartnerDialog() {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val name = EditText(this).apply { hint = "Nome partner" }
        val category = EditText(this).apply { hint = "Categoria (opzionale)" }
        layout.addView(name); layout.addView(category)
        android.app.AlertDialog.Builder(this)
            .setTitle("Nuovo partner")
            .setView(layout)
            .setPositiveButton("Crea") { _, _ ->
                val p = JSONObject().put("name", name.text.toString().trim()).put("category", category.text.toString())
                doAsync({ ApiClient.postJson(this, "/admin/commercial/partners", p) }) { r ->
                    toast(if (r.ok) "Partner creato" else r.message()); if (r.ok) loadPartners()
                }
            }.setNegativeButton("Annulla", null).show()
    }

    private fun showVerifySubscription() {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val child = EditText(this).apply { hint = "child_id" }
        val plan = EditText(this).apply { hint = "product_id (piano)" }
        val token = EditText(this).apply { hint = "purchase_token (Google Play Billing)" }
        layout.addView(child); layout.addView(plan); layout.addView(token)
        android.app.AlertDialog.Builder(this)
            .setTitle("Verifica abbonamento Premium (Billing)")
            .setView(layout)
            .setPositiveButton("Verifica") { _, _ ->
                val c = child.text.toString().toIntOrNull()
                val p = plan.text.toString().toIntOrNull()
                if (c == null || p == null) { toast("child_id e product_id obbligatori"); return@setPositiveButton }
                val t = token.text.toString().trim()
                if (t.isEmpty()) { toast("purchase_token obbligatorio"); return@setPositiveButton }
                val p2 = JSONObject().put("child_id", c).put("product_id", p).put("purchase_token", t)
                doAsync({ ApiClient.postJson(this, "/admin/commercial/subscriptions/verify", p2) }) { r ->
                    toast(if (r.ok) "Abbonamento verificato" else r.message())
                }
            }.setNegativeButton("Annulla", null).show()
    }

    private fun halfButton(label: String, color: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 11f
        gravity = Gravity.CENTER
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(Color.parseColor(color)) }
        setPadding(dp(8), dp(12), dp(8), dp(12))
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(4) }
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
