package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.ProxyConfig
import com.example.ui.theme.AppTheme
import com.example.ui.theme.MonoFontFamily

sealed class BrowserLoginUiState {
    data object Idle : BrowserLoginUiState()
    data object Starting : BrowserLoginUiState()
    data class Waiting(
        val authUrl: String,
        val baseUrl: String,
        val remainingSeconds: Int
    ) : BrowserLoginUiState()
    data class Success(
        val accountLabel: String,
        val maskedToken: String
    ) : BrowserLoginUiState()
    data class Failed(val message: String) : BrowserLoginUiState()
}

@Composable
fun BrowserLoginDialog(
    uiState: BrowserLoginUiState,
    defaultBaseUrl: String,
    onStartLogin: (baseUrl: String, customLabel: String) -> Unit,
    onOpenUrl: (String) -> Unit,
    onCopied: (String) -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit
) {
    val sem = AppTheme.semantic
    val clipboard = LocalClipboardManager.current

    var selectedUrl by remember(defaultBaseUrl) {
        mutableStateOf(
            ProxyConfig.UPSTREAM_PRESETS.firstOrNull { it.second == defaultBaseUrl.trimEnd('/') }?.second
                ?: ProxyConfig.UPSTREAM_PRESETS.first().second
        )
    }
    var customLabel by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = {
            if (uiState is BrowserLoginUiState.Waiting || uiState is BrowserLoginUiState.Starting) {
                onCancel()
            }
            onDismiss()
        },
        title = { Text("浏览器登录 WorkBuddy", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (uiState) {
                    is BrowserLoginUiState.Idle -> {
                        Text(
                            text = "选择站点后将自动打开系统浏览器，完成登录后 Token 会自动写入号池。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(ProxyConfig.UPSTREAM_PRESETS) { (name, url) ->
                                FilterChip(
                                    selected = selectedUrl == url,
                                    onClick = { selectedUrl = url },
                                    label = { Text(name) },
                                    modifier = Modifier.testTag("login_site_${name.hashCode()}")
                                )
                            }
                        }
                        OutlinedTextField(
                            value = customLabel,
                            onValueChange = { customLabel = it.take(48) },
                            label = { Text("备注名称（可选）") },
                            placeholder = { Text("留空自动使用账号昵称") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("browser_login_label_input")
                        )
                    }
                    is BrowserLoginUiState.Starting -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                            Text("正在创建登录会话...", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    is BrowserLoginUiState.Waiting -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp)
                            Column {
                                Text("等待浏览器授权完成...", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = "剩余 ${uiState.remainingSeconds}s 自动检测",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Text(
                            text = uiState.authUrl,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { onOpenUrl(uiState.authUrl) },
                                contentPadding = CompactButtonPadding,
                                modifier = Modifier.weight(1f).testTag("reopen_login_browser_button")
                            ) {
                                Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                AutoFitText(text = "打开浏览器", maxFontSize = 13.sp, minFontSize = 9.5.sp)
                            }
                            OutlinedButton(
                                onClick = {
                                    clipboard.setText(AnnotatedString(uiState.authUrl))
                                    onCopied("已复制登录链接")
                                },
                                contentPadding = CompactButtonPadding,
                                modifier = Modifier.testTag("copy_login_url_button")
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = "复制链接", modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                    is BrowserLoginUiState.Success -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = null,
                                tint = sem.healthy,
                                modifier = Modifier.size(28.dp)
                            )
                            Column {
                                Text("登录成功并已加入号池", style = MaterialTheme.typography.titleSmall, color = sem.healthy)
                                Text(
                                    text = "${uiState.accountLabel} · ${uiState.maskedToken}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = MonoFontFamily),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    is BrowserLoginUiState.Failed -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = sem.danger,
                                modifier = Modifier.size(24.dp)
                            )
                            Text(
                                text = uiState.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = sem.danger
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            when (uiState) {
                is BrowserLoginUiState.Idle -> {
                    Button(
                        onClick = { onStartLogin(selectedUrl, customLabel) },
                        modifier = Modifier.testTag("start_browser_login_button")
                    ) {
                        Text("去浏览器登录")
                    }
                }
                is BrowserLoginUiState.Failed -> {
                    Button(
                        onClick = { onStartLogin(selectedUrl, customLabel) },
                        modifier = Modifier.testTag("retry_browser_login_button")
                    ) {
                        Text("重试")
                    }
                }
                is BrowserLoginUiState.Success -> {
                    Button(
                        onClick = onDismiss,
                        modifier = Modifier.testTag("done_browser_login_button")
                    ) {
                        Text("完成")
                    }
                }
                else -> {}
            }
        },
        dismissButton = {
            if (uiState !is BrowserLoginUiState.Success) {
                TextButton(
                    onClick = {
                        onCancel()
                        onDismiss()
                    }
                ) {
                    Text(if (uiState is BrowserLoginUiState.Waiting) "取消登录" else "关闭")
                }
            }
        }
    )
}
