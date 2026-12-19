package com.example.apkforge.ui.screens.clone

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.apkforge.model.IconLookMode
import com.example.apkforge.model.IconShape
import com.example.apkforge.ui.components.CosmicOutlinedButton
import com.example.apkforge.ui.components.GalaxyGlassCard
import com.example.ui.theme.CosmicTheme

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun IconStyleSection(
    iconLookMode: IconLookMode,
    iconShape: IconShape,
    customIconBitmap: Bitmap?,
    customIconMissing: Boolean,
    onLookModeSelected: (IconLookMode) -> Unit,
    onShapeSelected: (IconShape) -> Unit,
    onPickCustomIcon: () -> Unit
) {
    val cosmic = CosmicTheme.colors
    val haptics = LocalHapticFeedback.current
    GalaxyGlassCard(accentColor = cosmic.cyan) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(
                stringResource(R.string.clone_icon_mode_label),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = cosmic.textPrimary
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val modes = listOf(
                    IconLookMode.NONE to stringResource(R.string.clone_icon_mode_none),
                    IconLookMode.SAFE_ZONE_BADGE to stringResource(R.string.clone_icon_mode_badge),
                    IconLookMode.TINT_RECOLOR to stringResource(R.string.clone_icon_mode_tint),
                    IconLookMode.CUSTOM_IMAGE to stringResource(R.string.clone_icon_mode_custom)
                )
                modes.forEach { (mode, label) ->
                    val selected = iconLookMode == mode
                    FilterChip(
                        selected = selected,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onLookModeSelected(mode)
                        },
                        label = { Text(label, fontSize = 12.sp) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("icon_look_${mode.name.lowercase()}"),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = cosmic.cyan.copy(alpha = 0.22f),
                            selectedLabelColor = cosmic.textPrimary
                        ),
                        border = BorderStroke(1.dp, if (selected) cosmic.cyan else cosmic.glassBorder)
                    )
                }
            }

            Text(
                stringResource(R.string.clone_icon_shape_label),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = cosmic.textPrimary
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val shapes = listOf(
                    IconShape.ORIGINAL to stringResource(R.string.clone_shape_original),
                    IconShape.CIRCLE to stringResource(R.string.clone_shape_circle),
                    IconShape.SQUIRCLE to stringResource(R.string.clone_shape_squircle),
                    IconShape.ROUNDED_SQUARE to stringResource(R.string.clone_shape_rounded_square)
                )
                shapes.forEach { (shapeOpt, label) ->
                    val selected = iconShape == shapeOpt
                    FilterChip(
                        selected = selected,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onShapeSelected(shapeOpt)
                        },
                        label = { Text(label, fontSize = 12.sp) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("icon_shape_${shapeOpt.name.lowercase()}"),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = cosmic.violet.copy(alpha = 0.22f),
                            selectedLabelColor = cosmic.textPrimary
                        ),
                        border = BorderStroke(1.dp, if (selected) cosmic.violet else cosmic.glassBorder)
                    )
                }
            }
            if (iconShape != IconShape.ORIGINAL) {
                Text(
                    text = stringResource(R.string.clone_icon_shape_note),
                    fontSize = 12.sp,
                    color = cosmic.textSecondary,
                    lineHeight = 16.sp
                )
            }

            if (iconLookMode == IconLookMode.CUSTOM_IMAGE) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(cosmic.codeSurface)
                            .border(1.dp, cosmic.cyan.copy(alpha = 0.5f), RoundedCornerShape(14.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (customIconBitmap != null) {
                            Image(
                                bitmap = customIconBitmap.asImageBitmap(),
                                contentDescription = stringResource(R.string.clone_icon_mode_custom),
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(Icons.Default.Image, contentDescription = null, tint = cosmic.cyan)
                        }
                    }
                    CosmicOutlinedButton(
                        text = if (customIconBitmap != null) {
                            stringResource(R.string.clone_change_custom_icon)
                        } else {
                            stringResource(R.string.clone_pick_custom_icon)
                        },
                        icon = Icons.Default.Image,
                        accentColor = cosmic.cyan,
                        onClick = onPickCustomIcon,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("pick_custom_icon_button")
                    )
                }
                if (customIconMissing) {
                    Text(
                        text = stringResource(R.string.clone_custom_icon_required),
                        fontSize = 12.sp,
                        color = cosmic.gold
                    )
                }
            }
        }
    }
}
