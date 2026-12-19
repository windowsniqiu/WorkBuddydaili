package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.ProxyConfig
import com.example.data.ThemeMode
import com.example.proxy.PoolStatsSnapshot
import com.example.proxy.TestChatOutcome
import com.example.proxy.UpstreamClient
import com.example.ui.components.AutoFitText
import com.example.ui.components.CompactButtonPadding
import com.example.ui.components.EndpointCopyRow
import com.example.ui.components.PoolDistributionBar
import com.example.ui.components.SparklineChart
import com.example.ui.components.TelemetryCard
import com.example.ui.theme.AppTheme
import com.example.ui.theme.MonoFontFamily
import java.util.Locale

@Composable
fun ConsoleScreen(
    config: ProxyConfig,
    stats: PoolStatsSnapshot,
    isRunning: Boolean,
    lastError: String?,
    lanIp: String?,
    isRefreshingBalance: Boolean,
    isTestingChat: Boolean,
    lastTestChatOutcome: TestChatOutcome?,
    onToggleServer: () -> Unit,
    onCycleTheme: () -> Unit,
    onImportFile: () -> Unit,
    onBrowserLogin: () -> Unit,
    onOpenWebAdmin: () -> Unit,
    onRefreshAllBalances: () -> Unit,
    onRunTestChat: () -> Unit,
    onCopied: (String) -> Unit
) {
    val sem = AppTheme.semantic
    var showAdminPass by remember { mutableStateOf(false) }

    val displayHost = if (config.bindHost == "0.0.0.0" && !lanIp.isNullOrBlank()) lanIp else "127.0.0.1"
    val proxyBaseUrl = "http://$displayHost:${config.port}/v1"
    val adminUrl = "http://$displayHost:${config.port}/admin"

    val themeIcon = when (config.themeMode) {
        ThemeMode.SYSTEM -> Icons.Rounded.BrightnessAuto
        ThemeMode.LIGHT -> Icons.Rounded.LightMode
        ThemeMode.DARK -> Icons.Rounded.DarkMode
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Minimal header
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "WorkBuddy 代理",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    IconButton(
                        onClick = onCycleTheme,
                        modifier = Modifier.testTag("cycle_theme_button")
                    ) {
                        Icon(
                            imageVector = themeIcon,
                            contentDescription = "切换深色/浅色主题",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // Clean Status & Power Card
            item {
                TelemetryCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(if (isRunning) sem.healthy else MaterialTheme.colorScheme.outline)
                                )
                                Text(
                                    text = if (isRunning) "运行中" else "已停止",
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "${config.bindHost}:${config.port}" +
                                    if (isRunning) " · ${formatUptime(stats.uptimeSeconds)}" else "",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Button(
                            onClick = onToggleServer,
                            contentPadding = CompactButtonPadding,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = if (isRunning) sem.dangerContainer else MaterialTheme.colorScheme.primary,
                                contentColor = if (isRunning) sem.danger else MaterialTheme.colorScheme.onPrimary
                            ),
                            modifier = Modifier.testTag("toggle_server_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PowerSettingsNew,
                                contentDescription = stringResource(R.string.cd_toggle_server),
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            AutoFitText(text = if (isRunning) "停止" else "启动", maxFontSize = 13.5.sp)
                        }
                    }

                    if (!lastError.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = lastError,
                            style = MaterialTheme.typography.labelMedium,
                            color = sem.danger
                        )
                    }

                    Spacer(modifier = Modifier.height(16.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(modifier = Modifier.height(14.dp))

                    // Unified 3-metric strip
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        CompactMetric(
                            label = "总请求",
                            value = stats.totalRequests.toString(),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f)
                        )
                        CompactMetric(
                            label = "成功率",
                            value = String.format(Locale.US, "%.0f%%", stats.successRatePercent),
                            color = sem.healthy,
                            modifier = Modifier.weight(1f)
                        )
                        CompactMetric(
                            label = "活跃 Token",
                            value = "${stats.activeTokens}/${stats.totalTokens}",
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(modifier = Modifier.height(10.dp))

                    // WorkBuddy balance summary row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.AccountBalanceWallet,
                                    contentDescription = "WorkBuddy 余额",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "WorkBuddy 总余额",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Spacer(modifier = Modifier.height(3.dp))
                            AutoFitText(
                                text = if (stats.balanceCheckedCount > 0) {
                                    buildString {
                                        append(UpstreamClient.formatCredits(stats.totalBalanceRemain))
                                        if (stats.totalBalanceCapacity > 0.0) {
                                            append(" / ")
                                            append(UpstreamClient.formatCredits(stats.totalBalanceCapacity))
                                        }
                                        append(" (${stats.balanceCheckedCount} 账号)")
                                    }
                                } else {
                                    "点击刷新查询"
                                },
                                style = MaterialTheme.typography.titleMedium.copy(
                                    fontFamily = if (stats.balanceCheckedCount > 0) MonoFontFamily else MaterialTheme.typography.titleMedium.fontFamily,
                                    fontWeight = FontWeight.SemiBold
                                ),
                                color = if (stats.balanceCheckedCount > 0) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxFontSize = 15.sp,
                                minFontSize = 11.sp
                            )
                            if (stats.balanceCheckedCount > 0 && stats.totalBalanceCapacity > 0.0) {
                                val ratio = (stats.totalBalanceRemain / stats.totalBalanceCapacity).toFloat().coerceIn(0f, 1f)
                                Spacer(modifier = Modifier.height(6.dp))
                                LinearProgressIndicator(
                                    progress = { ratio },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp),
                                    color = if (ratio < 0.15f) sem.cooldown else MaterialTheme.colorScheme.primary,
                                    trackColor = MaterialTheme.colorScheme.surfaceVariant
                                )
                            } else if (isRefreshingBalance) {
                                Spacer(modifier = Modifier.height(6.dp))
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        IconButton(
                            onClick = onRefreshAllBalances,
                            enabled = !isRefreshingBalance && stats.totalTokens > 0,
                            modifier = Modifier.testTag("refresh_all_balances_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "刷新全部余额",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }

            // Endpoints & Admin Password Card
            item {
                TelemetryCard(modifier = Modifier.fillMaxWidth()) {
                    EndpointCopyRow(
                        label = "代理 API",
                        value = proxyBaseUrl,
                        testTag = "copy_proxy_url",
                        onCopied = onCopied
                    )
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                    EndpointCopyRow(
                        label = "Web 后台",
                        value = adminUrl,
                        testTag = "copy_admin_url",
                        onCopied = onCopied
                    )
                    HorizontalDivider(
                        color = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "后台密码",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = if (showAdminPass) config.adminPassword else "••••••••••••",
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        IconButton(
                            onClick = { showAdminPass = !showAdminPass },
                            modifier = Modifier.testTag("toggle_admin_pass_visibility")
                        ) {
                            Icon(
                                imageVector = if (showAdminPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = stringResource(R.string.cd_visibility),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }

            // Quick Actions Row (clean minimal buttons)
            item {
                val clipboard = LocalClipboardManager.current
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = onBrowserLogin,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                            modifier = Modifier
                                .weight(1.2f)
                                .height(48.dp)
                                .testTag("quick_browser_login_button")
                        ) {
                            AutoFitText(text = "浏览器登录", maxFontSize = 12.5.sp, minFontSize = 9.5.sp)
                        }
                        OutlinedButton(
                            onClick = onRunTestChat,
                            enabled = !isTestingChat && stats.totalTokens > 0,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("test_chat_button")
                        ) {
                            AutoFitText(text = if (isTestingChat) "测试中" else "测试对话", maxFontSize = 12.5.sp, minFontSize = 9.5.sp)
                        }
                        OutlinedButton(
                            onClick = onImportFile,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                            modifier = Modifier
                                .weight(0.9f)
                                .height(48.dp)
                                .testTag("quick_import_button")
                        ) {
                            AutoFitText(text = "导入", maxFontSize = 12.5.sp, minFontSize = 9.5.sp)
                        }
                        OutlinedButton(
                            onClick = onOpenWebAdmin,
                            enabled = isRunning,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                            modifier = Modifier
                                .weight(0.9f)
                                .height(48.dp)
                                .testTag("quick_open_admin_button")
                        ) {
                            AutoFitText(text = "后台", maxFontSize = 12.5.sp, minFontSize = 9.5.sp)
                        }
                    }

                    if (isTestingChat) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else if (lastTestChatOutcome != null) {
                        TelemetryCard(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = if (lastTestChatOutcome.ok) {
                                        "对话测试正常 · ${lastTestChatOutcome.latencyMs}ms"
                                    } else {
                                        "对话测试失败 · ${lastTestChatOutcome.latencyMs}ms"
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (lastTestChatOutcome.ok) sem.healthy else sem.danger,
                                    modifier = Modifier.weight(1f)
                                )
                                androidx.compose.material3.TextButton(
                                    onClick = {
                                        val diag = "${lastTestChatOutcome.endpoint}\nmodel=${lastTestChatOutcome.model}\n${lastTestChatOutcome.message}"
                                        clipboard.setText(AnnotatedString(diag))
                                        onCopied("已复制测试详情")
                                    },
                                    modifier = Modifier.testTag("copy_test_chat_result")
                                ) {
                                    Text("复制")
                                }
                            }
                            Text(
                                text = lastTestChatOutcome.message,
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // Quiet Traffic Trend Card
            item {
                TelemetryCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "流量趋势",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "平均 ${stats.avgLatencyMs}ms",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    SparklineChart(
                        buckets = stats.recentBuckets,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    PoolDistributionBar(
                        active = stats.activeTokens,
                        cooldown = stats.cooldownTokens,
                        abnormal = stats.expiredTokens + stats.invalidTokens,
                        disabled = stats.disabledTokens
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactMetric(
    label: String,
    value: String,
    color: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(2.dp))
        AutoFitText(
            text = value,
            style = MaterialTheme.typography.titleLarge.copy(
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold
            ),
            color = color,
            maxFontSize = 18.sp,
            minFontSize = 12.sp
        )
    }
}

private fun formatUptime(sec: Long): String {
    val h = sec / 3600L
    val m = (sec % 3600L) / 60L
    val s = sec % 60L
    return buildString {
        if (h > 0) append("${h}h ")
        if (h > 0 || m > 0) append("${m}m ")
        append("${s}s")
    }
}
