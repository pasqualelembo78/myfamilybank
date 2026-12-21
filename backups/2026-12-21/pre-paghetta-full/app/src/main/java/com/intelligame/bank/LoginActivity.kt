package com.intelligame.bank

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import org.json.JSONObject
import kotlin.concurrent.thread

class LoginActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLog.install(this)
        SessionManager.init(this)
        if (SessionManager.isLoggedIn(this)) { goHome(); return }

        val scroll = ScrollView(this).apply { setBackgroundColor(Color.parseColor(UiKit.BG)) }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(40), dp(20), dp(24))
        }

        // Logo del flavor (User o Admin) identico a quello usato nella Play Store
        root.addView(ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher)
            layoutParams = LinearLayout.LayoutParams(dp(88), dp(88)).apply { bottomMargin = dp(8) }
            contentDescription = "Logo MyFamilyBank"
        })
        root.addView(TextView(this).apply {
            text = "MYFAMILYBANK"; textSize = 24f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "La banca virtuale della famiglia"; textSize = 12f
            setTextColor(Color.parseColor(UiKit.ACCENT)); gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(24))
        })

        val modeLabel = TextView(this).apply {
            text = if (SessionManager.isAdmin()) "Accesso amministratore" else "Accesso figlio"
            textSize = 14f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
            setPadding(0, 0, 0, dp(10))
        }
        root.addView(modeLabel)

        val ident = field(if (SessionManager.isAdmin()) "Email" else "Username")
        val secret = field(if (SessionManager.isAdmin()) "Password" else "PIN").apply {
            inputType = if (SessionManager.isAdmin())
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            else
                InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        root.addView(ident); root.addView(secret)

        val status = TextView(this).apply {
            textSize = 12f; setTextColor(Color.parseColor("#FF8A80")); gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, dp(8))
        }

        root.addView(actionButton("Accedi") {
            val id = ident.text.toString().trim()
            val pw = secret.text.toString()
            if (id.isBlank() || pw.isBlank()) { status.text = "Inserisci credenziali."; return@actionButton }
            status.setTextColor(Color.parseColor(UiKit.TEXT_DIM)); status.text = "Connessione..."
            doAsync({
                ApiClient.postJson(this, "/auth/login", JSONObject().put("identifier", id).put("secret", pw))
            }) { res ->
                if (res.ok) {
                    val j = res.json()
                    val role = j.optJSONObject("user")?.optString("role", "") ?: ""
                    val expected = if (SessionManager.isAdmin()) "admin" else "child"
                    if (role != expected) {
                        status.setTextColor(Color.parseColor("#FF8A80"))
                        status.text = "Usa l'app ${if (role == "admin") "Admin" else "User"} per questo account."
                        return@doAsync
                    }
                    SessionManager.saveSession(this, j)
                    FcmHelper.ensureNotificationPermission(this)
                    FcmHelper.registerToken(this)
                    goHome()
                } else {
                    status.setTextColor(Color.parseColor("#FF8A80"))
                    status.text = res.message()
                }
            }
        })
        root.addView(status)

        if (SessionManager.isAdmin()) {
            root.addView(TextView(this).apply {
                text = "Prima volta? Registra la famiglia"; textSize = 13f
                setTextColor(Color.parseColor(UiKit.ACCENT)); gravity = Gravity.CENTER
                setPadding(0, dp(18), 0, dp(8)); isClickable = true
            })
            root.addView(registerBlock())
        } else {
            root.addView(TextView(this).apply {
                text = "Chiedi username e PIN all'amministratore della famiglia."
                textSize = 12f; setTextColor(Color.parseColor(UiKit.TEXT_DIM)); gravity = Gravity.CENTER
                setPadding(0, dp(18), 0, 0)
            })
        }

        root.addView(serverBlock())
        scroll.addView(root)
        setContentView(scroll)
    }

    private fun registerBlock(): LinearLayout {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(14).toFloat(); setColor(Color.parseColor(UiKit.BG_CARD))
            }
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        fun lbl(t: String) = TextView(this).apply { text=t; textSize=12f; setTextColor(Color.parseColor(UiKit.ACCENT)) }
        val fam = field("Nome famiglia")
        val admin = field("Nome amministratore")
        val email = field("Email").apply { inputType = InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS }
        val pass = field("Password").apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD }
        val child = field("Nome primo figlio (facoltativo)")
        val childUser = field("Username figlio (facoltativo)")
        val childPin = field("PIN figlio (facoltativo)").apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD }
        val code = field("Codice invito (facoltativo)")
        listOf(lbl("Famiglia"), fam, lbl("Amministratore"), admin, lbl("Email"), email, lbl("Password"), pass,
            lbl("Primo figlio"), child, lbl("Username figlio"), childUser, lbl("PIN figlio"), childPin,
            lbl("Codice invito"), code).forEach { box.addView(it) }
        val st = TextView(this).apply { textSize=12f; setTextColor(Color.parseColor("#FF8A80")) }
        box.addView(actionButton("Crea famiglia") {
            val payload = JSONObject()
                .put("family_name", fam.text.toString().trim())
                .put("admin_name", admin.text.toString().trim())
                .put("email", email.text.toString().trim())
                .put("password", pass.text.toString())
            val cn = child.text.toString().trim()
            if (cn.isNotBlank()) {
                payload.put("child_name", cn)
                payload.put("child_username", childUser.text.toString().trim().ifBlank { cn.lowercase().replace(" ", ".") })
                payload.put("child_pin", childPin.text.toString().ifBlank { "1234" })
            }
            val inv = code.text.toString().trim()
            if (inv.isNotBlank()) payload.put("invite_code", inv)
            if (payload.optString("family_name").isBlank() || payload.optString("admin_name").isBlank()
                || payload.optString("email").isBlank() || payload.optString("password").length < 6) {
                st.text = "Compila famiglia, nome, email e password (min 6)."; return@actionButton
            }
            st.setTextColor(Color.parseColor(UiKit.TEXT_DIM)); st.text = "Creazione..."
            doAsync({ ApiClient.postJson(this, "/auth/register", payload) }) { res ->
                if (res.ok) {
                    SessionManager.saveSession(this, res.json())
                    FcmHelper.ensureNotificationPermission(this)
                    FcmHelper.registerToken(this)
                    goHome()
                }
                else { st.setTextColor(Color.parseColor("#FF8A80")); st.text = res.message() }
            }
        })
        box.addView(st)
        return box
    }

    private fun serverBlock(): LinearLayout {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(20), 0, 0) }
        val lbl = TextView(this).apply { text = "Server API"; textSize = 11f; setTextColor(Color.parseColor(UiKit.TEXT_DIM)) }
        val url = field("URL API").apply { setText(SessionManager.baseUrl(this@LoginActivity)) }
        val save = TextView(this).apply {
            text = "Salva server"; textSize = 12f; setTextColor(Color.parseColor(UiKit.ACCENT))
            setPadding(0, dp(6), 0, 0); isClickable = true
            setOnClickListener { SessionManager.setBaseUrl(this@LoginActivity, url.text.toString()); Toast.makeText(this@LoginActivity, "Server salvato", Toast.LENGTH_SHORT).show() }
        }
        box.addView(lbl); box.addView(url); box.addView(save)
        return box
    }

    private fun field(hint: String): EditText = EditText(this).apply {
        this.hint = hint; setHintTextColor(Color.parseColor(UiKit.TEXT_DIM))
        setTextColor(Color.WHITE); textSize = 14f
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(10).toFloat(); setColor(Color.parseColor("#1A1030"))
            setStroke(dp(1), Color.parseColor("#332255"))
        }
        setPadding(dp(12), dp(10), dp(12), dp(10))
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
    }

    private fun actionButton(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; setTextColor(Color.WHITE); textSize = 14f
        background = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = dp(12).toFloat(); setColor(Color.parseColor(UiKit.ACCENT))
        }
        setOnClickListener { onClick() }
    }

    private fun doAsync(work: () -> ApiClient.ApiResult, then: (ApiClient.ApiResult) -> Unit) {
        thread {
            val res = try { work() } catch (e: Exception) { ApiClient.ApiResult(false, 0, e.message ?: "Errore") }
            runOnUiThread { then(res) }
        }
    }

    private fun goHome() {
        val next = if (!SessionManager.isAdmin() && !CallConsentStore.isSetupDone(this))
            CallConsentActivity::class.java else HomeActivity::class.java
        startActivity(Intent(this, next))
        finish()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
