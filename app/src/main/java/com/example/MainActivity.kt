package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.data.ThemeMode
import com.example.proxy.ProxyRuntime
import com.example.ui.MainViewModel
import com.example.ui.components.AutoFitText
import com.example.ui.components.BrowserLoginDialog
import com.example.ui.components.PasteImportDialog
import com.example.ui.screens.ConsoleScreen
import com.example.ui.screens.LogsScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.TokensScreen
import com.example.ui.theme.WorkBuddyProxyTheme

private enum class AppTab(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    CONSOLE("console", R.string.nav_console, Icons.Rounded.Dashboard, Icons.Outlined.Dashboard),
    TOKENS("tokens", R.string.nav_tokens, Icons.Rounded.Key, Icons.Outlined.Key),
    LOGS("logs", R.string.nav_logs, Icons.Rounded.Terminal, Icons.Outlined.Terminal),
    SETTINGS("settings", R.string.nav_settings, Icons.Rounded.Settings, Icons.Outlined.Settings)
}

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ProxyRuntime.ensureInitialized(this)
        enableEdgeToEdge()

        setContent {
            val config by viewModel.config.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val isDark = when (config.themeMode) {
                ThemeMode.SYSTEM -> systemDark
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }

            // Keep system status bar & navigation bar icons readable in both light and dark modes
            LaunchedEffect(isDark) {
                val barStyle = if (isDark) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
            }

            WorkBuddyProxyTheme(darkTheme = isDark) {
                WorkBuddyProxyApp(viewModel = viewModel)
            }
        }
    }
}

