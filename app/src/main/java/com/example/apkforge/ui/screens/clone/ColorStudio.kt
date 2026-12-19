package com.example.apkforge.ui.screens.clone

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.apkforge.engine.AndroidIconRasterizer
import com.example.apkforge.engine.IconPaletteHelper
import com.example.apkforge.model.IconLookMode
import com.example.apkforge.ui.components.GalaxyGlassCard
import com.example.ui.theme.CosmicTheme

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColorStudioCard(
    iconLookMode: IconLookMode,
    editingBackgroundColor: Boolean,
    selectedAccentHex: String,
    selectedBgHex: String?,
    suggestedColors: List<String>,
    recentColors: List<String>,
    sliderH: Float,
    sliderS: Float,
    sliderV: Float,
    onEditAccent: () -> Unit,
    onEditBackground: () -> Unit,
    onClearBackground: () -> Unit,
    onSelectHex: (String) -> Unit,
    onHsvChanged: (Float, Float, Float) -> Unit
) {
    val cosmic = CosmicTheme.colors
    val activeHexString = if (editingBackgroundColor) (selectedBgHex ?: "#1E293B") else selectedAccentHex
    val activeArgb = IconPaletteHelper.parseHexOrNull(activeHexString) ?: 0xFF22D3EE.toInt()

    GalaxyGlassCard(accentColor = cosmic.gold) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Palette, contentDescription = null, tint = cosmic.gold, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.clone_color_picker_title),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = cosmic.gold
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = !editingBackgroundColor,
                    onClick = onEditAccent,
                    label = { Text(stringResource(R.string.clone_color_target_accent), fontSize = 12.sp) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("color_target_accent")
                )
                FilterChip(
                    selected = editingBackgroundColor,
                    onClick = onEditBackground,
                    label = { Text(stringResource(R.string.clone_color_target_bg), fontSize = 12.sp) },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("color_target_bg")
                )
                if (selectedBgHex != null) {
                    TextButton(
                        onClick = onClearBackground,
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.clone_color_clear_bg), fontSize = 12.sp, color = cosmic.rose)
                    }
                }
            }

            if (suggestedColors.isNotEmpty()) {
                Text(stringResource(R.string.clone_color_suggested), fontSize = 12.sp, color = cosmic.textSecondary)
                ColorChipRow(
                    colorsHex = suggestedColors,
                    selectedHex = activeHexString,
                    onSelectHex = onSelectHex
                )
            }

            if (recentColors.isNotEmpty()) {
                Text(stringResource(R.string.clone_color_recent), fontSize = 12.sp, color = cosmic.textSecondary)
                ColorChipRow(
                    colorsHex = recentColors,
                    selectedHex = activeHexString,
                    onSelectHex = onSelectHex
                )
            }

            // LTR-locked HueSlider using Slider(track = ...) so thumb position ALWAYS matches track color
            HueSlider(
                hue = sliderH,
                activeArgb = activeArgb,
                onHueChange = { newHue -> onHsvChanged(newHue, sliderS, sliderV) }
            )

            // Compact LTR-locked Saturation / Value 2D pad + exact sliders for TalkBack / precision
            SvPad(
                hue = sliderH,
                sat = sliderS,
                value = sliderV,
                onSvChange = { s, v -> onHsvChanged(sliderH, s, v) }
            )

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${stringResource(R.string.clone_color_sat)} ${(sliderS * 100).toInt()}%",
                        fontSize = 12.sp,
                        color = cosmic.textSecondary
                    )
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Slider(
                            value = sliderS,
                            onValueChange = { onHsvChanged(sliderH, it, sliderV) },
                            valueRange = 0f..1f,
                            modifier = Modifier.testTag("color_sat_slider")
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${stringResource(R.string.clone_color_val)} ${(sliderV * 100).toInt()}%",
                        fontSize = 12.sp,
                        color = cosmic.textSecondary
                    )
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Slider(
                            value = sliderV,
                            onValueChange = { onHsvChanged(sliderH, sliderS, it) },
                            valueRange = 0.08f..1f,
                            modifier = Modifier.testTag("color_val_slider")
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(activeArgb))
                        .border(1.5.dp, cosmic.glassBorder, RoundedCornerShape(10.dp))
                )
                Text(
                    text = activeHexString.uppercase(),
                    fontSize = 12.sp,
                    color = cosmic.textSecondary,
                    fontWeight = FontWeight.Medium
                )
                if (iconLookMode == IconLookMode.SAFE_ZONE_BADGE) {
                    val accentInt = IconPaletteHelper.parseHexOrNull(selectedAccentHex) ?: 0xFF22D3EE.toInt()
                    val lum = AndroidIconRasterizer.relativeLuminance(accentInt)
                    val haloInt = if (lum > 0.55f) 0xFF080C1E.toInt() else 0xFFF8FAFC.toInt()
                    val ratio = IconPaletteHelper.contrastRatio(accentInt, haloInt)
                    Text(
                        text = stringResource(R.string.clone_badge_contrast_fmt, ratio),
                        fontSize = 12.sp,
                        color = if (ratio >= 3.0f) cosmic.green else cosmic.gold
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HueSlider(
    hue: Float,
    activeArgb: Int,
    onHueChange: (Float) -> Unit
) {
    val cosmic = CosmicTheme.colors
    val hueLabel = stringResource(R.string.clone_color_hue)
    val clampedHue = hue.coerceIn(0f, 360f)
    val spectrumColors = listOf(
        Color(0xFFFF0000),
        Color(0xFFFFFF00),
        Color(0xFF00FF00),
        Color(0xFF00FFFF),
        Color(0xFF0000FF),
        Color(0xFFFF00FF),
        Color(0xFFFF0000)
    )
    Column {
        Text(
            text = "$hueLabel (${clampedHue.toInt()}°)",
            fontSize = 12.sp,
            color = cosmic.textSecondary
        )
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Slider(
                value = clampedHue,
                onValueChange = onHueChange,
                valueRange = 0f..360f,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("color_hue_slider")
                    .semantics {
                        contentDescription = "$hueLabel ${clampedHue.toInt()}°"
                    },
                thumb = {
                    Box(
                        modifier = Modifier
                            .size(22.dp)
                            .clip(CircleShape)
                            .background(Color(IconPaletteHelper.hsvToArgb(clampedHue, 1f, 1f)))
                            .border(2.5.dp, Color.White, CircleShape)
                            .border(1.dp, Color.Black.copy(alpha = 0.35f), CircleShape)
                    )
                },
                track = {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(12.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Brush.horizontalGradient(spectrumColors))
                            .border(1.dp, cosmic.glassBorder, RoundedCornerShape(999.dp))
                    )
                },
                colors = SliderDefaults.colors(
                    thumbColor = Color(activeArgb),
                    activeTrackColor = Color.Transparent,
                    inactiveTrackColor = Color.Transparent
                )
            )
        }
    }
}

