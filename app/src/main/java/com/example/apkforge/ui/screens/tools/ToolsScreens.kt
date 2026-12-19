package com.example.apkforge.ui.screens.tools

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.apkforge.engine.ArchiveDetector
import com.example.apkforge.engine.AtomicCancellationToken
import com.example.apkforge.tools.ApkInspectorReport
import com.example.apkforge.tools.ApkToolsEngine
import com.example.apkforge.tools.ArchiveEntryRow
import com.example.apkforge.tools.ResignAlignOutcome
import com.example.apkforge.ui.ApkForgeViewModel
import com.example.apkforge.ui.components.CosmicOutlinedButton
import com.example.apkforge.ui.components.CosmicPillBadge
import com.example.apkforge.ui.components.CosmicPrimaryButton
import com.example.apkforge.ui.components.GalaxyGlassCard
import com.example.apkforge.ui.components.InstalledAppPicker
import com.example.apkforge.ui.components.formatFileSize
import com.example.ui.theme.CosmicTheme
import com.example.ui.theme.ForgeMonoFontFamily
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val TOOL_MIME_TYPES = arrayOf(
    "application/vnd.android.package-archive",
    "application/zip",
    "application/octet-stream",
    "*/*"
)

@Composable
private fun ToolScaffold(
    title: String,
    onNavigateBack: () -> Unit,
    content: @Composable () -> Unit
) {
    val cosmic = CosmicTheme.colors
    BackHandler { onNavigateBack() }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .widthIn(max = 720.dp)
            .padding(horizontal = 16.dp)
    ) {
        Spacer(modifier = Modifier.height(6.dp))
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
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = cosmic.textPrimary
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        content()
    }
}

