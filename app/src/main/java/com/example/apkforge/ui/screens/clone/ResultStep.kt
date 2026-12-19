package com.example.apkforge.ui.screens.clone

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
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.apkforge.UiError
import com.example.apkforge.engine.ApkPostBuildVerifier
import com.example.apkforge.engine.InstallSessionBus
import com.example.apkforge.engine.InstallSessionUiState
import com.example.apkforge.toUiError
import com.example.apkforge.ui.BuildProgressState
import com.example.apkforge.ui.ExportResult
import com.example.apkforge.ui.InstallOutcome
import com.example.apkforge.ui.components.CloneAppIcon
import com.example.apkforge.ui.components.CosmicOutlinedButton
import com.example.apkforge.ui.components.CosmicPillBadge
import com.example.apkforge.ui.components.CosmicPrimaryButton
import com.example.apkforge.ui.components.GalaxyGlassCard
import com.example.apkforge.ui.components.UiErrorCard
import com.example.apkforge.ui.components.formatFileSize
import com.example.ui.theme.CosmicTheme
import com.example.ui.theme.ForgeMonoFontFamily
import java.io.File

@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.resultStepItems(
    buildProgress: BuildProgressState,
    targetPackageId: String,
    targetLabel: String,
    versionName: String,
    versionCode: Long,
    isUpdateFlow: Boolean,
    installSession: InstallSessionUiState,
    installOutcome: InstallOutcome?,
    exportResult: ExportResult?,
    actionError: UiError?,
    postVerifySummary: ApkPostBuildVerifier.VerificationSummary?,
    showVerifyDetails: Boolean,
    launchIntentLookup: (String) -> android.content.Intent?,
    onToggleVerifyDetails: () -> Unit,
    onInstall: (File, String) -> Unit,
    onExport: (File) -> Unit,
    onShare: (File) -> Unit,
    onCloneAgain: (() -> Unit)?,
    onQuickCloneBatch: ((Int) -> Unit)? = null,
    originalPackageName: String = "",
    onHome: () -> Unit,
    onAnotherClone: () -> Unit,
    onDismissActionError: () -> Unit,
    onActionError: (UiError) -> Unit,
    onDismissInstallOutcome: () -> Unit,
    onDismissExportResult: () -> Unit
) {
    val outFile = buildProgress.completedOutputFile
    if (outFile == null || !outFile.exists()) {
        item {
            CosmicPrimaryButton(
                text = stringResource(R.string.action_another_clone),
                onClick = onAnotherClone,
                modifier = Modifier.fillMaxWidth()
            )
        }
        return
    }

    item {
        val cosmic = CosmicTheme.colors
        val context = LocalContext.current
        val haptics = LocalHapticFeedback.current
        val isArabic = androidx.compose.ui.platform.LocalConfiguration.current.locales.get(0)?.language == "ar"
        val errLaunchCloneMsg = stringResource(R.string.err_launch_clone)
        val knownBehavior = remember(originalPackageName) {
            if (originalPackageName.isNotBlank()) {
                com.example.apkforge.engine.KnownAppBehaviorCatalog.findForPackage(originalPackageName)
            } else null
        }
        val nextInstallable = remember(buildProgress.chainOutcomes) {
            com.example.apkforge.ui.CloneBatchPlanner.nextInstallableCopy(buildProgress.chainOutcomes)
        }
        val launchIntent = remember(targetPackageId, installSession.isSuccess) {
            launchIntentLookup(targetPackageId)
        }
        GalaxyGlassCard(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("clone_result_verified_card"),
            accentColor = cosmic.green,
            elevated = true
        ) {
            // F5: 56dp real rounded-mask icon rendered from the built APK
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                CloneAppIcon(
                    apkPath = outFile.absolutePath,
                    packageName = targetPackageId,
                    contentDescription = targetLabel,
                    size = 56.dp,
                    cornerRadius = 14.dp,
                    modifier = Modifier.testTag("result_app_icon")
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isUpdateFlow) {
                            stringResource(R.string.result_header_updated)
                        } else if (buildProgress.chainOutcomes.size > 1) {
                            stringResource(
                                R.string.clone_chain_summary_fmt,
                                buildProgress.chainOutcomes.count { it.success },
                                buildProgress.chainOutcomes.size
                            )
                        } else {
                            stringResource(R.string.clone_step_result)
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = cosmic.green
                    )
                    Text(
                        text = targetLabel,
                        style = MaterialTheme.typography.titleLarge,
                        color = cosmic.textPrimary
                    )
                    Text(
                        text = targetPackageId,
                        style = TextStyle(
                            fontFamily = ForgeMonoFontFamily,
                            fontSize = 12.sp,
                            color = cosmic.cyan,
                            textDirection = TextDirection.Ltr
                        )
                    )
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = if (versionName.isNotBlank()) {
                    "v$versionName ($versionCode) • ${formatFileSize(outFile.length())}"
                } else {
                    "${outFile.name} • ${formatFileSize(outFile.length())}"
                },
                fontSize = 12.sp,
                color = cosmic.textSecondary
            )

            val displayFp = buildProgress.signerFingerprint.ifBlank {
                postVerifySummary?.signatureReport?.certSha256Fingerprint.orEmpty()
            }
            if (displayFp.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(R.string.result_signer_sha256_fmt, displayFp.take(35)),
                    style = TextStyle(
                        fontSize = 12.sp,
                        fontFamily = ForgeMonoFontFamily,
                        color = cosmic.textMuted,
                        textDirection = TextDirection.Ltr
                    ),
                    modifier = Modifier.testTag("result_signer_sha256")
                )
            }

            if (knownBehavior != null) {
                Spacer(modifier = Modifier.height(8.dp))
                GalaxyGlassCard(accentColor = cosmic.gold, contentPadding = 10.dp) {
                    Text(
                        text = stringResource(R.string.result_known_app_note_title),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = cosmic.gold
                    )
                    Text(
                        text = if (isArabic) knownBehavior.reasonAr else knownBehavior.reasonEn,
                        fontSize = 12.sp,
                        color = cosmic.textSecondary,
                        maxLines = 2
                    )
                }
            }

            if (buildProgress.chainOutcomes.size > 1) {
                Spacer(modifier = Modifier.height(10.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    buildProgress.chainOutcomes.forEach { item ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${item.index}. ${item.appLabel}",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (item.success) cosmic.textPrimary else cosmic.rose
                                )
                                Text(
                                    text = if (item.success) item.packageId else (item.errorMessage ?: stringResource(R.string.clone_chain_copy_failed_fmt, item.index)),
                                    style = TextStyle(
                                        fontSize = 12.sp,
                                        fontFamily = ForgeMonoFontFamily,
                                        color = if (item.success) cosmic.textMuted else cosmic.rose,
                                        textDirection = if (item.success) TextDirection.Ltr else TextDirection.Content
                                    )
                                )
                            }
                            if (item.success && item.outputFile?.exists() == true) {
                                CosmicPillBadge(
                                    text = if (item.installed) "✓" else "APK",
                                    color = if (item.installed) cosmic.green else cosmic.cyan
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
            if (buildProgress.chainOutcomes.size > 1 && nextInstallable?.outputFile != null) {
                CosmicPrimaryButton(
                    text = "${stringResource(R.string.action_install_next)}: ${nextInstallable.appLabel}",
                    icon = Icons.Default.InstallMobile,
                    containerColor = cosmic.green,
                    enabled = !installSession.isInstalling,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onDismissActionError()
                        onInstall(nextInstallable.outputFile, nextInstallable.packageId)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("clone_result_install_next_button")
                )
            } else {
                CosmicPrimaryButton(
                    text = stringResource(R.string.action_install),
                    icon = Icons.Default.InstallMobile,
                    containerColor = cosmic.green,
                    enabled = !installSession.isInstalling,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onDismissActionError()
                        onInstall(outFile, targetPackageId)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("clone_result_install_button")
                )
            }

            if (launchIntent != null) {
                Spacer(modifier = Modifier.height(8.dp))
                CosmicPrimaryButton(
                    text = stringResource(R.string.action_open_app),
                    icon = Icons.AutoMirrored.Filled.OpenInNew,
                    containerColor = cosmic.cyan,
                    onClick = {
                        runCatching { context.startActivity(launchIntent) }
                            .onFailure { t ->
                                onActionError(
                                    t.toUiError(
                                        fallbackMessage = errLaunchCloneMsg,
                                        fallbackRes = R.string.err_launch_clone
                                    )
                                )
                            }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Spacer(modifier = Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CosmicOutlinedButton(
                    text = stringResource(R.string.action_export),
                    icon = Icons.Default.Download,
                    accentColor = cosmic.gold,
                    onClick = {
                        onDismissActionError()
                        onExport(outFile)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("clone_result_save_button")
                )
                CosmicOutlinedButton(
                    text = stringResource(R.string.action_share),
                    icon = Icons.Default.Share,
                    accentColor = cosmic.cyan,
                    onClick = {
                        onDismissActionError()
                        onShare(outFile)
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("clone_result_share_button")
                )
            }

            if (onCloneAgain != null || onQuickCloneBatch != null) {
                Spacer(modifier = Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (onCloneAgain != null) {
                        CosmicOutlinedButton(
                            text = stringResource(R.string.action_clone_again),
                            icon = Icons.Default.ContentCopy,
                            accentColor = cosmic.gold,
                            onClick = onCloneAgain,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("result_clone_again_button")
                        )
                    }
                    if (onQuickCloneBatch != null) {
                        listOf(1, 2, 3).forEach { count ->
                            CosmicOutlinedButton(
                                text = stringResource(R.string.clone_copies_chip_fmt, count),
                                accentColor = cosmic.cyan,
                                onClick = { onQuickCloneBatch(count) },
                                modifier = Modifier.testTag("result_clone_again_x$count")
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CosmicPrimaryButton(
                    text = stringResource(R.string.action_home),
                    icon = Icons.Default.Home,
                    containerColor = cosmic.cyan,
                    onClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onHome()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("result_home_primary_button")
                )
                CosmicOutlinedButton(
                    text = stringResource(R.string.action_another_clone),
                    icon = Icons.Default.AutoAwesome,
                    accentColor = cosmic.violet,
                    onClick = onAnotherClone,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("result_another_clone_button")
                )
            }

            if (installSession.statusMessage.isNotBlank() && installSession.error == null) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (installSession.isInstalling) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = cosmic.cyan)
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text(
                        text = installSession.statusMessage,
                        fontSize = 12.sp,
                        color = if (installSession.isSuccess) cosmic.green else cosmic.cyan
                    )
                }
            }

            installSession.error?.let { err ->
                Spacer(modifier = Modifier.height(10.dp))
                UiErrorCard(
                    error = err,
                    onDismiss = { InstallSessionBus.clearState() },
                    testTag = "install_session_error"
                )
            }

            (installOutcome as? InstallOutcome.Failed)?.let { failed ->
                Spacer(modifier = Modifier.height(10.dp))
                UiErrorCard(
                    error = failed.error,
                    onDismiss = onDismissInstallOutcome
                )
            }

            exportResult?.let { res ->
                Spacer(modifier = Modifier.height(10.dp))
                when (res) {
                    is ExportResult.Success -> Text(
                        text = stringResource(
                            R.string.export_success_fmt,
                            res.fileName,
                            formatFileSize(res.bytesWritten)
                        ),
                        fontSize = 12.sp,
                        color = cosmic.green
                    )
                    is ExportResult.Failure -> UiErrorCard(
                        error = res.error,
                        onDismiss = onDismissExportResult
                    )
                }
            }

            actionError?.let { err ->
                Spacer(modifier = Modifier.height(10.dp))
                UiErrorCard(error = err, onDismiss = onDismissActionError)
            }

            postVerifySummary?.let { summary ->
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable { onToggleVerifyDetails() }
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.result_verification_details),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (summary.isPassed) cosmic.green else cosmic.gold
                    )
                    Icon(
                        imageVector = if (showVerifyDetails) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = stringResource(R.string.result_verification_details),
                        tint = cosmic.textSecondary
                    )
                }
                if (showVerifyDetails) {
                    Spacer(modifier = Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CosmicPillBadge(
                            text = if (summary.zipIntegrityOk) "ZIP CRC OK" else "ZIP ERR",
                            color = if (summary.zipIntegrityOk) cosmic.green else cosmic.rose
                        )
                        CosmicPillBadge(
                            text = "Sig ${summary.verifiedSchemesLabel}",
                            color = if (summary.signatureOk) cosmic.green else cosmic.rose
                        )
                        CosmicPillBadge(
                            text = if (summary.alignmentOk) "ZipAlign OK" else "Align Check",
                            color = if (summary.alignmentOk) cosmic.green else cosmic.gold
                        )
                        CosmicPillBadge(
                            text = if (summary.manifestOk) "Manifest & ARSC OK" else "Manifest Check",
                            color = if (summary.manifestOk) cosmic.green else cosmic.rose
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = summary.diagnostics,
                        fontSize = 12.sp,
                        fontFamily = ForgeMonoFontFamily,
                        color = cosmic.textSecondary
                    )
                }
            }
        }
    }
}
