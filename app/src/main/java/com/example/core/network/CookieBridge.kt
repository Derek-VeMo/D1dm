package com.example.core.network

import android.webkit.CookieManager
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object CookieBridge {

    const val DEFAULT_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    fun createSharedOkHttpClient(): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()

    fun getCookiesForUrl(url: String): String? {
        return runCatching {
            CookieManager.getInstance().getCookie(url)
        }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    fun buildHeadersMap(
        url: String,
        referer: String? = null,
        userAgent: String = DEFAULT_USER_AGENT,
        extraHeaders: Map<String, String> = emptyMap(),
        includeCookies: Boolean = !url.contains("googlevideo.com", ignoreCase = true)
    ): Map<String, String> {
        val map = linkedMapOf<String, String>()
        map["User-Agent"] = userAgent
        if (!referer.isNullOrBlank()) {
            map["Referer"] = referer
        }
        if (includeCookies) {
            getCookiesForUrl(url)?.let { map["Cookie"] = it }
        }
        extraHeaders.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) {
                map[k] = v
            }
        }
        return map
    }

    fun serializeHeaders(headers: Map<String, String>): String? {
        if (headers.isEmpty()) return null
        val obj = JSONObject()
        headers.forEach { (k, v) -> obj.put(k, v) }
        return obj.toString()
    }

    fun deserializeHeaders(json: String?): Map<String, String> {
        if (json.isNullOrBlank()) return emptyMap()
        return runCatching {
            val obj = JSONObject(json)
            val result = linkedMapOf<String, String>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                result[key] = obj.optString(key, "")
            }
            result
        }.getOrDefault(emptyMap())
    }

    fun Request.Builder.applyHeaders(headers: Map<String, String>): Request.Builder {
        var hasUserAgent = false
        headers.forEach { (key, value) ->
            if (key.startsWith("X-D1dm-", ignoreCase = true)) return@forEach
            if (key.equals("User-Agent", ignoreCase = true)) hasUserAgent = true
            if (value.isNotBlank()) {
                header(key, value)
            }
        }
        if (!hasUserAgent) {
            header("User-Agent", DEFAULT_USER_AGENT)
        }
        return this
    }
}
