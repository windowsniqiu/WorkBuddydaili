package com.example.ui.screens

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.ProxyConfig
import com.example.proxy.PoolStatsSnapshot
import com.example.ui.components.EndpointCopyRow
import com.example.ui.components.PoolDistributionBar
import com.example.ui.components.SparklineChart
import com.example.ui.components.TelemetryCard
import com.example.ui.theme.AmberCooldown
import com.example.ui.theme.CobaltSecondary
import com.example.ui.theme.CoralError
import com.example.ui.theme.EmeraldHealthy
import com.example.ui.theme.MonoFontFamily
import java.util.Locale

@Composable
fun ConsoleScreen(
    config: ProxyConfig,
    stats: PoolStatsSnapshot,
    isRunning: Boolean,
    lastError: String?,
    lanIp: String?,
    isProbing: Boolean,
    onToggleServer: () -> Unit,
    onImportFile: () -> Unit,
    onOpenWebAdmin: () -> Unit,
    onProbeAll: () -> Unit,
    onCopied: (String) -> Unit
) {
    var showAdminPass by remember { mutableStateOf(false) }

    val displayHost = if (config.bindHost == "0.0.0.0" && !lanIp.isNullOrBlank()) lanIp else "127.0.0.1"
    val proxyBaseUrl = "http://$displayHost:${config.port}/v1"
    val adminUrl = "http://$displayHost:${config.port}/admin"

    val infinite = rememberInfiniteTransition(label = "pulse")
    val pulseScale by infinite.animateFloat(
        initialValue = 1f,
        targetValue = 1.24f,
        animationSpec = infiniteRepeatable(tween(1500), RepeatMode.Reverse),
        label = "pulseScale"
    )

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(
                            text = "WorkBuddy 代理网关",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground
                        )
                        Text(
                            text = if (isRunning) {
                                "运行中 · ${config.bindHost}:${config.port} · ${formatUptime(stats.uptimeSeconds)}"
                            } else {
                                "已停止 · 监听端口 ${config.port}"
                            },
                            style = MaterialTheme.typography.labelMedium.copy(fontFamily = MonoFontFamily),
                            color = if (isRunning) EmeraldHealthy else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = if (isRunning) EmeraldHealthy.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            text = if (isRunning) "ONLINE" else "IDLE",
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = if (isRunning) EmeraldHealthy else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            // Hero Power Control Card
            item {
                val heroGradient = Brush.linearGradient(
                    colors = if (isRunning) {
                        listOf(
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
                            MaterialTheme.colorScheme.surface
                        )
                    } else {
                        listOf(
                            MaterialTheme.colorScheme.surfaceContainerHigh,
                            MaterialTheme.colorScheme.surface
                        )
                    }
                )
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = MaterialTheme.shapes.extraLarge,
                    border = BorderStroke(
                        1.dp,
                        if (isRunning) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                        else MaterialTheme.colorScheme.outlineVariant
                    ),
                    color = Color.Transparent
                ) {
                    Row(
                        modifier = Modifier
                            .background(heroGradient)
                            .padding(20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (isRunning) "本地反向代理已就绪" else "启动反向代理服务",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = if (stats.activeTokens > 0) {
                                    "当前 ${stats.activeTokens} 个活跃 Token 参与轮询分发，自动剔除失效凭据。"
                                } else {
                                    "当前无活跃 Token，请先导入 access_token 文件。"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (!lastError.isNullOrBlank()) {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "异常：$lastError",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = CoralError
                                )
                            }
                            Spacer(modifier = Modifier.height(14.dp))
                            Button(
                                onClick = onToggleServer,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isRunning) CoralError else MaterialTheme.colorScheme.primary,
                                    contentColor = if (isRunning) Color.White else MaterialTheme.colorScheme.onPrimary
                                ),
                                modifier = Modifier.testTag("toggle_server_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PowerSettingsNew,
                                    contentDescription = stringResource(R.string.cd_toggle_server),
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(text = if (isRunning) "停止代理" else "启动代理")
                            }
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier.size(72.dp)
                        ) {
                            if (isRunning) {
                                Box(
                                    modifier = Modifier
                                        .size(56.dp)
                                        .scale(pulseScale)
                                        .clip(CircleShape)
                                        .background(EmeraldHealthy.copy(alpha = 0.16f))
                                )
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isRunning) EmeraldHealthy.copy(alpha = 0.22f)
                                        else MaterialTheme.colorScheme.surfaceContainerHighest
                                    )
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(18.dp)
                                        .clip(CircleShape)
                                        .background(
                                            if (isRunning) EmeraldHealthy
                                            else MaterialTheme.colorScheme.outline
                                        )
                                )
                            }
                        }
                    }
                }
            }

            // KPI Metrics Grid (2x2)
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        KpiTile(
                            title = "总转发请求",
                            value = stats.totalRequests.toString(),
                            subtitle = "重试 ${stats.retriedRequests} 次",
                            accent = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f)
                        )
                        KpiTile(
                            title = "请求成功率",
                            value = String.format(Locale.US, "%.1f%%", stats.successRatePercent),
                            subtitle = "成 ${stats.successRequests} / 败 ${stats.failedRequests}",
                            accent = EmeraldHealthy,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        KpiTile(
                            title = "活跃 Token",
                            value = "${stats.activeTokens}/${stats.totalTokens}",
                            subtitle = "冷却 ${stats.cooldownTokens} · 异常 ${stats.expiredTokens + stats.invalidTokens}",
                            accent = CobaltSecondary,
                            modifier = Modifier.weight(1f)
                        )
                        KpiTile(
                            title = "平均延迟",
                            value = "${stats.avgLatencyMs}ms",
                            subtitle = stats.lastDispatchTokenLabel.ifBlank { "等待请求" },
                            accent = AmberCooldown,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Sparkline & Pool Health Bar
            item {
                TelemetryCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "近 60 秒转发流量",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = "3s / 采样",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    SparklineChart(
                        buckets = stats.recentBuckets,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(86.dp)
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    PoolDistributionBar(
                        active = stats.activeTokens,
                        cooldown = stats.cooldownTokens,
                        abnormal = stats.expiredTokens + stats.invalidTokens,
                        disabled = stats.disabledTokens
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = "活跃 ${stats.activeTokens} · 冷却 ${stats.cooldownTokens} · 过期/失效 ${stats.expiredTokens + stats.invalidTokens} · 停用 ${stats.disabledTokens}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Endpoints & Web Admin Access Card
            item {
                TelemetryCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "接入地址与 Web 管理后台",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    EndpointCopyRow(
                        label = "OpenAI 兼容 API Base URL",
                        value = proxyBaseUrl,
                        testTag = "copy_proxy_url",
                        onCopied = onCopied
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    EndpointCopyRow(
                        label = "Web 管理后台 URL（支持上传 Token 与实时日志）",
                        value = adminUrl,
                        testTag = "copy_admin_url",
                        onCopied = onCopied
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.background,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Web 后台管理密码",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = if (showAdminPass) config.adminPassword else "••••••••••••••••",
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
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    if (config.bindHost == "0.0.0.0") {
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "已开启局域网监听 (0.0.0.0)，同 Wi-Fi 设备可通过上方地址访问。",
                            style = MaterialTheme.typography.labelMedium,
                            color = AmberCooldown
                        )
                    }
                }
            }

            // Quick Actions Row
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    QuickActionCard(
                        title = "导入文件",
                        icon = Icons.Rounded.UploadFile,
                        tint = MaterialTheme.colorScheme.primary,
                        testTag = "quick_import_button",
                        onClick = onImportFile,
                        modifier = Modifier.weight(1f)
                    )
                    QuickActionCard(
                        title = "打开后台",
                        icon = Icons.Rounded.OpenInBrowser,
                        tint = CobaltSecondary,
                        testTag = "quick_open_admin_button",
                        enabled = isRunning,
                        onClick = onOpenWebAdmin,
                        modifier = Modifier.weight(1f)
                    )
                    QuickActionCard(
                        title = if (isProbing) "检测中..." else "健康检测",
                        icon = Icons.Rounded.HealthAndSafety,
                        tint = EmeraldHealthy,
                        testTag = "quick_probe_button",
                        enabled = !isProbing && stats.totalTokens > 0,
                        onClick = onProbeAll,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(8.dp)) }
        }
    }
}

@Composable
private fun KpiTile(
    title: String,
    value: String,
    subtitle: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    TelemetryCard(modifier = modifier) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.headlineSmall.copy(
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.Bold
            ),
            color = accent,
            maxLines = 1
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
    }
}

@Composable
private fun QuickActionCard(
    title: String,
    icon: ImageVector,
    tint: Color,
    testTag: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.testTag(testTag)
    ) {
        Column(
            modifier = Modifier.padding(vertical = 14.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(tint.copy(alpha = if (enabled) 0.16f else 0.06f))
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = if (enabled) tint else MaterialTheme.colorScheme.outline,
                    modifier = Modifier.size(20.dp)
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
                maxLines = 1
            )
        }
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
