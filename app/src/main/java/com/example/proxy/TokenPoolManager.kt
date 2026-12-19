package com.example.proxy

import com.example.data.LogLevel
import com.example.data.ProxyConfig
import com.example.data.ProxyLogEntity
import com.example.data.TokenEntity
import com.example.data.TokenImportSummary
import com.example.data.TokenParseResult
import com.example.data.TokenRepository
import com.example.data.TokenStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class PoolStatsSnapshot(
    val totalTokens: Int = 0,
    val activeTokens: Int = 0,
    val cooldownTokens: Int = 0,
    val expiredTokens: Int = 0,
    val invalidTokens: Int = 0,
    val disabledTokens: Int = 0,
    val totalRequests: Long = 0L,
    val successRequests: Long = 0L,
    val failedRequests: Long = 0L,
    val retriedRequests: Long = 0L,
    val avgLatencyMs: Long = 0L,
    val uptimeSeconds: Long = 0L,
    val lastDispatchTokenLabel: String = "",
    val recentBuckets: List<Int> = List(20) { 0 },
    val totalBalanceRemain: Double = 0.0,
    val totalBalanceCapacity: Double = 0.0,
    val balanceCheckedCount: Int = 0
) {
    val successRatePercent: Double
        get() = if (totalRequests > 0L) (successRequests * 100.0) / totalRequests else 100.0
}

data class ProbeResult(
    val tokenId: Long,
    val label: String,
    val ok: Boolean,
    val statusCode: Int,
    val latencyMs: Long,
    val message: String
)

