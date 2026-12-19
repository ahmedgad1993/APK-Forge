package com.example.apkforge.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.apkforge.engine.ArchiveDetector
import com.example.apkforge.engine.InstallSessionBus
import com.example.apkforge.ui.ApkForgeViewModel
import com.example.apkforge.ui.ExportResult
import com.example.apkforge.ui.InstallOutcome
import com.example.apkforge.ui.components.AnalysisStageCard
import com.example.apkforge.ui.components.CosmicOutlinedButton
import com.example.apkforge.ui.components.CosmicPillBadge
import com.example.apkforge.ui.components.CosmicPrimaryButton
import com.example.apkforge.ui.components.GalaxyGlassCard
import com.example.apkforge.ui.components.InstalledAppPicker
import com.example.apkforge.ui.components.UiErrorCard
import com.example.apkforge.ui.components.formatFileSize
import com.example.ui.theme.CosmicTheme

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(
    viewModel: ApkForgeViewModel,
    onNavigate: (AppRoute) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cosmic = CosmicTheme.colors
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val isAnalyzing by viewModel.isAnalyzing.collectAsState()
    val analysisProgress by viewModel.analysisProgress.collectAsState()
    val analysisError by viewModel.analysisError.collectAsState()
    val installedApps by viewModel.installedApps.collectAsState()
    val isLoadingInstalledApps by viewModel.isLoadingInstalledApps.collectAsState()
    val installedAppsError by viewModel.installedAppsError.collectAsState()
    val outputs by viewModel.outputFiles.collectAsState()
    val availableUpdatesCount by viewModel.availableUpdatesCount.collectAsState()
    val exportResult by viewModel.exportResult.collectAsState()
    val installOutcome by viewModel.installOutcome.collectAsState()
    val installSession by InstallSessionBus.uiState.collectAsState()
    val userPrefs by viewModel.userPreferences.collectAsState()

    var showInstalledAppsSheet by remember { mutableStateOf(false) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val displayName = ArchiveDetector.resolveDisplayName(context, uri, "imported.apk")
            viewModel.analyzeUri(uri, displayName, targetRouteAfterAnalyze = AppRoute.CloneWizard)
        }
    }

    val mimeTypes = remember {
        arrayOf(
            "application/vnd.android.package-archive",
            "application/zip",
            "application/octet-stream",
            "*/*"
        )
    }

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 680.dp)
                .padding(horizontal = 16.dp)
                .testTag("dashboard_lazy_list"),
            contentPadding = PaddingValues(top = 12.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Compact Header with My Clones + Settings (wraps cleanly at 200% fontScale)
            item {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(end = 8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(13.dp))
                                .background(
                                    Brush.linearGradient(
                                        listOf(cosmic.cyan.copy(alpha = 0.22f), cosmic.violet.copy(alpha = 0.24f))
                                    )
                                )
                                .border(1.dp, cosmic.cyan.copy(alpha = 0.45f), RoundedCornerShape(13.dp)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_launcher_monochrome),
                                contentDescription = stringResource(R.string.app_name),
                                tint = cosmic.cyan,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column {
                            Text(
                                text = stringResource(R.string.app_name),
                                style = MaterialTheme.typography.titleLarge,
                                color = cosmic.textPrimary
                            )
                            Text(
                                text = stringResource(R.string.status_offline_updater_note),
                                fontSize = 12.sp,
                                color = cosmic.green,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CosmicOutlinedButton(
                            text = if (outputs.isNotEmpty()) {
                                "${stringResource(R.string.nav_my_clones)} (${outputs.size})"
                            } else {
                                stringResource(R.string.nav_my_clones)
                            },
                            icon = Icons.Default.FolderZip,
                            accentColor = if (availableUpdatesCount > 0) cosmic.gold else cosmic.cyan,
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onNavigate(AppRoute.MyClones)
                            },
                            modifier = Modifier.testTag("open_my_clones_button")
                        )
                        if (availableUpdatesCount > 0) {
                            CosmicPillBadge(
                                text = availableUpdatesCount.toString(),
                                color = cosmic.gold
                            )
                        }

                        IconButton(
                            onClick = {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onOpenSettings()
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("open_settings_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = stringResource(R.string.nav_settings),
                                tint = cosmic.textSecondary
                            )
                        }
                    }
                }
            }

            // Dominant Clone Hero Card
            item {
                GalaxyGlassCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("hero_header_card"),
                    accentColor = cosmic.gold,
                    elevated = true,
                    contentPadding = 20.dp
                ) {
                    Text(
                        text = stringResource(R.string.home_clone_hero_title),
                        style = MaterialTheme.typography.headlineSmall,
                        color = cosmic.textPrimary
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = stringResource(R.string.home_clone_hero_desc),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cosmic.textSecondary,
                        lineHeight = 20.sp
                    )

                    Spacer(modifier = Modifier.height(18.dp))
                    CosmicPrimaryButton(
                        text = stringResource(R.string.home_clone_pick_file),
                        icon = Icons.Default.AutoAwesome,
                        containerColor = cosmic.gold,
                        enabled = !isAnalyzing,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            filePicker.launch(mimeTypes)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("action_clone_file")
                    )

                    Spacer(modifier = Modifier.height(10.dp))
                    CosmicOutlinedButton(
                        text = "${stringResource(R.string.home_clone_pick_installed)} (${installedApps.size})",
                        icon = Icons.Default.Android,
                        accentColor = cosmic.green,
                        enabled = !isAnalyzing,
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            showInstalledAppsSheet = !showInstalledAppsSheet
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("action_clone_installed")
                    )

                    AnimatedVisibility(visible = isAnalyzing) {
                        Column {
                            Spacer(modifier = Modifier.height(14.dp))
                            AnalysisStageCard(
                                stageLabel = analysisProgress.stageLabel,
                                elapsedMs = analysisProgress.elapsedMs,
                                progressFraction = analysisProgress.progressFraction,
                                showSlowHint = analysisProgress.showSlowHint,
                                onCancel = {
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    viewModel.cancelAnalysis()
                                },
                                cardTestTag = "home_analysis_progress_card",
                                cancelButtonTestTag = "cancel_analysis_button"
                            )
                        }
                    }

                    analysisError?.let { err ->
                        Spacer(modifier = Modifier.height(12.dp))
                        UiErrorCard(
                            error = err,
                            onDismiss = { viewModel.clearAnalysisError() },
                            testTag = "home_analysis_error"
                        )
                    }
                }
            }

            // Quick Clone Row (between Clone hero and Update banner)
            item {
                val recentClones = outputs.take(3)
                if (recentClones.isNotEmpty() || userPrefs.lastQuickClonePackage.isNotBlank()) {
                    GalaxyGlassCard(
                        accentColor = cosmic.cyan,
                        contentPadding = 12.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("home_quick_clone_row")
                    ) {
                        Text(
                            text = stringResource(R.string.quick_clone_row_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = cosmic.cyan
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            recentClones.forEach { clone ->
                                CosmicOutlinedButton(
                                    text = clone.appLabel.ifBlank { clone.packageName },
                                    accentColor = cosmic.cyan,
                                    onClick = {
                                        val srcPkg = clone.sourcePackage.ifBlank { clone.packageName }
                                        val match = installedApps.firstOrNull { it.packageName == srcPkg }
                                        if (match != null) {
                                            viewModel.analyzeInstalledApp(match, targetRouteAfterAnalyze = AppRoute.CloneWizard)
                                        } else {
                                            onNavigate(AppRoute.MyClones)
                                        }
                                    },
                                    modifier = Modifier.testTag("quick_clone_chip_${clone.packageName}")
                                )
                            }
                        }
                    }
                }
            }

            // In-App Update Banner (between Quick Clone row and Tools grid)
            item {
                val updateState by com.example.apkforge.updater.UpdateStateBus.state.collectAsState()
                val release = updateState.availableRelease
                var expandChangelog by remember(release?.versionName) { mutableStateOf(false) }
                if (release != null && release.versionName != userPrefs.dismissedUpdateVersion) {
                    GalaxyGlassCard(
                        accentColor = cosmic.violet,
                        contentPadding = 14.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("home_update_card")
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.updater_card_title_fmt, release.versionName),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                color = cosmic.violet,
                                modifier = Modifier.weight(1f)
                            )
                            if (release.apkSizeBytes > 0L) {
                                Text(
                                    text = formatFileSize(release.apkSizeBytes),
                                    fontSize = 12.sp,
                                    color = cosmic.textMuted
                                )
                            }
                        }
                        if (release.changelogShort.isNotBlank()) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = if (expandChangelog) release.changelogShort else release.changelogShort.lines().firstOrNull().orEmpty(),
                                fontSize = 12.sp,
                                color = cosmic.textSecondary,
                                maxLines = if (expandChangelog) 12 else 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            TextButton(
                                onClick = { expandChangelog = !expandChangelog },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(
                                    text = stringResource(
                                        if (expandChangelog) R.string.updater_changelog_collapse
                                        else R.string.updater_changelog_expand
                                    ),
                                    fontSize = 12.sp,
                                    color = cosmic.violet
                                )
                            }
                        }
                        if (updateState.isDownloading || updateState.isPaused || updateState.isVerifying) {
                            Spacer(modifier = Modifier.height(6.dp))
                            if (updateState.isVerifying) {
                                androidx.compose.material3.LinearProgressIndicator(
                                    modifier = Modifier.fillMaxWidth(),
                                    color = cosmic.green
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(stringResource(R.string.updater_verifying), fontSize = 12.sp, color = cosmic.green)
                            } else {
                                androidx.compose.material3.LinearProgressIndicator(
                                    progress = { updateState.downloadFraction },
                                    modifier = Modifier.fillMaxWidth(),
                                    color = cosmic.violet
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                val pct = (updateState.downloadFraction * 100f).toInt()
                                val detail = buildString {
                                    append(com.example.apkforge.ui.ForgeFormatter.isolateLtr("$pct%"))
                                    if (updateState.totalBytes > 0L) {
                                        append(" • ${formatFileSize(updateState.downloadedBytes)} / ${formatFileSize(updateState.totalBytes)}")
                                    }
                                    if (updateState.speedBytesPerSec > 0L) {
                                        append(" • ${formatFileSize(updateState.speedBytesPerSec)}/s")
                                    }
                                    if (updateState.etaSeconds > 0L) {
                                        append(" • ${com.example.apkforge.ui.ForgeFormatter.formatDurationSeconds(updateState.etaSeconds)}")
                                    }
                                    if (updateState.isPaused) {
                                        append(" • ${stringResource(R.string.updater_paused)}")
                                    }
                                }
                                Text(detail, fontSize = 12.sp, color = cosmic.textSecondary)
                            }
                        }
                        updateState.errorMessage?.let { err ->
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(err, fontSize = 12.sp, color = cosmic.rose)
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val downloaded = updateState.downloadedApkFile
                            when {
                                downloaded != null && downloaded.exists() -> {
                                    CosmicPrimaryButton(
                                        text = stringResource(R.string.updater_install_ready),
                                        containerColor = cosmic.green,
                                        onClick = { viewModel.installApk(downloaded, context.packageName) },
                                        modifier = Modifier.testTag("updater_install_button")
                                    )
                                }
                                updateState.isDownloading -> {
                                    CosmicOutlinedButton(
                                        text = stringResource(R.string.updater_pause),
                                        accentColor = cosmic.gold,
                                        onClick = { viewModel.pauseAppUpdateDownload() }
                                    )
                                    CosmicOutlinedButton(
                                        text = stringResource(R.string.action_cancel),
                                        accentColor = cosmic.rose,
                                        onClick = { viewModel.cancelAppUpdateDownload(release) }
                                    )
                                }
                                updateState.isPaused -> {
                                    CosmicPrimaryButton(
                                        text = stringResource(R.string.updater_resume),
                                        containerColor = cosmic.violet,
                                        onClick = { viewModel.startAppUpdateDownload(release) }
                                    )
                                    CosmicOutlinedButton(
                                        text = stringResource(R.string.action_cancel),
                                        accentColor = cosmic.rose,
                                        onClick = { viewModel.cancelAppUpdateDownload(release) }
                                    )
                                }
                                !updateState.isVerifying -> {
                                    CosmicPrimaryButton(
                                        text = stringResource(R.string.updater_download_in_app),
                                        containerColor = cosmic.violet,
                                        onClick = { viewModel.startAppUpdateDownload(release) },
                                        modifier = Modifier.testTag("updater_download_button")
                                    )
                                }
                            }
                            CosmicOutlinedButton(
                                text = stringResource(R.string.updater_open_github),
                                accentColor = cosmic.cyan,
                                onClick = {
                                    runCatching {
                                        val i = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(release.htmlUrl))
                                        context.startActivity(i)
                                    }
                                }
                            )
                            TextButton(
                                onClick = { viewModel.dismissAppUpdateVersion(release.versionName) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(stringResource(R.string.updater_skip_version), color = cosmic.textMuted)
                            }
                        }
                    }
                }
            }

            // Compact 2-column Tools Section + All Tools Hub link
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.tools_section_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = cosmic.textPrimary,
                            modifier = Modifier.padding(horizontal = 2.dp)
                        )
                        TextButton(
                            onClick = { onNavigate(AppRoute.AllTools) },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("open_all_tools_button")
                        ) {
                            Text(stringResource(R.string.tools_all_button), color = cosmic.cyan, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    val toolTiles = listOf(
                        Triple(R.string.tool_merge_splits, R.string.tool_merge_splits_desc, AppRoute.ToolMergeSplits to cosmic.gold),
                        Triple(R.string.tool_extract_apk, R.string.tool_extract_apk_desc, AppRoute.ToolExtractApk to cosmic.green),
                        Triple(R.string.tool_install_bundle, R.string.tool_install_bundle_desc, AppRoute.ToolInstallBundle to cosmic.cyan),
                        Triple(R.string.tool_resign_align, R.string.tool_resign_align_desc, AppRoute.ToolResignAlign to cosmic.violet),
                        Triple(R.string.tool_inspector, R.string.tool_inspector_desc, AppRoute.ToolInspector to cosmic.cyan),
                        Triple(R.string.tool_archive_browser, R.string.tool_archive_browser_desc, AppRoute.ToolArchiveBrowser to cosmic.gold)
                    )
                    toolTiles.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            pair.forEach { (titleRes, descRes, routeAndColor) ->
                                val (route, accent) = routeAndColor
                                GalaxyGlassCard(
                                    accentColor = accent,
                                    contentPadding = 12.dp,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 84.dp)
                                        .clip(RoundedCornerShape(16.dp))
                                        .clickable {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            onNavigate(route)
                                        }
                                        .testTag("tool_tile_${route::class.simpleName}")
                                ) {
                                    Text(
                                        text = stringResource(titleRes),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = cosmic.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = stringResource(descRes),
                                        fontSize = 12.sp,
                                        color = cosmic.textSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Persistent retry card if system install confirmation failed to launch
            val retryConfirmIntent = installSession.pendingConfirmIntent
            if (installSession.confirmLaunchFailed && retryConfirmIntent != null) {
                item {
                    GalaxyGlassCard(
                        accentColor = cosmic.gold,
                        contentPadding = 12.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("install_confirm_retry_card")
                    ) {
                        Text(
                            text = stringResource(R.string.err_install_confirm_launch_failed),
                            fontSize = 12.sp,
                            color = cosmic.textPrimary
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        CosmicPrimaryButton(
                            text = stringResource(R.string.action_continue_install),
                            containerColor = cosmic.gold,
                            onClick = {
                                val res = runCatching { context.startActivity(retryConfirmIntent) }
                                if (res.isSuccess) InstallSessionBus.consumePendingConfirmIntent()
                            },
                            modifier = Modifier.testTag("continue_install_retry_button")
                        )
                    }
                }
            }

            // Export / Install Feedback Banners
            exportResult?.let { res ->
                item {
                    when (res) {
                        is ExportResult.Success -> {
                            GalaxyGlassCard(accentColor = cosmic.green, contentPadding = 12.dp) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string.export_success_fmt,
                                            res.fileName,
                                            formatFileSize(res.bytesWritten)
                                        ),
                                        fontSize = 12.sp,
                                        color = cosmic.green,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(
                                        onClick = { viewModel.clearExportResult() },
                                        modifier = Modifier.heightIn(min = 48.dp)
                                    ) {
                                        Text(stringResource(R.string.action_dismiss), color = cosmic.textSecondary, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                        is ExportResult.Failure -> {
                            UiErrorCard(
                                error = res.error,
                                onDismiss = { viewModel.clearExportResult() },
                                testTag = "home_export_error"
                            )
                        }
                    }
                }
            }

            installSession.error?.let { err ->
                if (!installSession.confirmLaunchFailed) {
                    item {
                        UiErrorCard(
                            error = err,
                            onDismiss = { InstallSessionBus.clearState() },
                            testTag = "home_install_error"
                        )
                    }
                }
            }
        }
    }

    if (showInstalledAppsSheet) {
        InstalledAppPicker(
            apps = installedApps,
            isLoading = isLoadingInstalledApps,
            errorMessage = installedAppsError?.userMessage,
            onRefresh = { viewModel.loadInstalledApps() },
            onSelectApp = { app ->
                showInstalledAppsSheet = false
                viewModel.analyzeInstalledApp(app, targetRouteAfterAnalyze = AppRoute.CloneWizard)
            },
            onDismiss = { showInstalledAppsSheet = false },
            selectedFilter = userPrefs.appPickerFilter,
            onFilterSelected = viewModel::setAppPickerFilter
        )
    }

    if (installOutcome is InstallOutcome.NeedsUnknownSourcesPermission) {
        AlertDialog(
            onDismissRequest = { viewModel.clearPendingInstall() },
            containerColor = cosmic.dialogSurface,
            title = {
                Text(
                    text = stringResource(R.string.unknown_sources_title),
                    color = cosmic.textPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.unknown_sources_desc),
                    fontSize = 13.sp,
                    color = cosmic.textSecondary,
                    lineHeight = 19.sp
                )
            },
            confirmButton = {
                CosmicPrimaryButton(
                    text = stringResource(R.string.action_grant_install_permission),
                    containerColor = cosmic.gold,
                    onClick = {
                        viewModel.clearInstallOutcome()
                        runCatching {
                            context.startActivity(viewModel.installerHelper.createUnknownSourcesSettingsIntent())
                        }
                    }
                )
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.clearPendingInstall() },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.action_cancel), color = cosmic.textSecondary)
                }
            }
        )
    }
}
