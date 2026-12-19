package com.example.proxy

import com.example.data.ParsedToken
import com.example.data.TokenParser
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

data class BrowserLoginSession(
    val state: String,
    val authUrl: String,
    val baseUrl: String,
    val platform: String = "CLI",
    val startedAtMs: Long = System.currentTimeMillis()
)

sealed class BrowserLoginPollResult {
    data object Pending : BrowserLoginPollResult()
    data class Success(val rawJson: String, val token: ParsedToken) : BrowserLoginPollResult()
    data class Failed(val message: String) : BrowserLoginPollResult()
}

class WorkBuddyAuthClient {

    private val moshi = Moshi.Builder().build()
    private val mapType = Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java)
    private val mapAdapter = moshi.adapter<Map<String, Any?>>(mapType)

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun startLogin(
        baseUrl: String,
        platform: String = "CLI",
        userAgent: String = "WorkBuddy/1.0 ProxyGateway"
    ): Result<BrowserLoginSession> = withContext(Dispatchers.IO) {
        try {
            val cleanBase = baseUrl.trim().trimEnd('/')
            val parsedBase = cleanBase.toHttpUrlOrNull()
                ?: return@withContext Result.failure(IllegalArgumentException("站点地址无效"))
            if (parsedBase.scheme != "https" && parsedBase.host != "127.0.0.1" && parsedBase.host != "localhost") {
                return@withContext Result.failure(IllegalArgumentException("登录地址必须使用 https:// 协议"))
            }

            val encodedPlatform = URLEncoder.encode(platform.ifBlank { "CLI" }, Charsets.UTF_8.name())
            val url = "$cleanBase/v2/plugin/auth/state?platform=$encodedPlatform"
            val domainHost = parsedBase.host
            val isIntl = domainHost.contains("workbuddy.ai") || domainHost.contains("codebuddy.ai")
            val effectiveUa = if (userAgent.isBlank() || userAgent == com.example.data.ProxyConfig.LEGACY_USER_AGENT) {
                if (isIntl) com.example.data.ProxyConfig.DEFAULT_INTL_USER_AGENT else com.example.data.ProxyConfig.DEFAULT_USER_AGENT
            } else userAgent
            val req = Request.Builder()
                .url(url)
                .post("{}".toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("Accept", "application/json")
                .header("User-Agent", effectiveUa)
                .header("X-Product", "SaaS")
                .header("X-Requested-With", "XMLHttpRequest")
                .header("X-Request-ID", java.util.UUID.randomUUID().toString())
                .header("X-Domain", domainHost)
                .header("X-IDE-Type", if (isIntl) "WorkBuddy" else "CLI")
                .header("X-IDE-Name", "WorkBuddy")
                .header("X-IDE-Version", com.example.data.ProxyConfig.CLIENT_VERSION)
                .build()

            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(
                        IllegalStateException("创建登录会话失败 (HTTP ${resp.code})")
                    )
                }
                val parsed = parseStateResponse(body, cleanBase, platform)
                    ?: return@withContext Result.failure(
                        IllegalStateException("上游未返回有效的 state 或 authUrl")
                    )
                Result.success(parsed)
            }
        } catch (e: Exception) {
            Result.failure(IllegalStateException("网络请求失败：${e.javaClass.simpleName}"))
        }
    }

    suspend fun pollToken(
        session: BrowserLoginSession,
        userAgent: String = "WorkBuddy/1.0 ProxyGateway",
        customLabel: String = ""
    ): BrowserLoginPollResult = withContext(Dispatchers.IO) {
        try {
            val encodedState = URLEncoder.encode(session.state, Charsets.UTF_8.name())
            val url = "${session.baseUrl}/v2/plugin/auth/token?state=$encodedState"
            val domainHost = session.baseUrl.toHttpUrlOrNull()?.host ?: ""
            val isIntl = domainHost.contains("workbuddy.ai") || domainHost.contains("codebuddy.ai")
            val effectiveUa = if (userAgent.isBlank() || userAgent == com.example.data.ProxyConfig.LEGACY_USER_AGENT) {
                if (isIntl) com.example.data.ProxyConfig.DEFAULT_INTL_USER_AGENT else com.example.data.ProxyConfig.DEFAULT_USER_AGENT
            } else userAgent
            val req = Request.Builder()
                .url(url)
                .get()
                .header("Accept", "application/json")
                .header("User-Agent", effectiveUa)
                .header("X-Product", "SaaS")
                .header("X-Requested-With", "XMLHttpRequest")
                .header("X-Request-ID", java.util.UUID.randomUUID().toString())
                .apply { if (domainHost.isNotBlank()) header("X-Domain", domainHost) }
                .header("X-IDE-Type", if (isIntl) "WorkBuddy" else "CLI")
                .header("X-IDE-Name", "WorkBuddy")
                .header("X-IDE-Version", com.example.data.ProxyConfig.CLIENT_VERSION)
                .build()

            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (resp.code == 202 || resp.code == 404 || resp.code == 425) {
                    return@withContext BrowserLoginPollResult.Pending
                }
                if (resp.code == 429) {
                    return@withContext BrowserLoginPollResult.Pending
                }
                if (resp.code !in 200..299 && resp.code != 400) {
                    return@withContext BrowserLoginPollResult.Failed("轮询异常 (HTTP ${resp.code})")
                }
                parseTokenPollResponse(body, session.baseUrl, customLabel)
            }
        } catch (e: Exception) {
            // Transient network glitch during polling — keep waiting gracefully
            BrowserLoginPollResult.Pending
        }
    }

    fun parseStateResponse(jsonBody: String, baseUrl: String, platform: String = "CLI"): BrowserLoginSession? {
        val root = try {
            mapAdapter.fromJson(jsonBody.trim())
        } catch (_: Exception) {
            null
        } ?: return null

        val dataMap = (root["data"] as? Map<*, *>)?.let { raw ->
            raw.entries.associate { (k, v) -> k.toString() to v }
        }
        val state = (dataMap?.get("state") ?: root["state"])?.toString()?.trim().orEmpty()
        val rawAuthUrl = (dataMap?.get("authUrl")
            ?: dataMap?.get("auth_url")
            ?: dataMap?.get("url")
            ?: root["authUrl"]
            ?: root["auth_url"]
            ?: root["url"])?.toString()?.trim().orEmpty()

        val safeUrl = validateAuthUrl(rawAuthUrl, baseUrl) ?: return null
        if (state.isBlank()) return null

        return BrowserLoginSession(
            state = state,
            authUrl = safeUrl,
            baseUrl = baseUrl.trimEnd('/'),
            platform = platform
        )
    }

    fun parseTokenPollResponse(
        jsonBody: String,
        baseUrl: String,
        customLabel: String = ""
    ): BrowserLoginPollResult {
        if (jsonBody.isBlank()) return BrowserLoginPollResult.Pending
        val root = try {
            mapAdapter.fromJson(jsonBody.trim())
        } catch (_: Exception) {
            return BrowserLoginPollResult.Pending
        } ?: return BrowserLoginPollResult.Pending

        val codeNum = when (val c = root["code"]) {
            is Number -> c.toInt()
            is String -> c.toIntOrNull()
            else -> null
        }
        val msg = (root["message"] ?: root["msg"] ?: root["error"] ?: "").toString()

        // CodeBuddy/WorkBuddy pending code (e.g., 11217) or pending messages
        if (codeNum == 11217 || msg.contains("pending", ignoreCase = true) || msg.contains("waiting", ignoreCase = true)) {
            return BrowserLoginPollResult.Pending
        }

        val parsedResult = TokenParser.parse(jsonBody, "browser_login.json")
        val firstToken = parsedResult.tokens.firstOrNull()
        if (firstToken != null) {
            val enriched = firstToken.copy(
                label = customLabel.trim().ifBlank { firstToken.label },
                domain = firstToken.domain?.takeIf { it.isNotBlank() } ?: baseUrl.trimEnd('/'),
                sourceFile = "browser_login"
            )
            return BrowserLoginPollResult.Success(jsonBody, enriched)
        }

        // Some backends return code != 0 while still waiting for authorization
        if (codeNum != null && codeNum != 0 && codeNum != 200) {
            return if (msg.contains("expire", ignoreCase = true) || msg.contains("cancel", ignoreCase = true) || msg.contains("denied", ignoreCase = true)) {
                BrowserLoginPollResult.Failed("登录已失效或被取消：$msg")
            } else {
                BrowserLoginPollResult.Pending
            }
        }

        return BrowserLoginPollResult.Pending
    }

    private fun validateAuthUrl(rawAuthUrl: String, baseUrl: String): String? {
        if (rawAuthUrl.isBlank()) return null
        val candidate = if (rawAuthUrl.startsWith("/")) {
            "${baseUrl.trimEnd('/')}$rawAuthUrl"
        } else {
            rawAuthUrl
        }
        val parsed = candidate.toHttpUrlOrNull() ?: return null
        val host = parsed.host.lowercase()
        if (parsed.scheme == "https") return candidate
        if (parsed.scheme == "http" && (host == "127.0.0.1" || host == "localhost")) return candidate
        return null
    }
}
