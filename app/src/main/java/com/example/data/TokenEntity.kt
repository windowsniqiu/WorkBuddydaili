package com.example.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

enum class TokenStatus(val labelZh: String) {
    ACTIVE("活跃"),
    COOLDOWN("冷却中"),
    EXPIRED("已过期"),
    INVALID("已失效"),
    DISABLED("已停用")
}

@Entity(
    tableName = "tokens",
    indices = [
        Index(value = ["tokenHash"], unique = true),
        Index(value = ["uid"])
    ]
)
data class TokenEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val label: String,
    val accessToken: String,
    val refreshToken: String? = null,
    val tokenHash: String,
    val maskedToken: String,
    val uid: String? = null,
    val enterpriseId: String? = null,
    val domain: String? = null,
    val sourceFile: String = "manual",
    val status: TokenStatus = TokenStatus.ACTIVE,
    val enabled: Boolean = true,
    val expiresAtMs: Long? = null,
    val cooldownUntilMs: Long = 0L,
    val totalRequests: Long = 0L,
    val successCount: Long = 0L,
    val failureCount: Long = 0L,
    val consecutiveFailures: Int = 0,
    val totalLatencyMs: Long = 0L,
    val lastStatusCode: Int? = null,
    val lastError: String? = null,
    val lastUsedAtMs: Long? = null,
    val lastCheckedAtMs: Long? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    val avgLatencyMs: Long
        get() = if (successCount > 0L) totalLatencyMs / successCount else 0L

    val successRatePercent: Int
        get() = if (totalRequests > 0L) ((successCount * 100L) / totalRequests).toInt() else 100
}
