package com.intelligame.bank

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.DataOutputStream
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

object ApiClient {
    // Default: HTTPS via Apache reverse proxy (to configure). Fallback direct port for LAN/dev.
    const val DEFAULT_BASE = "https://mail.mevacoin.com/myfamilybank"

    data class ApiResult(val ok: Boolean, val code: Int, val body: String) {
        fun json(): JSONObject = try { JSONObject(body) } catch (_: Exception) { JSONObject() }
        fun arr(): JSONArray = try { JSONArray(body) } catch (_: Exception) { JSONArray() }
        fun message(): String {
            val j = json()
            return j.optString("detail", j.optString("message", body.take(180)))
        }
    }

    fun get(ctx: Context, path: String): ApiResult = request(ctx, "GET", path, null)
    fun postJson(ctx: Context, path: String, payload: JSONObject, idem: Boolean = false): ApiResult =
        request(ctx, "POST", path, payload.toString(), "application/json", idem)
    fun patchJson(ctx: Context, path: String, payload: JSONObject): ApiResult =
        request(ctx, "PATCH", path, payload.toString(), "application/json")
    fun delete(ctx: Context, path: String): ApiResult = request(ctx, "DELETE", path, null)
    fun getBytes(ctx: Context, path: String): Pair<Boolean, ByteArray?> {
        val conn = open(ctx, "GET", path, null, false)
        return try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
            val bytes = stream.use { it.readBytes() }
            if (code in 200..299) true to bytes else { AppLog.w("API", "GET \$path -> \$code"); false to null }
        } catch (e: Exception) {
            AppLog.e("API", "GET bytes \$path fallito: \${e.message}", e)
            false to null
        } finally { conn.disconnect() }
    }
    fun postForm(ctx: Context, path: String, fields: Map<String, String>, idem: Boolean = false): ApiResult {
        val body = fields.entries.joinToString("&") { (k, v) ->
            java.net.URLEncoder.encode(k, "UTF-8") + "=" + java.net.URLEncoder.encode(v, "UTF-8")
        }
        return request(ctx, "POST", path, body, "application/x-www-form-urlencoded", idem)
    }
    fun postMultipart(ctx: Context, path: String, fields: Map<String, String>, fileField: String?, file: File?,
                      mimeType: String = "image/jpeg"): ApiResult {
        val boundary = "----MFB" + UUID.randomUUID().toString().replace("-", "")
        val conn = open(ctx, "POST", path, "multipart/form-data; boundary=$boundary", false)
        try {
            DataOutputStream(conn.outputStream).use { out ->
                for ((k, v) in fields) {
                    out.writeBytes("--$boundary\r\n")
                    out.writeBytes("Content-Disposition: form-data; name=\"$k\"\r\n\r\n")
                    out.writeBytes(v)
                    out.writeBytes("\r\n")
                }
                if (fileField != null && file != null && file.exists()) {
                    out.writeBytes("--$boundary\r\n")
                    out.writeBytes("Content-Disposition: form-data; name=\"$fileField\"; filename=\"${file.name}\"\r\n")
                    out.writeBytes("Content-Type: ${mimeType.replace(Regex("[^\\w.+/-]"), "")}\r\n\r\n")
                    file.inputStream().use { it.copyTo(out) }
                    out.writeBytes("\r\n")
                }
                out.writeBytes("--$boundary--\r\n")
            }
            return read(conn)
        } catch (e: Exception) {
            AppLog.e("API", "Multipart ${path} fallito: ${e.message}", e)
            return ApiResult(false, 0, "Errore di rete: ${e.message}")
        } finally {
            conn.disconnect()
        }
    }

    private fun request(ctx: Context, method: String, path: String, body: String?, contentType: String? = null, idem: Boolean = false): ApiResult {
        val conn = open(ctx, method, path, contentType, idem)
        return try {
            if (body != null) {
                DataOutputStream(conn.outputStream).use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            read(conn)
        } catch (e: Exception) {
            // Solo categoria + tipo di eccezione: niente URL, token o dati utente.
            CrashlyticsHelper.recordNonFatal("api_network_error", e)
            AppLog.e("API", "${method} ${path} fallito: ${e.message}", e)
            ApiResult(false, 0, "Errore di rete: ${e.message}")
        } finally {
            conn.disconnect()
        }
    }

    private fun open(ctx: Context, method: String, path: String, contentType: String?, idem: Boolean): HttpURLConnection {
        val base = SessionManager.baseUrl(ctx).trimEnd('/')
        val url = URL(base + path)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10000
            readTimeout = 15000
            doInput = true
            setRequestProperty("Accept", "application/json")
            val token = SessionManager.token(ctx)
            if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
            if (contentType != null) setRequestProperty("Content-Type", contentType)
            if (idem) setRequestProperty("Idempotency-Key", UUID.randomUUID().toString())
            if (method == "POST" || method == "PUT" || method == "PATCH") doOutput = true
        }
        return conn
    }

    private fun read(conn: HttpURLConnection): ApiResult {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else (conn.errorStream ?: conn.inputStream)
        val text = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
        return ApiResult(code in 200..299, code, text)
    }
}
