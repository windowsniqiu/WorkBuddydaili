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
import com.example.R
import com.example.data.ProxyConfig
import com.example.ui.components.EndpointCopyRow
import com.example.ui.components.TelemetryCard
import com.example.ui.theme.AmberCooldown
import com.example.ui.theme.MonoFontFamily

@Composable
fun SettingsScreen(
    config: ProxyConfig,
    isServerRunning: Boolean,
    lanIp: String?,
    onSaveConfig: (ProxyConfig, Boolean) -> Unit,
    onRegenerateAdminPassword: () -> Unit,
    onRegenerateProxyApiKey: () -> Unit,
    onCopied: (String) -> Unit
) {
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
    var darkTheme by remember(config.darkTheme) { mutableStateOf(config.darkTheme) }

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
                .widthIn(max = 760.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Column {
                    Text(
                        text = "代理与安全设置",
                        style = MaterialTheme.typography.headlineMedium
                    )
                    Text(
                        text = "上游转发规则、Token 剔除策略与 Web 后台密码管理",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Server & Upstream Card
            item {
                TelemetryCard(modifier = Modifier.fillMaxWidth()) {
                    Text(text = "服务监听与上游配置", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(10.dp))

                    SwitchSettingRow(
                        title = "允许局域网访问 (0.0.0.0)",
                        subtitle = if (bindLan) "同 Wi-Fi 设备可访问代理与 Web 后台" else "仅限本机回环 (127.0.0.1) 访问（更安全）",
                        checked = bindLan,
                        onCheckedChange = { bindLan = it },
                        testTag = "switch_bind_lan"
                    )
                    if (bindLan) {
                        Text(
                            text = "提示：开放局域网后建议开启 Proxy API Key 并妥善保管 Web 后台密码。",
                            style = MaterialTheme.typography.labelSmall,
                            color = AmberCooldown,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = portText,
                        onValueChange = { portText = it.filter(Char::isDigit).take(5) },
                        label = { Text("本地监听端口 (1024-65535)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_port_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    Text(
                        text = "上游预设地址",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(ProxyConfig.UPSTREAM_PRESETS) { (name, url) ->
                            FilterChip(
                                selected = upstreamUrl.trimEnd('/') == url,
                                onClick = { upstreamUrl = url },
                                label = { Text(name) }
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = upstreamUrl,
                        onValueChange = { upstreamUrl = it },
                        label = { Text("上游 Base URL") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("settings_upstream_input")
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    SwitchSettingRow(
                        title = "路径重写 (/v1/* → /v2/*)",
                        subtitle = "自动将 OpenAI 兼容的 /v1/chat/completions 映射到 WorkBuddy /v2/chat/completions",
                        checked = rewriteV1ToV2,
                        onCheckedChange = { rewriteV1ToV2 = it },
                        testTag = "switch_rewrite_v1_v2"
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = probePath,
                        onValueChange = { probePath = it },
                        label = { Text("健康检测路径") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = defaultDomain,
                        onValueChange = { defaultDomain = it },
                        label = { Text("可选 X-Domain 请求头") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = userAgent,
                        onValueChange = { userAgent = it },
                        label = { Text("自定义 User-Agent") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Security & Auth Card
            item {
                TelemetryCard(modifier = Modifier.fillMaxWidth()) {
                    Text(text = "鉴权与访问控制", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = adminPassword,
                        onValueChange = { adminPassword = it },
                        label = { Text("Web 后台管理密码") },
                        singleLine = true,
                        visualTransformation = if (showAdminPass) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            Row {
                                IconButton(onClick = { showAdminPass = !showAdminPass }) {
                                    Icon(
                                        imageVector = if (showAdminPass) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = stringResource(R.string.cd_visibility),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(onClick = {
                                    clipboard.setText(AnnotatedString(adminPassword))
                                    onCopied("已复制 Web 后台密码")
                                }) {
                                    Icon(
                                        imageVector = Icons.Rounded.ContentCopy,
                                        contentDescription = stringResource(R.string.cd_copy),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(
                                    onClick = onRegenerateAdminPassword,
                                    modifier = Modifier.testTag("regen_admin_pass_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Autorenew,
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
                    SwitchSettingRow(
                        title = "要求客户端校验 Proxy API Key",
                        subtitle = "开启后请求 /v1/* 必须携带下方 Authorization Bearer 密钥",
                        checked = requireProxyKey,
                        onCheckedChange = { requireProxyKey = it },
                        testTag = "switch_require_proxy_key"
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = proxyApiKey,
                        onValueChange = { proxyApiKey = it },
                        label = { Text("客户端 Proxy API Key") },
                        singleLine = true,
                        visualTransformation = if (showProxyKey) VisualTransformation.None else PasswordVisualTransformation(),
                        trailingIcon = {
                            Row {
                                IconButton(onClick = { showProxyKey = !showProxyKey }) {
                                    Icon(
                                        imageVector = if (showProxyKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                        contentDescription = stringResource(R.string.cd_visibility),
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                IconButton(
                                    onClick = onRegenerateProxyApiKey,
                                    modifier = Modifier.testTag("regen_proxy_key_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Autorenew,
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

            // Token Rotation & Eviction Policy
            item {
                TelemetryCard(modifier = Modifier.fillMaxWidth()) {
                    Text(text = "Token 轮询与自动剔除策略", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(10.dp))

                    SwitchSettingRow(
                        title = "遇到 HTTP 401/403 立即剔除",
                        subtitle = "鉴权失效时马上将该 Token 移出轮询池并无缝切换下一凭据",
                        checked = evictOn401,
                        onCheckedChange = { evictOn401 = it },
                        testTag = "switch_evict_401"
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        OutlinedTextField(
                            value = maxFailuresText,
                            onValueChange = { maxFailuresText = it.filter(Char::isDigit).take(2) },
                            label = { Text("连续失败阈值") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = cooldownText,
                            onValueChange = { cooldownText = it.filter(Char::isDigit).take(4) },
                            label = { Text("429 冷却(秒)") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = maxRetriesText,
                            onValueChange = { maxRetriesText = it.filter(Char::isDigit).take(1) },
                            label = { Text("最大故障重试") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    SwitchSettingRow(
                        title = "深色控制台外观",
                        subtitle = "切换深色黑曜石 / 浅色高对比主题",
                        checked = darkTheme,
                        onCheckedChange = { darkTheme = it },
                        testTag = "switch_dark_theme"
                    )
                }
            }

            // Save Button
            item {
                Button(
                    onClick = {
                        val updated = config.copy(
                            bindHost = if (bindLan) "0.0.0.0" else "127.0.0.1",
                            port = portText.toIntOrNull()?.coerceIn(1024, 65535) ?: config.port,
                            upstreamBaseUrl = upstreamUrl.trim().trimEnd('/'),
                            rewriteV1ToV2 = rewriteV1ToV2,
                            healthProbePath = probePath.trim().ifBlank { "/v2/models" },
                            requireProxyApiKey = requireProxyKey,
                            proxyApiKey = proxyApiKey.trim(),
                            adminPassword = adminPassword.trim().ifBlank { config.adminPassword },
                            evictOnUnauthorized = evictOn401,
                            maxConsecutiveFailures = maxFailuresText.toIntOrNull()?.coerceIn(1, 10) ?: 3,
                            rateLimitCooldownSeconds = cooldownText.toIntOrNull()?.coerceIn(10, 3600) ?: 60,
                            maxRetryAttempts = maxRetriesText.toIntOrNull()?.coerceIn(1, 8) ?: 3,
                            customUserAgent = userAgent.trim(),
                            defaultDomain = defaultDomain.trim(),
                            darkTheme = darkTheme
                        )
                        val needsRestart = updated.bindHost != config.bindHost || updated.port != config.port
                        onSaveConfig(updated, needsRestart && isServerRunning)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("save_settings_button")
                ) {
                    Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (isServerRunning) "保存设置（端口变动将自动重启）" else "保存设置")
                }
            }

            // Quick cURL test card
            item {
                TelemetryCard(modifier = Modifier.fillMaxWidth()) {
                    Text(text = "快速测试命令 (cURL)", style = MaterialTheme.typography.titleMedium)
                    Spacer(modifier = Modifier.height(8.dp))
                    EndpointCopyRow(
                        label = "复制后在终端测试 SSE 流式转发",
                        value = curlSnippet,
                        testTag = "copy_curl_button",
                        onCopied = onCopied
                    )
                }
            }

            item { Spacer(modifier = Modifier.height(14.dp)) }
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
            Text(text = title, style = MaterialTheme.typography.titleSmall)
            Text(
                text = subtitle,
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
