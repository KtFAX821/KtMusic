package com.neomusic.qq.data.qq

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * 音源协议层通用 HTTP 封装（已脱敏）。
 *
 * 请求头中的 User-Agent / Referer / Origin 均由 [MusicSourceConfig] 统一配置，
 * 支持 JSON、表单提交与 JSONP 剥壳解析。
 */
class QQHttp(private val client: OkHttpClient = defaultClient()) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun getJson(url: String, query: List<Pair<String, String>>, cred: QQCredential?): JsonElement =
        execute(url.toHttpUrl().newBuilder().apply { addAll(query) }.build(), cred, null, null)

    suspend fun getText(url: String, query: List<Pair<String, String>>, cred: QQCredential?): String {
        val builder = url.toHttpUrl().newBuilder().apply { addAll(query) }
        return executeText(builder.build(), cred)
    }

    suspend fun postJson(url: String, body: String, cred: QQCredential?): JsonElement =
        execute(url.toHttpUrl(), cred, body, JSON_TYPE)

    suspend fun postForm(url: String, fields: List<Pair<String, String>>, cred: QQCredential?): JsonElement {
        val body = fields.joinToString("&") { (name, value) ->
            name.encode() + "=" + value.encode()
        }
        return execute(url.toHttpUrl(), cred, body, FORM_TYPE)
    }

    /** 表单 POST 并直接返回原始文本（用于 XML 等非 JSON 响应）。 */
    suspend fun postFormText(url: String, fields: List<Pair<String, String>>, cred: QQCredential?): String {
        val body = fields.joinToString("&") { (name, value) -> name.encode() + "=" + value.encode() }
        return executeText(url.toHttpUrl(), cred, body, FORM_TYPE)
    }

    private fun HttpUrl.Builder.addAll(query: List<Pair<String, String>>) {
        query.forEach { (name, value) -> addQueryParameter(name, value) }
    }

    private fun String.encode(): String = URLEncoder.encode(this, "UTF-8")

    private suspend fun execute(url: HttpUrl, cred: QQCredential?, body: String?, contentType: String?): JsonElement {
        val text = executeText(url, cred, body, contentType)
        return try {
            json.parseToJsonElement(peel(text))
        } catch (error: Exception) {
            throw QQMusicException.Malformed()
        }
    }

    private suspend fun executeText(
        url: HttpUrl,
        cred: QQCredential?,
        body: String? = null,
        contentType: String? = null,
    ): String {
        val request = Request.Builder()
            .url(url)
            .apply {
                val ua = MusicSourceConfig.userAgent.trim()
                if (ua.isNotEmpty()) header("User-Agent", ua)
                val ref = MusicSourceConfig.referer.trim()
                if (ref.isNotEmpty()) header("Referer", ref)
                val orig = MusicSourceConfig.origin.trim()
                if (orig.isNotEmpty()) header("Origin", orig)
                header("Accept", "application/json, text/plain, */*")
                header("Accept-Language", "zh-CN,zh;q=0.9")
                if (cred != null && cred.cookie.isNotEmpty()) {
                    val cookie = buildString {
                        append(cred.cookie.trim().trimEnd(';'))
                        if (!cred.cookie.contains("qqmusic_key=")) {
                            append("; qqmusic_key=").append(cred.musicKey)
                        }
                        if (!cred.cookie.contains("qqmusic_uin=")) {
                            append("; qqmusic_uin=").append(cred.uin)
                        }
                    }
                    header("Cookie", cookie)
                }
                when {
                    body != null && contentType != null -> post(body.toRequestBody(contentType.toMediaType()))
                    else -> get()
                }
            }
            .build()
        return withContext(Dispatchers.IO) {
            var lastError: Exception? = null
            repeat(3) { attempt ->
                try {
                    client.newCall(request).execute().use { response ->
                        if (response.code == 401 || response.code == 403) throw QQMusicException.NotLoggedIn()
                        if (response.code >= 500 && attempt == 0) {
                            android.util.Log.w("QQHttp", "HTTP ${response.code} ${url.encodedPath}, retry")
                            lastError = QQMusicException.Http(response.code)
                            return@use
                        }
                        if (!response.isSuccessful) throw QQMusicException.Http(response.code)
                        lastError = null
                        return@withContext response.body?.string().orEmpty()
                    }
                    if (lastError != null) kotlinx.coroutines.delay(400)
                } catch (error: IOException) {
                    IPv4FirstDns.markHostFailed(url.host)
                    IPv4FirstDns.markIpFailed(error.message)
                    runCatching { client.connectionPool.evictAll() }
                    lastError = QQMusicException.Http(0)
                    if (attempt < 2) kotlinx.coroutines.delay(if (attempt == 0) 250L else 600L)
                }
            }
            throw lastError ?: QQMusicException.Http(0)
        }
    }

    private fun peel(text: String): String = peelJsonp(text)

    companion object {
        /** 剥离 JSONP 外层回调包装。 */
        internal fun peelJsonp(text: String): String =
            jsonp.find(text)?.groupValues?.get(1) ?: text

        private const val JSON_TYPE = "application/json; charset=utf-8"
        private const val FORM_TYPE = "application/x-www-form-urlencoded; charset=utf-8"
        private val jsonp = Regex("""^[^(]*\((\{.*\}|\[.*\])\)\s*;?\s*$""", RegexOption.DOT_MATCHES_ALL)

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .dns(IPv4FirstDns())
            .retryOnConnectionFailure(true)
            .connectionPool(okhttp3.ConnectionPool(12, 25, TimeUnit.SECONDS))
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .build()
    }
}
