package com.example.apkforge.ui.components

import android.app.ActivityManager
import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.apkforge.engine.PackageInstallerHelper
import com.example.ui.theme.CosmicTheme
import com.example.ui.theme.ForgeMonoFontFamily
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

fun formatFileSize(bytes: Long): String {
    if (bytes < 0L) return "\u20660 B\u2069"
    if (bytes < 1024L) return "\u2066$bytes B\u2069"
    val nf = java.text.NumberFormat.getNumberInstance(Locale.US).apply {
        minimumFractionDigits = 1
        maximumFractionDigits = 2
    }
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "\u2066${nf.format(kb)} KB\u2069"
    val mb = kb / 1024.0
    if (mb < 1024.0) return "\u2066${nf.format(mb)} MB\u2069"
    val gb = mb / 1024.0
    return "\u2066${nf.format(gb)} GB\u2069"
}

fun formatFileSize(context: android.content.Context, bytes: Long): String {
    return "\u2066${android.text.format.Formatter.formatFileSize(context, bytes.coerceAtLeast(0L))}\u2069"
}

fun contrastingInkFor(background: Color): Color {
    return if (background.luminance() > 0.45f) Color(0xFF04121C) else Color.White
}

private data class SpatialEnvironment(
    val reduceMotion: Boolean,
    val solidFallback: Boolean,
    val supportsAmbientBlur: Boolean
)

@Composable
private fun rememberSpatialEnvironment(): SpatialEnvironment {
    val context = LocalContext.current
    return remember(context) {
        val animatorScale = runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
        val powerSave = runCatching {
            (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true
        }.getOrDefault(false)
        val lowRam = runCatching {
            (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
        }.getOrDefault(false)
        val reduceMotion = animatorScale == 0f
        val solidFallback = powerSave || lowRam
        SpatialEnvironment(
            reduceMotion = reduceMotion,
            solidFallback = solidFallback,
            supportsAmbientBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !solidFallback && !reduceMotion
        )
    }
}

fun Modifier.spatialPressScale(
    interactionSource: MutableInteractionSource,
    pressedScale: Float = 0.975f
): Modifier = composed {
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "spatial_press_scale"
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

@Composable
fun CosmicBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val cosmic = CosmicTheme.colors
    val env = rememberSpatialEnvironment()
    val context = LocalContext.current

    // Gentle optional accelerometer parallax for spatial depth (no-op when reduced motion/power save)
    var tiltOffset by remember { mutableStateOf(Offset.Zero) }
    if (!env.reduceMotion && !env.solidFallback) {
        DisposableEffect(context) {
            val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            val accel = sm?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            val listener = if (sm != null && accel != null) {
                object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent?) {
                        if (event == null || event.values.size < 2) return
                        val nx = (event.values[0] / 9.81f).coerceIn(-1f, 1f) * 18f
                        val ny = (event.values[1] / 9.81f).coerceIn(-1f, 1f) * 14f
                        tiltOffset = Offset(
                            x = tiltOffset.x * 0.85f + nx * 0.15f,
                            y = tiltOffset.y * 0.85f + ny * 0.15f
                        )
                    }
                    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                }
            } else null
            if (listener != null && accel != null) {
                runCatching { sm.registerListener(listener, accel, SensorManager.SENSOR_DELAY_UI) }
            }
            onDispose {
                if (listener != null) runCatching { sm?.unregisterListener(listener) }
            }
        }
    }

    val driftPhase by if (env.reduceMotion || env.solidFallback) {
        remember { mutableStateOf(0f) }
    } else {
        val inf = rememberInfiniteTransition(label = "spatial_orb_drift")
        inf.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 22_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "orb_phase"
        )
    }

    val blurModifier = if (env.supportsAmbientBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        Modifier.graphicsLayer {
            renderEffect = android.graphics.RenderEffect.createBlurEffect(
                68f,
                68f,
                android.graphics.Shader.TileMode.CLAMP
            ).asComposeRenderEffect()
        }
    } else {
        Modifier
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(cosmic.backdropTop, cosmic.backdropMid, cosmic.backdropBottom)
                )
            )
    ) {
        // Single ambient mesh orb layer blurred once on GPU (never per list item)
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .then(blurModifier)
        ) {
            val w = size.width
            val h = size.height
            val dx = sin(driftPhase) * w * 0.05f + tiltOffset.x
            val dy = cos(driftPhase) * h * 0.04f + tiltOffset.y

            val alphaMain = if (cosmic.isDark) 0.20f else 0.14f
            val alphaSec = if (cosmic.isDark) 0.16f else 0.11f
            val alphaWarm = if (cosmic.isDark) 0.10f else 0.08f

            // Top-right cyan aura
            val c1 = Offset(w * 0.84f + dx, h * 0.12f + dy)
            val r1 = size.minDimension * 0.62f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(cosmic.cyan.copy(alpha = alphaMain), Color.Transparent),
                    center = c1,
                    radius = r1
                ),
                center = c1,
                radius = r1
            )

            // Bottom-left violet aura
            val c2 = Offset(w * 0.14f - dx * 0.8f, h * 0.82f - dy * 0.7f)
            val r2 = size.minDimension * 0.58f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(cosmic.violet.copy(alpha = alphaSec), Color.Transparent),
                    center = c2,
                    radius = r2
                ),
                center = c2,
                radius = r2
            )

            // Soft mid gold/aurora orb
            val c3 = Offset(w * 0.48f + dy * 0.9f, h * 0.44f - dx * 0.6f)
            val r3 = size.minDimension * 0.45f
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(cosmic.gold.copy(alpha = alphaWarm), Color.Transparent),
                    center = c3,
                    radius = r3
                ),
                center = c3,
                radius = r3
            )
        }
        content()
    }
}