@Composable
internal fun SvPad(
    hue: Float,
    sat: Float,
    value: Float,
    onSvChange: (Float, Float) -> Unit
) {
    val hueColor = Color(IconPaletteHelper.hsvToArgb(hue.coerceIn(0f, 360f), 1f, 1f))
    val borderColor = CosmicTheme.colors.glassBorder
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(84.dp)
                .clip(RoundedCornerShape(12.dp))
                .border(1.dp, borderColor, RoundedCornerShape(12.dp))
                .testTag("color_sv_pad")
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val s = (offset.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        val v = (1f - offset.y / size.height.coerceAtLeast(1)).coerceIn(0.08f, 1f)
                        onSvChange(s, v)
                    }
                }
                .pointerInput(Unit) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        val s = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0f, 1f)
                        val v = (1f - change.position.y / size.height.coerceAtLeast(1)).coerceIn(0.08f, 1f)
                        onSvChange(s, v)
                    }
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                drawRoundRect(
                    brush = Brush.horizontalGradient(listOf(Color.White, hueColor)),
                    cornerRadius = CornerRadius(12.dp.toPx(), 12.dp.toPx())
                )
                drawRoundRect(
                    brush = Brush.verticalGradient(listOf(Color.Transparent, Color.Black)),
                    cornerRadius = CornerRadius(12.dp.toPx(), 12.dp.toPx())
                )
                val cx = sat.coerceIn(0f, 1f) * size.width
                val cy = (1f - value.coerceIn(0f, 1f)) * size.height
                drawCircle(color = Color.White, radius = 9.dp.toPx(), center = Offset(cx, cy), style = Stroke(width = 2.5.dp.toPx()))
                drawCircle(color = Color.Black.copy(alpha = 0.5f), radius = 10.5.dp.toPx(), center = Offset(cx, cy), style = Stroke(width = 1.dp.toPx()))
            }
        }
    }
}

@Composable
internal fun TintIntensityCard(
    tintIntensity: Float,
    onIntensityChanged: (Float) -> Unit
) {
    val cosmic = CosmicTheme.colors
    GalaxyGlassCard(accentColor = cosmic.cyan) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = "${stringResource(R.string.clone_tint_intensity)} ${(tintIntensity * 100).toInt()}%",
                fontSize = 12.sp,
                color = cosmic.cyan,
                fontWeight = FontWeight.Medium
            )
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Slider(
                    value = tintIntensity,
                    onValueChange = onIntensityChanged,
                    valueRange = 0.2f..1f,
                    modifier = Modifier.testTag("tint_intensity_slider")
                )
            }
        }
    }
}

@Composable
internal fun ColorChipRow(
    colorsHex: List<String>,
    selectedHex: String,
    onSelectHex: (String) -> Unit
) {
    val cosmic = CosmicTheme.colors
    val haptics = LocalHapticFeedback.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        colorsHex.forEach { hex ->
            val argb = IconPaletteHelper.parseHexOrNull(hex) ?: return@forEach
            val isSelected = selectedHex.equals(hex, ignoreCase = true)
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSelectHex(hex)
                    },
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(Color(argb))
                        .border(
                            width = if (isSelected) 2.5.dp else 1.dp,
                            color = if (isSelected) cosmic.textPrimary else cosmic.glassBorder,
                            shape = CircleShape
                        )
                )
            }
        }
    }
}
