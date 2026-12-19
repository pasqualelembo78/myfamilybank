package com.intelligame.bank

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.*
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.thread

class ActivitiesActivity : BaseNavActivity() {
    override fun activeTab() = "Attivita"
    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private val members = mutableListOf<JSONObject>()
    private var pendingPhotoActivityId: Int = -1
    private var pendingPhotoNote: String = ""
    private val verificationValues = arrayOf("nessuna", "foto_facoltativa", "foto_obbligatoria", "videochiamata", "manuale")
    private val verificationLabels = arrayOf("Nessuna", "Foto facoltativa", "Foto obbligatoria", "Videochiamata live", "Manuale")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        status = TextView(this).apply { setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize = 12f }
        val admin = SessionManager.isAdmin()
        list.addView(UiKit.title(this, if (admin) "Attività" else "Attività disponibili", "🧹"))
        list.addView(UiKit.subtitle(this, if (admin) "Crea, assegna e gestisci le attività" else "Completa un'attività e invia la richiesta"))
        list.addView(status)
        if (admin) {
            list.addView(UiKit.button(this, "⭐ Crea attività giornaliere standard", "#FFD700") { showDailyPack() })
            list.addView(UiKit.button(this, "➕ Nuova attività", "#00897B") { showCreate() })
        }
        setContentView(UiKit.scroll(this, list))
        load()
    }

    private fun load() {
        status.text = "Caricamento..."
        thread {
            val ar = ApiClient.get(this, "/activities")
            val mr = if (SessionManager.isAdmin()) ApiClient.get(this, "/family/members") else null
            runOnUiThread {
                while (list.childCount > (if (SessionManager.isAdmin()) 4 else 3)) list.removeViewAt(if (SessionManager.isAdmin()) 4 else 3)
                if (mr != null && mr.ok) { members.clear(); val a = mr.arr(); for (i in 0 until a.length()) members.add(a.getJSONObject(i)) }
                if (!ar.ok) { status.text = "Errore: ${ar.message()}"; return@runOnUiThread }
                val arr = ar.arr()
                status.text = if (arr.length() == 0) "Nessuna attività." else "${arr.length()} attività"
                for (i in 0 until arr.length()) {
                    val a = arr.getJSONObject(i)
                    val card = UiKit.card(this,
                        UiKit.row(this, a.optString("name"), SessionManager.fmtMvc(a.optInt("reward_cents", 0))),
                        UiKit.row(this, "Frequenza", a.optString("frequency", "")),
                        UiKit.row(this, "Verifica", verificationLabel(a.optString("verification", "foto_facoltativa"))),
                        UiKit.row(this, "Descrizione", a.optString("description", "-"))
                    )
                    if (SessionManager.isAdmin()) {
                        card.addView(UiKit.button(this, "👥 Assegnata a ${a.optJSONArray("child_ids")?.length() ?: 0} figli", "#455A64") {})
                    } else {
                        card.addView(UiKit.button(this, "✅ Ho completato", "#00A86B") { showSubmit(a) })
                    }
                    list.addView(card)
                }
            }
        }
    }

    private fun showDailyPack() {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        layout.addView(TextView(this).apply {
            text = "Verranno create (se non esistono già):\n• Rifare il letto — 10 MVC\n• Riordinare la camera — 20 MVC\n• Igiene personale mattina e sera — 10 MVC\n• Svolgere tutti i compiti — 40 MVC\n• Preparare lo zaino — 10 MVC\n• Apparecchiare o sparecchiare — 10 MVC\n• Riordinare dopo aver utilizzato qualcosa — 10 MVC"
            textSize = 13f; setPadding(0, 0, 0, dp(8))
        })
        val checks = mutableListOf<CheckBox>()
        if (members.isNotEmpty()) {
            layout.addView(TextView(this).apply { text = "Assegna a:"; setPadding(0, dp(4), 0, dp(4)) })
            for (m in members) {
                val cb = CheckBox(this).apply { text = m.optString("name"); tag = m.optInt("id"); isChecked = true }
                checks.add(cb); layout.addView(cb)
            }
        }
        android.app.AlertDialog.Builder(this).setTitle("Attività giornaliere standard").setView(layout)
            .setPositiveButton("Crea") { _, _ ->
                val ids = org.json.JSONArray(); checks.filter { it.isChecked }.forEach { ids.put(it.tag as Int) }
                val p = JSONObject().put("child_ids", ids)
                doAsync({ ApiClient.postJson(this, "/admin/activities/daily-pack", p) }) { r ->
                    toast(r.json().optString("message").ifBlank { if (r.ok) "Attività create" else r.message() })
                    if (r.ok) load()
                }
            }.setNegativeButton("Annulla", null).show()
    }

    private fun showCreate() {
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val name = EditText(this).apply { hint = "Nome attività (es. Rifare il letto)" }
        val desc = EditText(this).apply { hint = "Descrizione" }
        val reward = EditText(this).apply { hint = "Compenso MVC (es. 10)"; inputType = android.text.InputType.TYPE_CLASS_NUMBER }
        val freq = EditText(this).apply { hint = "Frequenza (giornaliera/settimanale/una_tantum)"; setText("giornaliera") }
        val verification = Spinner(this)
        verification.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, verificationLabels).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        layout.addView(name); layout.addView(desc); layout.addView(reward); layout.addView(freq)
        layout.addView(TextView(this).apply { text = "Tipo di verifica"; setPadding(0, dp(8), 0, dp(2)) })
        layout.addView(verification)
        val checks = mutableListOf<CheckBox>()
        if (members.isNotEmpty()) {
            layout.addView(TextView(this).apply { text = "Assegna a:"; setPadding(0, dp(8), 0, dp(4)) })
            for (m in members) {
                val cb = CheckBox(this).apply { text = m.optString("name"); tag = m.optInt("id"); isChecked = true }
                checks.add(cb); layout.addView(cb)
            }
        }
        android.app.AlertDialog.Builder(this).setTitle("Nuova attività").setView(layout)
            .setPositiveButton("Crea") { _, _ ->
                val mvc = reward.text.toString().toIntOrNull()
                if (name.text.isBlank() || mvc == null || mvc <= 0) { toast("Nome e compenso validi obbligatori"); return@setPositiveButton }
                val ids = org.json.JSONArray(); checks.filter { it.isChecked }.forEach { ids.put(it.tag as Int) }
                val p = JSONObject().put("name", name.text.toString().trim()).put("description", desc.text.toString().trim())
                    .put("reward_mvc", mvc).put("frequency", freq.text.toString().trim().ifBlank { "giornaliera" })
                    .put("verification", verificationValues.getOrElse(verification.selectedItemPosition) { 1 }).put("child_ids", ids)
                doAsync({ ApiClient.postJson(this, "/admin/activities", p) }) { r ->
                    toast(if (r.ok) "Attività creata" else r.message()); if (r.ok) load()
                }
            }.setNegativeButton("Annulla", null).show()
    }

    private fun showSubmit(a: JSONObject) {
        val verification = a.optString("verification", "foto_facoltativa")
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val note = EditText(this).apply { hint = "Nota (facoltativa)" }
        layout.addView(note)
        val builder = android.app.AlertDialog.Builder(this)
            .setTitle(if (verification == "videochiamata") "Verifica live" else "Richiesta approvazione")
            .setView(layout)
        when (verification) {
            "foto_obbligatoria" -> {
                builder.setMessage("Per questa attività serve una foto.")
                    .setPositiveButton("Scegli foto") { _, _ -> pickPhoto(a, note.text.toString()) }
                    .setNegativeButton("Annulla", null)
            }
            "videochiamata" -> {
                builder.setMessage("Segna l'attività come completata. Il genitore riceverà una notifica e potrà richiedere una verifica audio/video, che partirà solo se accetti.")
                    .setPositiveButton("Segna completato") { _, _ -> submit(a.optInt("id"), note.text.toString(), null) }
                    .setNegativeButton("Annulla", null)
            }
            "nessuna", "manuale" -> {
                builder.setMessage("Nessuna prova automatica richiesta.")
                    .setPositiveButton("Invia richiesta") { _, _ -> submit(a.optInt("id"), note.text.toString(), null) }
                    .setNegativeButton("Annulla", null)
            }
            else -> {
                builder.setNeutralButton("Con foto") { _, _ -> pickPhoto(a, note.text.toString()) }
                    .setPositiveButton("Senza foto") { _, _ -> submit(a.optInt("id"), note.text.toString(), null) }
                    .setNegativeButton("Annulla", null)
            }
        }
        builder.show()
    }

    private fun pickPhoto(a: JSONObject, note: String) {
        pendingPhotoActivityId = a.optInt("id")
        pendingPhotoNote = note
        val pick = Intent(Intent.ACTION_PICK, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        startActivityForResult(pick, 9001)
    }

    private fun verificationLabel(value: String): String {
        val i = verificationValues.indexOf(value)
        return if (i >= 0) verificationLabels[i] else value.replace('_', ' ')
    }

    private fun submit(activityId: Int, note: String, photoUri: Uri?) {
        status.text = "Invio richiesta..."
        thread {
            val file = photoUri?.let { uriToTempFile(it) }
            val res = ApiClient.postMultipart(this, "/submissions", mapOf("activity_id" to activityId.toString(), "note" to note), if (file != null) "photo" else null, file)
            file?.delete()
            runOnUiThread {
                status.text = ""
                toast(if (res.ok) "Richiesta inviata" else res.message())
            }
        }
    }

    private fun uriToTempFile(uri: Uri): File? {
        return try {
            val input = contentResolver.openInputStream(uri) ?: return null
            val f = File(cacheDir, "upload_${System.currentTimeMillis()}.jpg")
            f.outputStream().use { out -> input.use { it.copyTo(out) } }
            f
        } catch (_: Exception) {
            null
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 9001 && resultCode == Activity.RESULT_OK) {
            submit(pendingPhotoActivityId, pendingPhotoNote, data?.data)
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
