package com.example.apkforge.ui.screens.tools

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.example.R
import com.example.apkforge.data.keystore.KeyManager
import com.example.apkforge.engine.ArchiveDetector
import com.example.apkforge.engine.AtomicCancellationToken
import com.example.apkforge.engine.IconPaletteHelper
import com.example.apkforge.model.IconLookMode
import com.example.apkforge.model.IconShape
import com.example.apkforge.tools.ApkDiffReport
import com.example.apkforge.tools.ApkToolsEngine
import com.example.apkforge.tools.ManifestEditOutcome
import com.example.apkforge.tools.ManifestEditRequest
import com.example.apkforge.tools.OptimizeOutcome
import com.example.apkforge.tools.ProToolsEngine
import com.example.apkforge.tools.ResourceViewerSnapshot
import com.example.apkforge.tools.SignatureAuditReport
import com.example.apkforge.ui.ApkForgeViewModel
import com.example.apkforge.ui.ForgeFormatter
import com.example.apkforge.ui.components.CosmicOutlinedButton
import com.example.apkforge.ui.components.CosmicPillBadge
import com.example.apkforge.ui.components.CosmicPrimaryButton
import com.example.apkforge.ui.components.GalaxyGlassCard
import com.example.ui.theme.CosmicTheme
import com.example.ui.theme.ForgeMonoFontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

@Composable
private fun ProToolShell(
    titleRes: Int,
    onNavigateBack: () -> Unit,
    content: @Composable () -> Unit
) {
    val cosmic = CosmicTheme.colors
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 680.dp)
                .padding(horizontal = 16.dp)
        ) {
            Spacer(modifier = Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onNavigateBack, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back), tint = cosmic.textPrimary)
                }
                Text(stringResource(titleRes), style = MaterialTheme.typography.titleLarge, color = cosmic.textPrimary)
            }
            Spacer(modifier = Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
fun CompareApksToolScreen(onNavigateBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cosmic = CosmicTheme.colors
    var leftFile by remember { mutableStateOf<File?>(null) }
    var rightFile by remember { mutableStateOf<File?>(null) }
    var working by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<ApkDiffReport?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    val pickLeft = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch(Dispatchers.IO) {
            runCatching { ApkToolsEngine.copyUriToTempFile(ctx, uri, "cmp_a", ArchiveDetector.resolveDisplayName(ctx, uri, "a.apk")) }
                .onSuccess { leftFile = it; error = null }
                .onFailure { error = it.message }
        }
    }
    val pickRight = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch(Dispatchers.IO) {
            runCatching { ApkToolsEngine.copyUriToTempFile(ctx, uri, "cmp_b", ArchiveDetector.resolveDisplayName(ctx, uri, "b.apk")) }
                .onSuccess { rightFile = it; error = null }
                .onFailure { error = it.message }
        }
    }

    ProToolShell(R.string.tool_compare_apks, onNavigateBack) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
            item {
                GalaxyGlassCard(accentColor = cosmic.cyan) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CosmicOutlinedButton(
                            text = leftFile?.name ?: "APK A",
                            accentColor = cosmic.cyan,
                            onClick = { pickLeft.launch(arrayOf("*/*")) },
                            modifier = Modifier.weight(1f)
                        )
                        CosmicOutlinedButton(
                            text = rightFile?.name ?: "APK B",
                            accentColor = cosmic.violet,
                            onClick = { pickRight.launch(arrayOf("*/*")) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    CosmicPrimaryButton(
                        text = stringResource(R.string.tool_compare_apks),
                        containerColor = cosmic.cyan,
                        enabled = leftFile != null && rightFile != null && !working,
                        onClick = {
                            val a = leftFile ?: return@CosmicPrimaryButton
                            val b = rightFile ?: return@CosmicPrimaryButton
                            working = true; error = null
                            scope.launch {
                                val res = withContext(Dispatchers.IO) { runCatching { ProToolsEngine.compareApks(a, b) } }
                                working = false
                                res.onSuccess { report = it }.onFailure { error = it.message }
                            }
                        },
                        modifier = Modifier.fillMaxWidth().testTag("tool_compare_run_button")
                    )
                    if (working) { Spacer(Modifier.height(8.dp)); LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    error?.let { Text(it, fontSize = 12.sp, color = cosmic.rose) }
                }
            }
            report?.let { r ->
                item {
                    GalaxyGlassCard(accentColor = if (r.sameSigner) cosmic.green else cosmic.gold) {
                        Text("${r.leftPkg} (${r.leftVersion}) → ${r.rightPkg} (${r.rightVersion})", fontSize = 12.sp, fontFamily = ForgeMonoFontFamily, color = cosmic.textPrimary)
                        Text("${ForgeFormatter.formatBytes(r.leftSize)} → ${ForgeFormatter.formatBytes(r.rightSize)}", fontSize = 12.sp, color = cosmic.textSecondary)
                        Text(if (r.sameSigner) "Same signer ✓" else "Different signer", fontSize = 12.sp, color = if (r.sameSigner) cosmic.green else cosmic.gold)
                        Text("+${r.addedEntries.size} / -${r.removedEntries.size} / ~${r.modifiedEntries.size} / =${r.identicalEntriesCount}", fontSize = 12.sp, color = cosmic.cyan)
                        if (r.addedPermissions.isNotEmpty()) Text("+Perms: ${r.addedPermissions.joinToString()}", fontSize = 11.sp, color = cosmic.gold)
                        if (r.removedPermissions.isNotEmpty()) Text("-Perms: ${r.removedPermissions.joinToString()}", fontSize = 11.sp, color = cosmic.green)
                    }
                }
            }
        }
    }
}

