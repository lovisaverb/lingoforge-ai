package com.englishcoach.app.ui.components

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.TextUnit

/**
 * 在不攔截子元件點擊與捲動的情況下，於手指放開（且未滑動超過 touchSlop）時清除焦點。
 */
fun Modifier.clearFocusOnTapOutside(focusManager: FocusManager): Modifier =
    pointerInput(focusManager) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val downPos = down.position
            var movedTooFar = false
            while (true) {
                val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                    if (!movedTooFar) {
                        focusManager.clearFocus()
                    }
                    break
                }
                if ((change.position - downPos).getDistance() > viewConfiguration.touchSlop) {
                    movedTooFar = true
                }
            }
        }
    }

/**
 * 浮動展開式底部輸入列（文字框高度優先）：
 * - 未聚焦或內容為空時為單行緊湊列，並回報收合高度給上方清單預留 bottom contentPadding。
 * - 聚焦且有內容時展開至至少 3 行高（依字體倍率動態計算），上限為內容區 60%（至少容納 3 行）。
 * - 「送出」固定於文字框右側，不與下方列搶垂直高度；可選「求救」按鈕緊湊放置於上方。
 */
@Composable
fun ExpandableOverlayInputBar(
    text: String,
    onTextChange: (String) -> Unit,
    label: String,
    placeholder: String,
    primaryButtonLabel: String,
    onPrimaryClick: () -> Unit,
    primaryEnabled: Boolean,
    maxOverlayHeight: Dp,
    modifier: Modifier = Modifier,
    secondaryButtonLabel: String? = null,
    onSecondaryClick: (() -> Unit)? = null,
    secondaryEnabled: Boolean = true,
    onCollapsedHeightChanged: (Dp) -> Unit = {},
    onLiveHeightChanged: (Dp) -> Unit = {},
    onExpandedOrFocusChanged: (Boolean) -> Unit = {},
    inputTestTag: String = "overlay_input_field",
    primaryButtonTestTag: String = "overlay_primary_button",
    secondaryButtonTestTag: String = "overlay_secondary_button"
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    var isFocused by remember { mutableStateOf(false) }
    val imeVisible = WindowInsets.ime.getBottom(density) > 0
    var wasImeVisibleWhileFocused by remember { mutableStateOf(false) }

    LaunchedEffect(isFocused, imeVisible) {
        if (!isFocused) {
            wasImeVisibleWhileFocused = false
        } else if (imeVisible) {
            wasImeVisibleWhileFocused = true
        } else if (wasImeVisibleWhileFocused) {
            wasImeVisibleWhileFocused = false
            focusManager.clearFocus()
        }
    }

    val expanded = isFocused && text.isNotEmpty()

    val bodyLineHeightDp = MaterialTheme.typography.bodyLarge.lineHeight.let { lh ->
        if (lh != TextUnit.Unspecified) with(density) { lh.toDp() } else 24.dp
    }
    val minExpandedFieldHeight = bodyLineHeightDp * 3.2f + 32.dp
    val hasSecondary = secondaryButtonLabel != null && onSecondaryClick != null
    val secondaryRowReserve = if (hasSecondary) 42.dp else 0.dp
    val containerPaddingReserve = 20.dp
    val maxFieldHeight = (maxOverlayHeight - secondaryRowReserve - containerPaddingReserve)
        .coerceAtLeast(minExpandedFieldHeight)

    Surface(
        tonalElevation = 4.dp,
        shadowElevation = 8.dp,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                }
            }
            .onSizeChanged { size ->
                val heightDp = with(density) { size.height.toDp() }
                onLiveHeightChanged(heightDp)
                if (!expanded) {
                    onCollapsedHeightChanged(heightDp)
                }
            }
            .testTag("overlay_input_surface")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val secondaryClick = onSecondaryClick
            val secondaryLabel = secondaryButtonLabel
            if (secondaryClick != null && !secondaryLabel.isNullOrBlank()) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = secondaryClick,
                        enabled = secondaryEnabled,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 1.dp, minHeight = 32.dp)
                            .testTag(secondaryButtonTestTag)
                    ) {
                        Text(
                            secondaryLabel,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val baseFieldModifier = Modifier
                    .weight(1f)
                    .onFocusChanged { focusState ->
                        isFocused = focusState.isFocused
                        onExpandedOrFocusChanged(focusState.isFocused)
                    }
                    .testTag(inputTestTag)
                val fieldModifier = if (expanded) {
                    baseFieldModifier.heightIn(min = minExpandedFieldHeight, max = maxFieldHeight)
                } else {
                    baseFieldModifier
                }

                OutlinedTextField(
                    value = text,
                    onValueChange = onTextChange,
                    label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    placeholder = { Text(placeholder, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = false,
                    minLines = if (expanded) 3 else 1,
                    maxLines = if (expanded) Int.MAX_VALUE else 1,
                    modifier = fieldModifier
                )
                FilledIconButton(
                    onClick = {
                        keyboardController?.hide()
                        focusManager.clearFocus()
                        onPrimaryClick()
                    },
                    enabled = primaryEnabled,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag(primaryButtonTestTag)
                ) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = primaryButtonLabel)
                }
            }
        }
    }
}
