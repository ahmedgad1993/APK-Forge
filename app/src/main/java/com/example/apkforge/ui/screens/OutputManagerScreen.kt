package com.example.apkforge.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.InstallMobile
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.apkforge.UiError
import com.example.apkforge.data.db.OutputFileEntity
import com.example.apkforge.engine.InstallSessionBus
import com.example.apkforge.toUiError
import com.example.apkforge.ui.ApkForgeViewModel
import com.example.apkforge.ui.CloneNumberingHelper
import com.example.apkforge.ui.ExportResult
import com.example.apkforge.ui.InstallOutcome
import com.example.apkforge.ui.PendingKeyMismatch
import com.example.apkforge.ui.UpdateCandidate
import com.example.apkforge.ui.components.CloneAppIcon
import com.example.apkforge.ui.components.CosmicPillBadge
import com.example.apkforge.ui.components.CosmicPrimaryButton
import com.example.apkforge.ui.components.CosmicSectionHeader
import com.example.apkforge.ui.components.GalaxyGlassCard
import com.example.apkforge.ui.components.UiErrorCard
import com.example.apkforge.ui.components.formatFileSize
import com.example.ui.theme.CosmicTheme
import com.example.ui.theme.ForgeMonoFontFamily
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun OutputManagerScreen(
    viewModel: ApkForgeViewModel,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cosmic = CosmicTheme.colors
    val outputs by viewModel.outputFiles.collectAsStateWithLifecycle()
    val updateCandidates by viewModel.updateCandidates.collectAsStateWithLifecycle()
    val updateError by viewModel.updateError.collectAsStateWithLifecycle()
    val pendingKeyMismatch by viewModel.pendingKeyMismatch.collectAsStateWithLifecycle()
    val buildProgress by viewModel.buildProgress.collectAsStateWithLifecycle()
    val exportResult by viewModel.exportResult.collectAsStateWithLifecycle()
    val installOutcome by viewModel.installOutcome.collectAsStateWithLifecycle()
    val lastUpdateMessage by viewModel.lastUpdateMessage.collectAsStateWithLifecycle()
    val installSession by InstallSessionBus.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = androidx.compose.runtime.rememberCoroutineScope()

    var searchQuery by remember { mutableStateOf("") }
    var actionError by remember { mutableStateOf<UiError?>(null) }
    var pendingFileUpdateTarget by remember { mutableStateOf<OutputFileEntity?>(null) }
    var pendingCloneAgain by remember { mutableStateOf<Pair<OutputFileEntity, CloneNumberingHelper.CloneIdentitySuggestion>?>(null) }
    var pendingCloneAgainFile by remember { mutableStateOf<Pair<OutputFileEntity, CloneNumberingHelper.CloneIdentitySuggestion>?>(null) }
    var pendingDeleteTarget by remember { mutableStateOf<OutputFileEntity?>(null) }

    LaunchedEffect(Unit) {
        viewModel.refreshUpdateStatuses()
    }

    LaunchedEffect(lastUpdateMessage) {
        val msg = lastUpdateMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearLastUpdateMessage()
    }

    val saveAsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")
    ) { destUri: Uri? ->
        if (destUri != null) {
            viewModel.exportPendingToUri(destUri)
        } else {
            viewModel.clearPendingExport()
        }
    }

    val updateFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { srcUri: Uri? ->
        val target = pendingFileUpdateTarget
        pendingFileUpdateTarget = null
        if (srcUri != null && target != null) {
            viewModel.updateCloneFromFile(target, srcUri)
        }
    }

    val cloneAgainFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { srcUri: Uri? ->
        val pair = pendingCloneAgainFile
        pendingCloneAgainFile = null
        if (srcUri != null && pair != null) {
            viewModel.cloneAgainFromOutput(pair.first, pair.second.packageId, pair.second.appLabel, srcUri)
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        if (outputs.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                GalaxyGlassCard(
                    modifier = Modifier.widthIn(max = 460.dp),
                    accentColor = cosmic.cyan,
                    contentPadding = 24.dp
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.FolderZip, contentDescription = null, tint = cosmic.cyan, modifier = Modifier.size(48.dp))
                        Spacer(modifier = Modifier.height(14.dp))
                        Text(stringResource(R.string.library_empty_title), style = MaterialTheme.typography.titleLarge, color = cosmic.textPrimary)
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            stringResource(R.string.library_empty_desc),
                            fontSize = 13.sp,
                            color = cosmic.textSecondary,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(18.dp))
                        CosmicPrimaryButton(
                            text = stringResource(R.string.action_back),
                            onClick = onNavigateBack
                        )
                    }
                }
            }
            return@Scaffold
        }

        val filteredOutputs = remember(outputs, searchQuery) {
            outputs.filter { out ->
                searchQuery.isBlank() ||
                    out.appLabel.contains(searchQuery, true) ||
                    out.packageName.contains(searchQuery, true) ||
                    out.fileName.contains(searchQuery, true) ||
                    out.sourcePackage.contains(searchQuery, true)
            }
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            val isWide = maxWidth >= 760.dp
            val maxContentWidth = if (isWide) 920.dp else 680.dp
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = maxContentWidth)
                    .padding(horizontal = 16.dp),
                contentPadding = PaddingValues(top = 8.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onNavigateBack, modifier = Modifier.size(48.dp)) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.action_back),
                                tint = cosmic.textPrimary
                            )
                        }
                        Text(
                            text = stringResource(R.string.nav_my_clones),
                            style = MaterialTheme.typography.titleLarge,
                            color = cosmic.textPrimary
                        )
                    }
                }

                item {
                    GalaxyGlassCard(accentColor = cosmic.cyan, elevated = true) {
                        Text(stringResource(R.string.library_subtitle), fontSize = 12.sp, color = cosmic.textSecondary)
                        Spacer(modifier = Modifier.height(10.dp))
                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            placeholder = { Text(stringResource(R.string.library_search_hint), fontSize = 12.sp) },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = cosmic.textMuted) },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = cosmic.cyan,
                                unfocusedBorderColor = cosmic.glassBorder
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("my_clones_search")
                        )
                    }
                }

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
                                    onDismiss = { viewModel.clearExportResult() }
                                )
                            }
                        }
                    }
                }

                installSession.error?.let { err ->
                    item { UiErrorCard(error = err, onDismiss = { InstallSessionBus.clearState() }) }
                }

                (installOutcome as? InstallOutcome.Failed)?.let { failed ->
                    item { UiErrorCard(error = failed.error, onDismiss = { viewModel.clearInstallOutcome() }) }
                }

                if (buildProgress.isBuilding) {
                    item {
                        GalaxyGlassCard(accentColor = cosmic.gold, contentPadding = 12.dp) {
                            Text(
                                text = buildProgress.statusMessage.ifBlank { buildProgress.stageName },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = cosmic.gold
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { buildProgress.progressFraction.coerceIn(0f, 1f) },
                                color = cosmic.gold,
                                trackColor = cosmic.glassBorder,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                updateError?.let { err ->
                    item { UiErrorCard(error = err, onDismiss = { viewModel.clearUpdateError() }, testTag = "my_clones_update_error") }
                }

                actionError?.let { err ->
                    item { UiErrorCard(error = err, onDismiss = { actionError = null }) }
                }

                item {
                    CosmicSectionHeader(
                        title = stringResource(R.string.nav_my_clones),
                        trailing = "${filteredOutputs.size} / ${outputs.size}"
                    )
                }

                items(filteredOutputs, key = { it.id }) { out ->
                    val file = File(out.filePath)
                    val exists = file.exists()
                    val launchIntent = remember(out.packageName, installSession.isSuccess) {
                        viewModel.launchInstalledApp(out.packageName)
                    }
                    val candidate = updateCandidates[out.packageName]
                    val errLaunchCloneMsg = stringResource(R.string.err_launch_clone)
                    val errShareFailedMsg = stringResource(R.string.err_share_failed)
                    val chainQueuedTemplate = stringResource(R.string.clone_chain_queued_fmt, "\u0000")
                    val actionCancelLabel = stringResource(R.string.action_cancel)

                    CloneOutputCard(
                        output = out,
                        fileExists = exists,
                        canOpenInstalled = launchIntent != null,
                        updateCandidate = candidate,
                        isBusyBuilding = buildProgress.isBuilding,
                        onUpdateNow = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            actionError = null
                            viewModel.startOneTapUpdate(out)
                        },
                        onUpdateFromFile = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            actionError = null
                            pendingFileUpdateTarget = out
                            updateFilePicker.launch(
                                arrayOf(
                                    "application/vnd.android.package-archive",
                                    "application/zip",
                                    "application/octet-stream",
                                    "*/*"
                                )
                            )
                        },
                        onInstall = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            actionError = null
                            viewModel.installApk(file, out.packageName)
                        },
                        onOpenApp = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            launchIntent?.let {
                                runCatching { context.startActivity(it) }
                                    .onFailure { t ->
                                        actionError = t.toUiError(
                                            fallbackMessage = errLaunchCloneMsg,
                                            fallbackRes = R.string.err_launch_clone
                                        )
                                    }
                            }
                        },
                        onSaveAs = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            actionError = null
                            viewModel.preparePendingExport(file)
                            saveAsLauncher.launch(out.fileName)
                        },
                        onShare = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            actionError = null
                            viewModel.createShareIntent(file).fold(
                                onSuccess = { shareIntent ->
                                    runCatching { context.startActivity(shareIntent) }
                                        .onFailure { t ->
                                            actionError = t.toUiError(
                                                fallbackMessage = errShareFailedMsg,
                                                fallbackRes = R.string.err_share_failed
                                            )
                                        }
                                },
                                onFailure = { t ->
                                    actionError = t.toUiError(
                                        fallbackMessage = errShareFailedMsg,
                                        fallbackRes = R.string.err_share_failed
                                    )
                                }
                            )
                        },
                        onCloneAgain = {
                            val basePkg = out.sourcePackage.ifBlank { out.packageName }
                            val suggestion = viewModel.suggestCloneIdentity(basePkg, out.appLabel)
                            val isFileSource = updateCandidates[out.packageName]?.sourceType == "FILE"
                            if (isFileSource) {
                                pendingCloneAgain = out to suggestion
                            } else {
                                viewModel.cloneAgainFromOutput(out, suggestion.packageId, suggestion.appLabel)
                                coroutineScope.launch {
                                    val res = snackbarHostState.showSnackbar(
                                        message = chainQueuedTemplate.replace("\u0000", suggestion.appLabel),
                                        actionLabel = actionCancelLabel,
                                        duration = androidx.compose.material3.SnackbarDuration.Long
                                    )
                                    if (res == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                                        viewModel.cancelActiveJob()
                                    }
                                }
                            }
                        },
                        onDelete = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            pendingDeleteTarget = out
                        }
                    )
                }
            }
        }
    }

    pendingCloneAgain?.let { (target, suggestion) ->
        val isFileSource = updateCandidates[target.packageName]?.sourceType == "FILE"
        AlertDialog(
            onDismissRequest = { pendingCloneAgain = null },
            containerColor = cosmic.dialogSurface,
            title = {
                Text(
                    text = stringResource(R.string.clone_again_confirm_title),
                    color = cosmic.textPrimary,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(
                            R.string.clone_again_confirm_body_fmt,
                            target.appLabel,
                            suggestion.appLabel,
                            suggestion.packageId
                        ),
                        fontSize = 13.sp,
                        color = cosmic.textSecondary,
                        lineHeight = 19.sp
                    )
                    if (isFileSource) {
                        Text(
                            text = stringResource(R.string.clone_again_pick_file_hint),
                            fontSize = 12.sp,
                            color = cosmic.gold
                        )
                    }
                }
            },
            confirmButton = {
                CosmicPrimaryButton(
                    text = stringResource(R.string.clone_again_confirm_btn),
                    containerColor = cosmic.cyan,
                    onClick = {
                        pendingCloneAgain = null
                        if (isFileSource) {
                            pendingCloneAgainFile = target to suggestion
                            cloneAgainFilePicker.launch(
                                arrayOf(
                                    "application/vnd.android.package-archive",
                                    "application/zip",
                                    "application/octet-stream",
                                    "*/*"
                                )
                            )
                        } else {
                            viewModel.cloneAgainFromOutput(target, suggestion.packageId, suggestion.appLabel)
                        }
                    },
                    modifier = Modifier.testTag("clone_again_confirm_button")
                )
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingCloneAgain = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.action_cancel), color = cosmic.textSecondary)
                }
            }
        )
    }

    pendingDeleteTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteTarget = null },
            containerColor = cosmic.dialogSurface,
            title = {
                Text(
                    text = stringResource(R.string.clone_delete_confirm_title),
                    color = cosmic.rose,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = stringResource(R.string.clone_delete_confirm_body_fmt, target.appLabel),
                    fontSize = 13.sp,
                    color = cosmic.textSecondary,
                    lineHeight = 19.sp
                )
            },
            confirmButton = {
                CosmicPrimaryButton(
                    text = stringResource(R.string.action_delete),
                    containerColor = cosmic.rose,
                    onClick = {
                        pendingDeleteTarget = null
                        viewModel.deleteOutput(target)
                    },
                    modifier = Modifier.testTag("clone_delete_confirm_button")
                )
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDeleteTarget = null },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.action_cancel), color = cosmic.textSecondary)
                }
            }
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

    pendingKeyMismatch?.let { mismatch ->
        AlertDialog(
            onDismissRequest = { viewModel.dismissPendingKeyMismatch() },
            containerColor = cosmic.dialogSurface,
            title = {
                Text(
                    text = stringResource(R.string.update_reinstall_warning_title),
                    color = cosmic.rose,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(R.string.err_update_key_mismatch),
                        fontSize = 13.sp,
                        color = cosmic.textSecondary,
                        lineHeight = 19.sp
                    )
                    Text(
                        text = stringResource(R.string.update_key_mismatch_backup_hint),
                        fontSize = 12.sp,
                        color = cosmic.cyan,
                        lineHeight = 17.sp
                    )
                }
            },
            confirmButton = {
                CosmicPrimaryButton(
                    text = stringResource(R.string.action_reinstall_wipe_data),
                    containerColor = cosmic.rose,
                    onClick = {
                        when (mismatch) {
                            is PendingKeyMismatch.FromInstalled ->
                                viewModel.startOneTapUpdate(mismatch.output, allowReinstallOnKeyMismatch = true)
                            is PendingKeyMismatch.FromFile ->
                                viewModel.updateCloneFromFile(mismatch.output, mismatch.uri, allowReinstallOnKeyMismatch = true)
                        }
                    }
                )
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.dismissPendingKeyMismatch() },
                    modifier = Modifier.heightIn(min = 48.dp)
                ) {
                    Text(stringResource(R.string.action_cancel), color = cosmic.textSecondary)
                }
            }
        )
    }
}

