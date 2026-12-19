package com.example.proxy

import com.example.data.ProxyConfig
import com.example.data.TokenEntity
import com.example.data.TokenParser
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
import java.util.UUID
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
    val source: String // "upstream:<path>" or "builtin"
)

data class TokenRefreshResult(
    val ok: Boolean,
    val updatedToken: TokenEntity? = null,
    val message: String = ""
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

    /**
     * Extracts a bare hostname for the `X-Domain` header (strips scheme/port/path).
     * WorkBuddy / CodeBuddy expects e.g. `copilot.tencent.com`, never `https://copilot.tencent.com`.
     */
    fun extractDomainHost(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
        return withScheme.toHttpUrlOrNull()?.host?.lowercase()
            ?: trimmed.substringAfter("://").substringBefore('/').substringBefore(':').lowercase()
    }

    fun isInternationalRealm(baseUrlOrHost: String): Boolean {
        val host = extractDomainHost(baseUrlOrHost)
        return host.contains("workbuddy.ai") || host.contains("codebuddy.ai")
    }

    /**
     * Matches workbuddy2api-panel realm split:
     * domestic `copilot.tencent.com` routes billing/resource queries to `www.codebuddy.cn`.
     */
    fun resolveBillingBaseUrl(chatBaseUrl: String): String {
        val host = extractDomainHost(chatBaseUrl)
        return if (host == "copilot.tencent.com") "https://www.codebuddy.cn" else chatBaseUrl.trimEnd('/')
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

    private fun applyWorkBuddyHeaders(
        builder: Request.Builder,
        token: TokenEntity,
        config: ProxyConfig,
        targetBaseUrl: String,
        incomingHeaders: Map<String, String> = emptyMap(),
        includeAgentPurpose: Boolean = true
    ) {
        val domainHost = extractDomainHost(
            config.defaultDomain.takeIf { it.isNotBlank() }
                ?: token.domain?.takeIf { it.isNotBlank() }
                ?: targetBaseUrl
        )
        val isIntl = isInternationalRealm(targetBaseUrl) || isInternationalRealm(domainHost)
        val defaultUa = if (isIntl) ProxyConfig.DEFAULT_INTL_USER_AGENT else ProxyConfig.DEFAULT_USER_AGENT
        val effectiveUa = if (config.customUserAgent.isBlank() || config.customUserAgent == ProxyConfig.LEGACY_USER_AGENT) {
            defaultUa
        } else {
            config.customUserAgent
        }

        builder.header("Authorization", "Bearer ${token.accessToken}")
        builder.header("User-Agent", effectiveUa)
        builder.header("X-Product", "SaaS")
        if (domainHost.isNotBlank()) {
            builder.header("X-Domain", domainHost)
        }
        builder.header("X-IDE-Type", if (isIntl) "WorkBuddy" else "CLI")
        builder.header("X-IDE-Name", "WorkBuddy")
        builder.header("X-IDE-Version", ProxyConfig.CLIENT_VERSION)
        if (includeAgentPurpose) {
            builder.header("X-Agent-Purpose", "conversation")
        }
        val reqId = incomingHeaders["x-request-id"]?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        builder.header("X-Request-ID", reqId)
        val convId = incomingHeaders["x-conversation-id"]?.takeIf { it.isNotBlank() }
        if (convId != null) {
            builder.header("X-Conversation-ID", convId)
        }
        if (!token.uid.isNullOrBlank()) {
            builder.header("X-User-Id", token.uid)
        }
        if (!token.enterpriseId.isNullOrBlank()) {
            builder.header("X-Enterprise-Id", token.enterpriseId)
        }
        // Disable upstream gzip so SSE streams & byte length stay clean and direct
        builder.header("Accept-Encoding", "identity")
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

        // Forward safe headers only; strip client SDK fingerprints & auth/cookie headers
        for ((key, value) in incomingHeaders) {
            val lower = key.lowercase()
            if (lower in STRIPPED_REQUEST_HEADERS ||
                lower.startsWith("x-stainless-") ||
                lower.startsWith("openai-") ||
                lower.startsWith("anthropic-")
            ) continue
            reqBuilder.header(key, value)
        }

        applyWorkBuddyHeaders(
            builder = reqBuilder,
            token = token,
            config = config,
            targetBaseUrl = baseUrl,
            incomingHeaders = incomingHeaders,
            includeAgentPurpose = true
        )

        getClient(config.requestTimeoutSeconds).newCall(reqBuilder.build()).execute()
    }

    /**
     * Refreshes an expired or 401 WorkBuddy/CodeBuddy accessToken using `/v2/plugin/auth/token/refresh`.
     */
    suspend fun refreshAccessToken(token: TokenEntity, config: ProxyConfig): TokenRefreshResult =
        withContext(Dispatchers.IO) {
            val refresh = token.refreshToken?.trim().orEmpty()
            if (refresh.isEmpty()) {
                return@withContext TokenRefreshResult(false, message = "缺少 refreshToken，无法自动刷新")
            }
            val baseUrl = resolveBaseUrlForToken(token, config)
            val validationError = validateUpstreamUrl(baseUrl, config.port)
            if (validationError != null) {
                return@withContext TokenRefreshResult(false, message = validationError)
            }
            try {
                val payloadJson = anyAdapter.toJson(mapOf("refreshToken" to refresh))
                val reqBuilder = Request.Builder()
                    .url("$baseUrl/v2/plugin/auth/token/refresh")
                    .post(payloadJson.toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull()))
                    .header("Accept", "application/json")
                    .header("X-Refresh-Token", refresh)
                applyWorkBuddyHeaders(
                    builder = reqBuilder,
                    token = token,
                    config = config,
                    targetBaseUrl = baseUrl,
                    includeAgentPurpose = false
                )

                getClient(15).newCall(reqBuilder.build()).execute().use { resp ->
                    val bodyText = resp.body?.string().orEmpty()
                    if (resp.code !in 200..299) {
                        return@withContext TokenRefreshResult(false, message = "刷新失败 (HTTP ${resp.code})")
                    }
                    val parsed = TokenParser.parse(bodyText, token.sourceFile).tokens.firstOrNull()
                        ?: return@withContext TokenRefreshResult(false, message = "刷新响应未包含新的 accessToken")

                    val now = System.currentTimeMillis()
                    val newToken = token.copy(
                        accessToken = parsed.accessToken,
                        refreshToken = parsed.refreshToken?.takeIf { it.isNotBlank() } ?: refresh,
                        tokenHash = TokenParser.sha256(parsed.accessToken),
                        maskedToken = TokenParser.maskToken(parsed.accessToken),
                        expiresAtMs = parsed.expiresAtMs,
                        status = com.example.data.TokenStatus.ACTIVE,
                        cooldownUntilMs = 0L,
                        consecutiveFailures = 0,
                        lastError = null,
                        updatedAtMs = now
                    )
                    TokenRefreshResult(true, updatedToken = newToken, message = "Token 自动刷新成功")
                }
            } catch (e: Exception) {
                TokenRefreshResult(false, message = "刷新网络异常：${e.javaClass.simpleName}")
            }
        }

    /**
     * Probes token validity using real workbuddy2api-panel endpoints:
     * configured path -> `/v3/config` -> `/v2/enterprises/personal/models` ->
     * `www.codebuddy.cn/v2/billing/meter/get-user-resource` -> `{base}/v2/billing/meter/get-user-resource` ->
     * `/v2/models` -> `/v1/models`.
     */
    suspend fun probeToken(token: TokenEntity, config: ProxyConfig): UpstreamProbeOutcome =
        withContext(Dispatchers.IO) {
            val startMs = System.currentTimeMillis()
            val baseUrl = resolveBaseUrlForToken(token, config)
            val validationError = validateUpstreamUrl(baseUrl, config.port)
            if (validationError != null) {
                return@withContext UpstreamProbeOutcome(false, 0, 0L, validationError)
            }
            val billingBase = resolveBillingBaseUrl(baseUrl)

            val configuredPath = config.healthProbePath.trim().let {
                if (it.isBlank()) "/v3/config" else if (it.startsWith("/")) it else "/$it"
            }

            data class ProbeTarget(val url: String, val displayPath: String, val method: String)

            val candidates = buildList {
                if (configuredPath != "/v2/models") {
                    add(ProbeTarget("$baseUrl$configuredPath", configuredPath, "GET"))
                }
                add(ProbeTarget("$baseUrl/v3/config", "/v3/config", "GET"))
                add(ProbeTarget("$baseUrl/v2/enterprises/personal/models", "/v2/enterprises/personal/models", "GET"))
                add(ProbeTarget("$billingBase/v2/billing/meter/get-user-resource", "/v2/billing/meter/get-user-resource", "POST"))
                if (billingBase != baseUrl) {
                    add(ProbeTarget("$baseUrl/v2/billing/meter/get-user-resource", "/v2/billing/meter/get-user-resource", "POST"))
                }
                add(ProbeTarget("$baseUrl/v2/models", "/v2/models", "GET"))
                add(ProbeTarget("$baseUrl/v1/models", "/v1/models", "GET"))
            }.distinctBy { "${it.method}:${it.url}" }

            val http = getClient(15)
            val emptyJsonBody = "{}".toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull())
            var lastStatus = 404
            var lastPath = configuredPath
            var networkException: Exception? = null

            for (target in candidates) {
                lastPath = target.displayPath
                try {
                    val reqBuilder = Request.Builder()
                        .url(target.url)
                        .method(target.method, if (target.method == "POST") emptyJsonBody else null)
                        .header("Accept", "application/json")
                    applyWorkBuddyHeaders(
                        builder = reqBuilder,
                        token = token,
                        config = config,
                        targetBaseUrl = if (target.url.startsWith(billingBase)) billingBase else baseUrl,
                        includeAgentPurpose = false
                    )

                    http.newCall(reqBuilder.build()).execute().use { resp ->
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
                                matchedPath = target.displayPath
                            )
                        }
                        if (code == 429) {
                            return@withContext UpstreamProbeOutcome(
                                ok = false,
                                statusCode = 429,
                                latencyMs = latency,
                                message = "触发限流 (HTTP 429)",
                                matchedPath = target.displayPath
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
                                    matchedPath = target.displayPath
                                )
                            }
                            return@withContext UpstreamProbeOutcome(
                                ok = true,
                                statusCode = code,
                                latencyMs = latency,
                                message = "可用 (HTTP $code · ${target.displayPath})",
                                matchedPath = target.displayPath
                            )
                        }
                        return@withContext UpstreamProbeOutcome(
                            ok = false,
                            statusCode = code,
                            latencyMs = latency,
                            message = "异常响应 (HTTP $code · ${target.displayPath})",
                            matchedPath = target.displayPath
                        )
                    }
                } catch (e: Exception) {
                    networkException = e
                    // Keep trying other domains (e.g. if codebuddy.cn is unreachable)
                }
            }

            val latency = System.currentTimeMillis() - startMs
            if (lastStatus == 404 && networkException != null) {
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
     * Fetches the available model list from real WorkBuddy endpoints (`/v3/config`,
     * `/v2/enterprises/personal/models`, `/v2/models`, `/v1/models`) using aligned headers,
     * falling back to the built-in catalog so OpenAI-compatible clients never hit 404.
     */
    suspend fun fetchModels(token: TokenEntity?, config: ProxyConfig): ModelCatalogResult =
        withContext(Dispatchers.IO) {
            if (token != null) {
                val baseUrl = resolveBaseUrlForToken(token, config)
                if (validateUpstreamUrl(baseUrl, config.port) == null) {
                    val candidates = listOf(
                        "/v3/config",
                        "/v2/enterprises/personal/models",
                        "/v2/models",
                        "/v1/models"
                    )
                    val http = getClient(15)
                    for (path in candidates) {
                        try {
                            val reqBuilder = Request.Builder()
                                .url("$baseUrl$path")
                                .get()
                                .header("Accept", "application/json")
                            applyWorkBuddyHeaders(
                                builder = reqBuilder,
                                token = token,
                                config = config,
                                targetBaseUrl = baseUrl,
                                includeAgentPurpose = false
                            )
                            http.newCall(reqBuilder.build()).execute().use { resp ->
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
            collectModelIds(root, out, depth = 0)
            out.toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun collectModelIds(node: Any?, out: MutableSet<String>, depth: Int) {
        if (depth > 5 || node == null) return
        when (node) {
            is Map<*, *> -> {
                for (key in MODEL_LIST_KEYS) {
                    val v = node[key]
                    if (v is List<*>) {
                        collectModelList(v, out)
                    } else if (v is Map<*, *>) {
                        collectModelIds(v, out, depth + 1)
                    }
                }
                val data = node["data"]
                if (data is List<*>) {
                    collectModelList(data, out)
                } else if (data is Map<*, *>) {
                    collectModelIds(data, out, depth + 1)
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
                    if (s.isNotEmpty() && s.length <= 120 && !s.contains(' ')) out.add(s)
                }
                is Map<*, *> -> {
                    val candidate = (
                        item["id"] ?: item["model"] ?: item["modelId"] ?: item["model_id"] ?: item["name"]
                        )?.toString()?.trim()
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
                codeNum == 401 || codeNum == 403 || codeNum == 10001 || codeNum == 10003 || codeNum == 11128 -> {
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
        private val MODEL_LIST_KEYS = listOf("models", "availableModels", "modelConfigs", "modelList", "list")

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
            "x-api-key",
            "cookie",
            "connection",
            "keep-alive",
            "proxy-authenticate",
            "te",
            "trailer",
            "transfer-encoding",
            "upgrade",
            "content-length",
            "accept-encoding",
            "user-agent",
            "origin",
            "referer",
            "http-referer",
            "x-title"
        )
    }
}
