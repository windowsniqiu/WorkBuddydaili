package com.example.data

import android.content.Context
import java.security.SecureRandom

enum class ThemeMode(val labelZh: String) {
    SYSTEM("跟随系统"),
    LIGHT("浅色"),
    DARK("深色")
}

data class ProxyConfig(
    val bindHost: String = "127.0.0.1",
    val port: Int = 8321,
    val upstreamBaseUrl: String = "https://copilot.tencent.com",
    val rewriteV1ToV2: Boolean = true,
    val healthProbePath: String = "/v3/config",
    val proxyApiKey: String = "",
    val requireProxyApiKey: Boolean = false,
    val adminPassword: String = "",
    val evictOnUnauthorized: Boolean = true,
    val maxConsecutiveFailures: Int = 3,
    val rateLimitCooldownSeconds: Int = 60,
    val maxRetryAttempts: Int = 3,
    val requestTimeoutSeconds: Int = 120,
    val customUserAgent: String = DEFAULT_USER_AGENT,
    val defaultDomain: String = "",
    val themeMode: ThemeMode = ThemeMode.SYSTEM
) {
    val normalizedUpstream: String
        get() = upstreamBaseUrl.trim().trimEnd('/')

    companion object {
        const val CLIENT_VERSION = "5.8.4"
        const val DEFAULT_USER_AGENT = "WorkBuddy/$CLIENT_VERSION workbuddy-ai/$CLIENT_VERSION CLI/$CLIENT_VERSION"
        const val DEFAULT_INTL_USER_AGENT = "WorkBuddy/$CLIENT_VERSION workbuddy-ai/$CLIENT_VERSION"
        const val LEGACY_USER_AGENT = "WorkBuddy/1.0 ProxyGateway"

        val UPSTREAM_PRESETS = listOf(
            "WorkBuddy 国内" to "https://copilot.tencent.com",
            "WorkBuddy 国际" to "https://www.workbuddy.ai",
            "CodeBuddy 国际" to "https://www.codebuddy.ai"
        )
    }
}

class ProxyConfigStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    fun load(): ProxyConfig {
        var adminPass = prefs.getString(KEY_ADMIN_PASSWORD, "").orEmpty()
        if (adminPass.isBlank()) {
            adminPass = generateSecureToken(16)
            prefs.edit().putString(KEY_ADMIN_PASSWORD, adminPass).apply()
        }
        val modeName = prefs.getString(KEY_THEME_MODE, ThemeMode.SYSTEM.name)
        val themeMode = runCatching { ThemeMode.valueOf(modeName ?: ThemeMode.SYSTEM.name) }
            .getOrDefault(ThemeMode.SYSTEM)

        val rawProbe = prefs.getString(KEY_PROBE_PATH, "/v3/config") ?: "/v3/config"
        val effectiveProbe = if (rawProbe == "/v2/models") "/v3/config" else rawProbe
        val rawUa = prefs.getString(KEY_USER_AGENT, ProxyConfig.DEFAULT_USER_AGENT)
            ?: ProxyConfig.DEFAULT_USER_AGENT
        val effectiveUa = if (rawUa == ProxyConfig.LEGACY_USER_AGENT || rawUa.isBlank()) {
            ProxyConfig.DEFAULT_USER_AGENT
        } else {
            rawUa
        }

