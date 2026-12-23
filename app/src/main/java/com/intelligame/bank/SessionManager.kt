package com.intelligame.bank

import android.content.Context
import org.json.JSONObject

object SessionManager {
    private const val PREFS = "myfamilybank_prefs"
    private const val KEY_TOKEN = "token"
    private const val KEY_FAMILY_ID = "family_id"
    private const val KEY_FAMILY_NAME = "family_name"
    private const val KEY_USER_ID = "user_id"
    private const val KEY_USER_NAME = "user_name"
    private const val KEY_ROLE = "role"
    private const val KEY_CHILD_ID = "child_id"
    private const val KEY_BASE_URL = "base_url"

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun init(c: Context) {
        val p = prefs(c)
        val current = p.getString(KEY_BASE_URL, null)
        val legacy = current == "https://mail.mevacoin.com/myfamilybank" ||
                     current == "https://mail.mevacoin.com/myfamilybank/"
        if (current.isNullOrBlank() || legacy) {
            p.edit().putString(KEY_BASE_URL, ApiClient.DEFAULT_BASE).apply()
        }
    }

    fun isLoggedIn(c: Context): Boolean = token(c).isNotBlank()
    fun isAdmin(): Boolean = BuildConfig.IS_ADMIN

    fun token(c: Context): String = prefs(c).getString(KEY_TOKEN, "") ?: ""
    fun familyId(c: Context): Int = prefs(c).getInt(KEY_FAMILY_ID, 0)
    fun familyName(c: Context): String = prefs(c).getString(KEY_FAMILY_NAME, "") ?: ""
    fun userId(c: Context): Int = prefs(c).getInt(KEY_USER_ID, 0)
    fun userName(c: Context): String = prefs(c).getString(KEY_USER_NAME, "") ?: ""
    fun role(c: Context): String = prefs(c).getString(KEY_ROLE, if (isAdmin()) "admin" else "child") ?: "child"
    fun childId(c: Context): Int = prefs(c).getInt(KEY_CHILD_ID, 0)
    fun baseUrl(c: Context): String = prefs(c).getString(KEY_BASE_URL, ApiClient.DEFAULT_BASE) ?: ApiClient.DEFAULT_BASE

    fun saveSession(c: Context, data: JSONObject) {
        val user = data.optJSONObject("user") ?: JSONObject()
        val family = data.optJSONObject("family") ?: JSONObject()
        val e = prefs(c).edit()
        if (data.has("token")) e.putString(KEY_TOKEN, data.optString("token", ""))
        e.putInt(KEY_FAMILY_ID, family.optInt("id", user.optInt("family_id", familyId(c))))
        e.putString(KEY_FAMILY_NAME, family.optString("name", familyName(c)))
        e.putInt(KEY_USER_ID, user.optInt("id", userId(c)))
        e.putString(KEY_USER_NAME, user.optString("name", userName(c)))
        e.putString(KEY_ROLE, user.optString("role", role(c)))
        val cid = if (data.has("child_id") && !data.isNull("child_id")) data.optInt("child_id", 0)
                  else user.optInt("child_id", childId(c))
        e.putInt(KEY_CHILD_ID, cid)
        e.apply()
    }

    fun setBaseUrl(c: Context, url: String) {
        prefs(c).edit().putString(KEY_BASE_URL, url.trim().trimEnd('/')).apply()
    }

    fun logout(c: Context) {
        val base = baseUrl(c)
        prefs(c).edit().clear().putString(KEY_BASE_URL, base).apply()
    }

    fun fmtMvc(cents: Int): String = String.format(java.util.Locale.ITALY, "%.2f MVC", cents / 1.0)

    fun fmtEuro(cents: Int): String = String.format(java.util.Locale.ITALY, "%.2f €", cents / 100.0)

    // Mostra sia il valore in MVC che l'equivalente in EUR (1 EUR = 100 MVC).
    // Il parametro è il conteggio di MVC dell'importo.
    fun fmtAmount(cents: Int): String {
        val mvc = String.format(java.util.Locale.ITALY, "%.2f MVC", cents / 1.0)
        val eur = String.format(java.util.Locale.ITALY, "%.2f EUR", cents / 100.0)
        return "$mvc ($eur)"
    }
}
