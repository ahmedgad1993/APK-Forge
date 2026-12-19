package com.example.apkforge.ui.screens.clone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.apkforge.ui.components.GalaxyGlassCard
import com.example.ui.theme.CosmicTheme
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppNameSection(
    originalLabel: String,
    defaultNumberedLabel: String,
    appLabelState: TextFieldState
) {
    val cosmic = CosmicTheme.colors
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    val numberedChipLabel = stringResource(R.string.clone_name_chip_plus_1)
    val cloneWordChipLabel = stringResource(R.string.clone_name_chip_clone)
    val cloneWordValue = "$originalLabel ${stringResource(R.string.clone_name_suffix_clone)}"
    val targetLabel = appLabelState.text.toString()
    val isModified = targetLabel != originalLabel

    GalaxyGlassCard(accentColor = cosmic.gold) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                state = appLabelState,
                lineLimits = TextFieldLineLimits.SingleLine,
                label = { Text(stringResource(R.string.clone_custom_label)) },
                textStyle = TextStyle(
                    textDirection = TextDirection.Content,
                    color = cosmic.textPrimary
                ),
                // Constant-size trailing slot: always render Reset icon, disabled when unchanged.
                trailingIcon = {
                    IconButton(
                        onClick = { appLabelState.setTextAndPlaceCursorAtEnd(originalLabel) },
                        enabled = isModified,
                        modifier = Modifier.testTag("reset_app_name_button")
                    ) {
                        Icon(
                            Icons.Default.RestartAlt,
                            contentDescription = stringResource(R.string.clone_reset_original),
                            tint = if (isModified) cosmic.gold else cosmic.textMuted.copy(alpha = 0.35f)
                        )
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .bringIntoViewRequester(bringIntoViewRequester)
                    .onFocusEvent { fs ->
                        if (fs.isFocused) {
                            scope.launch { bringIntoViewRequester.bringIntoView() }
                        }
                    }
                    .testTag("target_label_input"),
                shape = RoundedCornerShape(12.dp)
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = targetLabel == defaultNumberedLabel,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        appLabelState.setTextAndPlaceCursorAtEnd(defaultNumberedLabel)
                    },
                    label = { Text(numberedChipLabel, fontSize = 12.sp) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("app_name_chip_plus_1")
                )
                FilterChip(
                    selected = targetLabel == cloneWordValue,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        appLabelState.setTextAndPlaceCursorAtEnd(cloneWordValue)
                    },
                    label = { Text(cloneWordChipLabel, fontSize = 12.sp) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("app_name_chip_clone")
                )
                FilterChip(
                    selected = targetLabel == originalLabel,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        appLabelState.setTextAndPlaceCursorAtEnd(originalLabel)
                    },
                    label = { Text(stringResource(R.string.clone_icon_mode_none), fontSize = 12.sp) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("app_name_chip_original")
                )
            }
        }
    }
}