@Composable
fun GalaxyGlassCard(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(22.dp),
    accentColor: Color? = null,
    elevated: Boolean = false,
    contentPadding: Dp = 16.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val cosmic = CosmicTheme.colors
    val env = rememberSpatialEnvironment()
    val interactionSource = remember { MutableInteractionSource() }

    val baseFill = when {
        env.solidFallback -> cosmic.glassBottomFallback
        elevated -> cosmic.glassElevated
        else -> cosmic.glassSurface
    }
    val topSheen = if (cosmic.isDark) {
        baseFill.copy(alpha = (baseFill.alpha + 0.08f).coerceAtMost(0.96f))
    } else {
        Color.White.copy(alpha = if (elevated) 0.92f else 0.82f)
    }

    val specularBrush = if (accentColor != null) {
        Brush.linearGradient(
            colors = listOf(
                cosmic.glassHighlight.copy(alpha = if (cosmic.isDark) 0.36f else 0.85f),
                accentColor.copy(alpha = if (cosmic.isDark) 0.44f else 0.38f),
                cosmic.glassBorder.copy(alpha = if (cosmic.isDark) 0.25f else 0.45f)
            )
        )
    } else {
        Brush.linearGradient(
            colors = listOf(
                cosmic.glassHighlight.copy(alpha = if (cosmic.isDark) 0.30f else 0.80f),
                cosmic.glassBorder
            )
        )
    }

    val shadowColor = (accentColor ?: if (cosmic.isDark) Color.Black else Color(0xFF475569))
        .copy(alpha = if (cosmic.isDark) 0.34f else 0.14f)

    val clickMod = if (onClick != null) {
        Modifier
            .spatialPressScale(interactionSource)
            .heightIn(min = 48.dp)
            .clickable(
                interactionSource = interactionSource,
                indication = androidx.compose.material3.ripple(),
                onClick = onClick
            )
    } else {
        Modifier
    }

    Surface(
        modifier = modifier
            .then(
                if (elevated && !env.solidFallback) {
                    Modifier.shadow(
                        elevation = if (cosmic.isDark) 12.dp else 8.dp,
                        shape = shape,
                        ambientColor = shadowColor,
                        spotColor = shadowColor
                    )
                } else {
                    Modifier
                }
            )
            .clip(shape)
            .then(clickMod),
        shape = shape,
        color = Color.Transparent,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        border = BorderStroke(1.dp, specularBrush)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(topSheen, baseFill)
                    )
                )
                .drawBehind {
                    // Subtle top inner specular highlight hairline
                    if (!env.solidFallback) {
                        drawRoundRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    cosmic.glassHighlight.copy(alpha = if (cosmic.isDark) 0.24f else 0.65f),
                                    Color.Transparent
                                )
                            ),
                            topLeft = Offset(12f, 1.5f),
                            size = androidx.compose.ui.geometry.Size(
                                (size.width - 24f).coerceAtLeast(0f),
                                2f
                            ),
                            cornerRadius = CornerRadius(1f, 1f)
                        )
                    }
                }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(contentPadding),
                content = content
            )
        }
    }
}

