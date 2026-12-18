package com.intelligame.bank

import android.graphics.Color
import android.os.Bundle
import android.widget.*
import org.json.JSONObject
import kotlin.concurrent.thread

class ApprovalsActivity : BaseNavActivity() {
    override fun activeTab() = "Altro"
    private lateinit var list: LinearLayout
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply { setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize = 12f }
        val admin = SessionManager.isAdmin()
        list.addView(UiKit.title(this, if (admin) "Approvazioni" else "Le mie richieste", "✅"))
        list.addView(UiKit.subtitle(this, if (admin) "Approva o rifiuta attività e premi" else "Stato delle tue richieste"))
        list.addView(status)
        setContentView(UiKit.scroll(this, list))
        load()
    }

    private fun load() {
        status.text = "Caricamento..."
        thread {
            val sr = ApiClient.get(this, "/submissions")
            val rr = ApiClient.get(this, "/redemptions")
            val rewards = ApiClient.get(this, "/rewards")
            runOnUiThread {
                while (list.childCount > 3) list.removeViewAt(3)
                val rewardNames = mutableMapOf<Int, String>()
                if (rewards.ok) { val a = rewards.arr(); for (i in 0 until a.length()) { val o=a.getJSONObject(i); rewardNames[o.optInt("id")] = o.optString("name") } }
                if (!sr.ok && !rr.ok) { status.text = "Errore: ${sr.message()}"; return@runOnUiThread }

                list.addView(UiKit.section(this, "Attività"))
                var pendingCount = 0
                if (sr.ok) {
                    val a = sr.arr()
                    if (a.length() == 0) list.addView(UiKit.row(this, "Nessuna richiesta attività"))
                    for (i in 0 until a.length()) {
                        val s = a.getJSONObject(i)
                        val st = s.optString("status")
                        if (st == "pending") pendingCount++
                        val hasPhoto = s.optBoolean("has_photo", false)
                        val card = UiKit.card(this,
                            UiKit.row(this, s.optString("activity", "Attività"), stLabel(st)),
                            UiKit.row(this, "Figlio", s.optString("child", "-")),
                            UiKit.row(this, "Data", s.optString("date", s.optString("day", ""))),
                            UiKit.row(this, "Nota", s.optString("note", "-").ifBlank { "-" }),
                            UiKit.row(this, "Foto", if (hasPhoto) "📎 Allegata" else "Nessuna")
                        )
                        if (hasPhoto) {
                            card.addView(actionBtn("Vedi foto", "#1565C0") { showPhoto(s.optInt("id")) })
                        }
                        if (SessionManager.isAdmin() && st == "pending") {
                            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                            row.addView(actionBtn("Approva", "#2E7D32") { reviewSub(s.optInt("id"), true) })
                            row.addView(actionBtn("Rifiuta", "#C62828") { reviewSub(s.optInt("id"), false) })
                            card.addView(row)
                        }
                        list.addView(card)
                    }
                }

                list.addView(UiKit.section(this, "Premi"))
                if (rr.ok) {
                    val a = rr.arr()
                    if (a.length() == 0) list.addView(UiKit.row(this, "Nessuna richiesta premio"))
                    for (i in 0 until a.length()) {
                        val r = a.getJSONObject(i)
                        val st = r.optString("status")
                        if (st == "pending") pendingCount++
                        val name = rewardNames[r.optInt("reward_id")] ?: "Premio #${r.optInt("reward_id")}"
                        val card = UiKit.card(this,
                            UiKit.row(this, name, stLabel(st)),
                            UiKit.row(this, "Data", r.optString("date", ""))
                        )
                        if (SessionManager.isAdmin() && st == "pending") {
                            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                            row.addView(actionBtn("Approva", "#2E7D32") { reviewRed(r.optInt("id"), true) })
                            row.addView(actionBtn("Rifiuta", "#C62828") { reviewRed(r.optInt("id"), false) })
                            card.addView(row)
                        }
                        list.addView(card)
                    }
                }
                status.text = if (SessionManager.isAdmin()) "$pendingCount in attesa" else "Aggiornato"
            }
        }
    }

    private fun stLabel(s: String) = when (s) { "pending" -> "⏳ In attesa"; "approved" -> "✅ Approvata"; "rejected" -> "❌ Rifiutata"; else -> s }

    private fun actionBtn(label: String, color: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; setTextColor(Color.WHITE); textSize = 12f
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(Color.parseColor(color)) }
        setPadding(dp(12), dp(10), dp(12), dp(10))
        val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f); lp.marginEnd = dp(6); lp.topMargin = dp(8)
        layoutParams = lp; isClickable = true; setOnClickListener { onClick() }
    }

    private fun reviewSub(id: Int, approve: Boolean) {
        val path = "/admin/submissions/$id/" + if (approve) "approve" else "reject"
        doAsync({ ApiClient.postJson(this, path, JSONObject()) }) { r ->
            runOnUiThread { Toast.makeText(this, if (r.ok) "Fatto" else r.message(), Toast.LENGTH_SHORT).show(); if (r.ok) load() }
        }
    }
    private fun reviewRed(id: Int, approve: Boolean) {
        val path = "/admin/redemptions/$id/" + if (approve) "approve" else "reject"
        doAsync({ ApiClient.postJson(this, path, JSONObject()) }) { r ->
            runOnUiThread { Toast.makeText(this, if (r.ok) "Fatto" else r.message(), Toast.LENGTH_SHORT).show(); if (r.ok) load() }
        }
    }

    private fun showPhoto(submissionId: Int) {
        status.text = "Carico foto..."
        thread {
            val (ok, bytes) = try { ApiClient.getBytes(this, "/submissions/$submissionId/photo") } catch (e: Exception) { AppLog.e("UI", "Errore download foto: ${e.message}", e); false to null }
            runOnUiThread {
                status.text = ""
                if (!ok || bytes == null || bytes.isEmpty()) {
                    Toast.makeText(this, "Foto non disponibile", Toast.LENGTH_SHORT).show(); return@runOnUiThread
                }
                val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (bmp == null) { Toast.makeText(this, "Foto non leggibile", Toast.LENGTH_SHORT).show(); return@runOnUiThread }
                val img = android.widget.ImageView(this).apply {
                    adjustViewBounds = true
                    setImageBitmap(bmp)
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                }
                val scroll = android.widget.ScrollView(this).apply { addView(img) }
                android.app.AlertDialog.Builder(this)
                    .setTitle("Foto attività")
                    .setView(scroll)
                    .setPositiveButton("Chiudi", null)
                    .show()
            }
        }
    }
}