@Composable
private fun WorkBuddyProxyApp(viewModel: MainViewModel) {
    val context = LocalContext.current
    val config by viewModel.config.collectAsStateWithLifecycle()
    val isRunning by viewModel.isServerRunning.collectAsStateWithLifecycle()
    val lastError by viewModel.lastServerError.collectAsStateWithLifecycle()
    val stats by viewModel.stats.collectAsStateWithLifecycle()
    val tokens by viewModel.tokens.collectAsStateWithLifecycle()
    val balances by viewModel.balances.collectAsStateWithLifecycle()
    val logs by viewModel.logs.collectAsStateWithLifecycle()
    val lanIp by viewModel.lanIp.collectAsStateWithLifecycle()
    val isProbing by viewModel.isProbing.collectAsStateWithLifecycle()
    val isRefreshingBalance by viewModel.isRefreshingBalance.collectAsStateWithLifecycle()
    val isTestingChat by viewModel.isTestingChat.collectAsStateWithLifecycle()
    val lastTestChatOutcome by viewModel.lastTestChatOutcome.collectAsStateWithLifecycle()
    val isImporting by viewModel.isImporting.collectAsStateWithLifecycle()
    val browserLoginState by viewModel.browserLoginState.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(AppTab.CONSOLE) }
    var showPasteDialog by remember { mutableStateOf(false) }
    var showBrowserLoginDialog by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.uiMessages.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            viewModel.importFiles(context, uris)
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        viewModel.toggleServer(context)
    }

    val handleToggleServer = {
        if (!isRunning && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (granted) {
                viewModel.toggleServer(context)
            } else {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            viewModel.toggleServer(context)
        }
    }

    val handleOpenWebAdmin: () -> Unit = {
        val host = if (config.bindHost == "0.0.0.0" && !lanIp.isNullOrBlank()) lanIp else "127.0.0.1"
        val url = "http://$host:${config.port}/admin"
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            context.startActivity(intent)
        }.onFailure {
            viewModel.emitMessage("无法打开浏览器，请手动访问：$url")
        }
    }

    val handleImportFile = {
        filePickerLauncher.launch(arrayOf("*/*"))
    }

    val openExternalUrl: (String) -> Unit = { url ->
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            context.startActivity(intent)
        }.onFailure {
            viewModel.emitMessage("无法打开浏览器，请复制链接手动打开")
        }
    }

    val handleOpenBrowserLogin = {
        viewModel.cancelBrowserLogin()
        showBrowserLoginDialog = true
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        AppTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = {
                                    AutoFitText(
                                        text = stringResource(tab.labelRes),
                                        style = MaterialTheme.typography.labelMedium,
                                        maxFontSize = 12.sp,
                                        minFontSize = 9.5.sp
                                    )
                                },
                                modifier = Modifier.testTag("nav_${tab.route}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail(containerColor = MaterialTheme.colorScheme.surface) {
                        AppTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = stringResource(tab.labelRes)
                                    )
                                },
                                label = {
                                    AutoFitText(
                                        text = stringResource(tab.labelRes),
                                        style = MaterialTheme.typography.labelMedium,
                                        maxFontSize = 12.sp,
                                        minFontSize = 9.5.sp
                                    )
                                },
                                modifier = Modifier.testTag("rail_${tab.route}")
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                    when (currentTab) {
                        AppTab.CONSOLE -> ConsoleScreen(
                            config = config,
                            stats = stats,
                            isRunning = isRunning,
                            lastError = lastError,
                            lanIp = lanIp,
                            isRefreshingBalance = isRefreshingBalance,
                            isTestingChat = isTestingChat,
                            lastTestChatOutcome = lastTestChatOutcome,
                            onToggleServer = handleToggleServer,
                            onCycleTheme = { viewModel.cycleThemeMode() },
                            onImportFile = handleImportFile,
                            onBrowserLogin = handleOpenBrowserLogin,
                            onOpenWebAdmin = handleOpenWebAdmin,
                            onRefreshAllBalances = { viewModel.refreshAllBalances() },
                            onRunTestChat = { viewModel.runTestChat() },
                            onCopied = { viewModel.emitMessage(it) }
                        )
                        AppTab.TOKENS -> TokensScreen(
                            tokens = tokens,
                            stats = stats,
                            balances = balances,
                            isProbing = isProbing,
                            isImporting = isImporting,
                            isRefreshingBalance = isRefreshingBalance,
                            onImportFile = handleImportFile,
                            onOpenPasteDialog = { showPasteDialog = true },
                            onBrowserLogin = handleOpenBrowserLogin,
                            onRefreshAllBalances = { viewModel.refreshAllBalances() },
                            onProbeAll = { viewModel.probeAllTokens() },
                            onResetAll = { viewModel.resetAllRecoverable() },
                            onClearInvalid = { viewModel.deleteInvalidAndExpired() },
                            onToggleEnabled = { id, en -> viewModel.toggleTokenEnabled(id, en) },
                            onRefreshSingleBalance = { id -> viewModel.refreshSingleBalance(id) },
                            onProbeSingle = { id -> viewModel.probeSingleToken(id) },
                            onResetSingle = { id -> viewModel.resetToken(id) },
                            onDeleteSingle = { id -> viewModel.deleteToken(id) }
                        )
                        AppTab.LOGS -> LogsScreen(
                            logs = logs,
                            onClearLogs = { viewModel.clearLogs() }
                        )
                        AppTab.SETTINGS -> SettingsScreen(
                            config = config,
                            isServerRunning = isRunning,
                            lanIp = lanIp,
                            onSetThemeMode = { viewModel.setThemeMode(it) },
                            onSaveConfig = { newCfg, restart ->
                                viewModel.saveConfig(newCfg, restartIfRunning = restart, context = context)
                            },
                            onRegenerateAdminPassword = { viewModel.regenerateAdminPassword() },
                            onRegenerateProxyApiKey = { viewModel.regenerateProxyApiKey() },
                            onCopied = { viewModel.emitMessage(it) }
                        )
                    }
                }
            }
        }
    }

    if (showPasteDialog) {
        PasteImportDialog(
            onDismiss = { showPasteDialog = false },
            onConfirmImport = { raw -> viewModel.importPastedText(raw) }
        )
    }

    if (showBrowserLoginDialog) {
        BrowserLoginDialog(
            uiState = browserLoginState,
            defaultBaseUrl = config.upstreamBaseUrl,
            onStartLogin = { baseUrl, label ->
                viewModel.startBrowserLogin(
                    baseUrl = baseUrl,
                    customLabel = label,
                    onOpenBrowserUrl = openExternalUrl
                )
            },
            onOpenUrl = openExternalUrl,
            onCopied = { viewModel.emitMessage(it) },
            onCancel = { viewModel.cancelBrowserLogin() },
            onDismiss = {
                viewModel.cancelBrowserLogin()
                showBrowserLoginDialog = false
            }
        )
    }
}
