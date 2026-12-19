package com.example.ui.screens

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
import androidx.compose.material3.HorizontalDivider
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
import com.example.ui.theme.AppTheme
import com.example.ui.theme.MonoFontFamily
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class LogFilter(val label: String) {
    ALL("全部"),
    OK("2xx"),
    WARN("告警"),
    ERROR("错误"),
    TOKEN("Token")
}

@Composable
fun LogsScreen(
    logs: List<ProxyLogEntity>,
    onClearLogs: () -> Unit
) {
    val sem = AppTheme.semantic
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
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("运行日志", style = MaterialTheme.typography.headlineMedium)
                    IconButton(
                        onClick = onClearLogs,
                        enabled = logs.isNotEmpty(),
                        modifier = Modifier.testTag("clear_logs_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteSweep,
                            contentDescription = stringResource(R.string.cd_clear_logs),
                            tint = if (logs.isNotEmpty()) sem.danger else MaterialTheme.colorScheme.outline
                        )
                    }
                }
            }

            item {
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    placeholder = { Text("搜索路径、标签或信息") },
                    leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = stringResource(R.string.cd_search)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("log_search_input")
                )
            }

            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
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
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 44.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Terminal,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(36.dp)
                        )
                        Text(
                            text = "暂无日志",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                items(filteredLogs, key = { it.id }) { log ->
                    FlatLogRow(
                        log = log,
                        expanded = expandedLogId == log.id,
                        onClick = {
                            expandedLogId = if (expandedLogId == log.id) null else log.id
                        }
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
            item { Spacer(modifier = Modifier.height(8.dp)) }
        }
    }
}

@Composable
private fun FlatLogRow(
    log: ProxyLogEntity,
    expanded: Boolean,
    onClick: () -> Unit
) {
    val sem = AppTheme.semantic
    val timeStr = remember(log.timestampMs) {
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(log.timestampMs))
    }
    val (levelBg, levelFg) = when (log.level) {
        LogLevel.INFO -> sem.infoContainer to sem.info
        LogLevel.WARN -> sem.cooldownContainer to sem.cooldown
        LogLevel.ERROR -> sem.dangerContainer to sem.danger
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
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
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                )
            }
            if (log.statusCode > 0) {
                val codeColor = when {
                    log.statusCode < 400 -> sem.healthy
                    log.statusCode < 500 -> sem.cooldown
                    else -> sem.danger
                }
                Text(
                    text = log.statusCode.toString(),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = codeColor
                )
            }
            Text(
                text = if (log.path.isNotBlank()) "${log.method} ${log.path}".trim() else log.category,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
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
            maxLines = if (expanded) 8 else 2,
            overflow = TextOverflow.Ellipsis
        )
        if (expanded) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = buildString {
                        if (log.tokenLabel.isNotBlank()) append("Token: ${log.tokenLabel}")
                        if (log.attemptCount > 1) append(" · 重试 ${log.attemptCount}")
                        if (log.tokenLabel.isBlank() && log.attemptCount <= 1) append("点击右侧可复制日志")
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
                androidx.compose.material3.TextButton(
                    onClick = {
                        val text = "[${log.level.name}] ${log.statusCode} ${log.method} ${log.path}\n${log.message}"
                        clipboard.setText(androidx.compose.ui.text.AnnotatedString(text))
                    },
                    modifier = Modifier.testTag("copy_log_${log.id}")
                ) {
                    Text("复制")
                }
            }
        }
    }
}
