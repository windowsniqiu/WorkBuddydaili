package com.example.ui.screens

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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.ProxyConfig
import com.example.data.ThemeMode
import com.example.ui.components.AutoFitText
import com.example.ui.components.EndpointCopyRow
import com.example.ui.components.TelemetryCard
import com.example.ui.theme.AppTheme
import com.example.ui.theme.MonoFontFamily

@Composable
fun SettingsScreen(
    config: ProxyConfig,
    isServerRunning: Boolean,
    lanIp: String?,
    onSetThemeMode: (ThemeMode) -> Unit,
    onSaveConfig: (ProxyConfig, Boolean) -> Unit,
    onRegenerateAdminPassword: () -> Unit,
    onRegenerateProxyApiKey: () -> Unit,
    onCopied: (String) -> Unit
) {
    val sem = AppTheme.semantic
    val clipboard = LocalClipboardManager.current

    var bindLan by remember(config.bindHost) { mutableStateOf(config.bindHost == "0.0.0.0") }
    var portText by remember(config.port) { mutableStateOf(config.port.toString()) }
    var upstreamUrl by remember(config.upstreamBaseUrl) { mutableStateOf(config.upstreamBaseUrl) }
    var rewriteV1ToV2 by remember(config.rewriteV1ToV2) { mutableStateOf(config.rewriteV1ToV2) }
    var probePath by remember(config.healthProbePath) { mutableStateOf(config.healthProbePath) }
    var requireProxyKey by remember(config.requireProxyApiKey) { mutableStateOf(config.requireProxyApiKey) }
    var proxyApiKey by remember(config.proxyApiKey) { mutableStateOf(config.proxyApiKey) }
    var adminPassword by remember(config.adminPassword) { mutableStateOf(config.adminPassword) }
    var evictOn401 by remember(config.evictOnUnauthorized) { mutableStateOf(config.evictOnUnauthorized) }
    var maxFailuresText by remember(config.maxConsecutiveFailures) { mutableStateOf(config.maxConsecutiveFailures.toString()) }
    var cooldownText by remember(config.rateLimitCooldownSeconds) { mutableStateOf(config.rateLimitCooldownSeconds.toString()) }
    var maxRetriesText by remember(config.maxRetryAttempts) { mutableStateOf(config.maxRetryAttempts.toString()) }
    var userAgent by remember(config.customUserAgent) { mutableStateOf(config.customUserAgent) }
    var defaultDomain by remember(config.defaultDomain) { mutableStateOf(config.defaultDomain) }

    var showAdminPass by remember { mutableStateOf(false) }
    var showProxyKey by remember { mutableStateOf(false) }

    LaunchedEffect(config.adminPassword) { adminPassword = config.adminPassword }
    LaunchedEffect(config.proxyApiKey) { proxyApiKey = config.proxyApiKey }

    val displayHost = if (config.bindHost == "0.0.0.0" && !lanIp.isNullOrBlank()) lanIp else "127.0.0.1"
    val curlSnippet = remember(displayHost, config.port, config.requireProxyApiKey, config.proxyApiKey) {
        val authLine = if (config.requireProxyApiKey && config.proxyApiKey.isNotBlank()) {
            "  -H \"Authorization: Bearer ${config.proxyApiKey}\" \\\n"
        } else {
            ""
        }
        "curl -X POST http://$displayHost:${config.port}/v1/chat/completions \\\n" +
            authLine +
            "  -H \"Content-Type: application/json\" \\\n" +
            "  -d '{\"model\":\"deepseek-v3\",\"messages\":[{\"role\":\"user\",\"content\":\"你好\"}],\"stream\":true}'"
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 680.dp),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text("设置", style = MaterialTheme.typography.headlineMedium)
            }

            // Appearance (instant apply)
            item {
                TelemetryCard(modifier = Modifier.fillMaxWidth()) {
                    Text("外观主题", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = config.themeMode == mode,
                                onClick = { onSetThemeMode(mode) },
                                label = {
                                    AutoFitText(
                                        text = mode.labelZh,
                                        maxFontSize = 13.sp,
                                        minFontSize = 10.sp
                                    )
                                },
                                modifier = Modifier.testTag("theme_mode_${mode.name.lowercase()}")
                            )
                        }
                    }
                }
            }

            // Server & Upstream
            item {
                TelemetryCard(modifier = Modifier.fillMaxWidth()) {
                    Text("服务与上游", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(10.dp))

                    SwitchSettingRow(
                        title = "局域网监听 (0.0.0.0)",
                        subtitle = if (bindLan) "同 Wi-Fi 设备可访问代理与 Web 后台" else "仅本机回环 (127.0.0.1)",
                        checked = bindLan,
                        onCheckedChange = { bindLan = it },
                        testTag = "switch_bind_lan"
                    )
                    if (bindLan) {
                        Text(
                            text = "建议同时开启 Proxy API Key 保护转发接口",
                            style = MaterialTheme.typography.labelSmall,
                            color = sem.cooldown,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    OutlinedTextField(
                        value = portText,
                        onValueChange = { portText = it.filter(Char::isDigit).take(5) },
                        label = { Text("监听端口") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("settings_port_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(ProxyConfig.UPSTREAM_PRESETS) { (name, url) ->
                            FilterChip(
                                selected = upstreamUrl.trimEnd('/') == url,
                                onClick = { upstreamUrl = url },
                                label = { Text(name) }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    OutlinedTextField(
                        value = upstreamUrl,
                        onValueChange = { upstreamUrl = it },
                        label = { Text("上游 Base URL") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                        modifier = Modifier.fillMaxWidth().testTag("settings_upstream_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    SwitchSettingRow(
                        title = "路径重写 (/v1 → /v2)",
                        subtitle = "自动适配 WorkBuddy 接口路径",
                        checked = rewriteV1ToV2,
                        onCheckedChange = { rewriteV1ToV2 = it },
                        testTag = "switch_rewrite_v1_v2"
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = probePath,
                        onValueChange = { probePath = it },
                        label = { Text("健康检测路径（404 自动回退）") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = defaultDomain,
                        onValueChange = { defaultDomain = it },
                        label = { Text("可选 X-Domain 头") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = userAgent,
                        onValueChange = { userAgent = it },
                        label = { Text("User-Agent") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Security
            item {
                TelemetryCard(modifier = Modifier.fillMaxWidth()) {
                    Text("安全与鉴权", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = adminPassword,
                        onValueChange = { adminPassword = it },
                        label = { Text("Web 后台密码") },
                        singleLine = true,
                        visualTransformation = if (showAdminPass) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            Row {
                                IconButton(onClick = { showAdminPass = !showAdminPass }) {
                                    Icon(
                                        if (showAdminPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = stringResource(R.string.cd_visibility),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(onClick = {
                                    clipboard.setText(AnnotatedString(adminPassword))
                                    onCopied("已复制后台密码")
                                }) {
                                    Icon(
                                        Icons.Rounded.ContentCopy,
                                        contentDescription = stringResource(R.string.cd_copy),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(
                                    onClick = onRegenerateAdminPassword,
                                    modifier = Modifier.testTag("regen_admin_pass_button")
                                ) {
                                    Icon(
                                        Icons.Rounded.Autorenew,
                                        contentDescription = stringResource(R.string.cd_regenerate),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(12.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Spacer(modifier = Modifier.height(10.dp))

                    SwitchSettingRow(
                        title = "客户端 API Key 校验",
                        subtitle = "要求 /v1/* 请求携带 Authorization Bearer",
                        checked = requireProxyKey,
                        onCheckedChange = { requireProxyKey = it },
                        testTag = "switch_require_proxy_key"
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = proxyApiKey,
                        onValueChange = { proxyApiKey = it },
                        label = { Text("Proxy API Key") },
                        singleLine = true,
                        visualTransformation = if (showProxyKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            Row {
                                IconButton(onClick = { showProxyKey = !showProxyKey }) {
                                    Icon(
                                        if (showProxyKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = stringResource(R.string.cd_visibility),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(
                                    onClick = onRegenerateProxyApiKey,
                                    modifier = Modifier.testTag("regen_proxy_key_button")
                                ) {
                                    Icon(
                                        Icons.Rounded.Autorenew,
                                        contentDescription = stringResource(R.string.cd_regenerate),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Token Rotation Policy
            item {
                TelemetryCard(modifier = Modifier.fillMaxWidth()) {
                    Text("轮询与剔除", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(10.dp))
                    SwitchSettingRow(
                        title = "401/403 立即剔除",
                        subtitle = "鉴权失效时直接移出轮询池",
                        checked = evictOn401,
                        onCheckedChange = { evictOn401 = it },
                        testTag = "switch_evict_401"
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = maxFailuresText,
                            onValueChange = { maxFailuresText = it.filter(Char::isDigit).take(2) },
                            label = { Text("失败阈值") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = cooldownText,
                            onValueChange = { cooldownText = it.filter(Char::isDigit).take(4) },
                            label = { Text("冷却(秒)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = maxRetriesText,
                            onValueChange = { maxRetriesText = it.filter(Char::isDigit).take(1) },
                            label = { Text("重试次数") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            item {
                Button(
                    onClick = {
                        val updated = config.copy(
                            bindHost = if (bindLan) "0.0.0.0" else "127.0.0.1",
                            port = portText.toIntOrNull()?.coerceIn(1024, 65535) ?: config.port,
                            upstreamBaseUrl = upstreamUrl.trim().trimEnd('/'),
                            rewriteV1ToV2 = rewriteV1ToV2,
                            healthProbePath = probePath.trim().ifBlank { "/v3/config" },
                            requireProxyApiKey = requireProxyKey,
                            proxyApiKey = proxyApiKey.trim(),
                            adminPassword = adminPassword.trim().ifBlank { config.adminPassword },
                            evictOnUnauthorized = evictOn401,
                            maxConsecutiveFailures = maxFailuresText.toIntOrNull()?.coerceIn(1, 10) ?: 3,
                            rateLimitCooldownSeconds = cooldownText.toIntOrNull()?.coerceIn(10, 3600) ?: 60,
                            maxRetryAttempts = maxRetriesText.toIntOrNull()?.coerceIn(1, 8) ?: 3,
                            customUserAgent = userAgent.trim(),
                            defaultDomain = defaultDomain.trim()
                        )
                        val needsRestart = updated.bindHost != config.bindHost || updated.port != config.port
                        onSaveConfig(updated, needsRestart && isServerRunning)
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp).testTag("save_settings_button")
                ) {
                    Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    AutoFitText(text = "保存设置", maxFontSize = 14.sp, minFontSize = 11.sp)
                }
            }

            item {
                TelemetryCard(modifier = Modifier.fillMaxWidth()) {
                    EndpointCopyRow(
                        label = "cURL 测试命令",
                        value = curlSnippet,
                        testTag = "copy_curl_button",
                        onCopied = onCopied
                    )
                }
            }
            item { Spacer(modifier = Modifier.height(8.dp)) }
        }
    }
}

@Composable
private fun SwitchSettingRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}