@Composable
fun AnalysisStageCard(
    stageLabel: String,
    elapsedMs: Long,
    progressFraction: Float?,
    showSlowHint: Boolean,
    onCancel: () -> Unit,
    cardTestTag: String,
    cancelButtonTestTag: String,
    modifier: Modifier = Modifier
) {
    val cosmic = CosmicTheme.colors
    val transition = rememberInfiniteTransition(label = "stage_a_skeleton")
    val pulse by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.62f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "skeleton_alpha"
    )
    val skeletonTint = cosmic.cyan.copy(alpha = if (cosmic.isDark) pulse * 0.28f else pulse * 0.20f)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(cosmic.codeSurface)
            .border(1.dp, cosmic.cyan.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .padding(14.dp)
            .testTag(cardTestTag),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    color = cosmic.cyan,
                    strokeWidth = 2.dp
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = stageLabel.ifBlank { stringResource(R.string.analyzing_package_status) },
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = cosmic.textPrimary
                    )
                    val elapsedSec = ((elapsedMs + 500L) / 1000L).toInt()
                    Text(
                        text = stringResource(R.string.analysis_elapsed_fmt, elapsedSec),
                        fontSize = 11.sp,
                        color = cosmic.textMuted,
                        fontFamily = ForgeMonoFontFamily
                    )
                }
            }
            TextButton(
                onClick = onCancel,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag(cancelButtonTestTag)
            ) {
                Text(
                    text = stringResource(R.string.analysis_cancel),
                    fontSize = 12.sp,
                    color = cosmic.rose,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        if (progressFraction != null) {
            LinearProgressIndicator(
                progress = { progressFraction.coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp)),
                color = cosmic.cyan,
                trackColor = cosmic.glassBorder
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp)),
                color = cosmic.cyan,
                trackColor = cosmic.glassBorder
            )
        }

        // Stage A skeleton preview placeholders while manifest/icon/splits settle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(skeletonTint)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.62f)
                        .height(10.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(skeletonTint)
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.84f)
                        .height(8.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(skeletonTint.copy(alpha = skeletonTint.alpha * 0.72f))
                )
            }
        }

        if (showSlowHint) {
            Text(
                text = stringResource(R.string.analysis_slow_hint),
                fontSize = 11.sp,
                color = cosmic.gold
            )
        }
    }
}


@Composable
fun CosmicBentoTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    accentColor: Color = CosmicTheme.colors.cyan,
    isMonospace: Boolean = false
) {
    val cosmic = CosmicTheme.colors
    GalaxyGlassCard(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        accentColor = accentColor,
        contentPadding = 12.dp
    ) {
        Text(
            text = label.uppercase(),
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            color = accentColor,
            letterSpacing = 0.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = value,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = cosmic.textPrimary,
            fontFamily = if (isMonospace) ForgeMonoFontFamily else MaterialTheme.typography.bodyMedium.fontFamily,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (!subtitle.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = subtitle,
                fontSize = 11.sp,
                color = cosmic.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                lineHeight = 14.sp
            )
        }
    }
}

@Composable
fun CosmicPillBadge(
    text: String,
    color: Color,
    modifier: Modifier = Modifier,
    showDot: Boolean = false
) {
    val cosmic = CosmicTheme.colors
    Surface(
        modifier = modifier,
        color = color.copy(alpha = if (cosmic.isDark) 0.15f else 0.12f),
        shape = RoundedCornerShape(999.dp),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (showDot) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(color)
                )
                Spacer(modifier = Modifier.width(6.dp))
            }
            Text(
                text = text,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = color,
                letterSpacing = 0.4.sp
            )
        }
    }
}

@Composable
fun CosmicSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    accentColor: Color = CosmicTheme.colors.cyan,
    trailing: String? = null
) {
    val cosmic = CosmicTheme.colors
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height(14.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(
                        Brush.verticalGradient(listOf(accentColor, cosmic.violet))
                    )
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = title.uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = cosmic.textSecondary,
                letterSpacing = 0.8.sp
            )
        }
        if (!trailing.isNullOrBlank()) {
            Text(
                text = trailing,
                fontSize = 12.sp,
                color = accentColor,
                fontFamily = ForgeMonoFontFamily
            )
        }
    }
}

