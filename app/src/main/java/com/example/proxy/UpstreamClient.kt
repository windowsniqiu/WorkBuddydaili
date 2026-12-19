package com.example.proxy

import com.example.data.ProxyConfig
import com.example.data.TokenEntity
import com.squareup.moshi.Moshi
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
    val message: String,
    val matchedPath: String = ""
)

data class ModelCatalogResult(
    val modelIds: List<String>,
    val source: String // "upstream" or "builtin"
)

class UpstreamClient {

    private val moshi = Moshi.Builder().build()
    private val anyAdapter = moshi.adapter(Any::class.java)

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

    /**
     * Probes token validity using the configured path first, and automatically falls back across
     * real WorkBuddy / CodeBuddy endpoints when the upstream returns HTTP 404/405.
     */
    suspend fun probeToken(token: TokenEntity, config: ProxyConfig): UpstreamProbeOutcome =
        withContext(Dispatchers.IO) {
            val startMs = System.currentTimeMillis()
            val baseUrl = resolveBaseUrlForToken(token, config)
            val validationError = validateUpstreamUrl(baseUrl, config.port)
            if (validationError != null) {
                return@withContext UpstreamProbeOutcome(false, 0, 0L, validationError)
            }

            val configuredPath = config.healthProbePath.trim().let {
                if (it.isBlank()) "/v2/models" else if (it.startsWith("/")) it else "/$it"
            }

            val candidates = buildList {
                add(configuredPath to "GET")
                add("/v2/models" to "GET")
                add("/v1/models" to "GET")
                add("/v2/billing/meter/get-user-resource" to "POST")
                add("/v2/billing/meter/get-user-resource" to "GET")
                add("/v3/config" to "GET")
            }.distinct()

            val http = getClient(15)
            val emptyJsonBody = "{}".toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull())
            var lastStatus = 404
            var lastPath = configuredPath
            var networkException: Exception? = null

            for ((path, method) in candidates) {
                lastPath = path
                try {
                    val req = Request.Builder()
                        .url("$baseUrl$path")
                        .method(method, if (method == "POST") emptyJsonBody else null)
                        .header("Authorization", "Bearer ${token.accessToken}")
                        .header("Accept", "application/json")
                        .header("Accept-Encoding", "identity")
                        .apply {
                            if (!token.uid.isNullOrBlank()) header("X-User-Id", token.uid)
                            if (!token.enterpriseId.isNullOrBlank()) header("X-Enterprise-Id", token.enterpriseId)
                            val domainHeader = token.domain?.takeIf { it.isNotBlank() }
                                ?: config.defaultDomain.takeIf { it.isNotBlank() }
                            if (domainHeader != null) header("X-Domain", domainHeader)
                            if (config.customUserAgent.isNotBlank()) header("User-Agent", config.customUserAgent)
                        }
                        .build()

                    http.newCall(req).execute().use { resp ->
                        val latency = System.currentTimeMillis() - startMs
                        val code = resp.code
                        lastStatus = code
                        if (code == 404 || code == 405) {
                            return@use
                        }
                        if (code == 401 || code == 403) {
                            return@withContext UpstreamProbeOutcome(
                                ok = false,
                                statusCode = code,
                                latencyMs = latency,
                                message = "鉴权失败 (HTTP $code)，Token 可能已失效",
                                matchedPath = path
                            )
                        }
                        if (code == 429) {
                            return@withContext UpstreamProbeOutcome(
                                ok = false,
                                statusCode = 429,
                                latencyMs = latency,
                                message = "触发限流 (HTTP 429)",
                                matchedPath = path
                            )
                        }
                        if (code in 200..299) {
                            val bodyText = resp.body?.string().orEmpty()
                            val authErr = detectJsonAuthError(bodyText)
                            if (authErr != null) {
                                return@withContext UpstreamProbeOutcome(
                                    ok = false,
                                    statusCode = 401,
                                    latencyMs = latency,
                                    message = "鉴权失败：$authErr",
                                    matchedPath = path
                                )
                            }
                            return@withContext UpstreamProbeOutcome(
                                ok = true,
                                statusCode = code,
                                latencyMs = latency,
                                message = "可用 (HTTP $code · $path)",
                                matchedPath = path
                            )
                        }
                        return@withContext UpstreamProbeOutcome(
                            ok = false,
                            statusCode = code,
                            latencyMs = latency,
                            message = "异常响应 (HTTP $code · $path)",
                            matchedPath = path
                        )
                    }
                } catch (e: Exception) {
                    networkException = e
                    break
                }
            }

