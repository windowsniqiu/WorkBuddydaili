package com.example.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.LogLevel
import com.example.data.ProxyConfig
import com.example.data.ProxyConfigStore
import com.example.data.ProxyLogEntity
import com.example.data.TokenEntity
import com.example.data.TokenParseResult
import com.example.data.TokenParser
import com.example.proxy.BrowserLoginPollResult
import com.example.proxy.NetworkUtils
import com.example.proxy.PoolStatsSnapshot
import com.example.proxy.ProxyRuntime
import com.example.service.ProxyForegroundService
import com.example.ui.components.BrowserLoginUiState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainViewModel(application: Application) : AndroidViewModel(application) {

    init {
        ProxyRuntime.ensureInitialized(application)
    }

    val config: StateFlow<ProxyConfig> = ProxyRuntime.config
    val isServerRunning: StateFlow<Boolean> = ProxyRuntime.isServerRunning
    val lastServerError: StateFlow<String?> = ProxyRuntime.lastServerError
    val stats: StateFlow<PoolStatsSnapshot> = ProxyRuntime.poolManager.stats
    val balances: StateFlow<Map<Long, com.example.proxy.TokenBalanceInfo>> = ProxyRuntime.poolManager.balances

    val tokens: StateFlow<List<TokenEntity>> = ProxyRuntime.repository.tokensFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val logs: StateFlow<List<ProxyLogEntity>> = ProxyRuntime.repository.recentLogsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _lanIp = MutableStateFlow<String?>(null)
    val lanIp: StateFlow<String?> = _lanIp.asStateFlow()

    private val _isProbing = MutableStateFlow(false)
    val isProbing: StateFlow<Boolean> = _isProbing.asStateFlow()

    private val _isRefreshingBalance = MutableStateFlow(false)
    val isRefreshingBalance: StateFlow<Boolean> = _isRefreshingBalance.asStateFlow()

    private val _isTestingChat = MutableStateFlow(false)
    val isTestingChat: StateFlow<Boolean> = _isTestingChat.asStateFlow()

    private val _lastTestChatOutcome = MutableStateFlow<com.example.proxy.TestChatOutcome?>(null)
    val lastTestChatOutcome: StateFlow<com.example.proxy.TestChatOutcome?> = _lastTestChatOutcome.asStateFlow()

    private val _isImporting = MutableStateFlow(false)
    val isImporting: StateFlow<Boolean> = _isImporting.asStateFlow()

    private val _uiMessages = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val uiMessages: SharedFlow<String> = _uiMessages.asSharedFlow()

    private val _browserLoginState = MutableStateFlow<BrowserLoginUiState>(BrowserLoginUiState.Idle)
    val browserLoginState: StateFlow<BrowserLoginUiState> = _browserLoginState.asStateFlow()

    private var browserLoginJob: Job? = null

    init {
        viewModelScope.launch {
            while (isActive) {
                ProxyRuntime.poolManager.publishStats()
                _lanIp.value = withContext(Dispatchers.IO) { NetworkUtils.getLocalLanIpv4() }
                delay(2_000L)
            }
        }
    }

    fun toggleServer(context: Context) {
        if (isServerRunning.value) {
            ProxyForegroundService.stop(context)
            emitMessage("正在停止代理服务...")
        } else {
            val cfg = config.value
            val validation = ProxyRuntime.upstreamClient.validateUpstreamUrl(cfg.normalizedUpstream, cfg.port)
            if (validation != null) {
                emitMessage("无法启动：$validation")
                return
            }
            ProxyForegroundService.start(context)
            emitMessage("代理服务启动中（端口 ${cfg.port}）")
        }
    }

    fun saveConfig(newConfig: ProxyConfig, restartIfRunning: Boolean = false, context: Context? = null) {
        val validation = ProxyRuntime.upstreamClient.validateUpstreamUrl(newConfig.normalizedUpstream, newConfig.port)
        if (validation != null) {
            emitMessage("配置未保存：$validation")
            return
        }
        ProxyRuntime.updateConfig(newConfig)
        if (restartIfRunning && isServerRunning.value && context != null) {
            ProxyForegroundService.stop(context)
            viewModelScope.launch {
                delay(450L)
                ProxyForegroundService.start(context)
            }
            emitMessage("配置已保存并正在重启代理服务")
        } else {
            emitMessage("配置已保存")
        }
    }

    fun regenerateAdminPassword() {
        val next = config.value.copy(adminPassword = ProxyConfigStore.generateSecureToken(16))
        ProxyRuntime.updateConfig(next)
        emitMessage("已重新生成 Web 后台管理密码")
    }

    fun regenerateProxyApiKey() {
        val next = config.value.copy(proxyApiKey = "wb-" + ProxyConfigStore.generateSecureToken(24))
        ProxyRuntime.updateConfig(next)
        emitMessage("已生成新的 Proxy API Key")
    }

    fun setThemeMode(mode: com.example.data.ThemeMode) {
        ProxyRuntime.updateConfig(config.value.copy(themeMode = mode))
    }

    fun cycleThemeMode() {
        val modes = com.example.data.ThemeMode.entries
        val next = modes[(modes.indexOf(config.value.themeMode) + 1) % modes.size]
        setThemeMode(next)
        emitMessage("外观：${next.labelZh}")
    }

    fun importFiles(context: Context, uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            _isImporting.value = true
            var added = 0
            var updated = 0
            var skipped = 0
            var dup = 0
            try {
                for (uri in uris) {
                    val fileName = resolveDisplayName(context, uri)
                    val content = withContext(Dispatchers.IO) {
                        context.contentResolver.openInputStream(uri)?.use { stream ->
                            val bytes = stream.readBytes()
                            if (bytes.size > 5 * 1024 * 1024) {
                                error("文件超过 5MB 上限")
                            }
                            bytes.toString(Charsets.UTF_8)
                        }.orEmpty()
                    }
                    if (content.isNotBlank()) {
                        val parsed = TokenParser.parse(content, fileName)
                        val summary = ProxyRuntime.poolManager.importParsedTokens(parsed)
                        added += summary.addedCount
                        updated += summary.updatedCount
                        skipped += summary.skippedCount
                        dup += summary.duplicateCount
                    }
                }
                emitMessage("导入完成：新增 $added，更新 $updated，跳过 $skipped，批内重复 $dup")
            } catch (e: Exception) {
                emitMessage("导入失败：${e.message ?: "无法读取文件"}")
            } finally {
                _isImporting.value = false
            }
        }
    }

    fun importPastedText(rawText: String, sourceLabel: String = "manual_paste.txt") {
        if (rawText.isBlank()) {
            emitMessage("请输入或粘贴 access_token 内容")
            return
        }
        viewModelScope.launch {
            _isImporting.value = true
            try {
                val parsed = withContext(Dispatchers.Default) {
                    TokenParser.parse(rawText, sourceLabel)
                }
                if (parsed.tokens.isEmpty()) {
                    emitMessage("未识别出有效的 access_token（已跳过 ${parsed.skippedLines} 行）")
                } else {
                    val summary = ProxyRuntime.poolManager.importParsedTokens(parsed)
                    emitMessage("解析完成：新增 ${summary.addedCount}，更新 ${summary.updatedCount}，跳过 ${summary.skippedCount}")
                }
            } finally {
                _isImporting.value = false
            }
        }
    }

    fun toggleTokenEnabled(tokenId: Long, enabled: Boolean) {
        viewModelScope.launch {
            ProxyRuntime.poolManager.setTokenEnabled(tokenId, enabled)
        }
    }

    fun resetToken(tokenId: Long) {
        viewModelScope.launch {
            ProxyRuntime.poolManager.resetToken(tokenId)
            emitMessage("已恢复该 Token 至轮询池")
        }
    }

    fun deleteToken(tokenId: Long) {
        viewModelScope.launch {
            ProxyRuntime.poolManager.deleteToken(tokenId)
            emitMessage("已删除 Token")
        }
    }

    fun probeSingleToken(tokenId: Long) {
        viewModelScope.launch {
            _isProbing.value = true
            try {
                val res = ProxyRuntime.poolManager.probeToken(
                    tokenId = tokenId,
                    config = config.value,
                    upstreamClient = ProxyRuntime.upstreamClient
                )
                emitMessage("[${res.label}] ${res.message} (${res.latencyMs}ms)")
            } finally {
                _isProbing.value = false
            }
        }
    }

    fun probeAllTokens() {
        viewModelScope.launch {
            _isProbing.value = true
            try {
                val results = ProxyRuntime.poolManager.probeAllTokens(
                    config = config.value,
                    upstreamClient = ProxyRuntime.upstreamClient
                )
                val ok = results.count { it.ok }
                emitMessage("批量检测完成：可用 $ok / 异常 ${results.size - ok}")
            } finally {
                _isProbing.value = false
            }
        }
    }

    fun runTestChat(model: String = "auto") {
        viewModelScope.launch {
            _isTestingChat.value = true
            try {
                val token = ProxyRuntime.poolManager.selectNextToken()
                if (token == null) {
                    val outcome = com.example.proxy.TestChatOutcome(
                        ok = false,
                        statusCode = 0,
                        latencyMs = 0L,
                        model = model,
                        endpoint = config.value.normalizedUpstream,
                        message = "Token 池为空或无活跃 Token"
                    )
                    _lastTestChatOutcome.value = outcome
                    emitMessage(outcome.message)
                    return@launch
                }
                val res = ProxyRuntime.upstreamClient.runTestChat(token, config.value, model)
                _lastTestChatOutcome.value = res
                ProxyRuntime.poolManager.emitLog(
                    ProxyLogEntity(
                        level = if (res.ok) LogLevel.INFO else LogLevel.WARN,
                        category = "TEST",
                        method = "POST",
                        path = res.endpoint,
                        statusCode = res.statusCode,
                        latencyMs = res.latencyMs,
                        tokenLabel = token.label,
                        message = if (res.ok) "对话测试成功 (${res.model}) · ${res.message}" else "对话测试失败 (${res.model}) · ${res.message}"
                    )
                )
                emitMessage(if (res.ok) "测试成功 (${res.latencyMs}ms)" else "测试失败：${res.message.take(80)}")
            } finally {
                _isTestingChat.value = false
            }
        }
    }

    fun refreshSingleBalance(tokenId: Long) {
        viewModelScope.launch {
            _isRefreshingBalance.value = true
            try {
                val info = ProxyRuntime.poolManager.refreshTokenBalance(
                    tokenId = tokenId,
                    config = config.value,
                    upstreamClient = ProxyRuntime.upstreamClient
                )
                val label = tokens.value.firstOrNull { it.id == tokenId }?.label ?: "账号"
                if (info.ok) {
                    emitMessage("[$label] 余额：${info.formattedSummary()}")
                } else {
                    emitMessage("[$label] 余额查询失败：${info.errorMessage ?: "未知错误"}")
                }
            } finally {
                _isRefreshingBalance.value = false
            }
        }
    }

    fun refreshAllBalances() {
        viewModelScope.launch {
            _isRefreshingBalance.value = true
            try {
                val results = ProxyRuntime.poolManager.refreshAllBalances(
                    config = config.value,
                    upstreamClient = ProxyRuntime.upstreamClient
                )
                val ok = results.values.count { it.ok }
                val totalRemain = results.values.filter { it.ok }.sumOf { it.totalRemain }
                if (results.isEmpty()) {
                    emitMessage("暂无已启用的 Token")
                } else if (ok > 0) {
                    emitMessage("余额刷新完成：${com.example.proxy.UpstreamClient.formatCredits(totalRemain)}（$ok/${results.size} 成功）")
                } else {
                    emitMessage("余额查询失败（0/${results.size}），请查看日志详情")
                }
            } finally {
                _isRefreshingBalance.value = false
            }
        }
    }

    fun resetAllRecoverable() {
        viewModelScope.launch {
            val count = ProxyRuntime.poolManager.resetAllRecoverable()
            emitMessage("已一键恢复 $count 个异常/冷却 Token")
        }
    }

    fun deleteInvalidAndExpired() {
        viewModelScope.launch {
            val count = ProxyRuntime.poolManager.deleteInvalidAndExpired()
            emitMessage("已清理 $count 个过期/失效 Token")
        }
    }

    fun clearLogs() {
        viewModelScope.launch {
            ProxyRuntime.poolManager.clearLogs()
            emitMessage("已清空运行日志")
        }
    }

    fun startBrowserLogin(
        baseUrl: String,
        customLabel: String,
        onOpenBrowserUrl: (String) -> Unit
    ) {
        browserLoginJob?.cancel()
        browserLoginJob = viewModelScope.launch {
            _browserLoginState.value = BrowserLoginUiState.Starting
            val sessionResult = ProxyRuntime.authClient.startLogin(
                baseUrl = baseUrl,
                platform = "CLI",
                userAgent = config.value.customUserAgent
            )
            val session = sessionResult.getOrNull()
            if (session == null) {
                val errMsg = sessionResult.exceptionOrNull()?.message ?: "创建登录会话失败"
                _browserLoginState.value = BrowserLoginUiState.Failed(errMsg)
                return@launch
            }

            onOpenBrowserUrl(session.authUrl)
            val totalWaitSeconds = 180
            val deadlineMs = System.currentTimeMillis() + totalWaitSeconds * 1000L

            while (isActive) {
                val leftSec = ((deadlineMs - System.currentTimeMillis()) / 1000L).toInt().coerceAtLeast(0)
                if (leftSec <= 0) {
                    _browserLoginState.value = BrowserLoginUiState.Failed("等待登录超时（180 秒），请重试")
                    return@launch
                }
                _browserLoginState.value = BrowserLoginUiState.Waiting(
                    authUrl = session.authUrl,
                    baseUrl = session.baseUrl,
                    remainingSeconds = leftSec
                )

                when (val poll = ProxyRuntime.authClient.pollToken(
                    session = session,
                    userAgent = config.value.customUserAgent,
                    customLabel = customLabel
                )) {
                    is BrowserLoginPollResult.Pending -> delay(2_000L)
                    is BrowserLoginPollResult.Failed -> {
                        _browserLoginState.value = BrowserLoginUiState.Failed(poll.message)
                        return@launch
                    }
                    is BrowserLoginPollResult.Success -> {
                        val parsed = TokenParseResult(
                            tokens = listOf(poll.token),
                            skippedLines = 0,
                            duplicateInBatch = 0,
                            formatDetected = "browser_login"
                        )
                        ProxyRuntime.poolManager.importParsedTokens(parsed)
                        val masked = TokenParser.maskToken(poll.token.accessToken)
                        ProxyRuntime.poolManager.emitLog(
                            ProxyLogEntity(
                                level = LogLevel.INFO,
                                category = "TOKEN",
                                tokenLabel = poll.token.label,
                                message = "浏览器登录成功并已自动导入号池 ($masked)"
                            )
                        )
                        _browserLoginState.value = BrowserLoginUiState.Success(
                            accountLabel = poll.token.label,
                            maskedToken = masked
                        )
                        emitMessage("浏览器登录成功：${poll.token.label}")
                        refreshAllBalances()
                        return@launch
                    }
                }
            }
        }
    }

    fun cancelBrowserLogin() {
        browserLoginJob?.cancel()
        browserLoginJob = null
        _browserLoginState.value = BrowserLoginUiState.Idle
    }

    override fun onCleared() {
        browserLoginJob?.cancel()
        super.onCleared()
    }

    fun emitMessage(msg: String) {
        _uiMessages.tryEmit(msg)
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        cursor.getString(0)?.takeIf { it.isNotBlank() }
                    } else {
                        null
                    }
                } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "imported_token.txt"
        } catch (_: Exception) {
            "imported_token.txt"
        }
    }
}
