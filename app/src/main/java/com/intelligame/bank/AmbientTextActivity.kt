package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AmbientTextActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SessionManager.init(this)
        render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(UiKit.BG))
            setPadding(dp(14), dp(14), dp(14), dp(20))
        }
        root.addView(UiKit.title(this, "Testo ambientale (test)", "📝"))
        root.addView(UiKit.subtitle(this, "Trascrizione testuale di test, suddivisa per figlio e data. Un file .txt per ogni avvio sessione."))
        root.addView(TextView(this).apply {
            text = "Funzione solo per test diagnostico. Non usare in produzione/Play Store senza revisione legale."
            setTextColor(Color.parseColor("#FFCC80"))
            textSize = 12f
            setPadding(dp(4), dp(8), dp(4), dp(10))
        })

        val files = AmbientTextRecorder.listFiles(this)
        if (files.isEmpty()) {
            root.addView(UiKit.card(this).apply {
                addView(UiKit.row(this@AmbientTextActivity, "Nessun file", "Nessuna registrazione testuale salvata."))
            })
        } else {
            val byChild = files.groupBy { it.parentFile?.parentFile?.name ?: "sconosciuto" }
            byChild.keys.sorted().forEach { child ->
                root.addView(UiKit.section(this, "Figlio: ${child.replace('_', ' ')}"))
                val childFiles = byChild[child].orEmpty()
                val byDate = childFiles.groupBy { it.parentFile?.name ?: "data-sconosciuta" }
                byDate.keys.sortedDescending().forEach { date ->
                    root.addView(TextView(this).apply {
                        text = "Data: $date"
                        setTextColor(Color.parseColor(UiKit.ACCENT))
                        textSize = 13f
                        setPadding(dp(4), dp(8), dp(4), dp(4))
                    })
                    val card = UiKit.card(this)
                    byDate[date].orEmpty().forEach { f ->
                        card.addView(fileRow(f))
                    }
                    root.addView(card)
                }
            }
        }

        root.addView(UiKit.button(this, "AGGIORNA", "#1565C0") { render() })
        root.addView(UiKit.button(this, "CHIUDI", "#455A64") { finish() })
        setContentView(UiKit.scroll(this, root))
    }

    private fun fileRow(file: File): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val whenText = try {
            SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.getDefault()).format(Date(file.lastModified()))
        } catch (_: Exception) { file.name }
        box.addView(TextView(this).apply {
            text = file.name
            setTextColor(Color.parseColor("#303047"))
            textSize = 13f
        })
        box.addView(TextView(this).apply {
            text = "$whenText · ${file.length()} byte"
            setTextColor(Color.parseColor(UiKit.TEXT_DIM))
            textSize = 11f
        })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(smallBtn("APRI", "#2E7D32") { openFile(file) })
        row.addView(smallBtn("CONDIVIDI", "#1565C0") { shareFile(file) })
        row.addView(smallBtn("ELIMINA", "#C62828") { deleteFileSafe(file) })
        box.addView(row)
        box.addView(android.view.View(this).apply {
            setBackgroundColor(Color.parseColor("#1A000000"))
            layoutParams = LinearLayout.LayoutParams(-1, dp(1)).apply { topMargin = dp(6) }
        })
        return box
    }

    private fun openFile(file: File) {
        val content = try { file.readText() } catch (e: Exception) { "Errore lettura: ${e.message}" }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor(UiKit.BG))
            setPadding(dp(14), dp(14), dp(14), dp(20))
        }
        root.addView(UiKit.title(this, "Testo ambientale", "📝"))
        root.addView(UiKit.subtitle(this, file.name))
        root.addView(UiKit.button(this, "CONDIVIDI FILE", "#1565C0") { shareFile(file) })
        val card = UiKit.card(this)
        card.addView(TextView(this).apply {
            text = content.ifBlank { "(file vuoto)" }
            setTextColor(Color.parseColor("#303047"))
            textSize = 12f
            setTextIsSelectable(true)
        })
        root.addView(card)
        root.addView(UiKit.button(this, "INDIETRO", "#455A64") { render() })
        setContentView(UiKit.scroll(this, root))
    }

    private fun shareFile(file: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Testo ambientale ${file.name}")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, "Condividi file"))
        } catch (e: Exception) {
            Toast.makeText(this, "Condivisione non riuscita: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun deleteFileSafe(file: File) {
        val ok = try { file.delete() } catch (_: Exception) { false }
        Toast.makeText(this, if (ok) "File eliminato" else "Eliminazione non riuscita", Toast.LENGTH_SHORT).show()
        render()
    }

    private fun smallBtn(label: String, color: String, onClick: () -> Unit) = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 11f
        gravity = Gravity.CENTER
        setPadding(dp(10), dp(8), dp(10), dp(8))
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(Color.parseColor(color))
        }
        layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(6); topMargin = dp(6) }
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