class TokenPoolManager(
    private val repository: TokenRepository? = null
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val roundRobinCursor = AtomicInteger(0)

    private var cachedTokens: MutableList<TokenEntity> = mutableListOf()
    @Volatile
    private var snapshotList: List<TokenEntity> = emptyList()

    private val totalRequestsCounter = AtomicLong(0L)
    private val successRequestsCounter = AtomicLong(0L)
    private val failedRequestsCounter = AtomicLong(0L)
    private val retriedRequestsCounter = AtomicLong(0L)
    private val totalLatencySum = AtomicLong(0L)
    private val latencySampleCount = AtomicLong(0L)
    @Volatile
    private var lastDispatchLabel: String = ""
    @Volatile
    private var startedAtMs: Long = 0L

    // 20 x 3-second rolling buckets (60s window) for sparkline telemetry
    private val bucketCount = 20
    private val bucketDurationMs = 3_000L
    private val bucketSlots = LongArray(bucketCount)
    private val bucketCounts = IntArray(bucketCount)
    private val bucketLock = Any()

    private val _stats = MutableStateFlow(PoolStatsSnapshot())
    val stats: StateFlow<PoolStatsSnapshot> = _stats.asStateFlow()

    private val _liveLogs = MutableSharedFlow<ProxyLogEntity>(extraBufferCapacity = 256)
    val liveLogs: SharedFlow<ProxyLogEntity> = _liveLogs.asSharedFlow()

    private val _balances = MutableStateFlow<Map<Long, TokenBalanceInfo>>(emptyMap())
    val balances: StateFlow<Map<Long, TokenBalanceInfo>> = _balances.asStateFlow()

    suspend fun reloadFromRepository() {
        val repo = repository ?: return
        val dbTokens = repo.getAllTokens()
        val now = System.currentTimeMillis()
        mutex.withLock {
            cachedTokens = dbTokens.map { token ->
                if (token.enabled && token.status == TokenStatus.ACTIVE && token.expiresAtMs != null && token.expiresAtMs <= now) {
                    val expired = token.copy(
                        status = TokenStatus.EXPIRED,
                        lastError = "Token 已超过 JWT 有效期",
                        updatedAtMs = now
                    )
                    scope.launch { repo.updateTokenTelemetry(expired) }
                    expired
                } else {
                    token
                }
            }.toMutableList()
            snapshotList = cachedTokens.toList()
        }
        publishStats()
    }

    /**
     * Loads in-memory tokens directly (used by unit tests without Room).
     */
    suspend fun setTokensForTest(tokens: List<TokenEntity>) {
        mutex.withLock {
            cachedTokens = tokens.toMutableList()
            snapshotList = cachedTokens.toList()
        }
        publishStats()
    }

    suspend fun getSnapshotTokens(): List<TokenEntity> = mutex.withLock {
        cachedTokens.toList()
    }

    fun markServerStarted() {
        startedAtMs = System.currentTimeMillis()
        publishStats()
    }

    fun markServerStopped() {
        startedAtMs = 0L
        publishStats()
    }

    fun incrementRetried() {
        retriedRequestsCounter.incrementAndGet()
        publishStats()
    }

    fun recordRequestCompleted(success: Boolean, latencyMs: Long) {
        totalRequestsCounter.incrementAndGet()
        if (success) {
            successRequestsCounter.incrementAndGet()
            totalLatencySum.addAndGet(latencyMs.coerceAtLeast(0L))
            latencySampleCount.incrementAndGet()
        } else {
            failedRequestsCounter.incrementAndGet()
        }
        val now = System.currentTimeMillis()
        synchronized(bucketLock) {
            val slot = now / bucketDurationMs
            val idx = ((slot % bucketCount) + bucketCount).toInt() % bucketCount
            if (bucketSlots[idx] != slot) {
                bucketSlots[idx] = slot
                bucketCounts[idx] = 0
            }
            bucketCounts[idx]++
        }
        publishStats()
    }

    suspend fun importParsedTokens(result: TokenParseResult): TokenImportSummary {
        val repo = repository
        return if (repo != null) {
            val summary = repo.importParsedTokens(result)
            reloadFromRepository()
            emitLog(
                ProxyLogEntity(
                    level = LogLevel.INFO,
                    category = "TOKEN",
                    message = "批量导入完成：新增 ${summary.addedCount}，更新 ${summary.updatedCount}，跳过 ${summary.skippedCount}，批内重复 ${summary.duplicateCount}（格式: ${summary.formatDetected}）"
                )
            )
            summary
        } else {
            TokenImportSummary(0, 0, result.skippedLines, result.duplicateInBatch, result.formatDetected)
        }
    }

    suspend fun setTokenEnabled(id: Long, enabled: Boolean): TokenEntity? {
        val updated = repository?.setTokenEnabled(id, enabled)
        reloadFromRepository()
        if (updated != null) {
            emitLog(
                ProxyLogEntity(
                    level = LogLevel.INFO,
                    category = "TOKEN",
                    tokenLabel = updated.label,
                    message = if (enabled) "已启用 Token" else "已停用 Token"
                )
            )
        }
        return updated
    }

    suspend fun resetToken(id: Long): TokenEntity? {
        val updated = repository?.resetToken(id)
        reloadFromRepository()
        if (updated != null) {
            emitLog(
                ProxyLogEntity(
                    level = LogLevel.INFO,
                    category = "TOKEN",
                    tokenLabel = updated.label,
                    message = "已重置状态并重新加入轮询池"
                )
            )
        }
        return updated
    }

    suspend fun deleteToken(id: Long) {
        val label = mutex.withLock { cachedTokens.find { it.id == id }?.label.orEmpty() }
        repository?.deleteToken(id)
        _balances.value = _balances.value - id
        reloadFromRepository()
        emitLog(
            ProxyLogEntity(
                level = LogLevel.INFO,
                category = "TOKEN",
                tokenLabel = label,
                message = "已删除 Token"
            )
        )
    }

    suspend fun resetAllRecoverable(): Int {
        val count = repository?.resetAllRecoverable() ?: 0
        reloadFromRepository()
        emitLog(
            ProxyLogEntity(
                level = LogLevel.INFO,
                category = "TOKEN",
                message = "已一键恢复 $count 个异常/冷却中的 Token"
            )
        )
        return count
    }

    suspend fun deleteInvalidAndExpired(): Int {
        val count = repository?.deleteInvalidAndExpired() ?: 0
        reloadFromRepository()
        emitLog(
            ProxyLogEntity(
                level = LogLevel.INFO,
                category = "TOKEN",
                message = "已清理 $count 个过期/失效 Token"
            )
        )
        return count
    }

    /**
     * Thread-safe round-robin dispatch over ACTIVE tokens.
     * Automatically recovers tokens whose cooldown elapsed and skips/marks JWT-expired tokens.
     */
    suspend fun selectNextToken(
        excludeIds: Set<Long> = emptySet(),
        nowMs: Long = System.currentTimeMillis()
    ): TokenEntity? {
        val expiredToPersist = mutableListOf<TokenEntity>()
        val recoveredToPersist = mutableListOf<TokenEntity>()

        val selected = mutex.withLock {
            if (cachedTokens.isEmpty()) return@withLock null

            val availableIndices = mutableListOf<Int>()
            for (i in cachedTokens.indices) {
                val t = cachedTokens[i]
                if (!t.enabled) continue

                // Proactive JWT expiry check
                if (t.expiresAtMs != null && t.expiresAtMs <= nowMs) {
                    if (t.status != TokenStatus.EXPIRED) {
                        val updated = t.copy(
                            status = TokenStatus.EXPIRED,
                            lastError = "Token 已超过 JWT 有效期",
                            updatedAtMs = nowMs
                        )
                        cachedTokens[i] = updated
                        expiredToPersist.add(updated)
                    }
                    continue
                }

                // Auto-recover from cooldown once cooldownUntilMs elapsed
                if (t.status == TokenStatus.COOLDOWN && t.cooldownUntilMs <= nowMs) {
                    val recovered = t.copy(
                        status = TokenStatus.ACTIVE,
                        cooldownUntilMs = 0L,
                        consecutiveFailures = 0,
                        lastError = null,
                        updatedAtMs = nowMs
                    )
                    cachedTokens[i] = recovered
                    recoveredToPersist.add(recovered)
                }

                val current = cachedTokens[i]
                if (current.status == TokenStatus.ACTIVE && current.id !in excludeIds) {
                    availableIndices.add(i)
                }
            }

            if (availableIndices.isEmpty()) return@withLock null
            val cursor = (roundRobinCursor.getAndIncrement() and Int.MAX_VALUE) % availableIndices.size
            val chosen = cachedTokens[availableIndices[cursor]]
            lastDispatchLabel = chosen.label
            snapshotList = cachedTokens.toList()
            chosen
        }

        val repo = repository
        if (repo != null) {
            for (exp in expiredToPersist) {
                scope.launch { repo.updateTokenTelemetry(exp) }
                emitLog(
                    ProxyLogEntity(
                        level = LogLevel.WARN,
                        category = "TOKEN",
                        tokenLabel = exp.label,
                        message = "JWT 已过期，自动移出轮询池"
                    )
                )
            }
            for (rec in recoveredToPersist) {
                scope.launch { repo.updateTokenTelemetry(rec) }
                emitLog(
                    ProxyLogEntity(
                        level = LogLevel.INFO,
                        category = "TOKEN",
                        tokenLabel = rec.label,
                        message = "冷却结束，自动恢复至轮询池"
                    )
                )
            }
        }

        if (selected != null) {
            publishStats()
        }
        return selected
    }

    suspend fun recordTokenSuccess(
        tokenId: Long,
        statusCode: Int,
        latencyMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val updated = mutex.withLock {
            val idx = cachedTokens.indexOfFirst { it.id == tokenId }
            if (idx < 0) return@withLock null
            val t = cachedTokens[idx]
            val next = t.copy(
                status = if (t.enabled) TokenStatus.ACTIVE else TokenStatus.DISABLED,
                cooldownUntilMs = 0L,
                consecutiveFailures = 0,
                totalRequests = t.totalRequests + 1L,
                successCount = t.successCount + 1L,
                totalLatencyMs = t.totalLatencyMs + latencyMs.coerceAtLeast(0L),
                lastStatusCode = statusCode,
                lastError = null,
                lastUsedAtMs = nowMs,
                updatedAtMs = nowMs
            )
            cachedTokens[idx] = next
            snapshotList = cachedTokens.toList()
            next
        }
        if (updated != null) {
            repository?.updateTokenTelemetry(updated)
            publishStats()
        }
    }

    /**
     * Records failure and automatically applies cooldown (429 / transient errors)
     * or eviction (401/403 or exceeding failure threshold).
     * Returns true if caller should retry with another token.
     */
    suspend fun recordTokenFailure(
        tokenId: Long,
        statusCode: Int,
        latencyMs: Long,
        errorMessage: String,
        config: ProxyConfig,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        var transitionNote: String? = null
        var shouldFailover = false

        val updated = mutex.withLock {
            val idx = cachedTokens.indexOfFirst { it.id == tokenId }
            if (idx < 0) return@withLock null
            val t = cachedTokens[idx]
            val sanitizedErr = scrubSecret(errorMessage, t).take(220)
            val newConsecutive = t.consecutiveFailures + 1

            var newStatus = t.status
            var newCooldown = t.cooldownUntilMs

            when (statusCode) {
                401, 403 -> {
                    shouldFailover = true
                    if (config.evictOnUnauthorized || newConsecutive >= config.maxConsecutiveFailures) {
                        newStatus = TokenStatus.INVALID
                        newCooldown = 0L
                        transitionNote = "上游返回 HTTP $statusCode，已自动剔除失效 Token"
                    } else {
                        newStatus = TokenStatus.COOLDOWN
                        newCooldown = nowMs + config.rateLimitCooldownSeconds * 1000L
                        transitionNote = "上游返回 HTTP $statusCode，暂时冷却（$newConsecutive/${config.maxConsecutiveFailures}）"
                    }
                }
                429 -> {
                    shouldFailover = true
                    newStatus = TokenStatus.COOLDOWN
                    newCooldown = nowMs + config.rateLimitCooldownSeconds * 1000L
                    transitionNote = "触发限流 HTTP 429，冷却 ${config.rateLimitCooldownSeconds}s 并切换下一 Token"
                }
                0, in 500..599 -> {
                    shouldFailover = true
                    if (newConsecutive >= config.maxConsecutiveFailures) {
                        newStatus = TokenStatus.COOLDOWN
                        newCooldown = nowMs + (config.rateLimitCooldownSeconds * 1000L)
                        transitionNote = "连续失败 $newConsecutive 次，暂挂冷却 ${config.rateLimitCooldownSeconds}s"
                    }
                }
                else -> {
                    // Other 4xx errors (e.g., 400 invalid JSON/model) are client request errors, not token fault
                    shouldFailover = false
                }
            }

            val next = t.copy(
                status = if (!t.enabled) TokenStatus.DISABLED else newStatus,
                cooldownUntilMs = newCooldown,
                consecutiveFailures = if (statusCode in 400..499 && statusCode != 401 && statusCode != 403 && statusCode != 429) {
                    t.consecutiveFailures
                } else {
                    newConsecutive
                },
                totalRequests = t.totalRequests + 1L,
                failureCount = t.failureCount + 1L,
                lastStatusCode = statusCode,
                lastError = sanitizedErr,
                lastUsedAtMs = nowMs,
                updatedAtMs = nowMs
            )
            cachedTokens[idx] = next
            snapshotList = cachedTokens.toList()
            next
        }

        if (updated != null) {
            repository?.updateTokenTelemetry(updated)
            publishStats()
            if (transitionNote != null) {
                emitLog(
                    ProxyLogEntity(
                        level = if (updated.status == TokenStatus.INVALID) LogLevel.ERROR else LogLevel.WARN,
                        category = "TOKEN",
                        statusCode = statusCode,
                        latencyMs = latencyMs,
                        tokenLabel = updated.label,
                        message = transitionNote
                    )
                )
            }
        }
        return shouldFailover
    }

    suspend fun probeToken(
        tokenId: Long,
        config: ProxyConfig,
        upstreamClient: UpstreamClient
    ): ProbeResult {
        val token = mutex.withLock { cachedTokens.find { it.id == tokenId } }
            ?: return ProbeResult(tokenId, "未知", false, 0, 0L, "Token 不存在")

        val now = System.currentTimeMillis()
        if (token.expiresAtMs != null && token.expiresAtMs <= now) {
            val expired = token.copy(
                status = TokenStatus.EXPIRED,
                lastError = "Token 已超过 JWT 有效期",
                lastCheckedAtMs = now,
                updatedAtMs = now
            )
            updateCachedToken(expired)
            return ProbeResult(token.id, token.label, false, 0, 0L, "JWT 已过期")
        }

        val outcome = upstreamClient.probeToken(token, config)
        val newStatus = when {
            !token.enabled -> TokenStatus.DISABLED
            outcome.ok -> TokenStatus.ACTIVE
            outcome.statusCode == 401 || outcome.statusCode == 403 -> TokenStatus.INVALID
            outcome.statusCode == 429 -> TokenStatus.COOLDOWN
            else -> token.status
        }
        val next = token.copy(
            status = newStatus,
            cooldownUntilMs = if (outcome.statusCode == 429) now + config.rateLimitCooldownSeconds * 1000L else if (outcome.ok) 0L else token.cooldownUntilMs,
            consecutiveFailures = if (outcome.ok) 0 else token.consecutiveFailures,
            lastStatusCode = outcome.statusCode.takeIf { it > 0 } ?: token.lastStatusCode,
            lastError = if (outcome.ok) null else scrubSecret(outcome.message, token).take(220),
            lastCheckedAtMs = now,
            updatedAtMs = now
        )
        updateCachedToken(next)

        emitLog(
            ProxyLogEntity(
                level = if (outcome.ok) LogLevel.INFO else LogLevel.WARN,
                category = "TOKEN",
                method = "GET",
                path = outcome.matchedPath.ifBlank { config.healthProbePath },
                statusCode = outcome.statusCode,
                latencyMs = outcome.latencyMs,
                tokenLabel = token.label,
                message = "健康检测：${outcome.message}"
            )
        )
        return ProbeResult(token.id, token.label, outcome.ok, outcome.statusCode, outcome.latencyMs, outcome.message)
    }

    suspend fun probeAllTokens(
        config: ProxyConfig,
        upstreamClient: UpstreamClient
    ): List<ProbeResult> {
        val tokens = getSnapshotTokens().filter { it.enabled }
        val results = mutableListOf<ProbeResult>()
        for (token in tokens) {
            results.add(probeToken(token.id, config, upstreamClient))
        }
        return results
    }

    suspend fun refreshTokenBalance(
        tokenId: Long,
        config: ProxyConfig,
        upstreamClient: UpstreamClient
    ): TokenBalanceInfo {
        val token = mutex.withLock { cachedTokens.find { it.id == tokenId } }
            ?: return TokenBalanceInfo(ok = false, errorMessage = "Token 不存在")
        val info = upstreamClient.fetchUserBalance(token, config)
        _balances.value = _balances.value + (tokenId to info)
        publishStats()
        emitLog(
            ProxyLogEntity(
                level = if (info.ok) LogLevel.INFO else LogLevel.WARN,
                category = "TOKEN",
                method = "POST",
                path = "/v2/billing/meter/get-user-resource",
                statusCode = if (info.ok) 200 else 0,
                tokenLabel = token.label,
                message = if (info.ok) {
                    "余额查询成功：${info.formattedSummary()}（${info.packages.size} 个资源包）"
                } else {
                    "余额查询失败：${info.errorMessage ?: "未知错误"}"
                }
            )
        )
        return info
    }

    suspend fun refreshAllBalances(
        config: ProxyConfig,
        upstreamClient: UpstreamClient
    ): Map<Long, TokenBalanceInfo> {
        val tokens = getSnapshotTokens().filter { it.enabled }
        val results = LinkedHashMap<Long, TokenBalanceInfo>()
        for (token in tokens) {
            results[token.id] = refreshTokenBalance(token.id, config, upstreamClient)
        }
        return results
    }

    suspend fun tryRefreshToken(
        tokenId: Long,
        config: ProxyConfig,
        upstreamClient: UpstreamClient
    ): TokenEntity? {
        val current = mutex.withLock { cachedTokens.find { it.id == tokenId } } ?: return null
        if (current.refreshToken.isNullOrBlank()) return null
        val res = upstreamClient.refreshAccessToken(current, config)
        val updated = res.updatedToken
        return if (res.ok && updated != null) {
            mutex.withLock {
                val idx = cachedTokens.indexOfFirst { it.id == updated.id }
                if (idx >= 0) {
                    cachedTokens[idx] = updated
                    snapshotList = cachedTokens.toList()
                }
            }
            repository?.updateFullToken(updated)
            publishStats()
            emitLog(
                ProxyLogEntity(
                    level = LogLevel.INFO,
                    category = "TOKEN",
                    tokenLabel = updated.label,
                    message = "已通过 refreshToken 自动续期"
                )
            )
            updated
        } else {
            emitLog(
                ProxyLogEntity(
                    level = LogLevel.WARN,
                    category = "TOKEN",
                    tokenLabel = current.label,
                    message = "自动刷新失败：${res.message}"
                )
            )
            null
        }
    }

    private suspend fun updateCachedToken(updated: TokenEntity) {
        mutex.withLock {
            val idx = cachedTokens.indexOfFirst { it.id == updated.id }
            if (idx >= 0) {
                cachedTokens[idx] = updated
                snapshotList = cachedTokens.toList()
            }
        }
        repository?.updateTokenTelemetry(updated)
        publishStats()
    }

    suspend fun emitLog(log: ProxyLogEntity) {
        val scrubbed = log.copy(message = scrubAnyKnownToken(log.message))
        val savedId = repository?.appendAndTrimLog(scrubbed) ?: 0L
        _liveLogs.tryEmit(scrubbed.copy(id = savedId))
    }

    suspend fun clearLogs() {
        repository?.clearLogs()
    }

    suspend fun getRecentLogs(limit: Int = 200): List<ProxyLogEntity> {
        return repository?.getRecentLogs(limit) ?: emptyList()
    }

    fun publishStats() {
        val now = System.currentTimeMillis()
        val snapshotTokens = snapshotList
        val active = snapshotTokens.count { it.enabled && it.status == TokenStatus.ACTIVE }
        val cooldown = snapshotTokens.count { it.enabled && it.status == TokenStatus.COOLDOWN }
        val expired = snapshotTokens.count { it.enabled && it.status == TokenStatus.EXPIRED }
        val invalid = snapshotTokens.count { it.enabled && it.status == TokenStatus.INVALID }
        val disabled = snapshotTokens.count { !it.enabled || it.status == TokenStatus.DISABLED }

        val samples = latencySampleCount.get()
        val avgLat = if (samples > 0L) totalLatencySum.get() / samples else 0L
        val uptime = if (startedAtMs > 0L) ((now - startedAtMs) / 1000L).coerceAtLeast(0L) else 0L

        val buckets = synchronized(bucketLock) {
            val currentSlot = now / bucketDurationMs
            List(bucketCount) { offset ->
                val targetSlot = currentSlot - (bucketCount - 1 - offset)
                val idx = ((targetSlot % bucketCount) + bucketCount).toInt() % bucketCount
                if (bucketSlots[idx] == targetSlot) bucketCounts[idx] else 0
            }
        }

        val balanceMap = _balances.value
        val activeIds = snapshotTokens.map { it.id }.toSet()
        val validBalances = balanceMap.filterKeys { it in activeIds }.values.filter { it.ok }
        val totalRemain = validBalances.sumOf { it.totalRemain }
        val totalCap = validBalances.sumOf { it.totalCapacity }

        _stats.value = PoolStatsSnapshot(
            totalTokens = snapshotTokens.size,
            activeTokens = active,
            cooldownTokens = cooldown,
            expiredTokens = expired,
            invalidTokens = invalid,
            disabledTokens = disabled,
            totalRequests = totalRequestsCounter.get(),
            successRequests = successRequestsCounter.get(),
            failedRequests = failedRequestsCounter.get(),
            retriedRequests = retriedRequestsCounter.get(),
            avgLatencyMs = avgLat,
            uptimeSeconds = uptime,
            lastDispatchTokenLabel = lastDispatchLabel,
            recentBuckets = buckets,
            totalBalanceRemain = totalRemain,
            totalBalanceCapacity = totalCap,
            balanceCheckedCount = validBalances.size
        )
    }

    private fun scrubSecret(text: String, token: TokenEntity): String {
        var out = text
        if (token.accessToken.length >= 10) {
            out = out.replace(token.accessToken, token.maskedToken)
        }
        val refresh = token.refreshToken
        if (!refresh.isNullOrBlank() && refresh.length >= 10) {
            out = out.replace(refresh, "[REDACTED_REFRESH]")
        }
        return out
    }

    private fun scrubAnyKnownToken(text: String): String {
        if (text.length < 16) return text
        var out = text
        val tokens = snapshotList
        for (t in tokens) {
            if (out.contains(t.accessToken)) {
                out = out.replace(t.accessToken, t.maskedToken)
            }
            if (!t.refreshToken.isNullOrBlank() && out.contains(t.refreshToken)) {
                out = out.replace(t.refreshToken, "[REDACTED_REFRESH]")
            }
        }
        return out
    }
}
