package com.intelligame.bank

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.UnknownHostException
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import okhttp3.Dns

/**
 * Resolver DNS resiliente per MyFamilyBank.
 *
 * 1) Prova prima il resolver di sistema Android (InetAddress.getAllByName).
 * 2) Se fallisce (UnknownHostException, timeout, etc.), prova Google DoH (dns.google).
 * 3) Poi Cloudflare DoH (1.1.1.1).
 * I risultati vengono cachati con TTL (5 minuti).
 */
object ResilientDns : Dns {
    private const val CACHE_TTL_MS = 5 * 60 * 1000L
    private const val DOH_TIMEOUT_MS = 5000

    private data class CacheEntry(val addrs: List<InetAddress>, val expiresAt: Long)

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    override fun lookup(hostname: String): List<InetAddress> {
        return resolve(
            hostname,
            systemLookup = { InetAddress.getAllByName(it).toList() },
            dohLookup = { queryDoHHost(it) }
        )
    }

    /**
     * Risoluzione centralizzata con lookup iniettabili (usata da unit test).
     * Prova prima il sistema, poi il DoH; i risultati vengono cachati (TTL 5 min).
     */
    fun resolve(
        host: String,
        systemLookup: (String) -> List<InetAddress>,
        dohLookup: (String) -> List<InetAddress>,
    ): List<InetAddress> {
        val cached = cache[host]
        if (cached != null && cached.expiresAt > System.currentTimeMillis()) {
            return cached.addrs
        }
        var addrs: List<InetAddress> = emptyList()
        try {
            val sys = systemLookup(host)
            if (sys.isNotEmpty()) addrs = sys
        } catch (e: Exception) {
            // il resolver di sistema non risolve (UnknownHostException, timeout, ...): prova DoH
        }
        if (addrs.isEmpty()) {
            addrs = dohLookup(host)
        }
        if (addrs.isEmpty()) {
            throw UnknownHostException("No address for $host")
        }
        cache[host] = CacheEntry(addrs, System.currentTimeMillis() + CACHE_TTL_MS)
        return addrs
    }

    // ---- DoH (Google, poi Cloudflare) ----

    private fun queryDoHHost(host: String): List<InetAddress> {
        val googleA = queryDoH(host, "A")
        if (googleA.isNotEmpty()) return googleA
        val googleAAAA = queryDoH(host, "AAAA")
        if (googleAAAA.isNotEmpty()) return googleAAAA
        val cfA = queryDoHCf(host, "A")
        if (cfA.isNotEmpty()) return cfA
        val cfAAAA = queryDoHCf(host, "AAAA")
        if (cfAAAA.isNotEmpty()) return cfAAAA
        return emptyList()
    }

    private fun urlEncode(s: String): String {
        return URLEncoder.encode(s, "UTF-8")
    }

    private fun queryDoH(host: String, type: String): List<InetAddress> {
        val url = "https://dns.google/resolve?name=" + urlEncode(host) + "&type=" + type
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = DOH_TIMEOUT_MS
            conn.readTimeout = DOH_TIMEOUT_MS
            conn.setRequestProperty("Accept", "application/dns-json")
            val code = conn.responseCode
            if (code !in 200..299) return emptyList()
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            parseDnsJson(text)
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun queryDoHCf(host: String, type: String): List<InetAddress> {
        val url = "https://1.1.1.1/dns-query?name=" + urlEncode(host) + "&type=" + type
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = DOH_TIMEOUT_MS
            conn.readTimeout = DOH_TIMEOUT_MS
            conn.setRequestProperty("Accept", "application/dns-json")
            val code = conn.responseCode
            if (code !in 200..299) return emptyList()
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            parseDnsJson(text)
        } catch (e: Exception) {
            emptyList()
        }
    }

    // Parse a dns-json response (Google: {"Answer":[{"data":...}]}; Cloudflare: {"Result":[{"Answer":[{"data":...}]}]})
    private fun parseDnsJson(text: String): List<InetAddress> {
        return try {
            val json = JSONObject(text)
            val sections = if (json.has("Answer")) json.getJSONArray("Answer") else json.getJSONArray("Result")
            val addrs = mutableListOf<InetAddress>()
            for (i in 0 until sections.length()) {
                val element = sections.getJSONObject(i)
                if (element.has("Answer")) {
                    val inner = element.getJSONArray("Answer")
                    for (j in 0 until inner.length()) {
                        addAddress(inner.getJSONObject(j), addrs)
                    }
                } else {
                    addAddress(element, addrs)
                }
            }
            addrs.distinct()
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun addAddress(entry: JSONObject, addrs: MutableList<InetAddress>) {
        try {
            val data = entry.getString("data")
            addrs.add(InetAddress.getByName(data))
        } catch (e: Exception) {
            // ignora record non validi
        }
    }
}
