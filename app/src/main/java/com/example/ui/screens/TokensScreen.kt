package com.example.ui.screens

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.AccountBalanceWallet
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.TokenEntity
import com.example.data.TokenStatus
import com.example.proxy.PoolStatsSnapshot
import com.example.proxy.TokenBalanceInfo
import com.example.proxy.UpstreamClient
import com.example.ui.components.AutoFitText
import com.example.ui.components.CompactButtonPadding
import com.example.ui.components.PoolDistributionBar
import com.example.ui.components.TelemetryCard
import com.example.ui.components.TokenStatusBadge
import com.example.ui.theme.AppTheme
import com.example.ui.theme.MonoFontFamily

private enum class TokenFilter(val label: String, val status: TokenStatus?) {
    ALL("全部", null),
    ACTIVE("活跃", TokenStatus.ACTIVE),
    COOLDOWN("冷却", TokenStatus.COOLDOWN),
    EXPIRED("过期", TokenStatus.EXPIRED),
    INVALID("失效", TokenStatus.INVALID),
    DISABLED("停用", TokenStatus.DISABLED)
}

@Composable
fun TokensScreen(
    tokens: List<TokenEntity>,
    stats: PoolStatsSnapshot,
    balances: Map<Long, TokenBalanceInfo>,
    isProbing: Boolean,
    isImporting: Boolean,
    isRefreshingBalance: Boolean,
    onImportFile: () -> Unit,
    onOpenPasteDialog: () -> Unit,
    onBrowserLogin: () -> Unit,
    onRefreshAllBalances: () -> Unit,
    onProbeAll: () -> Unit,
    onResetAll: () -> Unit,
    onClearInvalid: () -> Unit,
    onToggleEnabled: (Long, Boolean) -> Unit,
    onRefreshSingleBalance: (Long) -> Unit,
    onProbeSingle: (Long) -> Unit,
    onResetSingle: (Long) -> Unit,
    onDeleteSingle: (Long) -> Unit
) {
    val sem = AppTheme.semantic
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
                    t.sourceFile.lowercase().contains(q)
                matchesStatus && matchesQuery
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Token 池", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        text = "${stats.activeTokens}/${stats.totalTokens} 活跃",
                        style = MaterialTheme.typography.labelLarge.copy(fontFamily = MonoFontFamily),
                        color = sem.healthy
                    )
                }
            }

            if (isImporting || isProbing || isRefreshingBalance) {
                item { LinearProgressIndicator(modifier = Modifier.fillMaxWidth()) }
            }

            // Actions & health bar
            item {
                TelemetryCard(modifier = Modifier.fillMaxWidth()) {
                    PoolDistributionBar(
                        active = stats.activeTokens,
                        cooldown = stats.cooldownTokens,
                        abnormal = stats.expiredTokens + stats.invalidTokens,
                        disabled = stats.disabledTokens
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = onBrowserLogin,
                        contentPadding = CompactButtonPadding,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("tokens_browser_login_button")
                    ) {
                        Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        AutoFitText(text = "浏览器登录 WorkBuddy", maxFontSize = 14.sp, minFontSize = 11.sp)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onImportFile,
                            contentPadding = CompactButtonPadding,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("import_token_file_button")
                        ) {
                            Icon(Icons.Rounded.UploadFile, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(modifier = Modifier.width(5.dp))
                            AutoFitText(text = "导入文件", maxFontSize = 13.5.sp, minFontSize = 10.sp)
                        }
                        OutlinedButton(
                            onClick = onOpenPasteDialog,
                            contentPadding = CompactButtonPadding,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("open_paste_dialog_button")
                        ) {
                            Icon(Icons.Rounded.ContentPaste, contentDescription = null, modifier = Modifier.size(17.dp))
                            Spacer(modifier = Modifier.width(5.dp))
                            AutoFitText(text = "粘贴导入", maxFontSize = 13.5.sp, minFontSize = 10.sp)
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    val tightPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        OutlinedButton(
                            onClick = onRefreshAllBalances,
                            enabled = !isRefreshingBalance && tokens.isNotEmpty(),
                            contentPadding = tightPadding,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("batch_balance_button")
                        ) {
                            AutoFitText(text = "查余额", maxFontSize = 12.sp, minFontSize = 9.5.sp)
                        }
                        OutlinedButton(
                            onClick = onProbeAll,
                            enabled = !isProbing && tokens.isNotEmpty(),
                            contentPadding = tightPadding,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("batch_probe_button")
                        ) {
                            AutoFitText(text = "检测", maxFontSize = 12.sp, minFontSize = 9.5.sp)
                        }
                        OutlinedButton(
                            onClick = onResetAll,
                            enabled = stats.cooldownTokens + stats.expiredTokens + stats.invalidTokens > 0,
                            contentPadding = tightPadding,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("batch_reset_button")
                        ) {
                            AutoFitText(text = "恢复", maxFontSize = 12.sp, minFontSize = 9.5.sp)
                        }
                        OutlinedButton(
                            onClick = onClearInvalid,
                            enabled = stats.expiredTokens + stats.invalidTokens > 0,
                            contentPadding = tightPadding,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("batch_clear_invalid_button")
                        ) {
                            AutoFitText(text = "清理", maxFontSize = 12.sp, minFontSize = 9.5.sp)
                        }
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("搜索标签、UID 或来源文件") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.cd_search)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("token_search_input")
                )
            }

            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 40.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Key,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(36.dp)
                        )
                        Text(
                            text = if (tokens.isEmpty()) "尚未导入 access_token" else "无匹配记录",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(filteredTokens, key = { it.id }) { token ->
                    TokenRowCard(
                        token = token,
                        balance = balances[token.id],
                        onToggleEnabled = { onToggleEnabled(token.id, it) },
                        onRefreshBalance = { onRefreshSingleBalance(token.id) },
                        onProbe = { onProbeSingle(token.id) },
                        onReset = { onResetSingle(token.id) },
                        onDelete = { onDeleteSingle(token.id) }
                    )
                }
            }
        }
    }
}