@Composable
private fun CloneOutputCard(
    output: OutputFileEntity,
    fileExists: Boolean,
    canOpenInstalled: Boolean,
    updateCandidate: UpdateCandidate?,
    isBusyBuilding: Boolean,
    onUpdateNow: () -> Unit,
    onUpdateFromFile: () -> Unit,
    onInstall: () -> Unit,
    onOpenApp: () -> Unit,
    onSaveAs: () -> Unit,
    onShare: () -> Unit,
    onCloneAgain: () -> Unit,
    onDelete: () -> Unit
) {
    val cosmic = CosmicTheme.colors
    val sdf = remember { SimpleDateFormat("MMM dd, yyyy HH:mm", Locale.getDefault()) }
    val dateStr = sdf.format(Date(if (output.lastUpdatedAt > 0L) output.lastUpdatedAt else output.createdAt))
    var menuExpanded by remember { mutableStateOf(false) }

    val hasUpdate = updateCandidate?.hasUpdate == true && !updateCandidate.cloneHasHigherVersion
    val wasUpdated = output.lastUpdatedAt > 0L

    val statusText: String
    val statusColor: Color
    when {
        hasUpdate -> {
            statusText = stringResource(R.string.status_update_available)
            statusColor = cosmic.gold
        }
        wasUpdated && canOpenInstalled -> {
            statusText = stringResource(R.string.status_updated)
            statusColor = cosmic.green
        }
        canOpenInstalled -> {
            statusText = stringResource(R.string.status_installed)
            statusColor = cosmic.cyan
        }
        !fileExists -> {
            statusText = stringResource(R.string.status_missing)
            statusColor = cosmic.rose
        }
        else -> {
            statusText = stringResource(R.string.status_not_installed)
            statusColor = cosmic.textSecondary
        }
    }

    GalaxyGlassCard(accentColor = statusColor, contentPadding = 14.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CloneAppIcon(
                    apkPath = output.filePath,
                    packageName = output.packageName,
                    contentDescription = output.appLabel,
                    size = 48.dp,
                    cornerRadius = 14.dp
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = output.appLabel,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = cosmic.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        Text(
                            text = output.packageName,
                            style = TextStyle(
                                fontSize = 12.sp,
                                color = cosmic.cyan,
                                fontFamily = ForgeMonoFontFamily,
                                textDirection = TextDirection.Ltr
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    val versionSummary = buildString {
                        append("v${output.versionName} (${output.versionCode})")
                        if (output.sourcePackage.isNotBlank() && output.sourcePackage != output.packageName) {
                            append(" • ")
                            append(stringResource(R.string.clone_from_version_fmt, output.sourcePackage.substringAfterLast('.'), output.versionName))
                        }
                    }
                    Text(
                        text = versionSummary,
                        fontSize = 12.sp,
                        color = cosmic.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = onCloneAgain,
                        enabled = !isBusyBuilding,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("clone_quick_clone_${output.packageName}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = stringResource(R.string.action_quick_clone),
                            tint = if (!isBusyBuilding) cosmic.gold else cosmic.textMuted
                        )
                    }
                    Box {
                        IconButton(
                            onClick = { menuExpanded = true },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("clone_overflow_${output.packageName}")
                        ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = stringResource(R.string.action_more_options),
                            tint = cosmic.textSecondary
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_export)) },
                            leadingIcon = { Icon(Icons.Default.Download, contentDescription = null) },
                            enabled = fileExists,
                            onClick = { menuExpanded = false; onSaveAs() }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_share)) },
                            leadingIcon = { Icon(Icons.Default.Share, contentDescription = null) },
                            enabled = fileExists,
                            onClick = { menuExpanded = false; onShare() }
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_clone_again)) },
                            leadingIcon = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                            enabled = !isBusyBuilding,
                            onClick = { menuExpanded = false; onCloneAgain() }
                        )
                        if (updateCandidate == null || updateCandidate.sourceType == "FILE") {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_update_from_file)) },
                                leadingIcon = { Icon(Icons.Default.FileOpen, contentDescription = null) },
                                enabled = !isBusyBuilding,
                                onClick = { menuExpanded = false; onUpdateFromFile() }
                            )
                        }
                        if (canOpenInstalled && hasUpdate && fileExists) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.action_open_app)) },
                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null) },
                                onClick = { menuExpanded = false; onOpenApp() }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_delete), color = cosmic.rose) },
                            leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, tint = cosmic.rose) },
                            onClick = { menuExpanded = false; onDelete() }
                        )
                    }
                }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CosmicPillBadge(text = statusText, color = statusColor)
                Text(
                    text = "${formatFileSize(output.fileSizeBytes)} • $dateStr",
                    fontSize = 12.sp,
                    color = cosmic.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (wasUpdated) {
                Text(
                    text = stringResource(R.string.clone_updated_to_fmt, output.versionName),
                    fontSize = 12.sp,
                    color = cosmic.green,
                    fontWeight = FontWeight.Medium
                )
            } else if (updateCandidate?.sourceUninstalled == true) {
                Text(
                    text = stringResource(R.string.err_update_source_uninstalled),
                    fontSize = 12.sp,
                    color = cosmic.textMuted
                )
            } else if (updateCandidate?.cloneHasHigherVersion == true) {
                Text(
                    text = stringResource(
                        R.string.err_update_clone_higher_fmt,
                        updateCandidate.cloneInstalledVersionCode ?: 0L,
                        updateCandidate.newVersionCode
                    ),
                    fontSize = 12.sp,
                    color = cosmic.orange
                )
            }

            // ONE primary button per card: Update > Install > Open
            when {
                hasUpdate -> {
                    CosmicPrimaryButton(
                        text = stringResource(R.string.action_update_clone),
                        icon = Icons.Default.SystemUpdate,
                        containerColor = cosmic.gold,
                        enabled = !isBusyBuilding,
                        onClick = onUpdateNow,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("clone_update_now_${output.packageName}")
                    )
                }
                !canOpenInstalled -> {
                    CosmicPrimaryButton(
                        text = stringResource(R.string.action_install),
                        icon = Icons.Default.InstallMobile,
                        containerColor = cosmic.green,
                        enabled = fileExists,
                        onClick = onInstall,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("clone_install_${output.packageName}")
                    )
                }
                else -> {
                    CosmicPrimaryButton(
                        text = stringResource(R.string.action_open_app),
                        icon = Icons.AutoMirrored.Filled.OpenInNew,
                        containerColor = cosmic.cyan,
                        onClick = onOpenApp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("clone_open_${output.packageName}")
                    )
                }
            }
        }
    }
}
