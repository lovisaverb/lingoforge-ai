package com.englishcoach.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.englishcoach.app.core.audio.SttRouteDecision
import com.englishcoach.app.core.domain.DiffKind
import com.englishcoach.app.core.domain.DiffSegment
import com.englishcoach.app.core.llm.displayLabel
import com.englishcoach.app.core.model.ProviderId
import com.englishcoach.app.feature.exam.ScheduleCardData
import com.englishcoach.app.ui.theme.EvalGreen
import com.englishcoach.app.ui.theme.EvalRed

@Composable
fun WordDiffText(segments: List<DiffSegment>, modifier: Modifier = Modifier) {
    val annotated = buildAnnotatedString {
        segments.forEachIndexed { idx, seg ->
            if (idx > 0) append(" ")
            when (seg.kind) {
                DiffKind.UNCHANGED -> append(seg.text)
                DiffKind.REMOVED -> withStyle(
                    SpanStyle(
                        color = EvalRed,
                        textDecoration = TextDecoration.LineThrough,
                        fontWeight = FontWeight.Medium
                    )
                ) { append(seg.text) }
                DiffKind.ADDED -> withStyle(
                    SpanStyle(
                        color = EvalGreen,
                        fontWeight = FontWeight.Bold
                    )
                ) { append(seg.text) }
            }
        }
    }
    Text(annotated, style = MaterialTheme.typography.bodyMedium, modifier = modifier)
}

@Composable
fun ToeicVectorSceneIllustration(sceneId: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(170.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFFE9F0F4))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(14.dp))
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            if (sceneId == "office_meeting") {
                // Wall & presentation screen
                drawRect(Color(0xFFF6F9FB), topLeft = Offset.Zero, size = Size(w, h * 0.65f))
                drawRoundRect(Color(0xFF1F3A52), topLeft = Offset(w * 0.25f, h * 0.08f), size = Size(w * 0.5f, h * 0.38f), cornerRadius = CornerRadius(12f, 12f))
                // Chart bars on screen
                drawRect(Color(0xFF4CD8C8), topLeft = Offset(w * 0.32f, h * 0.26f), size = Size(w * 0.06f, h * 0.14f))
                drawRect(Color(0xFFFFC857), topLeft = Offset(w * 0.42f, h * 0.20f), size = Size(w * 0.06f, h * 0.20f))
                drawRect(Color(0xFF6DA9E4), topLeft = Offset(w * 0.52f, h * 0.15f), size = Size(w * 0.06f, h * 0.25f))
                // Conference table
                drawRoundRect(Color(0xFF8D6E63), topLeft = Offset(w * 0.14f, h * 0.60f), size = Size(w * 0.72f, h * 0.22f), cornerRadius = CornerRadius(20f, 20f))
                // Laptop + mugs
                drawRect(Color(0xFFCFD8DC), topLeft = Offset(w * 0.28f, h * 0.52f), size = Size(w * 0.14f, h * 0.08f))
                drawCircle(Color(0xFFFFFFFF), radius = 12f, center = Offset(w * 0.56f, h * 0.57f))
                drawCircle(Color(0xFFE07A5F), radius = 12f, center = Offset(w * 0.66f, h * 0.57f))
                // People silhouettes
                drawCircle(Color(0xFF2D4A63), radius = 20f, center = Offset(w * 0.20f, h * 0.45f))
                drawCircle(Color(0xFF3E6B64), radius = 20f, center = Offset(w * 0.78f, h * 0.45f))
            } else {
                // Cafe counter scene
                drawRect(Color(0xFFFDF6EE), topLeft = Offset.Zero, size = Size(w, h))
                // Menu board
                drawRoundRect(Color(0xFF2B2D42), topLeft = Offset(w * 0.12f, h * 0.08f), size = Size(w * 0.46f, h * 0.34f), cornerRadius = CornerRadius(10f, 10f))
                drawRect(Color(0xFFEAE2B7), topLeft = Offset(w * 0.16f, h * 0.14f), size = Size(w * 0.28f, 8f))
                drawRect(Color(0xFFEAE2B7), topLeft = Offset(w * 0.16f, h * 0.24f), size = Size(w * 0.22f, 8f))
                // "CASH ONLY" sign on counter
                drawRoundRect(Color(0xFFFFD166), topLeft = Offset(w * 0.66f, h * 0.36f), size = Size(w * 0.20f, h * 0.18f), cornerRadius = CornerRadius(8f, 8f))
                // Espresso machine + pastry case
                drawRoundRect(Color(0xFF6D7278), topLeft = Offset(w * 0.10f, h * 0.46f), size = Size(w * 0.20f, h * 0.20f), cornerRadius = CornerRadius(10f, 10f))
                drawRoundRect(Color(0xFFB5E2FA), topLeft = Offset(w * 0.36f, h * 0.48f), size = Size(w * 0.24f, h * 0.18f), cornerRadius = CornerRadius(8f, 8f))
                // Countertop
                drawRect(Color(0xFF6F4E37), topLeft = Offset(0f, h * 0.66f), size = Size(w, h * 0.34f))
            }
        }
        Surface(
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(8.dp)
        ) {
            Text(
                text = if (sceneId == "office_meeting") "會議室簡報場景" else "精品咖啡廳櫃檯（含 Cash Only 標示）",
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }
}