@Composable
fun CosmicPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    containerColor: Color = CosmicTheme.colors.cyan,
    contentColor: Color = contrastingInkFor(containerColor)
) {
    val interactionSource = remember { MutableInteractionSource() }
    Button(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor,
            disabledContainerColor = containerColor.copy(alpha = 0.28f),
            disabledContentColor = contentColor.copy(alpha = 0.55f)
        ),
        shape = RoundedCornerShape(16.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        modifier = modifier
            .spatialPressScale(interactionSource, pressedScale = 0.965f)
            .heightIn(min = 48.dp)
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun CosmicOutlinedButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    accentColor: Color = CosmicTheme.colors.cyan
) {
    val interactionSource = remember { MutableInteractionSource() }
    val cosmic = CosmicTheme.colors
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        interactionSource = interactionSource,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(
            width = 1.dp,
            color = accentColor.copy(alpha = if (enabled) 0.58f else 0.25f)
        ),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = accentColor.copy(alpha = if (cosmic.isDark) 0.08f else 0.06f),
            contentColor = accentColor
        ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        modifier = modifier
            .spatialPressScale(interactionSource, pressedScale = 0.965f)
            .heightIn(min = 48.dp)
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun PreflightInstallDialog(
    fileName: String,
    packageName: String,
    preflight: PackageInstallerHelper.PreflightCheck,
    onDismiss: () -> Unit,
    onOpenInstallPermissionSettings: (() -> Unit)? = null,
    onProceedInstall: () -> Unit
) {
    val cosmic = CosmicTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = cosmic.dialogSurface,
        titleContentColor = cosmic.textPrimary,
        textContentColor = cosmic.textSecondary,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = when {
                        preflight.hasSignatureConflict -> Icons.Default.ErrorOutline
                        preflight.warnings.isNotEmpty() -> Icons.Default.WarningAmber
                        else -> Icons.Default.CheckCircle
                    },
                    contentDescription = null,
                    tint = when {
                        preflight.hasSignatureConflict -> cosmic.rose
                        preflight.warnings.isNotEmpty() -> cosmic.gold
                        else -> cosmic.green
                    }
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(stringResource(R.string.preflight_title), style = MaterialTheme.typography.titleMedium)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(fileName, fontWeight = FontWeight.Bold, color = cosmic.textPrimary, fontSize = 14.sp)
                Text(
                    packageName,
                    fontFamily = ForgeMonoFontFamily,
                    color = cosmic.cyan,
                    fontSize = 12.sp
                )
                Text(
                    text = stringResource(R.string.preflight_free_storage, formatFileSize(preflight.freeSpaceBytes)),
                    fontSize = 12.sp,
                    color = cosmic.textSecondary
                )

                if (!preflight.canRequestInstalls && onOpenInstallPermissionSettings != null) {
                    CosmicOutlinedButton(
                        text = stringResource(R.string.action_grant_install_permission),
                        icon = Icons.Default.Settings,
                        accentColor = cosmic.gold,
                        onClick = onOpenInstallPermissionSettings,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("grant_unknown_sources_button")
                    )
                }

                if (preflight.warnings.isEmpty()) {
                    GalaxyGlassCard(accentColor = cosmic.green, contentPadding = 12.dp) {
                        Text(
                            stringResource(R.string.preflight_clean),
                            fontSize = 12.sp,
                            color = cosmic.green
                        )
                    }
                } else {
                    preflight.warnings.forEach { warn ->
                        val isFatal = preflight.hasSignatureConflict && warn.contains("Signature", ignoreCase = true)
                        val warnColor = if (isFatal) cosmic.rose else cosmic.gold
                        GalaxyGlassCard(
                            accentColor = warnColor,
                            contentPadding = 10.dp
                        ) {
                            Text(
                                text = warn,
                                fontSize = 12.sp,
                                color = warnColor,
                                lineHeight = 16.sp
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            val btnColor = if (preflight.hasSignatureConflict) cosmic.gold else cosmic.green
            Button(
                onClick = onProceedInstall,
                colors = ButtonDefaults.buttonColors(
                    containerColor = btnColor,
                    contentColor = contrastingInkFor(btnColor)
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("confirm_preflight_install_button")
            ) {
                Icon(Icons.Default.InstallMobile, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (preflight.hasSignatureConflict) {
                        stringResource(R.string.preflight_install_anyway)
                    } else {
                        stringResource(R.string.preflight_install_system)
                    },
                    fontWeight = FontWeight.Bold
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp)
            ) {
                Text(stringResource(R.string.action_cancel), color = cosmic.textSecondary)
            }
        }
    )
}

@Composable
fun UiErrorCard(
    error: com.example.apkforge.UiError,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null,
    testTag: String = "ui_error_card"
) {
    val cosmic = CosmicTheme.colors
    val context = androidx.compose.ui.platform.LocalContext.current
    val resolvedMessage = error.resolveMessage(context)
    val copiedState = remember(error) { androidx.compose.runtime.mutableStateOf(false) }

    GalaxyGlassCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag(testTag),
        accentColor = cosmic.rose,
        contentPadding = 12.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = Icons.Default.ErrorOutline,
                contentDescription = null,
                tint = cosmic.rose,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = resolvedMessage,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = cosmic.rose,
                    lineHeight = 18.sp
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(
                onClick = {
                    val sanitized = com.example.apkforge.CrashReporter.sanitizeDiagnostics(
                        "$resolvedMessage\n\n${error.technicalDetails}"
                    )
                    val cb = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                    cb?.setPrimaryClip(
                        android.content.ClipData.newPlainText("APK Forge Diagnostics", sanitized)
                    )
                    copiedState.value = true
                },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("copy_diagnostics_button")
            ) {
                Text(
                    text = if (copiedState.value) {
                        stringResource(R.string.error_copied)
                    } else {
                        stringResource(R.string.action_copy_error)
                    },
                    fontSize = 12.sp,
                    color = if (copiedState.value) cosmic.green else cosmic.cyan
                )
            }
            if (onDismiss != null) {
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(
                        text = stringResource(R.string.action_dismiss),
                        fontSize = 12.sp,
                        color = cosmic.textSecondary
                    )
                }
            }
        }
    }
}

