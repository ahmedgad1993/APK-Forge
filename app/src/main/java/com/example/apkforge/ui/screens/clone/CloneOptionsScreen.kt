package com.example.apkforge.ui.screens.clone

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.apkforge.UiError
import com.example.apkforge.engine.SplitMergerEngine
import com.example.apkforge.model.ApkAnalysisReport
import com.example.apkforge.model.IconLookMode
import com.example.apkforge.model.IconShape
import com.example.apkforge.model.RiskLevel
import com.example.apkforge.ui.DeepScanUiState
import com.example.apkforge.ui.components.CosmicOutlinedButton
import com.example.apkforge.ui.components.CosmicPillBadge
import com.example.apkforge.ui.components.CosmicPrimaryButton
import com.example.apkforge.ui.components.GalaxyGlassCard
import com.example.apkforge.ui.components.UiErrorCard
import com.example.ui.theme.CosmicTheme

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CloneBottomActionBar(
    isConfigValid: Boolean,
    isBuilding: Boolean,
    copiesCount: Int = 1,
    baseApkBytes: Long = 0L,
    startIndex: Int = 1,
    autoVaryHue: Boolean = true,
    sharedKeyForBatch: Boolean = false,
    onCopiesCountChanged: ((Int) -> Unit)? = null,
    onStartIndexChanged: ((Int) -> Unit)? = null,
    onAutoVaryHueChanged: ((Boolean) -> Unit)? = null,
    onSharedKeyChanged: ((Boolean) -> Unit)? = null,
    onBack: () -> Unit,
    onExecuteClone: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cosmic = CosmicTheme.colors
    Surface(
        color = cosmic.glassSurface,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, cosmic.glassBorder),
        tonalElevation = 3.dp,
        modifier = modifier.testTag("clone_bottom_action_bar")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (onCopiesCountChanged != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.clone_copies_label),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = cosmic.textSecondary
                    )
                    if (copiesCount > 1 && baseApkBytes > 0L) {
                        val est = com.example.apkforge.ui.CloneBatchPlanner.estimateStorageBytes(baseApkBytes, copiesCount)
                        Text(
                            text = stringResource(
                                R.string.quick_clone_est_storage_fmt,
                                com.example.apkforge.ui.ForgeFormatter.formatBytes(est)
                            ),
                            fontSize = 11.sp,
                            color = cosmic.textMuted
                        )
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf(1, 2, 3, 5, 10, 20).forEach { n ->
                        val selected = copiesCount == n
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = if (selected) cosmic.gold.copy(alpha = 0.22f) else cosmic.codeSurface,
                            border = BorderStroke(
                                width = if (selected) 1.5.dp else 1.dp,
                                color = if (selected) cosmic.gold else cosmic.glassBorder
                            ),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .clickable(enabled = !isBuilding) { onCopiesCountChanged(n) }
                                .testTag("copies_stepper_$n")
                        ) {
                            Text(
                                text = stringResource(R.string.clone_copies_chip_fmt, n),
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) cosmic.gold else cosmic.textSecondary,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp)
                            )
                        }
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = cosmic.codeSurface,
                        border = BorderStroke(1.dp, cosmic.glassBorder),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(enabled = !isBuilding && copiesCount > 1) {
                                onCopiesCountChanged((copiesCount - 1).coerceAtLeast(1))
                            }
                            .testTag("copies_dec_button")
                    ) {
                        Text(
                            text = "−",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = cosmic.textPrimary,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = cosmic.codeSurface,
                        border = BorderStroke(1.dp, cosmic.glassBorder),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(enabled = !isBuilding && copiesCount < 20) {
                                onCopiesCountChanged((copiesCount + 1).coerceAtMost(20))
                            }
                            .testTag("copies_inc_button")
                    ) {
                        Text(
                            text = "+",
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            color = cosmic.textPrimary,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                        )
                    }
                }
                if (copiesCount > 1) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (onAutoVaryHueChanged != null) {
                            androidx.compose.material3.FilterChip(
                                selected = autoVaryHue,
                                onClick = { onAutoVaryHueChanged(!autoVaryHue) },
                                label = { Text(stringResource(R.string.quick_clone_hue_step), fontSize = 11.sp) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                        if (onSharedKeyChanged != null) {
                            androidx.compose.material3.FilterChip(
                                selected = sharedKeyForBatch,
                                onClick = { onSharedKeyChanged(!sharedKeyForBatch) },
                                label = { Text(stringResource(R.string.quick_clone_shared_key), fontSize = 11.sp) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            )
                        }
                        if (onStartIndexChanged != null) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = cosmic.codeSurface,
                                border = BorderStroke(1.dp, cosmic.glassBorder),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(enabled = !isBuilding) {
                                        onStartIndexChanged(if (startIndex >= 20) 1 else startIndex + 1)
                                    }
                            ) {
                                Text(
                                    text = "${stringResource(R.string.quick_clone_start_index)}: #$startIndex",
                                    fontSize = 11.sp,
                                    color = cosmic.cyan,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 14.dp)
                                )
                            }
                        }
                    }
                    Text(
                        text = stringResource(R.string.quick_clone_install_note),
                        fontSize = 11.sp,
                        color = cosmic.textMuted
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CosmicOutlinedButton(
                    text = stringResource(R.string.action_back),
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    onClick = onBack,
                    modifier = Modifier.weight(0.38f)
                )
                CosmicPrimaryButton(
                    text = if (copiesCount > 1) {
                        "${stringResource(R.string.clone_execute_btn)} ×$copiesCount"
                    } else {
                        stringResource(R.string.clone_execute_btn)
                    },
                    icon = Icons.Default.Build,
                    enabled = isConfigValid && !isBuilding,
                    containerColor = cosmic.gold,
                    onClick = onExecuteClone,
                    modifier = Modifier
                        .weight(0.62f)
                        .testTag("execute_clone_button")
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.cloneOptionsItems(
    report: ApkAnalysisReport?,
    activeSplitSet: SplitMergerEngine.SplitSetInfo?,
    deepScanState: DeepScanUiState,
    showCompatDetails: Boolean,
    onToggleCompatDetails: () -> Unit,
    onGoToSourceStep: () -> Unit,
    optionsState: CloneOptionsState,
    defaultNumberedLabel: String,
    packageValidationText: String?,
    isPackageSameAsOriginal: Boolean,
    isTargetAlreadyInstalled: Boolean,
    pkgCopiedBanner: Boolean,
    onClearCopiedBanner: () -> Unit,
    onPackageCopied: () -> Unit,
    onGenerateNewPackageId: () -> Unit,
    customIconBitmap: Bitmap?,
    customIconMissing: Boolean,
    onPickCustomIcon: () -> Unit,
    suggestedColors: List<String>,
    recentColors: List<String>,
    sliderH: Float,
    sliderS: Float,
    sliderV: Float,
    onSelectHex: (String) -> Unit,
    onHsvChanged: (Float, Float, Float) -> Unit,
    actionError: UiError?,
    onDismissActionError: () -> Unit
) {
    if (report == null) {
        item {
            CosmicPrimaryButton(
                text = stringResource(R.string.clone_step_select),
                onClick = onGoToSourceStep,
                modifier = Modifier.fillMaxWidth()
            )
        }
        return
    }

    // Single Compatibility Verdict Card with 1–3 plain reasons + offline known-app catalog
    item {
        val cosmic = CosmicTheme.colors
        val isArabic = androidx.compose.ui.platform.LocalConfiguration.current.locales.get(0)?.language == "ar"
        val knownBehavior = com.example.apkforge.engine.KnownAppBehaviorCatalog.findForPackage(report.packageName)
        val (staticVerdict, reasons) = report.computeCompatibilityVerdict()
        val verdict = when {
            knownBehavior?.parsedVerdict() == com.example.apkforge.model.CompatibilityVerdict.UNLIKELY ->
                com.example.apkforge.model.CompatibilityVerdict.UNLIKELY
            knownBehavior?.parsedVerdict() == com.example.apkforge.model.CompatibilityVerdict.WORKS_WITH_LIMITS &&
                staticVerdict == com.example.apkforge.model.CompatibilityVerdict.READY ->
                com.example.apkforge.model.CompatibilityVerdict.WORKS_WITH_LIMITS
            else -> staticVerdict
        }
        val accent = when (verdict) {
            com.example.apkforge.model.CompatibilityVerdict.READY -> cosmic.green
            com.example.apkforge.model.CompatibilityVerdict.WORKS_WITH_LIMITS -> cosmic.gold
            com.example.apkforge.model.CompatibilityVerdict.UNLIKELY -> cosmic.rose
        }
        val headerText = when {
            deepScanState.isScanning -> stringResource(
                R.string.clone_compat_scanning_fmt,
                deepScanState.progressPercent
            )
            verdict == com.example.apkforge.model.CompatibilityVerdict.READY ->
                stringResource(R.string.compat_verdict_ready)
            verdict == com.example.apkforge.model.CompatibilityVerdict.WORKS_WITH_LIMITS ->
                stringResource(R.string.compat_verdict_limits)
            else -> stringResource(R.string.compat_verdict_unlikely)
        }
        GalaxyGlassCard(accentColor = accent, contentPadding = 10.dp) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onToggleCompatDetails() }
                    .padding(horizontal = 4.dp, vertical = 4.dp)
                    .testTag("compat_verdict_header"),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = headerText,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (deepScanState.isScanning) cosmic.cyan else accent,
                    modifier = Modifier.weight(1f)
                )
                if (deepScanState.isScanning) {
                    CircularProgressIndicator(
                        modifier = Modifier
                            .padding(end = 6.dp)
                            .size(14.dp),
                        color = cosmic.cyan,
                        strokeWidth = 2.dp
                    )
                }
                Icon(
                    imageVector = if (showCompatDetails) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = stringResource(R.string.clone_step_audit),
                    tint = cosmic.textSecondary
                )
            }

            if (knownBehavior != null) {
                Column(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "• ${if (isArabic) knownBehavior.reasonAr else knownBehavior.reasonEn}",
                        fontSize = 12.sp,
                        color = accent,
                        lineHeight = 16.sp
                    )
                    Text(
                        text = if (isArabic) knownBehavior.alternativeAr else knownBehavior.alternativeEn,
                        fontSize = 12.sp,
                        color = cosmic.textMuted,
                        lineHeight = 16.sp
                    )
                }
            }

            if (reasons.isNotEmpty()) {
                Column(
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    reasons.forEach { reason ->
                        val text = when (reason) {
                            com.example.apkforge.model.CompatibilityReason.PLAY_INTEGRITY ->
                                stringResource(R.string.compat_reason_play_integrity)
                            com.example.apkforge.model.CompatibilityReason.SIGNATURE_SELF_CHECK ->
                                stringResource(R.string.compat_reason_sig_check)
                            com.example.apkforge.model.CompatibilityReason.GMS_FIREBASE ->
                                stringResource(R.string.compat_reason_gms)
                            com.example.apkforge.model.CompatibilityReason.DEX_HARDCODED_REFS ->
                                stringResource(R.string.compat_reason_dex_refs_fmt, report.dexHardcodedPackageRefs)
                            com.example.apkforge.model.CompatibilityReason.AUTO_VERIFY_APP_LINKS ->
                                stringResource(R.string.compat_reason_auto_verify)
                            com.example.apkforge.model.CompatibilityReason.SHARED_USER_ID ->
                                stringResource(R.string.compat_reason_shared_uid)
                            com.example.apkforge.model.CompatibilityReason.OBB_DATA ->
                                stringResource(R.string.compat_reason_obb)
                            com.example.apkforge.model.CompatibilityReason.SIGNATURE_PERMISSION ->
                                stringResource(R.string.compat_reason_sig_perm)
                        }
                        Text(
                            text = "• $text",
                            fontSize = 12.sp,
                            color = cosmic.textSecondary,
                            lineHeight = 16.sp
                        )
                    }
                }
            }

            if (!deepScanState.isScanning && deepScanState.isPartialScan) {
                Text(
                    text = stringResource(R.string.clone_compat_partial_note),
                    fontSize = 12.sp,
                    color = cosmic.textMuted,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }

            if (showCompatDetails) {
                Spacer(modifier = Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    CosmicPillBadge(
                        text = "${report.dexHardcodedPackageRefs} DEX Pkg Refs",
                        color = if (report.dexHardcodedPackageRefs > 0) cosmic.gold else cosmic.green
                    )
                    if (report.hasFirebaseOrGms) {
                        CosmicPillBadge(text = "GMS / Firebase", color = cosmic.gold)
                    }
                    if (report.hasPlayIntegrityOrLicensing) {
                        CosmicPillBadge(text = "Play Integrity", color = cosmic.rose)
                    }
                    if (report.hasSignatureSelfCheck) {
                        CosmicPillBadge(text = "Signature Self-Check", color = cosmic.gold)
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                report.cloneRisks.forEach { risk ->
                    val rColor = when (risk.level) {
                        RiskLevel.LOW -> cosmic.green
                        RiskLevel.MEDIUM -> cosmic.gold
                        RiskLevel.HIGH -> cosmic.orange
                        RiskLevel.CRITICAL -> cosmic.rose
                    }
                    Column(modifier = Modifier.padding(vertical = 3.dp)) {
                        Text("• [${risk.level.label}] ${risk.title}", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = rColor)
                        Text("  ${risk.description}", fontSize = 12.sp, color = cosmic.textSecondary, lineHeight = 16.sp)
                    }
                }
            }
        }
    }

    activeSplitSet?.let { splitSet ->
        val totalSplits = splitSet.totalSplitCount
        item {
            val cosmic = CosmicTheme.colors
            GalaxyGlassCard(accentColor = cosmic.violet, contentPadding = 12.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Layers, contentDescription = null, tint = cosmic.violet)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.split_auto_merge_title, totalSplits),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = cosmic.violet
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.split_auto_merge_desc),
                    fontSize = 12.sp,
                    color = cosmic.textSecondary
                )
            }
        }
    }

    item {
        PackageNameSection(
            originalPackageName = report.packageName,
            packageIdState = optionsState.packageIdState,
            packageValidationText = packageValidationText,
            isPackageSameAsOriginal = isPackageSameAsOriginal,
            isTargetAlreadyInstalled = isTargetAlreadyInstalled,
            pkgCopiedBanner = pkgCopiedBanner,
            onClearCopiedBanner = onClearCopiedBanner,
            onCopied = onPackageCopied,
            onGenerateNew = onGenerateNewPackageId
        )
    }

    item {
        AppNameSection(
            originalLabel = report.appLabel,
            defaultNumberedLabel = defaultNumberedLabel,
            appLabelState = optionsState.appLabelState
        )
    }

    item {
        IconStyleSection(
            iconLookMode = optionsState.iconLookMode,
            iconShape = optionsState.iconShape,
            customIconBitmap = customIconBitmap,
            customIconMissing = customIconMissing,
            onLookModeSelected = { optionsState.iconLookMode = it },
            onShapeSelected = { optionsState.iconShape = it },
            onPickCustomIcon = onPickCustomIcon
        )
    }

    if (optionsState.iconLookMode == IconLookMode.SAFE_ZONE_BADGE ||
        optionsState.iconLookMode == IconLookMode.TINT_RECOLOR ||
        optionsState.iconShape != IconShape.ORIGINAL
    ) {
        item {
            ColorStudioCard(
                iconLookMode = optionsState.iconLookMode,
                editingBackgroundColor = optionsState.editingBackgroundColor,
                selectedAccentHex = optionsState.selectedAccentHex,
                selectedBgHex = optionsState.selectedBgHex,
                suggestedColors = suggestedColors,
                recentColors = recentColors,
                sliderH = sliderH,
                sliderS = sliderS,
                sliderV = sliderV,
                onEditAccent = { optionsState.editingBackgroundColor = false },
                onEditBackground = {
                    optionsState.editingBackgroundColor = true
                    if (optionsState.selectedBgHex == null) optionsState.selectedBgHex = "#1E293B"
                },
                onClearBackground = {
                    optionsState.selectedBgHex = null
                    optionsState.editingBackgroundColor = false
                },
                onSelectHex = onSelectHex,
                onHsvChanged = onHsvChanged
            )
        }
    }

    if (optionsState.iconLookMode == IconLookMode.TINT_RECOLOR && !optionsState.editingBackgroundColor) {
        item {
            TintIntensityCard(
                tintIntensity = optionsState.tintIntensity,
                onIntensityChanged = { optionsState.tintIntensity = it }
            )
        }
    }

    item {
        val cosmic = CosmicTheme.colors
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            actionError?.let { err ->
                UiErrorCard(error = err, onDismiss = onDismissActionError)
            }
            Text(
                text = stringResource(R.string.clone_non_blocking_note),
                fontSize = 12.sp,
                color = cosmic.textMuted,
                lineHeight = 16.sp,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }
    }
}