@Composable
fun ResourceViewerToolScreen(onNavigateBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cosmic = CosmicTheme.colors
    var apkFile by remember { mutableStateOf<File?>(null) }
    var query by remember { mutableStateOf("") }
    var snapshot by remember { mutableStateOf<ResourceViewerSnapshot?>(null) }
    var previewTitle by remember { mutableStateOf<String?>(null) }
    var previewText by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            working = true
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val f = ApkToolsEngine.copyUriToTempFile(ctx, uri, "resv", ArchiveDetector.resolveDisplayName(ctx, uri, "app.apk"))
                        f to ProToolsEngine.inspectResources(f, query)
                    }
                }
                working = false
                res.onSuccess { (f, snap) -> apkFile = f; snapshot = snap }
            }
        }
    }

    ProToolShell(R.string.tool_resource_viewer, onNavigateBack) {
        CosmicPrimaryButton(
            text = apkFile?.name ?: stringResource(R.string.tool_pick_file),
            containerColor = cosmic.violet,
            onClick = { picker.launch(arrayOf("*/*")) },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = query,
            onValueChange = { q ->
                query = q
                apkFile?.let { f ->
                    scope.launch {
                        snapshot = withContext(Dispatchers.IO) { ProToolsEngine.inspectResources(f, q) }
                    }
                }
            },
            singleLine = true,
            placeholder = { Text(stringResource(R.string.tool_search_hint)) },
            modifier = Modifier.fillMaxWidth()
        )
        if (working) { Spacer(Modifier.height(6.dp)); LinearProgressIndicator(Modifier.fillMaxWidth()) }
        Spacer(Modifier.height(8.dp))
        val snap = snapshot
        if (snap != null) {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
                item {
                    GalaxyGlassCard(accentColor = cosmic.violet, contentPadding = 12.dp) {
                        Text("XML: ${snap.binaryXmlPaths.size} • ARSC Strings: ${snap.arscStringsCount}", fontSize = 12.sp, color = cosmic.violet)
                    }
                }
                items(snap.binaryXmlPaths) { path ->
                    GalaxyGlassCard(
                        contentPadding = 10.dp,
                        modifier = Modifier.fillMaxWidth().clickable {
                            val f = apkFile ?: return@clickable
                            scope.launch {
                                val text = withContext(Dispatchers.IO) { runCatching { ProToolsEngine.decodeBinaryXmlEntry(f, path) }.getOrElse { it.message.orEmpty() } }
                                previewTitle = path
                                previewText = text
                            }
                        }
                    ) {
                        Text(path, fontSize = 12.sp, fontFamily = ForgeMonoFontFamily, color = cosmic.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                items(snap.arscSampleStrings) { s ->
                    Text(s, fontSize = 12.sp, color = cosmic.textSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp))
                }
            }
        }
    }

    if (previewText != null) {
        AlertDialog(
            onDismissRequest = { previewText = null },
            containerColor = cosmic.dialogSurface,
            title = { Text(previewTitle.orEmpty(), fontSize = 13.sp, fontFamily = ForgeMonoFontFamily, color = cosmic.textPrimary) },
            text = { Text(previewText.orEmpty().take(4000), fontSize = 11.sp, fontFamily = ForgeMonoFontFamily, color = cosmic.textSecondary) },
            confirmButton = {
                TextButton(onClick = { previewText = null }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.action_dismiss), color = cosmic.cyan)
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CertManagerToolScreen(onNavigateBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cosmic = CosmicTheme.colors
    var report by remember { mutableStateOf<SignatureAuditReport?>(null) }
    var working by remember { mutableStateOf(false) }
    val keyAliases = remember {
        runCatching { KeyManager(ctx).listAllAliases() }.getOrDefault(emptyList())
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            working = true
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val f = ApkToolsEngine.copyUriToTempFile(ctx, uri, "sig", ArchiveDetector.resolveDisplayName(ctx, uri, "app.apk"))
                        ProToolsEngine.inspectSignatures(f)
                    }
                }
                working = false
                res.onSuccess { report = it }
            }
        }
    }

    ProToolShell(R.string.tool_cert_manager, onNavigateBack) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
            item {
                CosmicPrimaryButton(
                    text = stringResource(R.string.tool_pick_file),
                    containerColor = cosmic.cyan,
                    onClick = { picker.launch(arrayOf("*/*")) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (working) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            report?.let { r ->
                item {
                    GalaxyGlassCard(accentColor = if (r.isVerified) cosmic.green else cosmic.rose) {
                        Text(r.fileName, fontWeight = FontWeight.Bold, color = cosmic.textPrimary)
                        Spacer(Modifier.height(6.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            CosmicPillBadge("v1 ${if (r.v1Verified) "✓" else "✗"}", if (r.v1Verified) cosmic.green else cosmic.textMuted)
                            CosmicPillBadge("v2 ${if (r.v2Verified) "✓" else "✗"}", if (r.v2Verified) cosmic.green else cosmic.textMuted)
                            CosmicPillBadge("v3 ${if (r.v3Verified) "✓" else "✗"}", if (r.v3Verified) cosmic.green else cosmic.textMuted)
                            CosmicPillBadge("v4 ${if (r.hasV4IdsigSidecar) "idsig" else "—"}", if (r.hasV4IdsigSidecar) cosmic.cyan else cosmic.textMuted)
                        }
                        Spacer(Modifier.height(6.dp))
                        if (r.certSubject.isNotBlank()) Text(r.certSubject, fontSize = 12.sp, color = cosmic.textSecondary)
                        if (r.certSha256.isNotBlank()) Text("SHA-256: ${ForgeFormatter.isolateLtr(r.certSha256)}", fontSize = 11.sp, fontFamily = ForgeMonoFontFamily, color = cosmic.cyan)
                        if (r.errors.isNotEmpty()) Text(r.errors.joinToString("\n"), fontSize = 11.sp, color = cosmic.rose)
                    }
                }
            }
            item {
                GalaxyGlassCard(accentColor = cosmic.violet) {
                    Text("Local Keystore (${keyAliases.size})", fontWeight = FontWeight.Bold, color = cosmic.textPrimary)
                    Spacer(Modifier.height(4.dp))
                    keyAliases.take(20).forEach { alias ->
                        Text("• $alias", fontSize = 12.sp, fontFamily = ForgeMonoFontFamily, color = cosmic.textSecondary)
                    }
                }
            }
        }
    }
}

@Composable
fun ManifestEditorToolScreen(onNavigateBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cosmic = CosmicTheme.colors
    var apkFile by remember { mutableStateOf<File?>(null) }
    var newLabel by remember { mutableStateOf("") }
    var newVerName by remember { mutableStateOf("") }
    var newVerCode by remember { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<ManifestEditOutcome?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch(Dispatchers.IO) {
            runCatching {
                val f = ApkToolsEngine.copyUriToTempFile(ctx, uri, "medit", ArchiveDetector.resolveDisplayName(ctx, uri, "app.apk"))
                val r = ApkToolsEngine.inspectApk(f)
                f to r
            }.onSuccess { (f, r) ->
                apkFile = f; newLabel = r.appLabel; newVerName = r.versionName; newVerCode = r.versionCode.toString(); error = null
            }.onFailure { error = it.message }
        }
    }
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")) { uri ->
        val out = outcome?.outputFile ?: return@rememberLauncherForActivityResult
        if (uri != null) scope.launch(Dispatchers.IO) { ApkToolsEngine.copyFileToUri(ctx, out, uri) }
    }

    ProToolShell(R.string.tool_manifest_editor, onNavigateBack) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
            item {
                GalaxyGlassCard(accentColor = cosmic.violet) {
                    Text(stringResource(R.string.tool_resign_warning), fontSize = 12.sp, color = cosmic.gold)
                    Spacer(Modifier.height(8.dp))
                    CosmicOutlinedButton(text = apkFile?.name ?: stringResource(R.string.tool_pick_file), onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(value = newLabel, onValueChange = { newLabel = it }, label = { Text("Label") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = newVerName, onValueChange = { newVerName = it }, label = { Text("versionName") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = newVerCode, onValueChange = { newVerCode = it.filter(Char::isDigit) }, label = { Text("versionCode") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(10.dp))
                    CosmicPrimaryButton(
                        text = stringResource(R.string.tool_manifest_editor),
                        containerColor = cosmic.violet,
                        enabled = apkFile != null && !working,
                        onClick = {
                            val src = apkFile ?: return@CosmicPrimaryButton
                            working = true; error = null
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val outDir = File(ctx.cacheDir, "tools_out").apply { mkdirs() }
                                        val outFile = File(outDir, "manifest_edited_${System.currentTimeMillis()}.apk")
                                        ProToolsEngine.editManifestAndResign(
                                            inputApk = src,
                                            outputApk = outFile,
                                            request = ManifestEditRequest(
                                                newLabel = newLabel.ifBlank { null },
                                                newVersionName = newVerName.ifBlank { null },
                                                newVersionCode = newVerCode.toLongOrNull()
                                            )
                                        )
                                    }
                                }
                                working = false
                                res.onSuccess { outcome = it }.onFailure { error = it.message }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (working) { Spacer(Modifier.height(8.dp)); LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    error?.let { Text(it, fontSize = 12.sp, color = cosmic.rose) }
                }
            }
            outcome?.let { o ->
                item {
                    GalaxyGlassCard(accentColor = cosmic.green) {
                        Text("16KB Align: ${if (o.is16KbAligned) "OK" else "Check"} • ${ForgeFormatter.formatBytes(o.outputFile.length())}", fontSize = 12.sp, color = cosmic.green)
                        Text("SHA-256: ${ForgeFormatter.isolateLtr(o.signerFingerprint.take(32))}", fontSize = 11.sp, fontFamily = ForgeMonoFontFamily, color = cosmic.textSecondary)
                        Spacer(Modifier.height(8.dp))
                        CosmicPrimaryButton(
                            text = stringResource(R.string.tool_save_output),
                            containerColor = cosmic.green,
                            onClick = { saveLauncher.launch(o.outputFile.name) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OptimizerToolScreen(onNavigateBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cosmic = CosmicTheme.colors
    var apkFile by remember { mutableStateOf<File?>(null) }
    var abis by remember { mutableStateOf<List<String>>(emptyList()) }
    var keepAbis by remember { mutableStateOf<Set<String>>(emptySet()) }
    var working by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<OptimizeOutcome?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch(Dispatchers.IO) {
            runCatching {
                val f = ApkToolsEngine.copyUriToTempFile(ctx, uri, "opt", ArchiveDetector.resolveDisplayName(ctx, uri, "app.apk"))
                f to ProToolsEngine.listNativeAbis(f)
            }.onSuccess { (f, list) ->
                apkFile = f; abis = list; keepAbis = list.toSet(); error = null
            }.onFailure { error = it.message }
        }
    }
    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")) { uri ->
        val out = outcome?.outputFile ?: return@rememberLauncherForActivityResult
        if (uri != null) scope.launch(Dispatchers.IO) { ApkToolsEngine.copyFileToUri(ctx, out, uri) }
    }

    ProToolShell(R.string.tool_optimizer, onNavigateBack) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
            item {
                GalaxyGlassCard(accentColor = cosmic.green) {
                    Text(stringResource(R.string.tool_resign_warning), fontSize = 12.sp, color = cosmic.gold)
                    Spacer(Modifier.height(8.dp))
                    CosmicOutlinedButton(text = apkFile?.name ?: stringResource(R.string.tool_pick_file), onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth())
                    if (abis.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            abis.forEach { abi ->
                                val selected = abi in keepAbis
                                FilterChip(
                                    selected = selected,
                                    onClick = { keepAbis = if (selected) keepAbis - abi else keepAbis + abi },
                                    label = { Text(abi, fontSize = 12.sp) },
                                    modifier = Modifier.heightIn(min = 48.dp)
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    CosmicPrimaryButton(
                        text = stringResource(R.string.tool_optimizer),
                        containerColor = cosmic.green,
                        enabled = apkFile != null && !working,
                        onClick = {
                            val src = apkFile ?: return@CosmicPrimaryButton
                            working = true; error = null
                            scope.launch {
                                val res = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val outDir = File(ctx.cacheDir, "tools_out").apply { mkdirs() }
                                        ProToolsEngine.optimizeApk(src, File(outDir, "optimized_${System.currentTimeMillis()}.apk"), keepAbis)
                                    }
                                }
                                working = false
                                res.onSuccess { outcome = it }.onFailure { error = it.message }
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (working) { Spacer(Modifier.height(8.dp)); LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    error?.let { Text(it, fontSize = 12.sp, color = cosmic.rose) }
                }
            }
            outcome?.let { o ->
                item {
                    GalaxyGlassCard(accentColor = cosmic.cyan) {
                        Text("${ForgeFormatter.formatBytes(o.beforeSizeBytes)} → ${ForgeFormatter.formatBytes(o.afterSizeBytes)}", fontWeight = FontWeight.Bold, color = cosmic.cyan)
                        Text("Removed ${o.removedEntriesCount} entries • 16KB Align: ${if (o.is16KbAligned) "OK" else "Check"}", fontSize = 12.sp, color = cosmic.textSecondary)
                        if (o.nonAlignedSoLibs.isNotEmpty()) {
                            Text("4KB ELF: ${o.nonAlignedSoLibs.take(6).joinToString()}", fontSize = 11.sp, color = cosmic.gold)
                        }
                        Spacer(Modifier.height(8.dp))
                        CosmicPrimaryButton(text = stringResource(R.string.tool_save_output), containerColor = cosmic.green, onClick = { saveLauncher.launch(o.outputFile.name) }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
    }
}

@Composable
fun InstalledBrowserToolScreen(viewModel: ApkForgeViewModel, onNavigateBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cosmic = CosmicTheme.colors
    val apps by viewModel.installedApps.collectAsState()
    var query by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }

    val filtered = remember(apps, query) {
        val needle = query.trim().lowercase()
        if (needle.isBlank()) apps else apps.filter { it.label.lowercase().contains(needle) || it.packageName.lowercase().contains(needle) }
    }

    ProToolShell(R.string.tool_installed_browser, onNavigateBack) {
        OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true, placeholder = { Text(stringResource(R.string.tool_search_hint)) }, modifier = Modifier.fillMaxWidth())
        status?.let { Text(it, fontSize = 12.sp, color = cosmic.green, modifier = Modifier.padding(vertical = 4.dp)) }
        Spacer(Modifier.height(6.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
            items(filtered, key = { it.packageName }) { app ->
                GalaxyGlassCard(contentPadding = 12.dp) {
                    Text(app.label, fontWeight = FontWeight.Bold, color = cosmic.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${ForgeFormatter.isolateLtr(app.packageName)} • v${app.versionName}", fontSize = 11.sp, fontFamily = ForgeMonoFontFamily, color = cosmic.cyan)
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CosmicOutlinedButton(
                            text = stringResource(R.string.tool_extract_apk),
                            accentColor = cosmic.green,
                            onClick = {
                                scope.launch {
                                    val res = withContext(Dispatchers.IO) {
                                        runCatching { ApkToolsEngine.extractInstalledApp(ctx, app.packageName, app.isSplitApp, AtomicCancellationToken()) }
                                    }
                                    res.onSuccess { f ->
                                        status = "Extracted ${f.name}"
                                        runCatching {
                                            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
                                            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                                type = "application/octet-stream"
                                                putExtra(Intent.EXTRA_STREAM, uri)
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }, f.name))
                                        }
                                    }.onFailure { status = it.message }
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                        CosmicOutlinedButton(
                            text = stringResource(R.string.action_uninstall),
                            accentColor = cosmic.rose,
                            onClick = {
                                runCatching {
                                    ctx.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:${app.packageName}")))
                                }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun IconStudioToolScreen(onNavigateBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val cosmic = CosmicTheme.colors
    var sourceBmp by remember { mutableStateOf<Bitmap?>(null) }
    var lookMode by remember { mutableStateOf(IconLookMode.SAFE_ZONE_BADGE) }
    var shape by remember { mutableStateOf(IconShape.CIRCLE) }
    var hue by remember { mutableFloatStateOf(190f) }

    val previewBmp = remember(sourceBmp, lookMode, shape, hue) {
        val accent = IconPaletteHelper.hsvToArgb(hue, 0.85f, 0.95f)
        IconPaletteHelper.renderLiveCloneIconBitmap(
            sourceBitmap = sourceBmp,
            customBitmap = null,
            mode = lookMode,
            shape = shape,
            accentArgb = accent,
            tintIntensity = 0.72f,
            backgroundArgb = null,
            sizePx = 256
        )
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch(Dispatchers.IO) {
            ctx.contentResolver.openInputStream(uri)?.use { inp ->
                sourceBmp = BitmapFactory.decodeStream(inp)
            }
        }
    }
    val savePng = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        val bmp = previewBmp ?: return@rememberLauncherForActivityResult
        if (uri != null) scope.launch(Dispatchers.IO) {
            ctx.contentResolver.openOutputStream(uri, "wt")?.use { out ->
                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }
    }

    ProToolShell(R.string.tool_icon_studio, onNavigateBack) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
            item {
                GalaxyGlassCard(accentColor = cosmic.gold) {
                    if (previewBmp != null) {
                        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            Image(bitmap = previewBmp.asImageBitmap(), contentDescription = stringResource(R.string.tool_icon_studio), modifier = Modifier.size(120.dp))
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    CosmicOutlinedButton(
                        text = stringResource(R.string.tool_pick_file),
                        accentColor = cosmic.gold,
                        onClick = { imagePicker.launch(androidx.activity.result.PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(IconLookMode.NONE, IconLookMode.SAFE_ZONE_BADGE, IconLookMode.TINT_RECOLOR).forEach { m ->
                            FilterChip(selected = lookMode == m, onClick = { lookMode = m }, label = { Text(m.name, fontSize = 11.sp) }, modifier = Modifier.heightIn(min = 48.dp))
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(IconShape.ORIGINAL, IconShape.CIRCLE, IconShape.ROUNDED_SQUARE, IconShape.SQUIRCLE).forEach { s ->
                            FilterChip(selected = shape == s, onClick = { shape = s }, label = { Text(s.name, fontSize = 11.sp) }, modifier = Modifier.heightIn(min = 48.dp))
                        }
                    }
                    Slider(value = hue, onValueChange = { hue = it }, valueRange = 0f..360f)
                    CosmicPrimaryButton(
                        text = stringResource(R.string.tool_save_output),
                        containerColor = cosmic.green,
                        enabled = previewBmp != null,
                        onClick = { savePng.launch("icon_studio_${System.currentTimeMillis()}.png") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}
