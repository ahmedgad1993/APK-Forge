package com.example.apkforge.ui.screens.clone

import android.graphics.Bitmap
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.apkforge.model.ApkAnalysisReport
import com.example.apkforge.ui.components.GalaxyGlassCard
import com.example.ui.theme.CosmicTheme
import com.example.ui.theme.ForgeMonoFontFamily

@Composable
internal fun LivePreviewCard(
    report: ApkAnalysisReport,
    sourceIconBitmap: Bitmap?,
    liveClonePreviewBitmap: Bitmap,
    targetLabel: String,
    targetPackageId: String,
    compactOverride: Boolean,
    onReset: () -> Unit
) {
    val cosmic = CosmicTheme.colors
    GalaxyGlassCard(
        accentColor = cosmic.cyan,
        elevated = true,
        contentPadding = if (compactOverride) 10.dp else 12.dp,
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize()
            .testTag("clone_live_preview_card")
    ) {
        if (compactOverride) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("clone_live_preview_compact"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(cosmic.codeSurface),
                    contentAlignment = Alignment.Center
                ) {
                    if (sourceIconBitmap != null) {
                        Image(
                            bitmap = sourceIconBitmap.asImageBitmap(),
                            contentDescription = stringResource(R.string.clone_preview_original),
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(30.dp)
                        )
                    } else {
                        Icon(Icons.Default.Android, contentDescription = null, tint = cosmic.textMuted, modifier = Modifier.size(20.dp))
                    }
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    tint = cosmic.gold,
                    modifier = Modifier.size(16.dp)
                )
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(cosmic.codeSurface),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        bitmap = liveClonePreviewBitmap.asImageBitmap(),
                        contentDescription = stringResource(R.string.clone_preview_clone),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(32.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = targetLabel.ifBlank { report.appLabel },
                        fontSize = 13.sp,
                        color = cosmic.textPrimary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = targetPackageId.ifBlank { report.packageName },
                            style = TextStyle(
                                fontSize = 11.sp,
                                color = cosmic.cyan,
                                fontFamily = ForgeMonoFontFamily,
                                textDirection = TextDirection.Ltr
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                IconButton(
                    onClick = onReset,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("reset_clone_options_button")
                ) {
                    Icon(
                        imageVector = Icons.Default.RestartAlt,
                        contentDescription = stringResource(R.string.clone_reset_original),
                        tint = cosmic.gold
                    )
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.clone_live_preview_title),
                    style = MaterialTheme.typography.titleSmall,
                    color = cosmic.cyan,
                    fontWeight = FontWeight.Bold
                )
                TextButton(
                    onClick = onReset,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("reset_clone_options_button")
                ) {
                    Icon(Icons.Default.RestartAlt, contentDescription = null, tint = cosmic.gold, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.clone_reset_original), fontSize = 12.sp, color = cosmic.gold)
                }
            }

            Spacer(modifier = Modifier.height(2.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                PreviewColumn(
                    label = stringResource(R.string.clone_preview_original),
                    labelColor = cosmic.textMuted,
                    appName = report.appLabel,
                    pkgId = report.packageName,
                    pkgColor = cosmic.textSecondary,
                    bitmap = sourceIconBitmap,
                    contentDescription = stringResource(R.string.clone_preview_original),
                    modifier = Modifier.weight(1f)
                )

                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    tint = cosmic.gold,
                    modifier = Modifier.padding(horizontal = 6.dp)
                )

                PreviewColumn(
                    label = stringResource(R.string.clone_preview_clone),
                    labelColor = cosmic.gold,
                    appName = targetLabel.ifBlank { report.appLabel },
                    pkgId = targetPackageId.ifBlank { report.packageName },
                    pkgColor = cosmic.cyan,
                    bitmap = liveClonePreviewBitmap,
                    contentDescription = stringResource(R.string.clone_preview_clone),
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun PreviewColumn(
    label: String,
    labelColor: androidx.compose.ui.graphics.Color,
    appName: String,
    pkgId: String,
    pkgColor: androidx.compose.ui.graphics.Color,
    bitmap: Bitmap?,
    contentDescription: String,
    modifier: Modifier = Modifier
) {
    val cosmic = CosmicTheme.colors
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(cosmic.codeSurface),
            contentAlignment = Alignment.Center
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(42.dp)
                )
            } else {
                Icon(Icons.Default.Android, contentDescription = null, tint = cosmic.textMuted, modifier = Modifier.size(26.dp))
            }
        }
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = label,
            fontSize = 12.sp,
            color = labelColor,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = appName,
            fontSize = 12.sp,
            color = cosmic.textPrimary,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Text(
                text = pkgId,
                style = TextStyle(
                    fontSize = 12.sp,
                    color = pkgColor,
                    fontFamily = ForgeMonoFontFamily,
                    textDirection = TextDirection.Ltr
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
