package com.example.proxy

import com.example.data.ProxyConfig
import com.example.data.TokenEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.TimeUnit

data class UpstreamProbeOutcome(
    val ok: Boolean,
    val statusCode: Int,
    val latencyMs: Long,
    val message: String
)

class UpstreamClient {

    @Volatile
    private var currentTimeoutSec: Int = 120

    @Volatile
    private var client: OkHttpClient = buildClient(120)

    private fun buildClient(timeoutSec: Int): OkHttpClient {
        val safeTimeout = timeoutSec.coerceIn(15, 300).toLong()
        return OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .readTimeout(safeTimeout, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(true)
            .build()
    }

    private fun getClient(timeoutSec: Int): OkHttpClient {
        if (timeoutSec != currentTimeoutSec) {
            synchronized(this) {
                if (timeoutSec != currentTimeoutSec) {
                    currentTimeoutSec = timeoutSec
                    client = buildClient(timeoutSec)
                }
            }
        }
        return client
    }

    fun validateUpstreamUrl(url: String, localPort: Int): String? {
        val trimmed = url.trim().trimEnd('/')
        if (trimmed.isEmpty()) return "上游地址不能为空"
        val parsed = trimmed.toHttpUrlOrNull() ?: return "上游 URL 格式无效"
        if (parsed.scheme != "https" && parsed.scheme != "http") {
            return "仅支持 https:// 或 http:// 协议"
        }
        val host = parsed.host.lowercase()
        if (host == "169.254.169.254" || host == "metadata.google.internal") {
            return "禁止指向云元数据地址"
        }
        if ((host == "127.0.0.1" || host == "localhost" || host == "::1") && parsed.port == localPort) {
            return "上游地址不能指向当前代理自身端口（会造成死循环）"
        }
        if (parsed.scheme == "http" && host != "127.0.0.1" && host != "localhost" && !isPrivateLanIp(host)) {
            return "公网上游地址必须使用 https:// 加密协议"
        }
        return null
    }

    private fun isPrivateLanIp(host: String): Boolean {
        return try {
            val addr = InetAddress.getByName(host)
            addr.isSiteLocalAddress || addr.isLoopbackAddress
        } catch (_: Exception) {
            false
        }
    }

    fun mapTargetPath(incomingPath: String, query: String?, rewriteV1ToV2: Boolean): String {
        val cleanPath = if (incomingPath.startsWith("/")) incomingPath else "/$incomingPath"
        val rewritten = if (rewriteV1ToV2) {
            when {
                cleanPath == "/v1/chat/completions" -> "/v2/chat/completions"
                cleanPath == "/v1/completions" -> "/v2/completions"
                cleanPath == "/v1/models" -> "/v2/models"
                cleanPath.startsWith("/v1/models/") -> "/v2/models/" + cleanPath.removePrefix("/v1/models/")
                else -> cleanPath
            }
        } else {
            cleanPath
        }
        return if (!query.isNullOrBlank()) "$rewritten?$query" else rewritten
    }

    suspend fun forwardRequest(
        method: String,
        targetPathWithQuery: String,
        incomingHeaders: Map<String, String>,
        bodyBytes: ByteArray?,
        token: TokenEntity,
        config: ProxyConfig
    ): Response = withContext(Dispatchers.IO) {
        val baseUrl = resolveBaseUrlForToken(token, config)
        val validationError = validateUpstreamUrl(baseUrl, config.port)
        require(validationError == null) { validationError ?: "上游地址校验失败" }

        val fullUrl = "$baseUrl$targetPathWithQuery"
        val mediaType = incomingHeaders["content-type"]?.toMediaTypeOrNull()
            ?: "application/json; charset=utf-8".toMediaTypeOrNull()

        val requestBody = when (method.uppercase()) {
            "GET", "HEAD", "DELETE" -> null
            else -> (bodyBytes ?: ByteArray(0)).toRequestBody(mediaType)
        }

        val reqBuilder = Request.Builder()
            .url(fullUrl)
            .method(method.uppercase(), requestBody)

        // Forward safe non-hop-by-hop headers (strip client Authorization / Host / Cookie)
        for ((key, value) in incomingHeaders) {
            val lower = key.lowercase()
            if (lower in STRIPPED_REQUEST_HEADERS) continue
            reqBuilder.header(key, value)
        }

        // Inject selected WorkBuddy access_token & optional identity headers
        reqBuilder.header("Authorization", "Bearer ${token.accessToken}")
        if (!token.uid.isNullOrBlank()) {
            reqBuilder.header("X-User-Id", token.uid)
        }
        if (!token.enterpriseId.isNullOrBlank()) {
            reqBuilder.header("X-Enterprise-Id", token.enterpriseId)
        }
        val domainHeader = token.domain?.takeIf { it.isNotBlank() } ?: config.defaultDomain.takeIf { it.isNotBlank() }
        if (domainHeader != null) {
            reqBuilder.header("X-Domain", domainHeader)
        }
        if (config.customUserAgent.isNotBlank()) {
            reqBuilder.header("User-Agent", config.customUserAgent)
        }
        // Disable upstream gzip so SSE streams & byte length stay clean and direct
        reqBuilder.header("Accept-Encoding", "identity")

        getClient(config.requestTimeoutSeconds).newCall(reqBuilder.build()).execute()
    }

    suspend fun probeToken(token: TokenEntity, config: ProxyConfig): UpstreamProbeOutcome =
        withContext(Dispatchers.IO) {
            val startMs = System.currentTimeMillis()
            try {
                val baseUrl = resolveBaseUrlForToken(token, config)
                val validationError = validateUpstreamUrl(baseUrl, config.port)
                if (validationError != null) {
                    return@withContext UpstreamProbeOutcome(false, 0, 0L, validationError)
                }
                val probePath = config.healthProbePath.trim().let {
                    if (it.startsWith("/")) it else "/$it"
                }
                val req = Request.Builder()
                    .url("$baseUrl$probePath")
                    .get()
                    .header("Authorization", "Bearer ${token.accessToken}")
                    .header("Accept", "application/json")
                    .apply {
                        if (!token.uid.isNullOrBlank()) header("X-User-Id", token.uid)
                        if (config.customUserAgent.isNotBlank()) header("User-Agent", config.customUserAgent)
                    }
                    .build()

                getClient(15).newCall(req).execute().use { resp ->
                    val latency = System.currentTimeMillis() - startMs
                    val code = resp.code
                    val ok = code in 200..299
                    val msg = when {
                        ok -> "可用 (HTTP $code)"
                        code == 401 || code == 403 -> "鉴权失败 (HTTP $code)，可能已失效"
                        code == 429 -> "触发限流 (HTTP 429)"
                        code == 404 -> "探测路径不存在 (HTTP 404)，可在设置中调整探测路径"
                        else -> "异常响应 (HTTP $code)"
                    }
                    UpstreamProbeOutcome(ok, code, latency, msg)
                }
            } catch (e: Exception) {
                val latency = System.currentTimeMillis() - startMs
                UpstreamProbeOutcome(
                    ok = false,
                    statusCode = 0,
                    latencyMs = latency,
                    message = "连接失败：${e.javaClass.simpleName}"
                )
            }
        }

    private fun resolveBaseUrlForToken(token: TokenEntity, config: ProxyConfig): String {
        val candidate = token.domain?.trim()?.trimEnd('/')
        if (!candidate.isNullOrBlank() && (candidate.startsWith("https://") || candidate.startsWith("http://"))) {
            return try {
                val uri = URI(candidate)
                if (!uri.host.isNullOrBlank()) candidate else config.normalizedUpstream
            } catch (_: Exception) {
                config.normalizedUpstream
            }
        }
        return config.normalizedUpstream
    }

    companion object {
        private val STRIPPED_REQUEST_HEADERS = setOf(
            "host",
            "authorization",
            "proxy-authorization",
            "cookie",
            "connection",
            "keep-alive",
            "proxy-authenticate",
            "te",
            "trailer",
            "transfer-encoding",
            "upgrade",
            "content-length",
            "accept-encoding"
        )
    }
}