@Composable
fun MergeSplitsToolScreen(onNavigateBack: () -> Unit) {
    val cosmic = CosmicTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isWorking by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var outputFile by remember { mutableStateOf<File?>(null) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var cancelToken by remember { mutableStateOf(AtomicCancellationToken()) }
    val doneSavedMsg = stringResource(R.string.tool_done_saved)
    val workingMsg = stringResource(R.string.tool_working)

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")) { dest ->
        val src = outputFile ?: return@rememberLauncherForActivityResult
        if (dest != null) {
            scope.launch(Dispatchers.IO) {
                runCatching { ApkToolsEngine.copyFileToUri(context, src, dest) }
                    .onSuccess { withContext(Dispatchers.Main) { statusText = doneSavedMsg } }
                    .onFailure { t -> withContext(Dispatchers.Main) { errorText = t.message } }
            }
        }
    }

    val pickLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        val token = AtomicCancellationToken()
        cancelToken = token
        errorText = null
        outputFile = null
        isWorking = true
        statusText = workingMsg
        activeJob = scope.launch {
            try {
                val name = ArchiveDetector.resolveDisplayName(context, uri, "bundle.apks")
                val out = withContext(Dispatchers.IO) {
                    val temp = ApkToolsEngine.copyUriToTempFile(context, uri, "merge_in", name, token)
                    try {
                        ApkToolsEngine.mergeSplitsOnly(context, temp, name, token) { msg ->
                            statusText = msg
                        }
                    } finally {
                        temp.delete()
                    }
                }
                outputFile = out
                statusText = "${out.name} (${formatFileSize(out.length())})"
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                errorText = t.message ?: "Merge failed."
            } finally {
                isWorking = false
            }
        }
    }

    ToolScaffold(stringResource(R.string.tool_merge_splits), onNavigateBack) {
        GalaxyGlassCard(accentColor = cosmic.gold) {
            Text(stringResource(R.string.tool_merge_splits_desc), fontSize = 13.sp, color = cosmic.textSecondary)
            Spacer(modifier = Modifier.height(6.dp))
            Text(stringResource(R.string.tool_resign_warning), fontSize = 12.sp, color = cosmic.gold)
            Spacer(modifier = Modifier.height(12.dp))
            CosmicPrimaryButton(
                text = stringResource(R.string.tool_pick_file),
                enabled = !isWorking,
                containerColor = cosmic.gold,
                onClick = { pickLauncher.launch(TOOL_MIME_TYPES) },
                modifier = Modifier.fillMaxWidth().testTag("tool_merge_pick_button")
            )
            if (isWorking) {
                Spacer(modifier = Modifier.height(10.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = cosmic.gold)
                Spacer(modifier = Modifier.height(6.dp))
                Text(statusText, fontSize = 12.sp, color = cosmic.textSecondary)
                TextButton(onClick = { cancelToken.cancel(); activeJob?.cancel() }) {
                    Text(stringResource(R.string.action_cancel), color = cosmic.rose)
                }
            }
            errorText?.let { Text(it, fontSize = 12.sp, color = cosmic.rose) }
            outputFile?.let { f ->
                Spacer(modifier = Modifier.height(10.dp))
                Text(statusText, fontSize = 12.sp, color = cosmic.green)
                Spacer(modifier = Modifier.height(8.dp))
                CosmicOutlinedButton(
                    text = stringResource(R.string.tool_save_output),
                    icon = Icons.Default.Download,
                    accentColor = cosmic.green,
                    onClick = { saveLauncher.launch(f.name) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
fun ExtractApkToolScreen(viewModel: ApkForgeViewModel, onNavigateBack: () -> Unit) {
    val cosmic = CosmicTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val installedApps by viewModel.installedApps.collectAsState()
    val isLoadingApps by viewModel.isLoadingInstalledApps.collectAsState()
    val userPrefs by viewModel.userPreferences.collectAsState()
    var showPicker by remember { mutableStateOf(false) }
    var asBundle by remember { mutableStateOf(false) }
    var isWorking by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    var extractedFile by remember { mutableStateOf<File?>(null) }
    val doneSavedMsg = stringResource(R.string.tool_done_saved)

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { dest ->
        val src = extractedFile ?: return@rememberLauncherForActivityResult
        if (dest != null) {
            scope.launch(Dispatchers.IO) {
                runCatching { ApkToolsEngine.copyFileToUri(context, src, dest) }
                    .onSuccess { withContext(Dispatchers.Main) { statusText = doneSavedMsg } }
                    .onFailure { t -> withContext(Dispatchers.Main) { errorText = t.message } }
            }
        }
    }

    ToolScaffold(stringResource(R.string.tool_extract_apk), onNavigateBack) {
        GalaxyGlassCard(accentColor = cosmic.green) {
            Text(stringResource(R.string.tool_extract_apk_desc), fontSize = 13.sp, color = cosmic.textSecondary)
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(".apks bundle (all splits)", fontSize = 13.sp, color = cosmic.textPrimary)
                Switch(checked = asBundle, onCheckedChange = { asBundle = it })
            }
            Spacer(modifier = Modifier.height(10.dp))
            CosmicPrimaryButton(
                text = stringResource(R.string.tool_pick_installed),
                enabled = !isWorking,
                containerColor = cosmic.green,
                onClick = { showPicker = true },
                modifier = Modifier.fillMaxWidth().testTag("tool_extract_pick_button")
            )
            if (isWorking) {
                Spacer(modifier = Modifier.height(10.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = cosmic.green)
            }
            errorText?.let { Text(it, fontSize = 12.sp, color = cosmic.rose) }
            extractedFile?.let { f ->
                Spacer(modifier = Modifier.height(10.dp))
                Text("${f.name} (${formatFileSize(f.length())})", fontSize = 12.sp, color = cosmic.green)
                Spacer(modifier = Modifier.height(8.dp))
                CosmicOutlinedButton(
                    text = stringResource(R.string.tool_save_output),
                    icon = Icons.Default.Download,
                    accentColor = cosmic.green,
                    onClick = { saveLauncher.launch(f.name) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }

    if (showPicker) {
        InstalledAppPicker(
            apps = installedApps,
            isLoading = isLoadingApps,
            errorMessage = null,
            onRefresh = { viewModel.loadInstalledApps() },
            onSelectApp = { app ->
                showPicker = false
                isWorking = true
                errorText = null
                extractedFile = null
                scope.launch {
                    try {
                        val file = withContext(Dispatchers.IO) {
                            ApkToolsEngine.extractInstalledApp(context, app.packageName, asBundle, AtomicCancellationToken())
                        }
                        extractedFile = file
                        statusText = file.name
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        errorText = t.message ?: "Extract failed."
                    } finally {
                        isWorking = false
                    }
                }
            },
            onDismiss = { showPicker = false },
            selectedFilter = userPrefs.appPickerFilter,
            onFilterSelected = viewModel::setAppPickerFilter
        )
    }
}

@Composable
fun InstallBundleToolScreen(onNavigateBack: () -> Unit) {
    val cosmic = CosmicTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isWorking by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }
    val workingMsg = stringResource(R.string.tool_working)

    val pickLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        isWorking = true
        errorText = null
        statusText = workingMsg
        scope.launch {
            try {
                val name = ArchiveDetector.resolveDisplayName(context, uri, "bundle.apks")
                withContext(Dispatchers.IO) {
                    val temp = ApkToolsEngine.copyUriToTempFile(context, uri, "inst_bundle", name)
                    try {
                        ApkToolsEngine.installSplitBundle(context, temp, name, AtomicCancellationToken()) { msg ->
                            statusText = msg
                        }
                    } finally {
                        temp.delete()
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                errorText = t.message ?: "Bundle install failed."
            } finally {
                isWorking = false
            }
        }
    }

    ToolScaffold(stringResource(R.string.tool_install_bundle), onNavigateBack) {
        GalaxyGlassCard(accentColor = cosmic.cyan) {
            Text(stringResource(R.string.tool_install_bundle_desc), fontSize = 13.sp, color = cosmic.textSecondary)
            Spacer(modifier = Modifier.height(12.dp))
            CosmicPrimaryButton(
                text = stringResource(R.string.tool_pick_file),
                enabled = !isWorking,
                containerColor = cosmic.cyan,
                onClick = { pickLauncher.launch(TOOL_MIME_TYPES) },
                modifier = Modifier.fillMaxWidth().testTag("tool_install_bundle_pick_button")
            )
            if (isWorking) {
                Spacer(modifier = Modifier.height(10.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = cosmic.cyan)
            }
            if (statusText.isNotBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                Text(statusText, fontSize = 12.sp, color = cosmic.textSecondary)
            }
            errorText?.let { Text(it, fontSize = 12.sp, color = cosmic.rose) }
        }
    }
}

@Composable
fun ResignAlignToolScreen(onNavigateBack: () -> Unit) {
    val cosmic = CosmicTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enable16Kb by remember { mutableStateOf(true) }
    var isWorking by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var outcome by remember { mutableStateOf<ResignAlignOutcome?>(null) }

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")) { dest ->
        val src = outcome?.outputFile ?: return@rememberLauncherForActivityResult
        if (dest != null) {
            scope.launch(Dispatchers.IO) {
                runCatching { ApkToolsEngine.copyFileToUri(context, src, dest) }
            }
        }
    }

    val pickLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        isWorking = true
        errorText = null
        outcome = null
        scope.launch {
            try {
                val name = ArchiveDetector.resolveDisplayName(context, uri, "app.apk")
                val res = withContext(Dispatchers.IO) {
                    val tempIn = ApkToolsEngine.copyUriToTempFile(context, uri, "resign_in", name)
                    val outDir = File(context.cacheDir, "tools_out").apply { mkdirs() }
                    val outApk = File(outDir, "resigned_${name.substringBeforeLast('.')}.apk")
                    try {
                        ApkToolsEngine.resignAndAlignApk(
                            inputApk = tempIn,
                            outputApk = outApk,
                            enable16Kb = enable16Kb,
                            enableV1 = true,
                            enableV2 = true,
                            enableV3 = true
                        )
                    } finally {
                        tempIn.delete()
                    }
                }
                outcome = res
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                errorText = t.message ?: "Re-sign failed."
            } finally {
                isWorking = false
            }
        }
    }

    ToolScaffold(stringResource(R.string.tool_resign_align), onNavigateBack) {
        GalaxyGlassCard(accentColor = cosmic.violet) {
            Text(stringResource(R.string.tool_resign_align_desc), fontSize = 13.sp, color = cosmic.textSecondary)
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("16KB page alignment", fontSize = 13.sp, color = cosmic.textPrimary)
                Switch(checked = enable16Kb, onCheckedChange = { enable16Kb = it })
            }
            Spacer(modifier = Modifier.height(10.dp))
            CosmicPrimaryButton(
                text = stringResource(R.string.tool_pick_file),
                enabled = !isWorking,
                containerColor = cosmic.violet,
                onClick = { pickLauncher.launch(TOOL_MIME_TYPES) },
                modifier = Modifier.fillMaxWidth().testTag("tool_resign_pick_button")
            )
            if (isWorking) {
                Spacer(modifier = Modifier.height(10.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = cosmic.violet)
            }
            errorText?.let { Text(it, fontSize = 12.sp, color = cosmic.rose) }
            outcome?.let { res ->
                Spacer(modifier = Modifier.height(10.dp))
                Text(stringResource(R.string.tool_before_after_fp), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = cosmic.cyan)
                Text(
                    text = "Before: ${res.beforeSha256.take(35)}\nAfter:  ${res.afterSha256.take(35)}",
                    style = TextStyle(fontFamily = ForgeMonoFontFamily, fontSize = 12.sp, color = cosmic.textSecondary, textDirection = TextDirection.Ltr)
                )
                Spacer(modifier = Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CosmicPillBadge(res.schemeLabel, cosmic.green)
                    CosmicPillBadge(if (res.is16KbAligned) "16KB OK" else "4B OK", if (res.is16KbAligned) cosmic.green else cosmic.gold)
                }
                Spacer(modifier = Modifier.height(8.dp))
                CosmicOutlinedButton(
                    text = stringResource(R.string.tool_save_output),
                    icon = Icons.Default.Download,
                    accentColor = cosmic.green,
                    onClick = { saveLauncher.launch(res.outputFile.name) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
fun ApkInspectorToolScreen(onNavigateBack: () -> Unit) {
    val cosmic = CosmicTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isWorking by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<ApkInspectorReport?>(null) }
    var manifestQuery by remember { mutableStateOf("") }

    val pickLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        isWorking = true
        errorText = null
        report = null
        scope.launch {
            try {
                val name = ArchiveDetector.resolveDisplayName(context, uri, "inspect.apk")
                val res = withContext(Dispatchers.IO) {
                    val temp = ApkToolsEngine.copyUriToTempFile(context, uri, "inspect_in", name)
                    try {
                        ApkToolsEngine.inspectApk(temp, name)
                    } finally {
                        temp.delete()
                    }
                }
                report = res
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                errorText = t.message ?: "Inspection failed."
            } finally {
                isWorking = false
            }
        }
    }

    ToolScaffold(stringResource(R.string.tool_inspector), onNavigateBack) {
        LazyColumn(
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                GalaxyGlassCard(accentColor = cosmic.cyan) {
                    Text(stringResource(R.string.tool_inspector_desc), fontSize = 13.sp, color = cosmic.textSecondary)
                    Spacer(modifier = Modifier.height(10.dp))
                    CosmicPrimaryButton(
                        text = stringResource(R.string.tool_pick_file),
                        enabled = !isWorking,
                        containerColor = cosmic.cyan,
                        onClick = { pickLauncher.launch(TOOL_MIME_TYPES) },
                        modifier = Modifier.fillMaxWidth().testTag("tool_inspector_pick_button")
                    )
                    if (isWorking) {
                        Spacer(modifier = Modifier.height(10.dp))
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = cosmic.cyan)
                    }
                    errorText?.let { Text(it, fontSize = 12.sp, color = cosmic.rose) }
                }
            }

            report?.let { r ->
                item {
                    GalaxyGlassCard(accentColor = cosmic.green) {
                        Text(r.appLabel, style = MaterialTheme.typography.titleMedium, color = cosmic.textPrimary)
                        Text(
                            text = "${r.packageName} • v${r.versionName} (${r.versionCode})",
                            style = TextStyle(fontFamily = ForgeMonoFontFamily, fontSize = 12.sp, color = cosmic.cyan, textDirection = TextDirection.Ltr)
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text("SDK ${r.minSdk}–${r.targetSdk} • ${formatFileSize(r.fileSizeBytes)}", fontSize = 12.sp, color = cosmic.textSecondary)
                        Text("MD5: ${r.md5}\nSHA-1: ${r.sha1}\nSHA-256: ${r.sha256}", style = TextStyle(fontFamily = ForgeMonoFontFamily, fontSize = 12.sp, color = cosmic.textMuted, textDirection = TextDirection.Ltr))
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            CosmicPillBadge(r.signerScheme, cosmic.green)
                            CosmicPillBadge(if (r.isZip16KbAligned && r.isElf16KbAligned) "16KB OK" else "Align Warn", if (r.isZip16KbAligned && r.isElf16KbAligned) cosmic.green else cosmic.gold)
                            if (r.isDebuggable) CosmicPillBadge("Debug", cosmic.gold)
                        }
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Activities: ${r.activitiesCount} • Services: ${r.servicesCount} • Receivers: ${r.receiversCount} • Providers: ${r.providersCount} • Perms: ${r.permissions.size}",
                            fontSize = 12.sp,
                            color = cosmic.textSecondary
                        )
                        if (r.nativeAbis.isNotEmpty()) {
                            Text("ABIs: ${r.nativeAbis.joinToString(", ")}", fontSize = 12.sp, color = cosmic.textMuted)
                        }
                    }
                }
                item {
                    GalaxyGlassCard(accentColor = cosmic.violet) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(stringResource(R.string.tool_manifest_title), fontWeight = FontWeight.Bold, color = cosmic.violet)
                            IconButton(onClick = {
                                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                cm.setPrimaryClip(ClipData.newPlainText("AndroidManifest.xml", r.manifestXml))
                            }) {
                                Icon(Icons.Default.ContentCopy, contentDescription = stringResource(R.string.tool_copy), tint = cosmic.cyan)
                            }
                        }
                        OutlinedTextField(
                            value = manifestQuery,
                            onValueChange = { manifestQuery = it },
                            label = { Text(stringResource(R.string.tool_search_hint)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        val filteredXml = remember(r.manifestXml, manifestQuery) {
                            if (manifestQuery.isBlank()) r.manifestXml.take(12_000)
                            else r.manifestXml.lineSequence()
                                .filter { it.contains(manifestQuery, ignoreCase = true) }
                                .joinToString("\n")
                                .take(12_000)
                        }
                        Text(
                            text = filteredXml,
                            style = TextStyle(fontFamily = ForgeMonoFontFamily, fontSize = 12.sp, color = cosmic.textSecondary, textDirection = TextDirection.Ltr),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(cosmic.codeSurface)
                                .padding(10.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun ArchiveBrowserToolScreen(onNavigateBack: () -> Unit) {
    val cosmic = CosmicTheme.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var archiveFile by remember { mutableStateOf<File?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<ArchiveEntryRow>>(emptyList()) }
    val selected = remember { mutableStateListOf<String>() }
    var previewTitle by remember { mutableStateOf<String?>(null) }
    var previewText by remember { mutableStateOf<String?>(null) }
    var previewImageBytes by remember { mutableStateOf<ByteArray?>(null) }
    var statusText by remember { mutableStateOf("") }

    val extractLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { dest ->
        val src = archiveFile ?: return@rememberLauncherForActivityResult
        if (dest != null && selected.isNotEmpty()) {
            scope.launch(Dispatchers.IO) {
                val tmpZip = File(context.cacheDir, "tools_out/extracted_${System.currentTimeMillis()}.zip").apply { parentFile?.mkdirs() }
                try {
                    val count = ApkToolsEngine.extractSelectedEntriesToZip(src, selected.toSet(), tmpZip)
                    ApkToolsEngine.copyFileToUri(context, tmpZip, dest)
                    withContext(Dispatchers.Main) { statusText = "Extracted $count entries" }
                } finally {
                    tmpZip.delete()
                }
            }
        }
    }

    val pickLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val name = ArchiveDetector.resolveDisplayName(context, uri, "archive.apk")
            val (file, list) = withContext(Dispatchers.IO) {
                val temp = ApkToolsEngine.copyUriToTempFile(context, uri, "browse_in", name)
                temp to ApkToolsEngine.listArchiveEntries(temp)
            }
            archiveFile = file
            entries = list
            selected.clear()
        }
    }

    val filtered = remember(entries, searchQuery) {
        if (searchQuery.isBlank()) entries
        else entries.filter { it.name.contains(searchQuery, ignoreCase = true) }
    }

    ToolScaffold(stringResource(R.string.tool_archive_browser), onNavigateBack) {
        GalaxyGlassCard(accentColor = cosmic.gold) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                CosmicPrimaryButton(
                    text = stringResource(R.string.tool_pick_file),
                    containerColor = cosmic.gold,
                    onClick = { pickLauncher.launch(TOOL_MIME_TYPES) },
                    modifier = Modifier.weight(1f).testTag("tool_archive_pick_button")
                )
                if (selected.isNotEmpty()) {
                    CosmicOutlinedButton(
                        text = "${stringResource(R.string.tool_extract_selected)} (${selected.size})",
                        accentColor = cosmic.green,
                        onClick = { extractLauncher.launch("extracted_entries.zip") }
                    )
                }
            }
            if (archiveFile != null) {
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    label = { Text(stringResource(R.string.tool_search_hint)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (statusText.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(statusText, fontSize = 12.sp, color = cosmic.green)
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        LazyColumn(
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(filtered.take(250), key = { it.name }) { row ->
                val isChecked = row.name in selected
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(cosmic.glassSurface)
                        .clickable {
                            val file = archiveFile ?: return@clickable
                            if (row.isImagePreviewable) {
                                scope.launch(Dispatchers.IO) {
                                    val bytes = runCatching { ApkToolsEngine.readEntryBytesSafe(file, row.name) }.getOrNull()
                                    withContext(Dispatchers.Main) {
                                        previewTitle = row.name
                                        previewText = null
                                        previewImageBytes = bytes
                                    }
                                }
                            } else if (row.isTextPreviewable) {
                                scope.launch(Dispatchers.IO) {
                                    val text = runCatching { ApkToolsEngine.readEntryTextPreview(file, row.name) }.getOrDefault("Unable to preview")
                                    withContext(Dispatchers.Main) {
                                        previewTitle = row.name
                                        previewText = text
                                        previewImageBytes = null
                                    }
                                }
                            }
                        }
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = isChecked,
                        onCheckedChange = { checked ->
                            if (checked) selected.add(row.name) else selected.remove(row.name)
                        }
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = row.name,
                            style = TextStyle(fontFamily = ForgeMonoFontFamily, fontSize = 12.sp, color = cosmic.textPrimary, textDirection = TextDirection.Ltr),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${formatFileSize(row.sizeBytes)} • ${row.method} • CRC ${row.crcHex}",
                            fontSize = 12.sp,
                            color = cosmic.textMuted
                        )
                    }
                }
            }
        }
    }

    if (previewTitle != null) {
        AlertDialog(
            onDismissRequest = { previewTitle = null; previewText = null; previewImageBytes = null },
            containerColor = cosmic.dialogSurface,
            title = { Text(previewTitle.orEmpty(), fontSize = 14.sp, maxLines = 2, color = cosmic.textPrimary) },
            text = {
                val imgBmp = remember(previewImageBytes) {
                    previewImageBytes?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }
                }
                if (imgBmp != null) {
                    Image(bitmap = imgBmp.asImageBitmap(), contentDescription = previewTitle, modifier = Modifier.fillMaxWidth().height(200.dp))
                } else {
                    Text(
                        text = previewText.orEmpty().take(3000),
                        style = TextStyle(fontFamily = ForgeMonoFontFamily, fontSize = 12.sp, color = cosmic.textSecondary, textDirection = TextDirection.Ltr)
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { previewTitle = null; previewText = null; previewImageBytes = null }) {
                    Text(stringResource(R.string.action_dismiss), color = cosmic.cyan)
                }
            }
        )
    }
}
