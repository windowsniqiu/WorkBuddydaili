package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.PaddingValues
import com.example.R
import com.example.data.TokenStatus
import com.example.ui.theme.AppTheme
import com.example.ui.theme.MonoFontFamily
import kotlinx.coroutines.delay

val CompactButtonPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)

/**
 * Single-line text that automatically shrinks down to [minFontSize] when constrained,
 * preventing clipped or wrapped button labels on narrow screens or larger system font scales.
 */
@Composable
fun AutoFitText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    style: TextStyle = MaterialTheme.typography.labelLarge,
    maxFontSize: TextUnit = style.fontSize.takeIf { it != TextUnit.Unspecified } ?: 13.sp,
    minFontSize: TextUnit = 9.5.sp,
    textAlign: TextAlign? = null,
    maxLines: Int = 1
) {
    var currentSize by remember(text, maxFontSize) { mutableStateOf(maxFontSize) }

    Text(
        text = text,
        modifier = modifier,
        color = color,
        style = style.copy(fontSize = currentSize, lineHeight = currentSize * 1.25f),
        maxLines = maxLines,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        textAlign = textAlign,
        onTextLayout = { result ->
            if (result.didOverflowWidth && currentSize > minFontSize) {
                val next = (currentSize.value - 0.5f).coerceAtLeast(minFontSize.value).sp
                if (next != currentSize) {
                    currentSize = next
                }
            }
        }
    )
}

@Composable
fun TelemetryCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    borderColor: Color = MaterialTheme.colorScheme.outlineVariant,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            content = content
        )
    }
}

@Composable
fun TokenStatusBadge(
    status: TokenStatus,
    modifier: Modifier = Modifier
) {
    val sem = AppTheme.semantic
    val (bg, fg) = when (status) {
        TokenStatus.ACTIVE -> sem.healthyContainer to sem.healthy
        TokenStatus.COOLDOWN -> sem.cooldownContainer to sem.cooldown
        TokenStatus.EXPIRED, TokenStatus.INVALID -> sem.dangerContainer to sem.danger
        TokenStatus.DISABLED -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(99.dp),
        color = bg
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(fg)
            )
            Text(
                text = status.labelZh,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                color = fg,
                maxLines = 1
            )
        }
    }
}

@Composable
fun SparklineChart(
    buckets: List<Int>,
    modifier: Modifier = Modifier,
    lineColor: Color = MaterialTheme.colorScheme.primary
) {
    val safeData = if (buckets.isEmpty()) List(20) { 0 } else buckets
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val topPad = 6.dp.toPx()
        val bottomPad = 4.dp.toPx()
        val chartH = (h - topPad - bottomPad).coerceAtLeast(1f)
        val maxVal = (safeData.maxOrNull() ?: 1).coerceAtLeast(1).toFloat()

        drawLine(
            color = gridColor,
            start = Offset(0f, h - bottomPad),
            end = Offset(w, h - bottomPad),
            strokeWidth = 1.dp.toPx()
        )

        val stepX = if (safeData.size > 1) w / (safeData.size - 1) else w
        val linePath = Path()
        val fillPath = Path()

        safeData.forEachIndexed { idx, value ->
            val x = idx * stepX
            val y = topPad + chartH * (1f - (value / maxVal))
            if (idx == 0) {
                linePath.moveTo(x, y)
                fillPath.moveTo(x, h - bottomPad)
                fillPath.lineTo(x, y)
            } else {
                linePath.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        fillPath.lineTo(w, h - bottomPad)
        fillPath.close()

        drawPath(
            path = fillPath,
            brush = Brush.verticalGradient(
                colors = listOf(lineColor.copy(alpha = 0.22f), Color.Transparent)
            )
        )
        drawPath(
            path = linePath,
            color = lineColor,
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

@Composable
fun PoolDistributionBar(
    active: Int,
    cooldown: Int,
    abnormal: Int,
    disabled: Int,
    modifier: Modifier = Modifier
) {
    val sem = AppTheme.semantic
    val total = (active + cooldown + abnormal + disabled).coerceAtLeast(1)
    val trackBg = MaterialTheme.colorScheme.surfaceContainerHighest
    val disabledColor = MaterialTheme.colorScheme.outline

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(6.dp)
            .clip(RoundedCornerShape(99.dp))
            .background(trackBg)
    ) {
        if (active + cooldown + abnormal + disabled > 0) {
            Row(modifier = Modifier.fillMaxSize()) {
                if (active > 0) {
                    Box(Modifier.weight(active.toFloat() / total).fillMaxSize().background(sem.healthy))
                }
                if (cooldown > 0) {
                    Box(Modifier.weight(cooldown.toFloat() / total).fillMaxSize().background(sem.cooldown))
                }
                if (abnormal > 0) {
                    Box(Modifier.weight(abnormal.toFloat() / total).fillMaxSize().background(sem.danger))
                }
                if (disabled > 0) {
                    Box(Modifier.weight(disabled.toFloat() / total).fillMaxSize().background(disabledColor))
                }
            }
        }
    }
}

@Composable
fun EndpointCopyRow(
    label: String,
    value: String,
    testTag: String,
    onCopied: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboardManager.current
    val healthy = AppTheme.semantic.healthy
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_400L)
            copied = false
        }
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(1.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(4.dp))
        IconButton(
            onClick = {
                clipboard.setText(AnnotatedString(value))
                copied = true
                onCopied("已复制：$label")
            },
            modifier = Modifier.testTag(testTag)
        ) {
            Icon(
                imageVector = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                contentDescription = stringResource(R.string.cd_copy),
                tint = if (copied) healthy else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}

@Composable
fun PasteImportDialog(
    onDismiss: () -> Unit,
    onConfirmImport: (String) -> Unit
) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("粘贴导入 Token", style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "支持 JSON、JSON 数组、ENV、CSV、label:token 或逐行 Token，自动去重。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = {
                        Text(
                            text = "eyJhbGciOi...\n账号A:eyJhbGciOi...",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily)
                        )
                    },
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = MonoFontFamily),
                    minLines = 5,
                    maxLines = 9,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("paste_token_input")
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onConfirmImport(text)
                    onDismiss()
                },
                enabled = text.isNotBlank(),
                modifier = Modifier.testTag("confirm_paste_import_button")
            ) {
                Text("导入")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
