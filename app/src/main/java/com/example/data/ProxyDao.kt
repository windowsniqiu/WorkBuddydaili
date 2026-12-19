package com.example.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ProxyDao {

    @Query("SELECT * FROM tokens ORDER BY createdAtMs DESC, id DESC")
    fun observeAllTokens(): Flow<List<TokenEntity>>

    @Query("SELECT * FROM tokens ORDER BY id ASC")
    suspend fun getAllTokens(): List<TokenEntity>

    @Query("SELECT * FROM tokens WHERE id = :id LIMIT 1")
    suspend fun getTokenById(id: Long): TokenEntity?

    @Query("SELECT * FROM tokens WHERE tokenHash = :hash LIMIT 1")
    suspend fun getTokenByHash(hash: String): TokenEntity?

    @Query("SELECT * FROM tokens WHERE uid = :uid LIMIT 1")
    suspend fun getTokenByUid(uid: String): TokenEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertToken(token: TokenEntity): Long

    @Update
    suspend fun updateToken(token: TokenEntity)

    @Query("DELETE FROM tokens WHERE id = :id")
    suspend fun deleteTokenById(id: Long)

    @Query("DELETE FROM tokens WHERE status IN ('EXPIRED', 'INVALID')")
    suspend fun deleteInvalidAndExpiredTokens(): Int

    @Query(
        "UPDATE tokens SET status = 'ACTIVE', enabled = 1, consecutiveFailures = 0, " +
            "cooldownUntilMs = 0, lastError = NULL, updatedAtMs = :nowMs " +
            "WHERE status IN ('EXPIRED', 'INVALID', 'COOLDOWN')"
    )
    suspend fun resetAllRecoverableTokens(nowMs: Long): Int

    @Query(
        "UPDATE tokens SET status = :status, enabled = :enabled, cooldownUntilMs = :cooldownUntilMs, " +
            "consecutiveFailures = :consecutiveFailures, totalRequests = :totalRequests, " +
            "successCount = :successCount, failureCount = :failureCount, " +
            "totalLatencyMs = :totalLatencyMs, lastStatusCode = :lastStatusCode, " +
            "lastError = :lastError, lastUsedAtMs = :lastUsedAtMs, " +
            "lastCheckedAtMs = :lastCheckedAtMs, updatedAtMs = :updatedAtMs WHERE id = :id"
    )
    suspend fun updateTokenTelemetry(
        id: Long,
        status: TokenStatus,
        enabled: Boolean,
        cooldownUntilMs: Long,
        consecutiveFailures: Int,
        totalRequests: Long,
        successCount: Long,
        failureCount: Long,
        totalLatencyMs: Long,
        lastStatusCode: Int?,
        lastError: String?,
        lastUsedAtMs: Long?,
        lastCheckedAtMs: Long?,
        updatedAtMs: Long
    )

    @Query("SELECT * FROM proxy_logs ORDER BY id DESC LIMIT :limit")
    fun observeRecentLogs(limit: Int = 250): Flow<List<ProxyLogEntity>>

    @Query("SELECT * FROM proxy_logs ORDER BY id DESC LIMIT :limit")
    suspend fun getRecentLogs(limit: Int = 200): List<ProxyLogEntity>

    @Insert
    suspend fun insertLog(log: ProxyLogEntity): Long

    @Query("DELETE FROM proxy_logs")
    suspend fun clearLogs()

    @Query(
        "DELETE FROM proxy_logs WHERE id NOT IN " +
            "(SELECT id FROM proxy_logs ORDER BY id DESC LIMIT :keepCount)"
    )
    suspend fun pruneLogs(keepCount: Int = 1000)
}