        return ProxyConfig(
            bindHost = prefs.getString(KEY_BIND_HOST, "127.0.0.1") ?: "127.0.0.1",
            port = prefs.getInt(KEY_PORT, 8321).coerceIn(1024, 65535),
            upstreamBaseUrl = prefs.getString(KEY_UPSTREAM, "https://copilot.tencent.com")
                ?: "https://copilot.tencent.com",
            rewriteV1ToV2 = prefs.getBoolean(KEY_REWRITE_V1_V2, true),
            healthProbePath = effectiveProbe,
            proxyApiKey = prefs.getString(KEY_PROXY_API_KEY, "").orEmpty(),
            requireProxyApiKey = prefs.getBoolean(KEY_REQUIRE_PROXY_KEY, false),
            adminPassword = adminPass,
            evictOnUnauthorized = prefs.getBoolean(KEY_EVICT_401, true),
            maxConsecutiveFailures = prefs.getInt(KEY_MAX_FAILURES, 3).coerceIn(1, 10),
            rateLimitCooldownSeconds = prefs.getInt(KEY_COOLDOWN_SEC, 60).coerceIn(10, 3600),
            maxRetryAttempts = prefs.getInt(KEY_MAX_RETRIES, 3).coerceIn(1, 8),
            requestTimeoutSeconds = prefs.getInt(KEY_TIMEOUT_SEC, 120).coerceIn(15, 300),
            customUserAgent = effectiveUa,
            defaultDomain = prefs.getString(KEY_DEFAULT_DOMAIN, "").orEmpty(),
            themeMode = themeMode
        )
    }

    fun save(config: ProxyConfig) {
        val safeAdminPass = config.adminPassword.trim().ifBlank { generateSecureToken(16) }
        prefs.edit()
            .putString(KEY_BIND_HOST, if (config.bindHost == "0.0.0.0") "0.0.0.0" else "127.0.0.1")
            .putInt(KEY_PORT, config.port.coerceIn(1024, 65535))
            .putString(KEY_UPSTREAM, config.upstreamBaseUrl.trim().trimEnd('/'))
            .putBoolean(KEY_REWRITE_V1_V2, config.rewriteV1ToV2)
            .putString(KEY_PROBE_PATH, config.healthProbePath.trim().ifBlank { "/v3/config" })
            .putString(KEY_PROXY_API_KEY, config.proxyApiKey.trim())
            .putBoolean(KEY_REQUIRE_PROXY_KEY, config.requireProxyApiKey)
            .putString(KEY_ADMIN_PASSWORD, safeAdminPass)
            .putBoolean(KEY_EVICT_401, config.evictOnUnauthorized)
            .putInt(KEY_MAX_FAILURES, config.maxConsecutiveFailures.coerceIn(1, 10))
            .putInt(KEY_COOLDOWN_SEC, config.rateLimitCooldownSeconds.coerceIn(10, 3600))
            .putInt(KEY_MAX_RETRIES, config.maxRetryAttempts.coerceIn(1, 8))
            .putInt(KEY_TIMEOUT_SEC, config.requestTimeoutSeconds.coerceIn(15, 300))
            .putString(KEY_USER_AGENT, config.customUserAgent.trim())
            .putString(KEY_DEFAULT_DOMAIN, config.defaultDomain.trim())
            .putString(KEY_THEME_MODE, config.themeMode.name)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "workbuddy_proxy_config"
        private const val KEY_BIND_HOST = "bind_host"
        private const val KEY_PORT = "port"
        private const val KEY_UPSTREAM = "upstream_url"
        private const val KEY_REWRITE_V1_V2 = "rewrite_v1_v2"
        private const val KEY_PROBE_PATH = "probe_path"
        private const val KEY_PROXY_API_KEY = "proxy_api_key"
        private const val KEY_REQUIRE_PROXY_KEY = "require_proxy_key"
        private const val KEY_ADMIN_PASSWORD = "admin_password"
        private const val KEY_EVICT_401 = "evict_401"
        private const val KEY_MAX_FAILURES = "max_failures"
        private const val KEY_COOLDOWN_SEC = "cooldown_sec"
        private const val KEY_MAX_RETRIES = "max_retries"
        private const val KEY_TIMEOUT_SEC = "timeout_sec"
        private const val KEY_USER_AGENT = "user_agent"
        private const val KEY_DEFAULT_DOMAIN = "default_domain"
        private const val KEY_THEME_MODE = "theme_mode"

        private val secureRandom = SecureRandom()
        private const val CHARSET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789"

        fun generateSecureToken(length: Int = 20): String {
            return buildString(length) {
                repeat(length) {
                    append(CHARSET[secureRandom.nextInt(CHARSET.length)])
                }
            }
        }
    }
}
