package com.intelligame.bank

import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.*
import androidx.appcompat.app.AlertDialog
import org.json.JSONObject

/**
 * Configurazione Admin dei contatti emergenza: il genitore inserisce numeri
 * verificati che il figlio può comporre dal dialer senza permessi aggiuntivi.
 */
class AdminEmergencyContactsActivity : BaseNavActivity() {
    override fun activeTab() = "Sicurezza"

    private lateinit var status: TextView
    private lateinit var filterSpinner: Spinner
    private lateinit var scopeSpinner: Spinner
    private lateinit var nameInput: EditText
    private lateinit var phoneInput: EditText
    private lateinit var relationInput: EditText
    private lateinit var notesInput: EditText
    private lateinit var saveButton: LinearLayout
    private lateinit var listBox: LinearLayout
    private val filterIds = mutableListOf<Int>()
    private val scopeIds = mutableListOf<Int>()
    private val childNames = mutableListOf<String>()
    private var editingId = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!requireLogin()) return
        if (!SessionManager.isAdmin()) { finish(); return }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(UiKit.title(this, "Contatti emergenza", "📇"))
        root.addView(UiKit.subtitle(this, "Numeri verificati dal genitore. Il figlio potrà aprirli nel dialer del telefono; l'app non effettua chiamate automatiche né richiede nuovi permessi."))
        status = TextView(this).apply { setTextColor(Color.parseColor(UiKit.TEXT_DIM)); textSize = 12f }
        root.addView(status)

        root.addView(UiKit.section(this, "Filtra per figlio"))
        filterSpinner = Spinner(this)
        root.addView(filterSpinner)

        root.addView(UiKit.section(this, "Nuovo contatto"))
        nameInput = EditText(this).apply { hint = "Nome e cognome" }
        phoneInput = EditText(this).apply { hint = "Numero di telefono" }
        relationInput = EditText(this).apply { hint = "Relazione (es. Nonna, Pediatra)" }
        notesInput = EditText(this).apply { hint = "Note (facoltative)" }
        root.addView(UiKit.card(this,
            TextView(this).apply { text = "Visibilità"; textSize = 12f; setTextColor(Color.parseColor(UiKit.TEXT_DIM)) },
            scopeSpinner.apply {
                prompt = "Visibilità del contatto"
            },
            nameInput, phoneInput, relationInput, notesInput))
        saveButton = UiKit.button(this, "➕ Salva contatto", "#43A653") { saveContact() }
        root.addView(saveButton)
        root.addView(UiKit.button(this, "↺ Pulisci modulo", "#77758B") { resetForm() })

        root.addView(UiKit.section(this, "Contatti salvati"))
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(listBox)
        setContentView(UiKit.scroll(this, root))
        loadChildren(intent.getIntExtra("child_id", 0))
    }

    private fun loadChildren(initialChild: Int) {
        doAsync({ ApiClient.get(this, "/family/members") }) { r ->
            if (!r.ok) { status.text = r.message(); return@doAsync }
            filterIds.clear(); filterIds.add(0)
            scopeIds.clear(); scopeIds.add(0)
            childNames.clear(); childNames.add("Tutta la famiglia")
            val a = r.arr()
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                filterIds.add(o.optInt("id"))
                scopeIds.add(o.optInt("id"))
                childNames.add(o.optString("name", "Figlio"))
            }
            fun adapter() = ArrayAdapter(this, android.R.layout.simple_spinner_item, childNames).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            filterSpinner.adapter = adapter()
            scopeSpinner.adapter = adapter()
            filterSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(p: AdapterView<*>, v: View?, pos: Int, id: Long) { loadContacts() }
                override fun onNothingSelected(p: AdapterView<*>) {}
            }
            if (initialChild > 0) {
                val idx = filterIds.indexOf(initialChild)
                if (idx >= 0) filterSpinner.setSelection(idx)
            }
            loadContacts()
        }
    }

    private fun selectedFilter(): Int = filterIds.getOrNull(filterSpinner.selectedItemPosition) ?: 0
    private fun selectedScope(): Int? = scopeIds.getOrNull(scopeSpinner.selectedItemPosition)?.takeIf { it > 0 }

    private fun loadContacts() {
        val cid = selectedFilter()
        val path = if (cid > 0) "/safety/contacts?child_id=$cid" else "/safety/contacts"
        doAsync({ ApiClient.get(this, path) }) { r ->
            listBox.removeAllViews()
            if (!r.ok) { listBox.addView(UiKit.row(this, "Errore", r.message())); return@doAsync }
            val a = r.arr()
            if (a.length() == 0) {
                listBox.addView(UiKit.card(this, TextView(this).apply {
                    text = "Nessun contatto: aggiungi almeno un numero per i casi di emergenza."
                    textSize = 13f; setTextColor(Color.parseColor(UiKit.TEXT_DIM))
                }))
                return@doAsync
            }
            for (i in 0 until a.length()) addContactCard(a.getJSONObject(i))
        }
    }

    private fun addContactCard(o: JSONObject) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scope = if (o.optString("scope") == "family") "Tutta la famiglia" else "Solo ${o.optString("child_name", "questo figlio")}"
        box.addView(UiKit.row(this, o.optString("name"), o.optString("phone")))
        box.addView(UiKit.row(this, "Visibilità", scope))
        val rel = o.optString("relation")
        if (rel.isNotBlank()) box.addView(UiKit.row(this, "Relazione", rel))
        val notes = o.optString("notes")
        if (notes.isNotBlank()) box.addView(UiKit.row(this, "Note", notes))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(halfButton("✏️ Modifica", "#3F51B5") {
            editingId = o.optInt("id")
            nameInput.setText(o.optString("name"))
            phoneInput.setText(o.optString("phone"))
            relationInput.setText(o.optString("relation"))
            notesInput.setText(o.optString("notes"))
            val idx = scopeIds.indexOf(o.optInt("child_id"))
            if (idx >= 0) scopeSpinner.setSelection(idx)
            saveButton.removeAllViews()
            saveButton.addView(TextView(this).apply {
                text = "💾 Aggiorna contatto"; textSize = 14f; setTextColor(Color.WHITE)
                typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
            })
            status.text = "Modifica in corso: ${o.optString("name")}"
        })
        row.addView(halfButton("🗑️ Elimina", "#C62828") {
            AlertDialog.Builder(this)
                .setTitle("Eliminare il contatto?")
                .setMessage("${o.optString("name")} non sarà più visibile ai figli.")
                .setNegativeButton("Annulla", null)
                .setPositiveButton("Elimina") { _, _ ->
                    doAsync({ ApiClient.delete(this, "/safety/contacts/${o.optInt("id")}") }) { rr ->
                        toast(if (rr.ok) "Contatto eliminato" else rr.message())
                        if (rr.ok) { resetForm(); loadContacts() }
                    }
                }.show()
        })
        box.addView(row)
        listBox.addView(UiKit.card(this, box))
    }

    private fun saveContact() {
        val name = nameInput.text.toString().trim()
        val phone = phoneInput.text.toString().trim()
        if (name.isBlank() || phone.isBlank()) { toast("Inserisci nome e numero di telefono"); return }
        val p = JSONObject().put("name", name).put("phone", phone)
            .put("relation", relationInput.text.toString().trim())
            .put("notes", notesInput.text.toString().trim())
        selectedScope()?.let { p.put("child_id", it) }
        val path = if (editingId > 0) "/safety/contacts/$editingId" else "/safety/contacts"
        doAsync({
            if (editingId > 0) ApiClient.patchJson(this, path, p) else ApiClient.postJson(this, path, p)
        }) { r ->
            if (!r.ok) { toast(r.message()); return@doAsync }
            toast(if (editingId > 0) "Contatto aggiornato" else "Contatto salvato")
            resetForm(); loadContacts()
        }
    }

    private fun resetForm() {
        editingId = 0
        nameInput.setText(""); phoneInput.setText(""); relationInput.setText(""); notesInput.setText("")
        status.text = ""
        saveButton.removeAllViews()
        saveButton.addView(TextView(this).apply {
            text = "➕ Salva contatto"; textSize = 14f; setTextColor(Color.WHITE)
            typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
        })
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun halfButton(label: String, color: String, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 12f; gravity = android.view.Gravity.CENTER; setTextColor(Color.WHITE)
        background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(Color.parseColor(color)) }
        setPadding(dp(8), dp(12), dp(8), dp(12))
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(4); rightMargin = dp(4); topMargin = dp(6) }
        isClickable = true; isFocusable = true; setOnClickListener { onClick() }
    }
}
