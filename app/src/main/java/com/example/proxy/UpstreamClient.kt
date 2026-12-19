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

data class TestChatOutcome(
    val ok: Boolean,
    val statusCode: Int,
    val latencyMs: Long,
    val model: String,
    val endpoint: String,
    val message: String
)

data class BalancePackageItem(
    val name: String,
    val remain: Double,
    val total: Double,
    val expireAt: String = ""
)

data class TokenBalanceInfo(
    val ok: Boolean,
    val totalRemain: Double = 0.0,
    val totalCapacity: Double = 0.0,
    val packages: List<BalancePackageItem> = emptyList(),
    val errorMessage: String? = null,
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    val earliestExpireShort: String
        get() = packages
            .mapNotNull { it.expireAt.trim().takeIf { e -> e.isNotEmpty() } }
            .minOrNull()
            ?.take(10)
            .orEmpty()

    val usedRatio: Float
        get() = if (totalCapacity > 0.0) {
            ((totalRemain / totalCapacity).toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

    fun formattedSummary(): String = if (!ok) {
        errorMessage ?: "查询失败"
    } else if (totalCapacity > 0.0) {
        "${UpstreamClient.formatCredits(totalRemain)} / ${UpstreamClient.formatCredits(totalCapacity)}"
    } else {
        UpstreamClient.formatCredits(totalRemain)
    }
}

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
        val reqId = incomingHeaders["x-request-id"]?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()
        builder.header("X-Request-ID", reqId)
        if (includeAgentPurpose) {
            builder.header("X-Agent-Purpose", "conversation")
            val convId = incomingHeaders["x-conversation-id"]?.takeIf { it.isNotBlank() }
                ?: UUID.randomUUID().toString()
            val convReqId = incomingHeaders["x-conversation-request-id"]?.takeIf { it.isNotBlank() }
                ?: UUID.randomUUID().toString()
            val convMsgId = incomingHeaders["x-conversation-message-id"]?.takeIf { it.isNotBlank() }
                ?: UUID.randomUUID().toString()
            builder.header("X-Conversation-ID", convId)
            builder.header("X-Conversation-Request-ID", convReqId)
            builder.header("X-Conversation-Message-ID", convMsgId)
            builder.header("Accept", "text/event-stream, application/json")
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
     * Runs a real end-to-end minimal chat completion request to diagnose exact upstream responses.
     */
    suspend fun runTestChat(
        token: TokenEntity,
        config: ProxyConfig,
        model: String = "auto"
    ): TestChatOutcome = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        val baseUrl = resolveBaseUrlForToken(token, config)
        val validationError = validateUpstreamUrl(baseUrl, config.port)
        if (validationError != null) {
            return@withContext TestChatOutcome(false, 0, 0L, model, baseUrl, validationError)
        }
        val targetPath = if (config.rewriteV1ToV2) "/v2/chat/completions" else "/v1/chat/completions"
        val endpoint = "$baseUrl$targetPath"
        val rawBody = anyAdapter.toJson(
            mapOf(
                "model" to model.ifBlank { "auto" },
                "stream" to true,
                "max_tokens" to 64,
                "messages" to listOf(
                    mapOf("role" to "system", "content" to "You are a helpful AI assistant."),
                    mapOf("role" to "user", "content" to "你好，请只回复OK")
                )
            )
        ).toByteArray(Charsets.UTF_8)

        val adapted = WorkBuddyProtocolAdapter.adaptRequest("POST", targetPath, null, rawBody, config.rewriteV1ToV2)
        try {
            forwardRequest(
                method = "POST",
                targetPathWithQuery = adapted.targetPath,
                incomingHeaders = mapOf("content-type" to "application/json; charset=utf-8"),
                bodyBytes = adapted.upstreamBody,
                token = token,
                config = config
            ).use { resp ->
                val latency = System.currentTimeMillis() - startMs
                val bodyText = resp.body?.string().orEmpty()
                if (resp.code in 200..299) {
                    val sseErr = WorkBuddyProtocolAdapter.extractEmbeddedError(bodyText)
                    if (sseErr != null) {
                        return@withContext TestChatOutcome(false, resp.code, latency, model, endpoint, "上游返回错误：$sseErr")
                    }
                    val agg = WorkBuddyProtocolAdapter.aggregateSseStream(bodyText, model)
                    val reply = agg.content.ifBlank { agg.reasoningContent }.trim().take(120)
                    return@withContext if (reply.isNotBlank()) {
                        TestChatOutcome(true, resp.code, latency, agg.model, endpoint, "回复：$reply")
                    } else {
                        val snippet = bodyText.replace('\n', ' ').replace('\r', ' ').trim().take(200)
                        TestChatOutcome(false, resp.code, latency, model, endpoint, "返回为空：$snippet")
                    }
                }
                val snippet = bodyText.replace('\n', ' ').replace('\r', ' ').trim().take(240)
                TestChatOutcome(
                    ok = false,
                    statusCode = resp.code,
                    latencyMs = latency,
                    model = model,
                    endpoint = endpoint,
                    message = "HTTP ${resp.code}${if (snippet.isNotBlank()) " · $snippet" else ""}"
                )
            }
        } catch (e: Exception) {
            val latency = System.currentTimeMillis() - startMs
            val detail = e.message?.take(160)?.let { " ($it)" }.orEmpty()
            TestChatOutcome(false, 0, latency, model, endpoint, "网络异常：${e.javaClass.simpleName}$detail")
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

    /**
     * Queries WorkBuddy / CodeBuddy account credit balance via `POST /v2/billing/meter/get-user-resource`.
     * Uses `www.codebuddy.cn` for domestic `copilot.tencent.com` accounts (matching workbuddy2api-panel)
     * and falls back to the token's primary base URL if needed.
     */
    suspend fun fetchUserBalance(token: TokenEntity, config: ProxyConfig): TokenBalanceInfo =
        withContext(Dispatchers.IO) {
            val baseUrl = resolveBaseUrlForToken(token, config)
            val validationError = validateUpstreamUrl(baseUrl, config.port)
            if (validationError != null) {
                return@withContext TokenBalanceInfo(ok = false, errorMessage = validationError)
            }
            val billingBase = resolveBillingBaseUrl(baseUrl)
            val targets = listOf(billingBase, baseUrl).distinct()
            val payload = """{"PageNumber":1,"PageSize":50}"""
                .toRequestBody("application/json; charset=utf-8".toMediaTypeOrNull())
            val http = getClient(15)
            var lastError = "未获取到余额信息"

            for (targetBase in targets) {
                try {
                    val reqBuilder = Request.Builder()
                        .url("$targetBase/v2/billing/meter/get-user-resource")
                        .post(payload)
                        .header("Accept", "application/json")
                    applyWorkBuddyHeaders(
                        builder = reqBuilder,
                        token = token,
                        config = config,
                        targetBaseUrl = targetBase,
                        includeAgentPurpose = false
                    )
                    http.newCall(reqBuilder.build()).execute().use { resp ->
                        val bodyText = resp.body?.string().orEmpty()
                        if (resp.code == 401 || resp.code == 403) {
                            return@withContext TokenBalanceInfo(
                                ok = false,
                                errorMessage = "鉴权失败 (HTTP ${resp.code})"
                            )
                        }
                        if (resp.code in 200..299) {
                            val authErr = detectJsonAuthError(bodyText)
                            if (authErr != null) {
                                return@withContext TokenBalanceInfo(
                                    ok = false,
                                    errorMessage = "鉴权失败：$authErr"
                                )
                            }
                            val parsed = parseBalanceResponse(bodyText)
                            if (parsed != null) {
                                return@withContext parsed
                            }
                            lastError = "响应格式未识别"
                        } else {
                            lastError = "HTTP ${resp.code}"
                        }
                    }
                } catch (e: Exception) {
                    lastError = "连接失败：${e.javaClass.simpleName}"
                }
            }
            TokenBalanceInfo(ok = false, errorMessage = lastError)
        }

    fun parseBalanceResponse(jsonText: String): TokenBalanceInfo? {
        val trimmed = jsonText.trim()
        if (!trimmed.startsWith("{")) return null
        return try {
            val root = anyAdapter.fromJson(trimmed) as? Map<*, *> ?: return null
            val accountsList = findAccountsList(root)
            if (accountsList != null) {
                val items = mutableListOf<BalancePackageItem>()
                var sumRemain = 0.0
                var sumTotal = 0.0
                for (entry in accountsList) {
                    val m = entry as? Map<*, *> ?: continue
                    val statusRaw = m["Status"] ?: m["status"]
                    if (isInactivePackageStatus(statusRaw)) continue

                    val name = (
                        m["PackageName"] ?: m["packageName"]
                            ?: m["PackageCode"] ?: m["packageCode"]
                            ?: m["name"] ?: "积分包"
                        ).toString().trim().ifBlank { "积分包" }

                    val cycleTotal = toDoubleOrNull(m["CycleCapacitySize"] ?: m["cycleCapacitySize"]) ?: 0.0
                    val cycleRemain = toDoubleOrNull(m["CycleCapacityRemain"] ?: m["cycleCapacityRemain"])
                    val capTotal = toDoubleOrNull(
                        m["CapacitySize"] ?: m["capacitySize"] ?: m["total"] ?: m["quota"]
                    ) ?: 0.0
                    val capRemain = toDoubleOrNull(
                        m["CapacityRemain"] ?: m["capacityRemain"] ?: m["remain"] ?: m["remaining"] ?: m["balance"]
                    )

                    val (remain, total) = if (cycleTotal > 0.0 || cycleRemain != null) {
                        (cycleRemain ?: 0.0) to cycleTotal
                    } else {
                        (capRemain ?: 0.0) to capTotal
                    }

                    val expireAt = (
                        m["CycleEndTime"] ?: m["cycleEndTime"]
                            ?: m["ExpireTime"] ?: m["expireTime"]
                            ?: m["DeadLine"] ?: m["deadline"] ?: ""
                        ).toString().trim()

                    items.add(
                        BalancePackageItem(
                            name = name,
                            remain = remain.coerceAtLeast(0.0),
                            total = total.coerceAtLeast(0.0),
                            expireAt = expireAt
                        )
                    )
                    sumRemain += remain.coerceAtLeast(0.0)
                    sumTotal += total.coerceAtLeast(0.0)
                }
                return TokenBalanceInfo(
                    ok = true,
                    totalRemain = sumRemain,
                    totalCapacity = sumTotal,
                    packages = items,
                    updatedAtMs = System.currentTimeMillis()
                )
            }

            // Fallback flat balance structure if returned directly
            val dataMap = (root["data"] as? Map<*, *>) ?: root
            val flatRemain = toDoubleOrNull(
                dataMap["creditBalance"] ?: dataMap["CreditBalance"]
                    ?: dataMap["balance"] ?: dataMap["remain"] ?: dataMap["remaining"]
            )
            val flatTotal = toDoubleOrNull(
                dataMap["total"] ?: dataMap["quota"] ?: dataMap["capacity"]
            ) ?: 0.0
            if (flatRemain != null) {
                return TokenBalanceInfo(
                    ok = true,
                    totalRemain = flatRemain.coerceAtLeast(0.0),
                    totalCapacity = flatTotal.coerceAtLeast(0.0),
                    packages = listOf(
                        BalancePackageItem(
                            name = "账户余额",
                            remain = flatRemain.coerceAtLeast(0.0),
                            total = flatTotal.coerceAtLeast(0.0)
                        )
                    ),
                    updatedAtMs = System.currentTimeMillis()
                )
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun findAccountsList(root: Map<*, *>): List<*>? {
        val data = root["data"] as? Map<*, *>
        val dataResp = data?.get("Response") as? Map<*, *>
        val dataRespData = dataResp?.get("Data") as? Map<*, *>
        (dataRespData?.get("Accounts") as? List<*>)?.let { return it }

        val topResp = root["Response"] as? Map<*, *>
        val topRespData = topResp?.get("Data") as? Map<*, *>
        (topRespData?.get("Accounts") as? List<*>)?.let { return it }

        for (container in listOfNotNull(data, root)) {
            for (key in listOf("Accounts", "accounts", "resourceAccounts", "packages", "PackageList")) {
                (container[key] as? List<*>)?.let { return it }
            }
        }
        return null
    }

    private fun isInactivePackageStatus(statusRaw: Any?): Boolean {
        if (statusRaw == null) return false
        return when (statusRaw) {
            is Number -> statusRaw.toInt() in setOf(2, 3, 4) // expired/exhausted/refunded
            is String -> {
                val s = statusRaw.lowercase()
                s.contains("expire") || s.contains("refund") || s.contains("deleted") || s.contains("disabled")
            }
            else -> false
        }
    }

    private fun toDoubleOrNull(value: Any?): Double? = when (value) {
        is Number -> value.toDouble()
        is String -> value.trim().toDoubleOrNull()
        else -> null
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

    fun resolveBaseUrlForToken(token: TokenEntity, config: ProxyConfig): String {
        val raw = token.domain?.trim()?.trimEnd('/')
        if (!raw.isNullOrBlank()) {
            val candidate = if (raw.startsWith("https://") || raw.startsWith("http://")) {
                raw
            } else {
                "https://${extractDomainHost(raw)}"
            }
            return try {
                val uri = URI(candidate)
                if (!uri.host.isNullOrBlank()) candidate.trimEnd('/') else config.normalizedUpstream
            } catch (_: Exception) {
                config.normalizedUpstream
            }
        }
        return config.normalizedUpstream
    }

    companion object {
        private val MODEL_LIST_KEYS = listOf("models", "availableModels", "modelConfigs", "modelList", "list")

        fun formatCredits(value: Double): String {
            val safe = value.coerceAtLeast(0.0)
            return if (kotlin.math.abs(safe - kotlin.math.round(safe)) < 0.005) {
                String.format(java.util.Locale.US, "%,.0f", safe)
            } else {
                String.format(java.util.Locale.US, "%,.2f", safe).trimEnd('0').trimEnd('.')
            }
        }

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
            "x-title",
            "anthropic-version",
            "anthropic-beta",
            "x-api-key"
        )
    }
}
