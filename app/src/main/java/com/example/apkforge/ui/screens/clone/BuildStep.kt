package com.example.apkforge.ui.screens.clone

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.apkforge.ui.BuildProgressState
import com.example.apkforge.ui.components.CosmicOutlinedButton
import com.example.apkforge.ui.components.CosmicPrimaryButton
import com.example.apkforge.ui.components.GalaxyGlassCard
import com.example.apkforge.ui.components.UiErrorCard
import com.example.ui.theme.CosmicTheme
import com.example.ui.theme.ForgeMonoFontFamily

internal fun LazyListScope.buildStepItems(
    buildProgress: BuildProgressState,
    logListState: LazyListState,
    onCancel: () -> Unit,
    onBack: () -> Unit,
    onRetry: () -> Unit
) {
    item {
        val cosmic = CosmicTheme.colors
        val statusColor = when {
            buildProgress.isCompleted && buildProgress.isSuccess -> cosmic.green
            buildProgress.isCompleted && !buildProgress.isSuccess -> cosmic.rose
            else -> cosmic.gold
        }
        GalaxyGlassCard(accentColor = statusColor, elevated = true) {
            Text(stringResource(R.string.clone_step_build), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = statusColor)
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = buildProgress.stageName.ifBlank { stringResource(R.string.clone_preparing_pipeline) },
                style = MaterialTheme.typography.titleLarge,
                color = cosmic.textPrimary
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = buildProgress.statusMessage,
                fontSize = 12.sp,
                color = cosmic.textSecondary
            )

            Spacer(modifier = Modifier.height(14.dp))
            LinearProgressIndicator(
                progress = { buildProgress.progressFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(RoundedCornerShape(4.dp)),
                color = statusColor,
                trackColor = cosmic.glassBorder
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${(buildProgress.progressFraction * 100).toInt()}%",
                    fontFamily = ForgeMonoFontFamily,
                    fontWeight = FontWeight.Bold,
                    color = statusColor
                )
                if (buildProgress.isBuilding) {
                    CosmicOutlinedButton(
                        text = stringResource(R.string.action_cancel),
                        icon = Icons.Default.Cancel,
                        accentColor = cosmic.rose,
                        onClick = onCancel
                    )
                }
            }

            buildProgress.error?.let { err ->
                Spacer(modifier = Modifier.height(12.dp))
                UiErrorCard(error = err, testTag = "build_failure_error")
            }

            if (buildProgress.isCompleted && !buildProgress.isSuccess) {
                Spacer(modifier = Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CosmicOutlinedButton(
                        text = stringResource(R.string.action_back),
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        onClick = onBack,
                        modifier = Modifier.weight(1f)
                    )
                    CosmicPrimaryButton(
                        text = stringResource(R.string.action_retry),
                        icon = Icons.Default.Refresh,
                        containerColor = cosmic.gold,
                        onClick = onRetry,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }

    if (buildProgress.logs.isNotEmpty()) {
        item {
            val cosmic = CosmicTheme.colors
            GalaxyGlassCard(accentColor = cosmic.cyan) {
                Text(stringResource(R.string.clone_live_logs), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = cosmic.cyan)
                Spacer(modifier = Modifier.height(8.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(220.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(cosmic.codeSurface)
                        .border(1.dp, cosmic.glassBorder, RoundedCornerShape(12.dp))
                        .padding(10.dp)
                ) {
                    LazyColumn(state = logListState, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(buildProgress.logs) { line ->
                            Text(
                                text = line,
                                fontSize = 12.sp,
                                fontFamily = ForgeMonoFontFamily,
                                color = if (line.contains("ERROR", true)) cosmic.rose else cosmic.textSecondary
                            )
                        }
                    }
                }
            }
        }
    }
}