@Composable
fun ScheduleAgendaCard(data: ScheduleCardData, modifier: Modifier = Modifier) {
    ElevatedCard(modifier = modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(data.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(data.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            HorizontalDivider()
            data.rows.forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        row.time,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.width(88.dp)
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(row.item, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        if (row.note.isNotBlank()) {
                            Text(row.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun PrivacyFirstLaunchDialog(
    onAccept: () -> Unit
) {
    AlertDialog(
        onDismissRequest = {},
        title = { Text("隱私與資料傳送說明") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("1. 所有對話紀錄、角色卡、錯題本與考場錄音皆僅存於本機，且已全面停用 Android 系統雲端自動備份。")
                Text("2. 您的文字／轉錄內容僅會在發起 AI 回應、批改或雲端語音時，直接傳送給您於「設定」自行填寫並授權的 AI 供應商。")
                Text("3. 日常語音輸入優先使用手機本機離線辨識；若需使用系統雲端辨識，將另行徵求您的明示同意。")
            }
        },
        confirmButton = {
            Button(onClick = onAccept) { Text("我已了解並開始使用") }
        }
    )
}

@Composable
fun SttConsentOrFallbackDialog(
    decision: SttRouteDecision,
    onAgreeCloudStt: () -> Unit,
    onOpenOfflineDownload: () -> Unit,
    onDismissToKeyboard: () -> Unit
) {
    val (msg, canDownload, canCloud) = when (decision) {
        is SttRouteDecision.RequireConsentOrOfflineFallback ->
            Triple(decision.reasonZh, decision.canOpenLanguageDownload, true)
        is SttRouteDecision.FailedClosed ->
            Triple(decision.errorMessageZh, decision.canOfferDownload, decision.canOfferCloudConsent)
        is SttRouteDecision.UseOnDevice,
        is SttRouteDecision.UseSystemCloudWithConsent -> return
    }

    AlertDialog(
        onDismissRequest = onDismissToKeyboard,
        title = { Text("離線語音辨識隱私確認") },
        text = { Text(msg) },
        confirmButton = {
            if (canCloud) {
                Button(onClick = onAgreeCloudStt) { Text("同意使用系統雲端語音") }
            }
        },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (canDownload) {
                    OutlinedButton(onClick = onOpenOfflineDownload) { Text("下載離線包") }
                }
                TextButton(onClick = onDismissToKeyboard) { Text("改用鍵盤打字") }
            }
        }
    )
}

@Composable
fun CrossProviderSwitchDialog(
    failedMessage: String,
    availableProviders: List<ProviderId>,
    onSelectFallback: (ProviderId) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("目前供應商執行失敗") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(failedMessage)
                Text(
                    "為保護隱私，App 不會在未經授權前私自將內容轉送給其他供應商。本地資料已保留，請選擇：",
                    style = MaterialTheme.typography.bodySmall
                )
                availableProviders.forEach { pid ->
                    OutlinedButton(
                        onClick = { onSelectFallback(pid) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("授權改用 ${pid.displayLabel()} 重試")
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("暫不切換") }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <T> LabeledExposedDropdown(
    label: String,
    selectedText: String,
    options: List<T>,
    optionLabel: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    fieldTestTag: String? = null
) {
    var expanded by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val colors = ExposedDropdownMenuDefaults.outlinedTextFieldColors()
    val textColor = if (enabled) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    }
    ExposedDropdownMenuBox(
        expanded = expanded && enabled,
        onExpandedChange = { want -> if (enabled) expanded = want },
        modifier = modifier.fillMaxWidth()
    ) {
        val anchorMod = Modifier
            .menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable, enabled = enabled)
            .fillMaxWidth()
            .let { if (fieldTestTag != null) it.testTag(fieldTestTag) else it }
        Box(
            modifier = anchorMod.defaultMinSize(
                minWidth = OutlinedTextFieldDefaults.MinWidth,
                minHeight = OutlinedTextFieldDefaults.MinHeight
            ),
            propagateMinConstraints = true
        ) {
            OutlinedTextFieldDefaults.DecorationBox(
                value = selectedText.ifEmpty { " " },
                innerTextField = {
                    Text(
                        text = selectedText,
                        style = MaterialTheme.typography.bodyLarge.copy(color = textColor),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth()
                    )
                },
                enabled = enabled,
                singleLine = true,
                visualTransformation = VisualTransformation.None,
                interactionSource = interactionSource,
                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded && enabled) },
                colors = colors
            )
        }
        ExposedDropdownMenu(
            expanded = expanded && enabled,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { opt ->
                DropdownMenuItem(
                    text = { Text(optionLabel(opt)) },
                    onClick = {
                        onSelect(opt)
                        expanded = false
                    }
                )
            }
        }
    }
}
