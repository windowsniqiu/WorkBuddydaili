package com.example.data

import kotlinx.coroutines.flow.Flow

class TokenRepository(private val dao: ProxyDao) {

    val tokensFlow: Flow<List<TokenEntity>> = dao.observeAllTokens()
    val recentLogsFlow: Flow<List<ProxyLogEntity>> = dao.observeRecentLogs(limit = 300)

    suspend fun getAllTokens(): List<TokenEntity> = dao.getAllTokens()

    suspend fun getTokenById(id: Long): TokenEntity? = dao.getTokenById(id)

    suspend fun importParsedTokens(result: TokenParseResult): TokenImportSummary {
        val now = System.currentTimeMillis()
        var added = 0
        var updated = 0

        for (parsed in result.tokens) {
            val hash = TokenParser.sha256(parsed.accessToken)
            val masked = TokenParser.maskToken(parsed.accessToken)
            val isAlreadyExpired = parsed.expiresAtMs != null && parsed.expiresAtMs <= now
            val initialStatus = if (isAlreadyExpired) TokenStatus.EXPIRED else TokenStatus.ACTIVE

            val existingByHash = dao.getTokenByHash(hash)
            val existingByUid = if (existingByHash == null && !parsed.uid.isNullOrBlank()) {
                dao.getTokenByUid(parsed.uid)
            } else {
                null
            }

            val existing = existingByHash ?: existingByUid
            if (existing != null) {
                dao.updateToken(
                    existing.copy(
                        label = parsed.label.ifBlank { existing.label },
                        accessToken = parsed.accessToken,
                        refreshToken = parsed.refreshToken ?: existing.refreshToken,
                        tokenHash = hash,
                        maskedToken = masked,
                        uid = parsed.uid ?: existing.uid,
                        enterpriseId = parsed.enterpriseId ?: existing.enterpriseId,
                        domain = parsed.domain ?: existing.domain,
                        sourceFile = parsed.sourceFile,
                        expiresAtMs = parsed.expiresAtMs ?: existing.expiresAtMs,
                        status = if (existing.enabled) initialStatus else TokenStatus.DISABLED,
                        consecutiveFailures = 0,
                        cooldownUntilMs = 0L,
                        lastError = if (isAlreadyExpired) "Token 已超过 JWT 有效期" else null,
                        updatedAtMs = now
                    )
                )
                updated++
            } else {
                dao.insertToken(
                    TokenEntity(
                        label = parsed.label,
                        accessToken = parsed.accessToken,
                        refreshToken = parsed.refreshToken,
                        tokenHash = hash,
                        maskedToken = masked,
                        uid = parsed.uid,
                        enterpriseId = parsed.enterpriseId,
                        domain = parsed.domain,
                        sourceFile = parsed.sourceFile,
                        status = initialStatus,
                        enabled = true,
                        expiresAtMs = parsed.expiresAtMs,
                        lastError = if (isAlreadyExpired) "Token 已超过 JWT 有效期" else null,
                        createdAtMs = now,
                        updatedAtMs = now
                    )
                )
                added++
            }
        }

        return TokenImportSummary(
            addedCount = added,
            updatedCount = updated,
            skippedCount = result.skippedLines,
            duplicateCount = result.duplicateInBatch,
            formatDetected = result.formatDetected
        )
    }

    suspend fun setTokenEnabled(id: Long, enabled: Boolean): TokenEntity? {
        val current = dao.getTokenById(id) ?: return null
        val now = System.currentTimeMillis()
        val isExpired = current.expiresAtMs != null && current.expiresAtMs <= now
        val newStatus = when {
            !enabled -> TokenStatus.DISABLED
            isExpired -> TokenStatus.EXPIRED
            else -> TokenStatus.ACTIVE
        }
        val updated = current.copy(
            enabled = enabled,
            status = newStatus,
            consecutiveFailures = if (enabled) 0 else current.consecutiveFailures,
            cooldownUntilMs = if (enabled) 0L else current.cooldownUntilMs,
            lastError = if (enabled && !isExpired) null else current.lastError,
            updatedAtMs = now
        )
        dao.updateToken(updated)
        return updated
    }

    suspend fun resetToken(id: Long): TokenEntity? {
        val current = dao.getTokenById(id) ?: return null
        val now = System.currentTimeMillis()
        val updated = current.copy(
            enabled = true,
            status = TokenStatus.ACTIVE,
            consecutiveFailures = 0,
            cooldownUntilMs = 0L,
            lastError = null,
            updatedAtMs = now
        )
        dao.updateToken(updated)
        return updated
    }

    suspend fun deleteToken(id: Long) = dao.deleteTokenById(id)

    suspend fun deleteInvalidAndExpired(): Int = dao.deleteInvalidAndExpiredTokens()

    suspend fun resetAllRecoverable(): Int = dao.resetAllRecoverableTokens(System.currentTimeMillis())

    suspend fun updateFullToken(token: TokenEntity) = dao.updateToken(token)

    suspend fun updateTokenTelemetry(token: TokenEntity) {
        dao.updateTokenTelemetry(
            id = token.id,
            status = token.status,
            enabled = token.enabled,
            cooldownUntilMs = token.cooldownUntilMs,
            consecutiveFailures = token.consecutiveFailures,
            totalRequests = token.totalRequests,
            successCount = token.successCount,
            failureCount = token.failureCount,
            totalLatencyMs = token.totalLatencyMs,
            lastStatusCode = token.lastStatusCode,
            lastError = token.lastError,
            lastUsedAtMs = token.lastUsedAtMs,
            lastCheckedAtMs = token.lastCheckedAtMs,
            updatedAtMs = token.updatedAtMs
        )
    }

    suspend fun appendLog(log: ProxyLogEntity) {
        dao.insertLog(log)
        if (log.id % 100L == 0L) {
            dao.pruneLogs(1000)
        }
    }

    suspend fun appendAndTrimLog(log: ProxyLogEntity): Long {
        val id = dao.insertLog(log)
        if (id % 50L == 0L) {
            dao.pruneLogs(1000)
        }
        return id
    }

    suspend fun getRecentLogs(limit: Int = 200): List<ProxyLogEntity> = dao.getRecentLogs(limit)

    suspend fun clearLogs() = dao.clearLogs()
}
