package com.example.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

enum class LogLevel {
    INFO,
    WARN,
    ERROR
}

@Entity(
    tableName = "proxy_logs",
    indices = [Index(value = ["timestampMs"])]
)
data class ProxyLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long = System.currentTimeMillis(),
    val level: LogLevel = LogLevel.INFO,
    val category: String = "PROXY", // PROXY | TOKEN | ADMIN | SYSTEM
    val method: String = "",
    val path: String = "",
    val statusCode: Int = 0,
    val latencyMs: Long = 0L,
    val tokenLabel: String = "",
    val attemptCount: Int = 1,
    val clientIp: String = "",
    val message: String = ""
)
