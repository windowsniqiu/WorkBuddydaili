package com.example.ui.screens

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.TokenEntity
import com.example.data.TokenStatus
import com.example.proxy.PoolStatsSnapshot
import com.example.ui.components.PoolDistributionBar
import com.example.ui.components.TelemetryCard
import com.example.ui.components.TokenStatusBadge
import com.example.ui.theme.AmberCooldown
import com.example.ui.theme.CoralError
import com.example.ui.theme.EmeraldHealthy
import com.example.ui.theme.MonoFontFamily
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class TokenFilter(val label: String, val status: TokenStatus?) {
    ALL("全部", null),
    ACTIVE("活跃", TokenStatus.ACTIVE),
    COOLDOWN("冷却中", TokenStatus.COOLDOWN),
    EXPIRED("已过期", TokenStatus.EXPIRED),
    INVALID("已失效", TokenStatus.INVALID),
    DISABLED("已停用", TokenStatus.DISABLED)
}

@Composable
fun TokensScreen(
    tokens: List<TokenEntity>,
    stats: PoolStatsSnapshot,
    isProbing: Boolean,
    isImporting: Boolean,
    onImportFile: () -> Unit,
    onOpenPasteDialog: () -> Unit,
    onProbeAll: () -> Unit,
    onResetAll: () -> Unit,
    onClearInvalid: () -> Unit,
    onToggleEnabled: (Long, Boolean) -> Unit,
    onProbeSingle: (Long) -> Unit,
    onResetSingle: (Long) -> Unit,
    onDeleteSingle: (Long) -> Unit
) {
    var searchQuery by remember { mutableStateOf("") }
    var selectedFilter by remember { mutableStateOf(TokenFilter.ALL) }

    val filteredTokens by remember(tokens, searchQuery, selectedFilter) {
        derivedStateOf {
            val q = searchQuery.trim().lowercase()
            tokens.filter { t ->
                val matchesStatus = selectedFilter.status == null || t.status == selectedFilter.status
                val matchesQuery = q.isEmpty() ||
                    t.label.lowercase().contains(q) ||
                    (t.uid?.lowercase()?.contains(q) == true) ||
                    t.sourceFile.lowercase().contains(q) ||
                    t.maskedToken.lowercase().contains(q)
                matchesStatus && matchesQuery
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "Token 池管理",
                            style = MaterialTheme.typography.headlineMedium
                        )
                        Text(
                            text = "轮询分发 · 自动剔除失效 · 原地更新去重",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = "${stats.activeTokens}/${stats.totalTokens}",
                        style = MaterialTheme.typography.titleLarge.copy(fontFamily = MonoFontFamily),
                        color = EmeraldHealthy
                    )
                }
            }

            if (isImporting || isProbing) {
                item {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            // Import & Distribution Card
            item {
                TelemetryCard(modifier = Modifier.fillMaxWidth()) {
                    PoolDistributionBar(
                        active = stats.activeTokens,
                        cooldown = stats.cooldownTokens,
                        abnormal = stats.expiredTokens + stats.invalidTokens,
                        disabled = stats.disabledTokens
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("活跃 ${stats.activeTokens}", style = MaterialTheme.typography.labelMedium, color = EmeraldHealthy)
                        Text("冷却 ${stats.cooldownTokens}", style = MaterialTheme.typography.labelMedium, color = AmberCooldown)
                        Text("失效/过期 ${stats.expiredTokens + stats.invalidTokens}", style = MaterialTheme.typography.labelMedium, color = CoralError)
                        Text("停用 ${stats.disabledTokens}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onImportFile,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("import_token_file_button")
                        ) {
                            Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("导入文件", maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = onOpenPasteDialog,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("open_paste_dialog_button")
                        ) {
                            Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("粘贴导入", maxLines = 1)
                        }
                    }
                }
            }

            // Batch Ops Row
            item {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    item {
                        OutlinedButton(
                            onClick = onProbeAll,
                            enabled = !isProbing && tokens.isNotEmpty(),
                            modifier = Modifier.testTag("batch_probe_button")
                        ) {
                            Icon(Icons.Rounded.HealthAndSafety, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("批量检测")
                        }
                    }
                    item {
                        OutlinedButton(
                            onClick = onResetAll,
                            enabled = stats.cooldownTokens + stats.expiredTokens + stats.invalidTokens > 0,
                            modifier = Modifier.testTag("batch_reset_button")
                        ) {
                            Icon(Icons.Rounded.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("一键恢复异常")
                        }
                    }
                    item {
                        OutlinedButton(
                            onClick = onClearInvalid,
                            enabled = stats.expiredTokens + stats.invalidTokens > 0,
                            modifier = Modifier.testTag("batch_clear_invalid_button")
                        ) {
                            Icon(Icons.Rounded.CleaningServices, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("清理失效/过期")
                        }
                    }
                }
            }

            // Search & Filter Chips
            item {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("搜索标签、UID 或来源文件名") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.cd_search)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("token_search_input")
                )
            }

            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(TokenFilter.entries) { filter ->
                        FilterChip(
                            selected = selectedFilter == filter,
                            onClick = { selectedFilter = filter },
                            label = { Text(filter.label) },
                            modifier = Modifier.testTag("token_filter_${filter.name.lowercase()}")
                        )
                    }
                }
            }

            if (filteredTokens.isEmpty()) {
                item {
                    TelemetryCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Key,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(40.dp)
                            )
                            Text(
                                text = if (tokens.isEmpty()) "尚未导入任何 access_token" else "没有符合筛选条件的 Token",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "支持导入 workbuddy-*.json、JSON 数组、TXT、CSV、ENV 文件",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(filteredTokens, key = { it.id }) { token ->
                    TokenCard(
                        token = token,
                        onToggleEnabled = { onToggleEnabled(token.id, it) },
                        onProbe = { onProbeSingle(token.id) },
                        onReset = { onResetSingle(token.id) },
                        onDelete = { onDeleteSingle(token.id) }
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun TokenCard(
    token: TokenEntity,
    onToggleEnabled: (Boolean) -> Unit,
    onProbe: () -> Unit,
    onReset: () -> Unit,
    onDelete: () -> Unit
) {
    val now = System.currentTimeMillis()
    val cooldownLeftSec = ((token.cooldownUntilMs - now) / 1000L).coerceAtLeast(0L)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(
            1.dp,
            when (token.status) {
                TokenStatus.INVALID, TokenStatus.EXPIRED -> CoralError.copy(alpha = 0.4f)
                TokenStatus.COOLDOWN -> AmberCooldown.copy(alpha = 0.4f)
                else -> MaterialTheme.colorScheme.outlineVariant
            }
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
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
                        Text(
                            text = token.label,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        TokenStatusBadge(status = token.status)
                    }
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = token.maskedToken + (token.uid?.let { "  ·  UID: $it" } ?: ""),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Switch(
                    checked = token.enabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.testTag("token_switch_${token.id}")
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                MiniStat(label = "请求", value = "${token.totalRequests}")
                MiniStat(label = "成功/失败", value = "${token.successCount}/${token.failureCount}")
                MiniStat(label = "平均延迟", value = "${token.avgLatencyMs}ms")
                MiniStat(
                    label = "来源",
                    value = token.sourceFile.take(12)
                )
            }

            if (token.expiresAtMs != null) {
                Spacer(modifier = Modifier.height(6.dp))
                val dateStr = remember(token.expiresAtMs) {
                    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(token.expiresAtMs))
                }
                Text(
                    text = "有效期至：$dateStr",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (token.expiresAtMs <= now) CoralError else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (token.status == TokenStatus.COOLDOWN && cooldownLeftSec > 0) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "限流冷却剩余约 ${cooldownLeftSec}s 后自动恢复轮询",
                    style = MaterialTheme.typography.labelMedium,
                    color = AmberCooldown
                )
            }

            if (!token.lastError.isNullOrBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = CoralError.copy(alpha = 0.12f)
                ) {
                    Text(
                        text = token.lastError,
                        style = MaterialTheme.typography.labelSmall,
                        color = CoralError,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 5.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onProbe,
                    modifier = Modifier.testTag("probe_token_${token.id}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.HealthAndSafety,
                        contentDescription = stringResource(R.string.cd_refresh_probe),
                        tint = EmeraldHealthy,
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(
                    onClick = onReset,
                    modifier = Modifier.testTag("reset_token_${token.id}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = stringResource(R.string.cd_reset_token),
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("delete_token_${token.id}")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = stringResource(R.string.cd_delete_token),
                        tint = CoralError,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun MiniStat(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge.copy(
                fontFamily = MonoFontFamily,
                fontWeight = FontWeight.SemiBold
            ),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
    }
}
