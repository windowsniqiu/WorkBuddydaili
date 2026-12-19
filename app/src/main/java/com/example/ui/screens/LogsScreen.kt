package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import com.example.data.LogLevel
import com.example.data.ProxyLogEntity
import com.example.ui.components.TelemetryCard
import com.example.ui.theme.AmberContainer
import com.example.ui.theme.AmberCooldown
import com.example.ui.theme.CobaltContainer
import com.example.ui.theme.CobaltSecondary
import com.example.ui.theme.CoralContainer
import com.example.ui.theme.CoralError
import com.example.ui.theme.EmeraldContainer
import com.example.ui.theme.EmeraldHealthy
import com.example.ui.theme.MonoFontFamily
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class LogFilter(val label: String) {
    ALL("全部"),
    OK("2xx"),
    WARN("告警/4xx"),
    ERROR("错误/5xx"),
    TOKEN("Token 事件")
}

@Composable
fun LogsScreen(
    logs: List<ProxyLogEntity>,
    onClearLogs: () -> Unit
) {
    var filter by remember { mutableStateOf(LogFilter.ALL) }
    var search by remember { mutableStateOf("") }
    var expandedLogId by remember { mutableStateOf<Long?>(null) }

    val filteredLogs by remember(logs, filter, search) {
        derivedStateOf {
            val q = search.trim().lowercase()
            logs.filter { log ->
                val matchFilter = when (filter) {
                    LogFilter.ALL -> true
                    LogFilter.OK -> log.statusCode in 200..299
                    LogFilter.WARN -> log.level == LogLevel.WARN || log.statusCode in 400..499
                    LogFilter.ERROR -> log.level == LogLevel.ERROR || log.statusCode >= 500
                    LogFilter.TOKEN -> log.category == "TOKEN"
                }
                val matchSearch = q.isEmpty() ||
                    log.path.lowercase().contains(q) ||
                    log.tokenLabel.lowercase().contains(q) ||
                    log.message.lowercase().contains(q)
                matchFilter && matchSearch
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "实时运行日志",
                            style = MaterialTheme.typography.headlineMedium
                        )
                        Text(
                            text = "已自动脱敏，日志中不会出现完整 access_token",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = onClearLogs,
                        enabled = logs.isNotEmpty(),
                        modifier = Modifier.testTag("clear_logs_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = stringResource(R.string.cd_clear_logs),
                            tint = if (logs.isNotEmpty()) CoralError else MaterialTheme.colorScheme.outline
                        )
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("搜索路径、Token 标签或错误信息") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.cd_search)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("log_search_input")
                )
            }

            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(LogFilter.entries) { item ->
                        FilterChip(
                            selected = filter == item,
                            onClick = { filter = item },
                            label = { Text(item.label) },
                            modifier = Modifier.testTag("log_filter_${item.name.lowercase()}")
                        )
                    }
                }
            }

            if (filteredLogs.isEmpty()) {
                item {
                    TelemetryCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Terminal,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(38.dp)
                            )
                            Text(
                                text = "暂无日志记录",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = "启动代理并发起请求或导入 Token 后将在此实时显示",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(filteredLogs, key = { it.id }) { log ->
                    LogEntryCard(
                        log = log,
                        expanded = expandedLogId == log.id,
                        onClick = {
                            expandedLogId = if (expandedLogId == log.id) null else log.id
                        }
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(10.dp)) }
        }
    }
}

@Composable
private fun LogEntryCard(
    log: ProxyLogEntity,
    expanded: Boolean,
    onClick: () -> Unit
) {
    val timeStr = remember(log.timestampMs) {
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(log.timestampMs))
    }
    val (levelBg, levelFg) = when (log.level) {
        LogLevel.INFO -> CobaltContainer to CobaltSecondary
        LogLevel.WARN -> AmberContainer to AmberCooldown
        LogLevel.ERROR -> CoralContainer to CoralError
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = timeStr,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Surface(shape = RoundedCornerShape(6.dp), color = levelBg) {
                    Text(
                        text = log.level.name,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = levelFg,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                if (log.statusCode > 0) {
                    val (cBg, cFg) = when {
                        log.statusCode < 400 -> EmeraldContainer to EmeraldHealthy
                        log.statusCode < 500 -> AmberContainer to AmberCooldown
                        else -> CoralContainer to CoralError
                    }
                    Surface(shape = RoundedCornerShape(6.dp), color = cBg) {
                        Text(
                            text = log.statusCode.toString(),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                            color = cFg,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                if (log.path.isNotBlank()) {
                    Text(
                        text = "${log.method} ${log.path}".trim(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    Text(
                        text = log.category,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (log.latencyMs > 0L) {
                    Text(
                        text = "${log.latencyMs}ms",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Text(
                text = log.message,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (expanded) 10 else 2,
                overflow = TextOverflow.Ellipsis
            )

            if (expanded && (log.tokenLabel.isNotBlank() || log.clientIp.isNotBlank() || log.attemptCount > 1)) {
                Text(
                    text = buildString {
                        if (log.tokenLabel.isNotBlank()) append("Token: ${log.tokenLabel}   ")
                        if (log.attemptCount > 1) append("重试次数: ${log.attemptCount}   ")
                        if (log.clientIp.isNotBlank()) append("客户端: ${log.clientIp}")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