            val latency = System.currentTimeMillis() - startMs
            if (networkException != null) {
                return@withContext UpstreamProbeOutcome(
                    ok = false,
                    statusCode = 0,
                    latencyMs = latency,
                    message = "连接失败：${networkException.javaClass.simpleName}",
                    matchedPath = lastPath
                )
            }
            UpstreamProbeOutcome(
                ok = false,
                statusCode = lastStatus,
                latencyMs = latency,
                message = "未找到可用探测路径 (HTTP $lastStatus)，不影响实际对话转发",
                matchedPath = lastPath
            )
        }

    /**
     * Fetches the available model list from upstream if supported, and falls back to the built-in
     * WorkBuddy / CodeBuddy model catalog so OpenAI-compatible clients never fail with 404.
     */
    suspend fun fetchModels(token: TokenEntity?, config: ProxyConfig): ModelCatalogResult =
        withContext(Dispatchers.IO) {
            if (token != null) {
                val baseUrl = resolveBaseUrlForToken(token, config)
                if (validateUpstreamUrl(baseUrl, config.port) == null) {
                    val candidates = listOf("/v2/models", "/v1/models", "/v3/config")
                    val http = getClient(15)
                    for (path in candidates) {
                        try {
                            val req = Request.Builder()
                                .url("$baseUrl$path")
                                .get()
                                .header("Authorization", "Bearer ${token.accessToken}")
                                .header("Accept", "application/json")
                                .header("Accept-Encoding", "identity")
                                .apply {
                                    if (!token.uid.isNullOrBlank()) header("X-User-Id", token.uid)
                                    if (!token.enterpriseId.isNullOrBlank()) header("X-Enterprise-Id", token.enterpriseId)
                                    val domainHeader = token.domain?.takeIf { it.isNotBlank() }
                                        ?: config.defaultDomain.takeIf { it.isNotBlank() }
                                    if (domainHeader != null) header("X-Domain", domainHeader)
                                    if (config.customUserAgent.isNotBlank()) header("User-Agent", config.customUserAgent)
                                }
                                .build()
                            http.newCall(req).execute().use { resp ->
                                if (resp.code in 200..299) {
                                    val bodyText = resp.body?.string().orEmpty()
                                    val extracted = extractModelIdsFromJson(bodyText)
                                    if (extracted.isNotEmpty()) {
                                        return@withContext ModelCatalogResult(
                                            modelIds = extracted,
                                            source = "upstream:$path"
                                        )
                                    }
                                }
                            }
                        } catch (_: Exception) {
                            // Continue to next candidate or fallback catalog
                        }
                    }
                }
            }
            ModelCatalogResult(
                modelIds = DEFAULT_WORKBUDDY_MODELS,
                source = "builtin"
            )
        }

    fun extractModelIdsFromJson(jsonText: String): List<String> {
        val trimmed = jsonText.trim()
        if (trimmed.isEmpty()) return emptyList()
        return try {
            val root = anyAdapter.fromJson(trimmed) ?: return emptyList()
            val out = LinkedHashSet<String>()
            collectModelIds(root, out)
            out.toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun collectModelIds(node: Any?, out: MutableSet<String>) {
        when (node) {
            is Map<*, *> -> {
                val data = node["data"]
                val models = node["models"]
                when {
                    data is List<*> -> collectModelList(data, out)
                    data is Map<*, *> -> {
                        val nestedModels = data["models"]
                        if (nestedModels is List<*>) {
                            collectModelList(nestedModels, out)
                        }
                        val nestedList = data["list"]
                        if (nestedList is List<*>) {
                            collectModelList(nestedList, out)
                        }
                    }
                }
                if (models is List<*>) {
                    collectModelList(models, out)
                }
            }
            is List<*> -> collectModelList(node, out)
        }
    }

    private fun collectModelList(list: List<*>, out: MutableSet<String>) {
        for (item in list) {
            when (item) {
                is String -> {
                    val s = item.trim()
                    if (s.isNotEmpty() && s.length <= 120) out.add(s)
                }
                is Map<*, *> -> {
                    val candidate = (item["id"] ?: item["model"] ?: item["modelId"] ?: item["name"])?.toString()?.trim()
                    if (!candidate.isNullOrEmpty() && candidate.length <= 120 && !candidate.contains(' ')) {
                        out.add(candidate)
                    }
                }
            }
        }
    }

    private fun detectJsonAuthError(bodyText: String): String? {
        val trimmed = bodyText.trim()
        if (!trimmed.startsWith("{")) return null
        return try {
            val map = anyAdapter.fromJson(trimmed) as? Map<*, *> ?: return null
            val codeNum = (map["code"] as? Number)?.toInt()
            val msg = (map["message"] ?: map["msg"] ?: "").toString()
            val lowerMsg = msg.lowercase()
            when {
                codeNum == 401 || codeNum == 403 || codeNum == 10001 || codeNum == 10003 -> {
                    msg.ifBlank { "code=$codeNum" }
                }
                codeNum != null && codeNum != 0 &&
                    (lowerMsg.contains("unauthorized") || lowerMsg.contains("invalid token") || lowerMsg.contains("expired")) -> {
                    msg.ifBlank { "code=$codeNum" }
                }
                else -> null
            }
        } catch (_: Exception) {
            null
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
        val DEFAULT_WORKBUDDY_MODELS: List<String> = listOf(
            "auto",
            "deepseek-v3",
            "deepseek-v3.2",
            "deepseek-v4-pro",
            "deepseek-v4-flash",
            "glm-5",
            "glm-5-turbo",
            "glm-5.1",
            "kimi-k2.5",
            "kimi-k2.6",
            "kimi-k2.7-code",
            "minimax-m2.5",
            "minimax-m2.7",
            "hy3",
            "hy3-preview"
        )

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