@Composable
private fun TokenRowCard(
    token: TokenEntity,
    balance: TokenBalanceInfo?,
    onToggleEnabled: (Boolean) -> Unit,
    onRefreshBalance: () -> Unit,
    onProbe: () -> Unit,
    onReset: () -> Unit,
    onDelete: () -> Unit
) {
    val sem = AppTheme.semantic
    var expandPackages by remember(token.id) { mutableStateOf(false) }

    TelemetryCard(modifier = Modifier.fillMaxWidth().animateContentSize()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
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
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = token.maskedToken,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
            Switch(
                checked = token.enabled,
                onCheckedChange = onToggleEnabled,
                modifier = Modifier.testTag("token_switch_${token.id}")
            )
        }

        if (balance != null) {
            Spacer(modifier = Modifier.height(8.dp))
            val canExpand = balance.ok && balance.packages.size > 1
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .let { base ->
                        if (canExpand) {
                            base
                                .clickable { expandPackages = !expandPackages }
                                .testTag("expand_balance_${token.id}")
                        } else {
                            base
                        }
                    }
                    .padding(vertical = 2.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AccountBalanceWallet,
                            contentDescription = "余额",
                            tint = if (balance.ok) MaterialTheme.colorScheme.primary else sem.cooldown,
                            modifier = Modifier.size(15.dp)
                        )
                        AutoFitText(
                            text = if (balance.ok) {
                                "余额 ${balance.formattedSummary()}"
                            } else {
                                "余额：${balance.errorMessage ?: "查询失败"}"
                            },
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontFamily = if (balance.ok) MonoFontFamily else MaterialTheme.typography.labelMedium.fontFamily,
                                fontWeight = if (balance.ok) FontWeight.SemiBold else FontWeight.Normal
                            ),
                            color = if (balance.ok) MaterialTheme.colorScheme.onSurface else sem.cooldown,
                            maxFontSize = 12.5.sp,
                            minFontSize = 10.sp
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (balance.ok && balance.earliestExpireShort.isNotEmpty()) {
                            Text(
                                text = "至 ${balance.earliestExpireShort}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (canExpand) {
                            Icon(
                                imageVector = if (expandPackages) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = if (expandPackages) "收起资源包" else "展开资源包",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
                if (balance.ok && balance.totalCapacity > 0.0) {
                    Spacer(modifier = Modifier.height(4.dp))
                    LinearProgressIndicator(
                        progress = { balance.usedRatio },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(4.dp),
                        color = if (balance.usedRatio < 0.15f) sem.cooldown else MaterialTheme.colorScheme.primary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                }
                if (expandPackages && balance.packages.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    balance.packages.forEach { pkg ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = pkg.name.ifBlank { "资源包" },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(end = 8.dp)
                            )
                            Text(
                                text = buildString {
                                    append(UpstreamClient.formatCredits(pkg.remain))
                                    if (pkg.total > 0.0) {
                                        append(" / ")
                                        append(UpstreamClient.formatCredits(pkg.total))
                                    }
                                    if (pkg.expireAt.isNotBlank()) {
                                        append(" · ")
                                        append(pkg.expireAt.take(10))
                                    }
                                },
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            }
        }

        if (!token.lastError.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(6.dp))
            val errColor = when (token.status) {
                TokenStatus.INVALID, TokenStatus.EXPIRED -> sem.danger
                else -> sem.cooldown
            }
            Text(
                text = token.lastError,
                style = MaterialTheme.typography.labelSmall,
                color = errColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.height(8.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "成 ${token.successCount} · 败 ${token.failureCount} · ${token.avgLatencyMs}ms",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(end = 4.dp)
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = onRefreshBalance,
                    modifier = Modifier.testTag("balance_token_${token.id}")
                ) {
                    Icon(
                        Icons.Rounded.AccountBalanceWallet,
                        contentDescription = "查询余额",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onProbe,
                    modifier = Modifier.testTag("probe_token_${token.id}")
                ) {
                    Icon(
                        Icons.Rounded.HealthAndSafety,
                        contentDescription = stringResource(R.string.cd_refresh_probe),
                        tint = sem.healthy,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onReset,
                    modifier = Modifier.testTag("reset_token_${token.id}")
                ) {
                    Icon(
                        Icons.Rounded.Refresh,
                        contentDescription = stringResource(R.string.cd_reset_token),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.testTag("delete_token_${token.id}")
                ) {
                    Icon(
                        Icons.Rounded.DeleteOutline,
                        contentDescription = stringResource(R.string.cd_delete_token),
                        tint = sem.danger,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
