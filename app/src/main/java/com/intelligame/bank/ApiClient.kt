package com.intelligame.bank

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.util.UUID
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.MultipartBody
import okhttp3.MediaType.Companion.toMediaTypeOrNull

object ApiClient {
    // Default: HTTPS via Apache reverse proxy (to configure). Fallback direct port for LAN/dev.
    const val DEFAULT_BASE = "https://www.myfamilybank.it/api"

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
        val r = request(ctx, "GET", path, null)
        return if (r.ok) { true to r.body!!.toByteArray() } else { false to null }
    }

    fun postForm(ctx: Context, path: String, fields: Map<String, String>, idem: Boolean = false): ApiResult {
        val body = fields.entries.joinToString("&") { (k, v) ->
            java.net.URLEncoder.encode(k, "UTF-8") + "=" + java.net.URLEncoder.encode(v, "UTF-8")
        }
        return request(ctx, "POST", path, body, "application/x-www-form-urlencoded", idem)
    }

    fun postMultipart(ctx: Context, path: String, fields: Map<String, String>, fileField: String?, file: File?,
                      mimeType: String = "image/jpeg"): ApiResult {
        val builder = MultipartBody.Builder().setType(MultipartBody.FORM)
        for ((name, value) in fields) {
            builder.addFormDataPart(name, value)
        }
        if (fileField != null && file != null && file.exists()) {
            val fileBody = RequestBody.create(null, file)
            val partHeaders = okhttp3.Headers.Builder()
                .add("Content-Disposition", "form-data; name=\"$fileField\"; filename=\"${file.name}\"")
                .add("Content-Type", mimeType)
                .build()
            val part = MultipartBody.Part.create(partHeaders, fileBody)
            builder.addPart(part)
        }
        val multipart = builder.build()
        return request(ctx, "POST", path, null, null, false, multipart)
    }

    private fun request(ctx: Context, method: String, path: String, body: String?, contentType: String? = null, idem: Boolean = false, multipart: MultipartBody? = null): ApiResult {
        val base = SessionManager.baseUrl(ctx).trimEnd('/')
        val url = URL(base + path)
        try {
            val reqBuilder = Request.Builder().url(url)
            val mediaType = contentType?.let { it.toMediaTypeOrNull() }
            val requestBody: RequestBody? = when {
                multipart != null -> multipart
                body != null && (method == "POST" || method == "PUT" || method == "PATCH") ->
                    RequestBody.create(mediaType, body)
                method == "POST" || method == "PUT" || method == "PATCH" ->
                    RequestBody.create(mediaType, ByteArray(0))
                else -> null
            }
            reqBuilder.method(method, requestBody)
            reqBuilder.header("Accept", "application/json")
            val token = SessionManager.token(ctx)
            if (token.isNotBlank()) reqBuilder.header("Authorization", "Bearer $token")
            if (contentType != null) reqBuilder.header("Content-Type", contentType)
            if (idem) reqBuilder.header("Idempotency-Key", UUID.randomUUID().toString())
            val response = ResilientHttpClient.client.newCall(reqBuilder.build()).execute()
            val code = response.code
            val text = response.body?.string() ?: ""
            val result = ApiResult(code in 200..299, code, text)
            if (!result.ok) {
                AppLog.w("API", "$method $path -> $code ${text.take(300)}")
            }
            return result
        } catch (e: Exception) {
            CrashlyticsHelper.recordNonFatal("api_network_error", e)
            AppLog.e("API", "${method} ${path} fallito: ${e.message}", e)
            return ApiResult(false, 0, "Errore di rete: ${e.message}")
        }
    }
}
