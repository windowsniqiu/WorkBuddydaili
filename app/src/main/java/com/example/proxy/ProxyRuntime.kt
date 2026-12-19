package com.example.proxy

import android.content.Context
import com.example.data.AppDatabase
import com.example.data.ProxyConfig
import com.example.data.ProxyConfigStore
import com.example.data.TokenRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Process-scoped dependency holder shared safely between ProxyForegroundService and MainViewModel.
 */
object ProxyRuntime {
    @Volatile
    private var initialized = false

    lateinit var configStore: ProxyConfigStore
        private set
    lateinit var repository: TokenRepository
        private set
    lateinit var poolManager: TokenPoolManager
        private set
    lateinit var upstreamClient: UpstreamClient
        private set
    lateinit var authClient: WorkBuddyAuthClient
        private set
    lateinit var server: LocalProxyServer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _config = MutableStateFlow(ProxyConfig())
    val config: StateFlow<ProxyConfig> = _config.asStateFlow()

    private val _isServerRunning = MutableStateFlow(false)
    val isServerRunning: StateFlow<Boolean> = _isServerRunning.asStateFlow()

    private val _lastServerError = MutableStateFlow<String?>(null)
    val lastServerError: StateFlow<String?> = _lastServerError.asStateFlow()

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appCtx = context.applicationContext
            configStore = ProxyConfigStore(appCtx)
            val loaded = configStore.load()
            _config.value = loaded

            val db = AppDatabase.getInstance(appCtx)
            repository = TokenRepository(db.proxyDao())
            poolManager = TokenPoolManager(repository)
            upstreamClient = UpstreamClient()
            authClient = WorkBuddyAuthClient()
            server = LocalProxyServer(
                poolManager = poolManager,
                upstreamClient = upstreamClient,
                configProvider = { _config.value }
            )
            initialized = true
            appScope.launch {
                poolManager.reloadFromRepository()
            }
        }
    }

    fun updateConfig(newConfig: ProxyConfig) {
        configStore.save(newConfig)
        _config.value = configStore.load()
    }

    fun startServerInternal(): Result<Unit> {
        val cfg = _config.value
        val urlErr = upstreamClient.validateUpstreamUrl(cfg.normalizedUpstream, cfg.port)
        if (urlErr != null) {
            _lastServerError.value = urlErr
            return Result.failure(IllegalArgumentException(urlErr))
        }
        val res = server.start(cfg)
        if (res.isSuccess) {
            _isServerRunning.value = true
            _lastServerError.value = null
        } else {
            _isServerRunning.value = false
            _lastServerError.value = res.exceptionOrNull()?.message ?: "端口绑定失败"
        }
        return res
    }

    fun stopServerInternal() {
        server.stop()
        _isServerRunning.value = false
        _lastServerError.value = null
    }
}
