package com.example.proxy

import com.example.data.LogLevel
import com.example.data.ProxyConfig
import com.example.data.ProxyLogEntity
import com.example.data.TokenImportSummary
import com.example.data.TokenParser
import com.squareup.moshi.Moshi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.security.MessageDigest

class LocalProxyServer(
    private val poolManager: TokenPoolManager,
    private val upstreamClient: UpstreamClient,
    private val configProvider: () -> ProxyConfig
) {
    private val moshi = Moshi.Builder().build()
    private val anyAdapter = moshi.adapter(Any::class.java)
    private val mapAdapter = moshi.adapter(Map::class.java)

    private var scope: CoroutineScope? = null
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    private val webAuthClient = WorkBuddyAuthClient()
    private var webLoginJob: Job? = null
    @Volatile
    private var webLoginStatusMap: Map<String, Any?> = mapOf("status" to "idle")

    @Volatile
    var isRunning: Boolean = false
        private set

    fun start(config: ProxyConfig): Result<Unit> {
        if (isRunning) return Result.success(Unit)
        return try {
            val bindAddress = if (config.bindHost == "0.0.0.0") {
                InetAddress.getByName("0.0.0.0")
            } else {
                InetAddress.getByName("127.0.0.1")
            }
            val ss = ServerSocket(config.port, 64, bindAddress).apply {
                reuseAddress = true
            }
            serverSocket = ss
            val newScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            scope = newScope
            isRunning = true
            poolManager.markServerStarted()

            acceptJob = newScope.launch {
                poolManager.emitLog(
                    ProxyLogEntity(
                        level = LogLevel.INFO,
                        category = "SYSTEM",
                        message = "代理服务已启动：${config.bindHost}:${config.port} -> ${config.normalizedUpstream}"
                    )
                )
                while (isActive && !ss.isClosed) {
                    val socket = try {
                        ss.accept()
                    } catch (_: SocketException) {
                        break
                    } catch (_: Exception) {
                        continue
                    }
                    launch { handleClientSocket(socket) }
                }
            }
            Result.success(Unit)
        } catch (e: Exception) {
            isRunning = false
            serverSocket = null
            Result.failure(e)
        }
    }

    fun stop() {
        isRunning = false
        poolManager.markServerStopped()
        val ss = serverSocket
        serverSocket = null
        try {
            ss?.close()
        } catch (_: Exception) {
        }
        acceptJob?.cancel()
        acceptJob = null
        webLoginJob?.cancel()
        webLoginJob = null
        webLoginStatusMap = mapOf("status" to "idle")
        val oldScope = scope
        scope = null
        oldScope?.launch {
            poolManager.emitLog(
                ProxyLogEntity(
                    level = LogLevel.INFO,
                    category = "SYSTEM",
                    message = "代理服务已停止"
                )
            )
            oldScope.cancel()
        } ?: Unit
    }

    private suspend fun handleClientSocket(socket: Socket) {
        socket.use { sock ->
            try {
                sock.soTimeout = 130_000
                val clientIp = sock.inetAddress?.hostAddress.orEmpty()
                val input = BufferedInputStream(sock.getInputStream())
                val output = sock.getOutputStream()

                val request = parseHttpRequest(input) ?: return
                val config = configProvider()
                val path = request.path

                when {
                    // Web Admin HTML page
                    request.method == "GET" && (path == "/" || path == "/admin" || path == "/admin/") -> {
                        writeResponse(
                            output = output,
                            statusCode = 200,
                            statusText = "OK",
                            contentType = "text/html; charset=utf-8",
                            body = WebAdminHtml.HTML.toByteArray(Charsets.UTF_8),
                            extraHeaders = mapOf(
                                "X-Content-Type-Options" to "nosniff",
                                "X-Frame-Options" to "DENY",
                                "Cache-Control" to "no-store"
                            )
                        )
                    }
                    // Public health probe endpoint
                    request.method == "GET" && path == "/health" -> {
                        val s = poolManager.stats.value
                        writeJson(
                            output,
                            200,
                            mapOf(
                                "status" to "ok",
                                "activeTokens" to s.activeTokens,
                                "totalTokens" to s.totalTokens,
                                "totalRequests" to s.totalRequests,
                                "uptimeSeconds" to s.uptimeSeconds
                            )
                        )
                    }
                    // Admin API (strictly authenticated with server-side Bearer password, NO wildcard CORS)
                    path.startsWith("/admin/api/") -> {
                        handleAdminApi(request, output, config, clientIp)
                    }
                    // OpenAI-compatible CORS preflight
                    request.method == "OPTIONS" -> {
                        writeResponse(
                            output = output,
                            statusCode = 204,
                            statusText = "No Content",
                            contentType = "text/plain",
                            body = ByteArray(0),
                            extraHeaders = mapOf(
                                "Access-Control-Allow-Origin" to "*",
                                "Access-Control-Allow-Headers" to "Authorization, Content-Type, X-API-Key, Anthropic-Version, Anthropic-Beta, X-Conversation-ID, X-Request-ID",
                                "Access-Control-Allow-Methods" to "GET, POST, OPTIONS"
                            )
                        )
                    }
                    // Reverse proxy forwarding to WorkBuddy upstream
                    else -> {
                        handleProxyForward(request, output, config, clientIp)
                    }
                }
            } catch (_: CancellationException) {
            } catch (e: Exception) {
                val msg = e.message.orEmpty()
                val isNormalClose = e is SocketException || msg.contains("Broken pipe", true) || msg.contains("reset by peer", true)
                if (!isNormalClose) {
                    poolManager.emitLog(
                        ProxyLogEntity(
                            level = LogLevel.WARN,
                            category = "SYSTEM",
                            message = "连接处理异常：${e.javaClass.simpleName}${if (msg.isNotBlank()) " · ${msg.take(120)}" else ""}"
                        )
                    )
                }
            }
        }
    }

    private suspend fun handleAdminApi(
        request: HttpRequestData,
        output: OutputStream,
        config: ProxyConfig,
        clientIp: String
    ) {
        val providedBearer = extractBearerToken(request.headers["authorization"])
        if (!constantTimeEquals(providedBearer, config.adminPassword)) {
            poolManager.emitLog(
                ProxyLogEntity(
                    level = LogLevel.WARN,
                    category = "ADMIN",
                    method = request.method,
                    path = request.path,
                    statusCode = 401,
                    clientIp = clientIp,
                    message = "Web 后台鉴权失败"
                )
            )
            writeJson(output, 401, mapOf("error" to "未授权：管理密码错误"), noStore = true)
            return
        }

        val path = request.path
        val method = request.method

        when {
            method == "POST" && path == "/admin/api/auth" -> {
                writeJson(output, 200, mapOf("ok" to true), noStore = true)
            }
            method == "GET" && path == "/admin/api/stats" -> {
                val s = poolManager.stats.value
                writeJson(
                    output,
                    200,
                    mapOf(
                        "totalTokens" to s.totalTokens,
                        "activeTokens" to s.activeTokens,
                        "cooldownTokens" to s.cooldownTokens,
                        "expiredTokens" to s.expiredTokens,
                        "invalidTokens" to s.invalidTokens,
                        "disabledTokens" to s.disabledTokens,
                        "totalRequests" to s.totalRequests,
                        "successRequests" to s.successRequests,
                        "failedRequests" to s.failedRequests,
                        "retriedRequests" to s.retriedRequests,
                        "successRatePercent" to s.successRatePercent,
                        "avgLatencyMs" to s.avgLatencyMs,
                        "uptimeSeconds" to s.uptimeSeconds,
                        "lastDispatchTokenLabel" to s.lastDispatchTokenLabel,
                        "recentBuckets" to s.recentBuckets,
                        "totalBalanceRemain" to s.totalBalanceRemain,
                        "totalBalanceCapacity" to s.totalBalanceCapacity,
                        "balanceCheckedCount" to s.balanceCheckedCount,
                        "port" to config.port,
                        "upstreamBaseUrl" to config.normalizedUpstream
                    ),
                    noStore = true
                )
            }
            method == "GET" && path == "/admin/api/tokens" -> {
                val balanceMap = poolManager.balances.value
                val list = poolManager.getSnapshotTokens().map { t ->
                    val b = balanceMap[t.id]
                    mapOf(
                        "id" to t.id,
                        "label" to t.label,
                        "maskedToken" to t.maskedToken,
                        "uid" to (t.uid ?: ""),
                        "enterpriseId" to (t.enterpriseId ?: ""),
                        "sourceFile" to t.sourceFile,
                        "status" to t.status.name,
                        "enabled" to t.enabled,
                        "expiresAtMs" to (t.expiresAtMs ?: 0L),
                        "cooldownUntilMs" to t.cooldownUntilMs,
                        "totalRequests" to t.totalRequests,
                        "successCount" to t.successCount,
                        "failureCount" to t.failureCount,
                        "avgLatencyMs" to t.avgLatencyMs,
                        "lastStatusCode" to (t.lastStatusCode ?: 0),
                        "lastError" to (t.lastError ?: ""),
                        "lastUsedAtMs" to (t.lastUsedAtMs ?: 0L),
                        "balanceOk" to (b?.ok == true),
                        "balanceRemain" to (b?.totalRemain ?: -1.0),
                        "balanceTotal" to (b?.totalCapacity ?: 0.0),
                        "balanceExpire" to (b?.earliestExpireShort ?: ""),
                        "balanceError" to (b?.errorMessage ?: ""),
                        "balanceSummary" to (b?.formattedSummary() ?: "")
                    )
                }
                writeJson(output, 200, mapOf("tokens" to list), noStore = true)
            }
            method == "POST" && path == "/admin/api/tokens/upload" -> {
                val ct = request.headers["content-type"].orEmpty()
                val files = parseMultipartFiles(ct, request.body)
                if (files.isEmpty()) {
                    // Fallback: treat body as raw text token file
                    val rawText = request.body.toString(Charsets.UTF_8)
                    val parsed = TokenParser.parse(rawText, "web_upload.txt")
                    val summary = poolManager.importParsedTokens(parsed)
                    writeJson(output, 200, summaryToMap(summary), noStore = true)
                } else {
                    var added = 0
                    var updated = 0
                    var skipped = 0
                    var dup = 0
                    val formats = mutableSetOf<String>()
                    for ((fileName, bytes) in files) {
                        val safeName = fileName.substringAfterLast('/').substringAfterLast('\\').take(80).ifBlank { "upload.txt" }
                        val text = bytes.toString(Charsets.UTF_8)
                        val parsed = TokenParser.parse(text, safeName)
                        val s = poolManager.importParsedTokens(parsed)
                        added += s.addedCount
                        updated += s.updatedCount
                        skipped += s.skippedCount
                        dup += s.duplicateCount
                        formats.add(s.formatDetected)
                    }
                    writeJson(
                        output,
                        200,
                        mapOf(
                            "addedCount" to added,
                            "updatedCount" to updated,
                            "skippedCount" to skipped,
                            "duplicateCount" to dup,
                            "formatDetected" to formats.joinToString(",")
                        ),
                        noStore = true
                    )
                }
            }
            method == "POST" && path == "/admin/api/tokens/import" -> {
                val payload = parseJsonMap(request.body)
                val content = payload["content"]?.toString().orEmpty()
                val source = payload["sourceFile"]?.toString()?.take(64)?.ifBlank { "web_paste.txt" } ?: "web_paste.txt"
                val parsed = TokenParser.parse(content, source)
                val summary = poolManager.importParsedTokens(parsed)
                writeJson(output, 200, summaryToMap(summary), noStore = true)
            }
            method == "POST" && path == "/admin/api/browser-login/start" -> {
                val payload = parseJsonMap(request.body)
                val targetBase = payload["baseUrl"]?.toString()?.trim()?.takeIf { it.isNotBlank() }
                    ?: config.normalizedUpstream
                val customLabel = payload["label"]?.toString()?.trim().orEmpty()
                val urlErr = upstreamClient.validateUpstreamUrl(targetBase, config.port)
                if (urlErr != null) {
                    writeJson(output, 400, mapOf("error" to urlErr), noStore = true)
                    return
                }
                webLoginJob?.cancel()
                val startRes = webAuthClient.startLogin(
                    baseUrl = targetBase,
                    platform = "CLI",
                    userAgent = config.customUserAgent
                )
                val session = startRes.getOrNull()
                if (session == null) {
                    val msg = startRes.exceptionOrNull()?.message ?: "创建登录会话失败"
                    webLoginStatusMap = mapOf("status" to "failed", "message" to msg)
                    writeJson(output, 502, mapOf("error" to msg), noStore = true)
                    return
                }
                webLoginStatusMap = mapOf(
                    "status" to "waiting",
                    "authUrl" to session.authUrl,
                    "message" to "请在弹出的浏览器窗口中完成 WorkBuddy 登录授权"
                )
                webLoginJob = scope?.launch {
                    val deadline = System.currentTimeMillis() + 180_000L
                    while (isActive && System.currentTimeMillis() < deadline) {
                        kotlinx.coroutines.delay(2_000L)
                        when (val poll = webAuthClient.pollToken(session, config.customUserAgent, customLabel)) {
                            is BrowserLoginPollResult.Pending -> Unit
                            is BrowserLoginPollResult.Failed -> {
                                webLoginStatusMap = mapOf("status" to "failed", "message" to poll.message)
                                return@launch
                            }
                            is BrowserLoginPollResult.Success -> {
                                val parsed = com.example.data.TokenParseResult(
                                    tokens = listOf(poll.token),
                                    formatDetected = "browser_login"
                                )
                                poolManager.importParsedTokens(parsed)
                                val masked = TokenParser.maskToken(poll.token.accessToken)
                                webLoginStatusMap = mapOf(
                                    "status" to "success",
                                    "accountLabel" to poll.token.label,
                                    "maskedToken" to masked,
                                    "message" to "登录成功，已自动加入号池"
                                )
                                return@launch
                            }
                        }
                    }
                    if (webLoginStatusMap["status"] == "waiting") {
                        webLoginStatusMap = mapOf("status" to "failed", "message" to "等待授权超时，请重新发起")
                    }
                }
                writeJson(output, 200, webLoginStatusMap, noStore = true)
            }
            method == "GET" && path == "/admin/api/browser-login/status" -> {
                writeJson(output, 200, webLoginStatusMap, noStore = true)
            }
            method == "POST" && path == "/admin/api/browser-login/cancel" -> {
                webLoginJob?.cancel()
                webLoginJob = null
                webLoginStatusMap = mapOf("status" to "idle")
                writeJson(output, 200, webLoginStatusMap, noStore = true)
            }
            method == "POST" && path == "/admin/api/tokens/balance" -> {
                val results = poolManager.refreshAllBalances(config, upstreamClient)
                val okCount = results.values.count { it.ok }
                val totalRemain = results.values.filter { it.ok }.sumOf { it.totalRemain }
                writeJson(
                    output,
                    200,
                    mapOf(
                        "okCount" to okCount,
                        "failCount" to (results.size - okCount),
                        "totalRemain" to totalRemain
                    ),
                    noStore = true
                )
            }
            method == "POST" && path == "/admin/api/tokens/test-chat" -> {
                val payload = parseJsonMap(request.body)
                val model = payload["model"]?.toString()?.trim().orEmpty().ifBlank { "auto" }
                val token = poolManager.selectNextToken()
                if (token == null) {
                    writeJson(output, 503, mapOf("ok" to false, "message" to "Token 池为空或无活跃 Token"), noStore = true)
                    return
                }
                val res = upstreamClient.runTestChat(token, config, model)
                poolManager.emitLog(
                    ProxyLogEntity(
                        level = if (res.ok) LogLevel.INFO else LogLevel.WARN,
                        category = "TEST",
                        method = "POST",
                        path = res.endpoint,
                        statusCode = res.statusCode,
                        latencyMs = res.latencyMs,
                        tokenLabel = token.label,
                        clientIp = clientIp,
                        message = if (res.ok) "对话测试成功 (${res.model}) · ${res.message}" else "对话测试失败 (${res.model}) · ${res.message}"
                    )
                )
                writeJson(
                    output,
                    200,
                    mapOf(
                        "ok" to res.ok,
                        "statusCode" to res.statusCode,
                        "latencyMs" to res.latencyMs,
                        "model" to res.model,
                        "endpoint" to res.endpoint,
                        "tokenLabel" to token.label,
                        "message" to res.message
                    ),
                    noStore = true
                )
            }
            method == "POST" && path == "/admin/api/tokens/probe" -> {
                val results = poolManager.probeAllTokens(config, upstreamClient)
                val okCount = results.count { it.ok }
                writeJson(
                    output,
                    200,
                    mapOf("okCount" to okCount, "failCount" to (results.size - okCount)),
                    noStore = true
                )
            }
            method == "POST" && path == "/admin/api/tokens/batch/reset" -> {
                val count = poolManager.resetAllRecoverable()
                writeJson(output, 200, mapOf("count" to count), noStore = true)
            }
            method == "POST" && path == "/admin/api/tokens/batch/clear-invalid" -> {
                val count = poolManager.deleteInvalidAndExpired()
                writeJson(output, 200, mapOf("count" to count), noStore = true)
            }
            path.startsWith("/admin/api/tokens/") -> {
                val rest = path.removePrefix("/admin/api/tokens/").split("/")
                val tokenId = rest.firstOrNull()?.toLongOrNull()
                if (tokenId == null) {
                    writeJson(output, 400, mapOf("error" to "无效的 Token ID"), noStore = true)
                    return
                }
                val action = rest.getOrNull(1)
                when {
                    method == "DELETE" && action == null -> {
                        poolManager.deleteToken(tokenId)
                        writeJson(output, 200, mapOf("ok" to true), noStore = true)
                    }
                    method == "POST" && action == "toggle" -> {
                        val payload = parseJsonMap(request.body)
                        val enabled = payload["enabled"] as? Boolean ?: true
                        poolManager.setTokenEnabled(tokenId, enabled)
                        writeJson(output, 200, mapOf("ok" to true), noStore = true)
                    }
                    method == "POST" && action == "reset" -> {
                        poolManager.resetToken(tokenId)
                        writeJson(output, 200, mapOf("ok" to true), noStore = true)
                    }
                    method == "POST" && action == "balance" -> {
                        val b = poolManager.refreshTokenBalance(tokenId, config, upstreamClient)
                        writeJson(
                            output,
                            200,
                            mapOf(
                                "ok" to b.ok,
                                "totalRemain" to b.totalRemain,
                                "totalCapacity" to b.totalCapacity,
                                "summary" to b.formattedSummary(),
                                "error" to (b.errorMessage ?: "")
                            ),
                            noStore = true
                        )
                    }
                    method == "POST" && action == "probe" -> {
                        val res = poolManager.probeToken(tokenId, config, upstreamClient)
                        writeJson(
                            output,
                            200,
                            mapOf(
                                "ok" to res.ok,
                                "statusCode" to res.statusCode,
                                "latencyMs" to res.latencyMs,
                                "message" to res.message
                            ),
                            noStore = true
                        )
                    }
                    else -> writeJson(output, 404, mapOf("error" to "接口不存在"), noStore = true)
                }
            }
            method == "GET" && path == "/admin/api/logs" -> {
                val limit = parseQueryParam(request.query, "limit")?.toIntOrNull()?.coerceIn(1, 300) ?: 150
                val logs = poolManager.getRecentLogs(limit).map { logToMap(it) }
                writeJson(output, 200, mapOf("logs" to logs), noStore = true)
            }
            method == "POST" && path == "/admin/api/logs/clear" -> {
                poolManager.clearLogs()
                writeJson(output, 200, mapOf("ok" to true), noStore = true)
            }
            method == "GET" && path == "/admin/api/logs/stream" -> {
                streamAdminLogsSse(output)
            }
            else -> writeJson(output, 404, mapOf("error" to "接口不存在"), noStore = true)
        }
    }

    private suspend fun streamAdminLogsSse(output: OutputStream) {
        val header = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: text/event-stream; charset=utf-8\r\n")
            append("Cache-Control: no-cache, no-store\r\n")
            append("Connection: close\r\n")
            append("X-Accel-Buffering: no\r\n")
            append("\r\n")
            append(": connected\n\n")
        }
        output.write(header.toByteArray(Charsets.UTF_8))
        output.flush()

        poolManager.liveLogs.collect { log ->
            val json = anyAdapter.toJson(logToMap(log))
            val event = "data: $json\n\n"
            output.write(event.toByteArray(Charsets.UTF_8))
            output.flush()
        }
    }

    private suspend fun handleProxyForward(
        request: HttpRequestData,
        output: OutputStream,
        config: ProxyConfig,
        clientIp: String
    ) {
        val startMs = System.currentTimeMillis()

        // Optional client-to-proxy API key check
        if (config.requireProxyApiKey && config.proxyApiKey.isNotBlank()) {
            val clientKey = extractBearerToken(request.headers["authorization"])
                .ifBlank { request.headers["x-api-key"].orEmpty() }
            if (!constantTimeEquals(clientKey, config.proxyApiKey)) {
                poolManager.recordRequestCompleted(success = false, latencyMs = 0L)
                poolManager.emitLog(
                    ProxyLogEntity(
                        level = LogLevel.WARN,
                        category = "PROXY",
                        method = request.method,
                        path = request.path,
                        statusCode = 401,
                        clientIp = clientIp,
                        message = "客户端 Proxy API Key 校验失败"
                    )
                )
                writeJson(
                    output,
                    401,
                    mapOf("error" to mapOf("message" to "Invalid proxy API key", "type" to "auth_error"))
                )
                return
            }
        }

        // Serve OpenAI-compatible /v1/models (queries upstream first, falls back to built-in catalog on 404)
        if (request.method == "GET" && isModelsListPath(request.path)) {
            handleModelsList(request, output, config, clientIp, startMs)
            return
        }
        if (request.method == "GET" && isSingleModelPath(request.path)) {
            handleSingleModel(request, output, config, clientIp, startMs)
            return
        }

        val adapted = WorkBuddyProtocolAdapter.adaptRequest(
            method = request.method,
            incomingPath = request.path,
            query = request.query,
            rawBody = request.body,
            rewriteV1ToV2 = config.rewriteV1ToV2
        )
        val targetPathWithQuery = adapted.targetPath
        val forwardBody = adapted.upstreamBody
        val forwardHeaders = if (adapted.dialect != ClientApiDialect.PASSTHROUGH) {
            LinkedHashMap(request.headers).apply {
                put("content-type", "application/json; charset=utf-8")
            }
        } else {
            request.headers
        }

        val triedIds = mutableSetOf<Long>()
        val maxAttempts = config.maxRetryAttempts.coerceIn(1, 8)
        var lastStatus = 502
        var lastErrorBody = """{"error":{"message":"No active WorkBuddy tokens available","type":"pool_exhausted"}}"""
        var lastContentType = "application/json; charset=utf-8"

        for (attempt in 1..maxAttempts) {
            val token = poolManager.selectNextToken(excludeIds = triedIds)
            if (token == null) {
                if (triedIds.isEmpty()) {
                    lastStatus = 503
                    lastErrorBody = """{"error":{"message":"Token 池为空或无活跃 Token，请先导入 access_token 文件","type":"pool_empty"}}"""
                }
                break
            }
            triedIds.add(token.id)
            if (attempt > 1) {
                poolManager.incrementRetried()
            }

            val attemptStart = System.currentTimeMillis()
            try {
                upstreamClient.forwardRequest(
                    method = request.method,
                    targetPathWithQuery = targetPathWithQuery,
                    incomingHeaders = forwardHeaders,
                    bodyBytes = forwardBody,
                    token = token,
                    config = config
                ).use { upstreamResp ->
                    val code = upstreamResp.code
                    val contentType = upstreamResp.header("Content-Type") ?: "application/json; charset=utf-8"
                    val latency = System.currentTimeMillis() - attemptStart

                    val shouldRetry = (code == 401 || code == 403 || code == 429 || code >= 500) && attempt < maxAttempts

                    if (code in 200..299) {
                        val isSse = contentType.contains("text/event-stream", ignoreCase = true)
                        if (adapted.dialect != ClientApiDialect.PASSTHROUGH && !isSse) {
                            val rawBytes = upstreamResp.body?.bytes() ?: ByteArray(0)
                            val rawText = rawBytes.toString(Charsets.UTF_8)
                            val looksLikeSse = rawText.trimStart().startsWith("data:")
                            val wrappedErr = WorkBuddyProtocolAdapter.extractEmbeddedError(rawText)
                            if (wrappedErr != null) {
                                val totalLatency = System.currentTimeMillis() - startMs
                                poolManager.recordRequestCompleted(success = false, latencyMs = totalLatency)
                                writeResponse(output, 400, "Bad Request", "application/json; charset=utf-8", rawBytes, corsForProxy = true)
                                poolManager.emitLog(
                                    ProxyLogEntity(
                                        level = LogLevel.WARN,
                                        category = "PROXY",
                                        method = request.method,
                                        path = request.path,
                                        statusCode = 400,
                                        latencyMs = totalLatency,
                                        tokenLabel = token.label,
                                        attemptCount = attempt,
                                        clientIp = clientIp,
                                        message = "上游返回业务错误 (${upstreamClient.resolveBaseUrlForToken(token, config)}$targetPathWithQuery) · $wrappedErr"
                                    )
                                )
                                return
                            }
                            poolManager.recordTokenSuccess(token.id, code, latency)
                            poolManager.recordRequestCompleted(success = true, latencyMs = System.currentTimeMillis() - startMs)
                            if (looksLikeSse && !adapted.clientWantsStream) {
                                val agg = WorkBuddyProtocolAdapter.aggregateSseStream(rawText, adapted.requestedModel)
                                val outJson = when (adapted.dialect) {
                                    ClientApiDialect.ANTHROPIC_MESSAGES -> WorkBuddyProtocolAdapter.toAnthropicMessageJson(agg)
                                    ClientApiDialect.OPENAI_RESPONSES -> WorkBuddyProtocolAdapter.toOpenAiResponsesJson(agg)
                                    else -> WorkBuddyProtocolAdapter.toOpenAiChatJson(agg)
                                }
                                writeResponse(output, 200, "OK", "application/json; charset=utf-8", outJson.toByteArray(Charsets.UTF_8), corsForProxy = true)
                            } else if (looksLikeSse && adapted.clientWantsStream) {
                                streamUpstreamSse(output, 200, "OK", "text/event-stream; charset=utf-8", rawBytes.inputStream())
                            } else {
                                writeAdaptedNonStreamBody(output, adapted, rawText, contentType, upstreamResp.message.ifBlank { "OK" })
                            }
                        } else if (adapted.dialect != ClientApiDialect.PASSTHROUGH && !adapted.clientWantsStream) {
                            // Upstream streamed SSE because we forced stream=true; aggregate into JSON for client
                            val sseText = upstreamResp.body?.string().orEmpty()
                            val embeddedErr = WorkBuddyProtocolAdapter.extractEmbeddedError(sseText)
                            if (embeddedErr != null) {
                                val totalLatency = System.currentTimeMillis() - startMs
                                poolManager.recordRequestCompleted(success = false, latencyMs = totalLatency)
                                val errJson = anyAdapter.toJson(mapOf("error" to mapOf("message" to embeddedErr, "type" to "upstream_error")))
                                writeResponse(output, 400, "Bad Request", "application/json; charset=utf-8", errJson.toByteArray(Charsets.UTF_8), corsForProxy = true)
                                poolManager.emitLog(
                                    ProxyLogEntity(
                                        level = LogLevel.WARN,
                                        category = "PROXY",
                                        method = request.method,
                                        path = request.path,
                                        statusCode = 400,
                                        latencyMs = totalLatency,
                                        tokenLabel = token.label,
                                        attemptCount = attempt,
                                        clientIp = clientIp,
                                        message = "上游流内返回错误 · $embeddedErr"
                                    )
                                )
                                return
                            }
                            val agg = WorkBuddyProtocolAdapter.aggregateSseStream(sseText, adapted.requestedModel)
                            val outJson = when (adapted.dialect) {
                                ClientApiDialect.ANTHROPIC_MESSAGES -> WorkBuddyProtocolAdapter.toAnthropicMessageJson(agg)
                                ClientApiDialect.OPENAI_RESPONSES -> WorkBuddyProtocolAdapter.toOpenAiResponsesJson(agg)
                                else -> WorkBuddyProtocolAdapter.toOpenAiChatJson(agg)
                            }
                            poolManager.recordTokenSuccess(token.id, code, latency)
                            poolManager.recordRequestCompleted(success = true, latencyMs = System.currentTimeMillis() - startMs)
                            writeResponse(output, 200, "OK", "application/json; charset=utf-8", outJson.toByteArray(Charsets.UTF_8), corsForProxy = true)
                        } else if (adapted.dialect == ClientApiDialect.ANTHROPIC_MESSAGES && adapted.clientWantsStream) {
                            poolManager.recordTokenSuccess(token.id, code, latency)
                            poolManager.recordRequestCompleted(success = true, latencyMs = System.currentTimeMillis() - startMs)
                            WorkBuddyProtocolAdapter.streamOpenAiSseAsAnthropic(output, upstreamResp.body?.byteStream(), adapted.requestedModel)
                        } else if (isSse) {
                            poolManager.recordTokenSuccess(token.id, code, latency)
                            poolManager.recordRequestCompleted(success = true, latencyMs = System.currentTimeMillis() - startMs)
                            streamUpstreamSse(output, code, upstreamResp.message.ifBlank { "OK" }, contentType, upstreamResp.body?.byteStream())
                        } else {
                            poolManager.recordTokenSuccess(token.id, code, latency)
                            poolManager.recordRequestCompleted(success = true, latencyMs = System.currentTimeMillis() - startMs)
                            val bytes = upstreamResp.body?.bytes() ?: ByteArray(0)
                            writeResponse(output, code, upstreamResp.message.ifBlank { "OK" }, contentType, bytes, corsForProxy = true)
                        }
                        poolManager.emitLog(
                            ProxyLogEntity(
                                level = LogLevel.INFO,
                                category = "PROXY",
                                method = request.method,
                                path = request.path,
                                statusCode = code,
                                latencyMs = System.currentTimeMillis() - startMs,
                                tokenLabel = token.label,
                                attemptCount = attempt,
                                clientIp = clientIp,
                                message = if (adapted.clientWantsStream && isSse) "SSE 流式转发完成" else "转发成功"
                            )
                        )
                        return
                    }

                    // Non-2xx upstream response
                    val errorBytes = upstreamResp.body?.bytes() ?: ByteArray(0)
                    val errorSnippet = errorBytes.toString(Charsets.UTF_8)
                        .replace('\n', ' ')
                        .replace('\r', ' ')
                        .trim()
                        .take(300)

                    // Attempt transparent token refresh once on 401/403 if refreshToken is present
                    if ((code == 401 || code == 403) && !token.refreshToken.isNullOrBlank()) {
                        val refreshed = poolManager.tryRefreshToken(token.id, config, upstreamClient)
                        if (refreshed != null) {
                            upstreamClient.forwardRequest(
                                method = request.method,
                                targetPathWithQuery = targetPathWithQuery,
                                incomingHeaders = forwardHeaders,
                                bodyBytes = forwardBody,
                                token = refreshed,
                                config = config
                            ).use { retryResp ->
                                val retryCode = retryResp.code
                                val retryCt = retryResp.header("Content-Type") ?: "application/json; charset=utf-8"
                                if (retryCode in 200..299) {
                                    poolManager.recordTokenSuccess(refreshed.id, retryCode, System.currentTimeMillis() - attemptStart)
                                    poolManager.recordRequestCompleted(success = true, latencyMs = System.currentTimeMillis() - startMs)
                                    val isSse = retryCt.contains("text/event-stream", ignoreCase = true)
                                    if (adapted.dialect != ClientApiDialect.PASSTHROUGH && isSse && !adapted.clientWantsStream) {
                                        val agg = WorkBuddyProtocolAdapter.aggregateSseStream(retryResp.body?.string().orEmpty(), adapted.requestedModel)
                                        val outJson = when (adapted.dialect) {
                                            ClientApiDialect.ANTHROPIC_MESSAGES -> WorkBuddyProtocolAdapter.toAnthropicMessageJson(agg)
                                            ClientApiDialect.OPENAI_RESPONSES -> WorkBuddyProtocolAdapter.toOpenAiResponsesJson(agg)
                                            else -> WorkBuddyProtocolAdapter.toOpenAiChatJson(agg)
                                        }
                                        writeResponse(output, 200, "OK", "application/json; charset=utf-8", outJson.toByteArray(Charsets.UTF_8), corsForProxy = true)
                                    } else if (adapted.dialect == ClientApiDialect.ANTHROPIC_MESSAGES && isSse && adapted.clientWantsStream) {
                                        WorkBuddyProtocolAdapter.streamOpenAiSseAsAnthropic(output, retryResp.body?.byteStream(), adapted.requestedModel)
                                    } else if (isSse) {
                                        streamUpstreamSse(output, retryCode, retryResp.message.ifBlank { "OK" }, retryCt, retryResp.body?.byteStream())
                                    } else {
                                        writeResponse(output, retryCode, retryResp.message.ifBlank { "OK" }, retryCt, retryResp.body?.bytes() ?: ByteArray(0), corsForProxy = true)
                                    }
                                    poolManager.emitLog(
                                        ProxyLogEntity(
                                            level = LogLevel.INFO,
                                            category = "PROXY",
                                            method = request.method,
                                            path = request.path,
                                            statusCode = retryCode,
                                            latencyMs = System.currentTimeMillis() - startMs,
                                            tokenLabel = refreshed.label,
                                            attemptCount = attempt,
                                            clientIp = clientIp,
                                            message = "刷新 Token 后重试转发成功"
                                        )
                                    )
                                    return
                                }
                            }
                        }
                    }

                    // Do not penalize healthy tokens for client-side parameter/format errors (400/422)
                    val isClientValidationError = code == 400 || code == 422
                    val failoverAllowed = if (isClientValidationError) {
                        false
                    } else {
                        poolManager.recordTokenFailure(
                            tokenId = token.id,
                            statusCode = code,
                            latencyMs = latency,
                            errorMessage = errorSnippet.ifBlank { "HTTP $code" },
                            config = config
                        )
                    }

                    lastStatus = code
                    lastContentType = contentType
                    lastErrorBody = errorBytes.toString(Charsets.UTF_8)

                    if (!failoverAllowed || !shouldRetry) {
                        val totalLatency = System.currentTimeMillis() - startMs
                        poolManager.recordRequestCompleted(success = false, latencyMs = totalLatency)
                        writeResponse(output, code, upstreamResp.message.ifBlank { "Error" }, contentType, errorBytes, corsForProxy = true)
                        poolManager.emitLog(
                            ProxyLogEntity(
                                level = if (code >= 500) LogLevel.ERROR else LogLevel.WARN,
                                category = "PROXY",
                                method = request.method,
                                path = request.path,
                                statusCode = code,
                                latencyMs = totalLatency,
                                tokenLabel = token.label,
                                attemptCount = attempt,
                                clientIp = clientIp,
                                message = if (errorSnippet.isNotBlank()) {
                                    "上游返回 HTTP $code · ${errorSnippet.take(160)}"
                                } else {
                                    "上游返回 HTTP $code"
                                }
                            )
                        )
                        return
                    }
                }
            } catch (e: Exception) {
                val latency = System.currentTimeMillis() - attemptStart
                val errText = "${e.javaClass.simpleName}${e.message?.take(180)?.let { ": $it" }.orEmpty()}"
                val failoverAllowed = poolManager.recordTokenFailure(
                    tokenId = token.id,
                    statusCode = 0,
                    latencyMs = latency,
                    errorMessage = errText,
                    config = config
                )
                poolManager.emitLog(
                    ProxyLogEntity(
                        level = LogLevel.WARN,
                        category = "PROXY",
                        method = request.method,
                        path = request.path,
                        statusCode = 0,
                        latencyMs = latency,
                        tokenLabel = token.label,
                        attemptCount = attempt,
                        clientIp = clientIp,
                        message = "转发异常 (${upstreamClient.resolveBaseUrlForToken(token, config)}$targetPathWithQuery) · $errText"
                    )
                )
                lastStatus = 502
                lastErrorBody = anyAdapter.toJson(mapOf("error" to mapOf("message" to "上游请求失败: $errText", "type" to "upstream_error")))
                if (!failoverAllowed || attempt >= maxAttempts) {
                    break
                }
            }
        }

        val totalLatency = System.currentTimeMillis() - startMs
        poolManager.recordRequestCompleted(success = false, latencyMs = totalLatency)
        writeResponse(output, lastStatus, "Upstream Error", lastContentType, lastErrorBody.toByteArray(Charsets.UTF_8), corsForProxy = true)
        poolManager.emitLog(
            ProxyLogEntity(
                level = LogLevel.ERROR,
                category = "PROXY",
                method = request.method,
                path = request.path,
                statusCode = lastStatus,
                latencyMs = totalLatency,
                attemptCount = triedIds.size,
                clientIp = clientIp,
                message = "转发失败（已尝试 ${triedIds.size} 个 Token）"
            )
        )
    }

    private fun streamUpstreamSse(
        output: OutputStream,
        statusCode: Int,
        statusText: String,
        contentType: String,
        inputStream: java.io.InputStream?
    ) {
        val headers = buildString {
            append("HTTP/1.1 $statusCode $statusText\r\n")
            append("Content-Type: $contentType\r\n")
            append("Cache-Control: no-cache\r\n")
            append("X-Accel-Buffering: no\r\n")
            append("Connection: close\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("\r\n")
        }
        output.write(headers.toByteArray(Charsets.UTF_8))
        output.flush()
        if (inputStream != null) {
            val buffer = ByteArray(4096)
            while (true) {
                val read = inputStream.read(buffer)
                if (read == -1) break
                output.write(buffer, 0, read)
                output.flush()
            }
        }
    }

    private fun writeAdaptedNonStreamBody(
        output: OutputStream,
        adapted: AdaptedChatRequest,
        rawText: String,
        contentType: String,
        statusText: String
    ) {
        if (adapted.dialect == ClientApiDialect.OPENAI_CHAT || adapted.dialect == ClientApiDialect.PASSTHROUGH) {
            writeResponse(output, 200, statusText, contentType, rawText.toByteArray(Charsets.UTF_8), corsForProxy = true)
            return
        }
        val agg = try {
            val obj = anyAdapter.fromJson(rawText) as? Map<*, *>
            val choice = (obj?.get("choices") as? List<*>)?.firstOrNull() as? Map<*, *>
            val msg = choice?.get("message") as? Map<*, *>
            val content = msg?.get("content")?.toString().orEmpty()
            val reasoning = msg?.get("reasoning_content")?.toString().orEmpty()
            val finish = choice?.get("finish_reason")?.toString() ?: "stop"
            val usage = (obj?.get("usage") as? Map<*, *>)?.entries?.associate { (k, v) -> k.toString() to v }
            AggregatedChatCompletion(
                id = obj?.get("id")?.toString() ?: "chatcmpl-${java.util.UUID.randomUUID().toString().take(16)}",
                model = obj?.get("model")?.toString() ?: adapted.requestedModel,
                created = (obj?.get("created") as? Number)?.toLong() ?: (System.currentTimeMillis() / 1000L),
                content = content,
                reasoningContent = reasoning,
                toolCalls = emptyList(),
                finishReason = finish,
                usage = usage
            )
        } catch (_: Exception) {
            writeResponse(output, 200, statusText, contentType, rawText.toByteArray(Charsets.UTF_8), corsForProxy = true)
            return
        }
        val converted = when (adapted.dialect) {
            ClientApiDialect.ANTHROPIC_MESSAGES -> WorkBuddyProtocolAdapter.toAnthropicMessageJson(agg)
            ClientApiDialect.OPENAI_RESPONSES -> WorkBuddyProtocolAdapter.toOpenAiResponsesJson(agg)
            else -> rawText
        }
        writeResponse(output, 200, "OK", "application/json; charset=utf-8", converted.toByteArray(Charsets.UTF_8), corsForProxy = true)
    }

    private fun detectWrappedUpstreamError(bodyText: String): String? {
        val trimmed = bodyText.trim()
        if (!trimmed.startsWith("{")) return null
        return try {
            val map = anyAdapter.fromJson(trimmed) as? Map<*, *> ?: return null
            if (map.containsKey("choices")) return null
            val codeNum = when (val c = map["code"]) {
                is Number -> c.toInt()
                is String -> c.toIntOrNull()
                else -> null
            }
            val errObj = map["error"]
            if (codeNum != null && codeNum != 0 && codeNum != 200) {
                val msg = (map["message"] ?: map["msg"] ?: "").toString().take(140)
                return "code=$codeNum ${msg.ifBlank { "" }}".trim()
            }
            if (errObj is Map<*, *>) {
                val msg = (errObj["message"] ?: errObj["code"] ?: "error").toString().take(140)
                return msg
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun isModelsListPath(path: String): Boolean {
        val normalized = path.trimEnd('/')
        return normalized == "/v1/models" || normalized == "/v2/models" || normalized == "/models"
    }

    private fun isSingleModelPath(path: String): Boolean {
        return path.startsWith("/v1/models/") || path.startsWith("/v2/models/") || path.startsWith("/models/")
    }

    private fun extractRequestedModelId(path: String): String {
        return when {
            path.startsWith("/v1/models/") -> path.removePrefix("/v1/models/")
            path.startsWith("/v2/models/") -> path.removePrefix("/v2/models/")
            path.startsWith("/models/") -> path.removePrefix("/models/")
            else -> ""
        }.trim('/')
    }

    private suspend fun handleModelsList(
        request: HttpRequestData,
        output: OutputStream,
        config: ProxyConfig,
        clientIp: String,
        startMs: Long
    ) {
        val token = poolManager.selectNextToken()
        val catalog = upstreamClient.fetchModels(token, config)
        val createdTs = 1735689600L
        val data = catalog.modelIds.map { id ->
            mapOf(
                "id" to id,
                "object" to "model",
                "created" to createdTs,
                "owned_by" to "workbuddy"
            )
        }
        val latency = System.currentTimeMillis() - startMs
        poolManager.recordRequestCompleted(success = true, latencyMs = latency)
        writeJson(
            output = output,
            statusCode = 200,
            data = mapOf("object" to "list", "data" to data),
            corsForProxy = true
        )
        poolManager.emitLog(
            ProxyLogEntity(
                level = LogLevel.INFO,
                category = "PROXY",
                method = request.method,
                path = request.path,
                statusCode = 200,
                latencyMs = latency,
                tokenLabel = token?.label.orEmpty(),
                clientIp = clientIp,
                message = if (catalog.source == "builtin") {
                    "返回内置模型列表（${catalog.modelIds.size} 个）"
                } else {
                    "返回上游模型列表（${catalog.modelIds.size} 个 · ${catalog.source}）"
                }
            )
        )
    }

    private suspend fun handleSingleModel(
        request: HttpRequestData,
        output: OutputStream,
        config: ProxyConfig,
        clientIp: String,
        startMs: Long
    ) {
        val requestedId = extractRequestedModelId(request.path)
        val token = poolManager.selectNextToken()
        val catalog = upstreamClient.fetchModels(token, config)
        val matched = catalog.modelIds.firstOrNull { it == requestedId }
        val latency = System.currentTimeMillis() - startMs
        if (matched != null) {
            poolManager.recordRequestCompleted(success = true, latencyMs = latency)
            writeJson(
                output = output,
                statusCode = 200,
                data = mapOf(
                    "id" to matched,
                    "object" to "model",
                    "created" to 1735689600L,
                    "owned_by" to "workbuddy"
                ),
                corsForProxy = true
            )
        } else {
            poolManager.recordRequestCompleted(success = false, latencyMs = latency)
            writeJson(
                output = output,
                statusCode = 404,
                data = mapOf(
                    "error" to mapOf(
                        "message" to "The model '$requestedId' does not exist",
                        "type" to "invalid_request_error",
                        "code" to "model_not_found"
                    )
                ),
                corsForProxy = true
            )
        }
        poolManager.emitLog(
            ProxyLogEntity(
                level = if (matched != null) LogLevel.INFO else LogLevel.WARN,
                category = "PROXY",
                method = request.method,
                path = request.path,
                statusCode = if (matched != null) 200 else 404,
                latencyMs = latency,
                tokenLabel = token?.label.orEmpty(),
                clientIp = clientIp,
                message = if (matched != null) "查询模型信息：$matched" else "未找到模型：$requestedId"
            )
        )
    }

    private fun writeJson(
        output: OutputStream,
        statusCode: Int,
        data: Map<String, Any?>,
        noStore: Boolean = false,
        corsForProxy: Boolean = false
    ) {
        val json = anyAdapter.toJson(data)
        val statusText = when (statusCode) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            500 -> "Internal Server Error"
            else -> "Status"
        }
        val extra = if (noStore) {
            mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff")
        } else {
            emptyMap()
        }
        writeResponse(
            output = output,
            statusCode = statusCode,
            statusText = statusText,
            contentType = "application/json; charset=utf-8",
            body = json.toByteArray(Charsets.UTF_8),
            extraHeaders = extra,
            corsForProxy = corsForProxy
        )
    }

    private fun writeResponse(
        output: OutputStream,
        statusCode: Int,
        statusText: String,
        contentType: String,
        body: ByteArray,
        extraHeaders: Map<String, String> = emptyMap(),
        corsForProxy: Boolean = false
    ) {
        val sb = StringBuilder()
        sb.append("HTTP/1.1 $statusCode $statusText\r\n")
        sb.append("Content-Type: $contentType\r\n")
        sb.append("Content-Length: ${body.size}\r\n")
        sb.append("Connection: close\r\n")
        if (corsForProxy) {
            sb.append("Access-Control-Allow-Origin: *\r\n")
        }
        for ((k, v) in extraHeaders) {
            sb.append("$k: $v\r\n")
        }
        sb.append("\r\n")
        output.write(sb.toString().toByteArray(Charsets.UTF_8))
        if (body.isNotEmpty()) {
            output.write(body)
        }
        output.flush()
    }

    private fun logToMap(l: ProxyLogEntity): Map<String, Any?> = mapOf(
        "id" to l.id,
        "timestampMs" to l.timestampMs,
        "level" to l.level.name,
        "category" to l.category,
        "method" to l.method,
        "path" to l.path,
        "statusCode" to l.statusCode,
        "latencyMs" to l.latencyMs,
        "tokenLabel" to l.tokenLabel,
        "attemptCount" to l.attemptCount,
        "message" to l.message
    )

    private fun summaryToMap(s: TokenImportSummary): Map<String, Any?> = mapOf(
        "addedCount" to s.addedCount,
        "updatedCount" to s.updatedCount,
        "skippedCount" to s.skippedCount,
        "duplicateCount" to s.duplicateCount,
        "formatDetected" to s.formatDetected
    )

    @Suppress("UNCHECKED_CAST")
    private fun parseJsonMap(body: ByteArray): Map<String, Any?> {
        return try {
            val text = body.toString(Charsets.UTF_8).trim()
            if (text.isEmpty()) emptyMap() else (mapAdapter.fromJson(text) as? Map<String, Any?>) ?: emptyMap()
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun parseHttpRequest(input: BufferedInputStream): HttpRequestData? {
        val headerBytes = ByteArrayOutputStream()
        var state = 0
        while (headerBytes.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b == -1) return null
            headerBytes.write(b)
            when {
                state == 0 && b == '\r'.code -> state = 1
                state == 1 && b == '\n'.code -> state = 2
                state == 2 && b == '\r'.code -> state = 3
                state == 3 && b == '\n'.code -> {
                    state = 4
                    break
                }
                else -> state = if (b == '\r'.code) 1 else 0
            }
        }
        if (state != 4) return null

        val headerLines = headerBytes.toString(Charsets.ISO_8859_1.name()).split("\r\n").filter { it.isNotEmpty() }
        if (headerLines.isEmpty()) return null

        val reqParts = headerLines.first().split(' ')
        if (reqParts.size < 2) return null
        val method = reqParts[0].uppercase()
        val rawTarget = reqParts[1]
        val path = rawTarget.substringBefore('?').ifBlank { "/" }
        val query = rawTarget.substringAfter('?', "").takeIf { rawTarget.contains('?') }

        val headers = LinkedHashMap<String, String>()
        for (i in 1 until headerLines.size) {
            val line = headerLines[i]
            val colon = line.indexOf(':')
            if (colon > 0) {
                headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
            }
        }

        val maxBodyBytes = if (path.startsWith("/admin/api/tokens/upload")) MAX_UPLOAD_BYTES else MAX_BODY_BYTES
        val isChunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0

        val body = when {
            isChunked -> readChunkedBody(input, maxBodyBytes)
            contentLength > 0 -> {
                if (contentLength > maxBodyBytes) return null
                readFixedBytes(input, contentLength)
            }
            else -> ByteArray(0)
        }

        return HttpRequestData(method, path, query, headers, body)
    }

    private fun readFixedBytes(input: BufferedInputStream, length: Int): ByteArray {
        val out = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(out, offset, length - offset)
            if (read == -1) break
            offset += read
        }
        return if (offset == length) out else out.copyOf(offset)
    }

    private fun readChunkedBody(input: BufferedInputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        while (out.size() < maxBytes) {
            val sizeLine = readLineAscii(input) ?: break
            val chunkSize = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
            if (chunkSize == 0) {
                readLineAscii(input)
                break
            }
            if (out.size() + chunkSize > maxBytes) break
            out.write(readFixedBytes(input, chunkSize))
            readLineAscii(input)
        }
        return out.toByteArray()
    }

    private fun readLineAscii(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 1024) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
        }
        return sb.toString()
    }

    private fun parseMultipartFiles(contentType: String, body: ByteArray): List<Pair<String, ByteArray>> {
        val boundaryKey = "boundary="
        val idx = contentType.indexOf(boundaryKey, ignoreCase = true)
        if (idx < 0) return emptyList()
        val rawBoundary = contentType.substring(idx + boundaryKey.length).substringBefore(';').trim().trim('"')
        if (rawBoundary.isEmpty()) return emptyList()

        val boundary = "--$rawBoundary".toByteArray(Charsets.ISO_8859_1)
        val headerSep = "\r\n\r\n".toByteArray(Charsets.ISO_8859_1)
        val positions = findAllOccurrences(body, boundary)
        if (positions.size < 2) return emptyList()

        val result = mutableListOf<Pair<String, ByteArray>>()
        for (i in 0 until positions.size - 1) {
            var partStart = positions[i] + boundary.size
            if (partStart + 1 < body.size && body[partStart] == '-'.code.toByte() && body[partStart + 1] == '-'.code.toByte()) {
                break
            }
            if (partStart + 1 < body.size && body[partStart] == '\r'.code.toByte() && body[partStart + 1] == '\n'.code.toByte()) {
                partStart += 2
            }
            var partEnd = positions[i + 1]
            if (partEnd >= 2 && body[partEnd - 2] == '\r'.code.toByte() && body[partEnd - 1] == '\n'.code.toByte()) {
                partEnd -= 2
            }
            if (partEnd <= partStart) continue

            val sepIdx = indexOfBytes(body, headerSep, partStart, partEnd)
            if (sepIdx < 0) continue

            val partHeaders = String(body, partStart, sepIdx - partStart, Charsets.UTF_8)
            val contentStart = sepIdx + headerSep.size
            val partBytes = body.copyOfRange(contentStart, partEnd)

            val filenameMatch = FILENAME_REGEX.find(partHeaders)
            val filename = filenameMatch?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
                ?: "upload_${i + 1}.txt"
            if (partBytes.isNotEmpty() && partHeaders.contains("filename=", ignoreCase = true)) {
                result.add(filename to partBytes)
            }
        }
        return result
    }

    private fun findAllOccurrences(haystack: ByteArray, needle: ByteArray): List<Int> {
        val list = mutableListOf<Int>()
        var from = 0
        while (from <= haystack.size - needle.size) {
            val found = indexOfBytes(haystack, needle, from, haystack.size)
            if (found < 0) break
            list.add(found)
            from = found + needle.size
        }
        return list
    }

    private fun indexOfBytes(haystack: ByteArray, needle: ByteArray, start: Int, end: Int): Int {
        outer@ for (i in start..(end - needle.size)) {
            for (j in needle.indices) {
                if (haystack[i + j] != needle[j]) continue@outer
            }
            return i
        }
        return -1
    }

    private fun extractBearerToken(headerValue: String?): String {
        if (headerValue.isNullOrBlank()) return ""
        return if (headerValue.startsWith("Bearer ", ignoreCase = true)) {
            headerValue.substring(7).trim()
        } else {
            headerValue.trim()
        }
    }

    private fun parseQueryParam(query: String?, key: String): String? {
        if (query.isNullOrBlank()) return null
        return query.split('&').firstNotNullOfOrNull { pair ->
            val k = pair.substringBefore('=')
            if (k == key) {
                runCatching { URLDecoder.decode(pair.substringAfter('=', ""), Charsets.UTF_8.name()) }.getOrNull()
            } else {
                null
            }
        }
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.isEmpty() || b.isEmpty()) return false
        return MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    }

    private data class HttpRequestData(
        val method: String,
        val path: String,
        val query: String?,
        val headers: Map<String, String>,
        val body: ByteArray
    )

    companion object {
        private const val MAX_HEADER_BYTES = 64 * 1024
        private const val MAX_UPLOAD_BYTES = 5 * 1024 * 1024
        private const val MAX_BODY_BYTES = 20 * 1024 * 1024
        private val FILENAME_REGEX = Regex("""filename="([^"]+)"""", RegexOption.IGNORE_CASE)
    }
}
