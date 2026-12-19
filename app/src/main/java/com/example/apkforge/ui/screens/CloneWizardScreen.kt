package com.example.apkforge.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.R
import com.example.apkforge.UiError
import com.example.apkforge.engine.ApkPostBuildVerifier
import com.example.apkforge.engine.ArchiveDetector
import com.example.apkforge.engine.CloneWizardEngine
import com.example.apkforge.engine.IconPaletteHelper
import com.example.apkforge.engine.InstallSessionBus
import com.example.apkforge.model.CloneConfig
import com.example.apkforge.model.IconLookMode
import com.example.apkforge.model.IconShape
import com.example.apkforge.toUiError
import com.example.apkforge.ui.ApkForgeViewModel
import com.example.apkforge.ui.InstallOutcome
import com.example.apkforge.ui.components.AnalysisStageCard
import com.example.apkforge.ui.components.CosmicOutlinedButton
import com.example.apkforge.ui.components.CosmicPrimaryButton
import com.example.apkforge.ui.components.GalaxyGlassCard
import com.example.apkforge.ui.components.InstalledAppPicker
import com.example.apkforge.ui.components.UiErrorCard
import com.example.apkforge.ui.screens.clone.CloneBottomActionBar
import com.example.apkforge.ui.screens.clone.LivePreviewCard
import com.example.apkforge.ui.screens.clone.buildStepItems
import com.example.apkforge.ui.screens.clone.cloneOptionsItems
import com.example.apkforge.ui.screens.clone.rememberCloneOptionsState
import com.example.apkforge.ui.screens.clone.resultStepItems
import com.example.ui.theme.CosmicTheme
import kotlinx.coroutines.launch

@Composable
fun CloneWizardScreen(
    viewModel: ApkForgeViewModel,
    onNavigateBack: () -> Unit,
    onNavigateHome: () -> Unit = onNavigateBack,
    modifier: Modifier = Modifier
) {
    val cosmic = CosmicTheme.colors
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()

    val report by viewModel.currentAnalysis.collectAsStateWithLifecycle()
    val activeSplitSet by viewModel.activeSplitSet.collectAsStateWithLifecycle()
    val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
    val isLoadingInstalledApps by viewModel.isLoadingInstalledApps.collectAsStateWithLifecycle()
    val installedAppsError by viewModel.installedAppsError.collectAsStateWithLifecycle()
    val isAnalyzing by viewModel.isAnalyzing.collectAsStateWithLifecycle()
    val analysisProgress by viewModel.analysisProgress.collectAsStateWithLifecycle()
    val deepScanState by viewModel.deepScanState.collectAsStateWithLifecycle()
    val analysisError by viewModel.analysisError.collectAsStateWithLifecycle()
    val buildProgress by viewModel.buildProgress.collectAsStateWithLifecycle()
    val exportResult by viewModel.exportResult.collectAsStateWithLifecycle()
    val installOutcome by viewModel.installOutcome.collectAsStateWithLifecycle()
    val installSession by InstallSessionBus.uiState.collectAsStateWithLifecycle()
    val sourceIconPath by viewModel.sourceIconPreviewPath.collectAsStateWithLifecycle()
    val suggestedColors by viewModel.suggestedIconColors.collectAsStateWithLifecycle()
    val userPrefs by viewModel.userPreferences.collectAsStateWithLifecycle()
    val isActiveBuildUpdate by viewModel.isActiveBuildUpdate.collectAsStateWithLifecycle()

    // 4 clean steps: 0 = Source, 1 = Configure, 2 = Build, 3 = Result
    var wizardStep by rememberSaveable { mutableIntStateOf(if (report != null) 1 else 0) }
    var awaitSourceSelectAdvance by remember { mutableStateOf(false) }
    var showInstalledAppsSheet by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf<UiError?>(null) }
    var postVerifySummary by remember { mutableStateOf<ApkPostBuildVerifier.VerificationSummary?>(null) }
    var showVerifyDetails by rememberSaveable { mutableStateOf(false) }
    var showCompatDetails by rememberSaveable { mutableStateOf(false) }
    var pkgCopiedBanner by remember { mutableStateOf(false) }

    val apkImportPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            awaitSourceSelectAdvance = true
            val displayName = ArchiveDetector.resolveDisplayName(context, uri, "clone_source.apk")
            viewModel.analyzeUri(uri, displayName, targetRouteAfterAnalyze = null)
        }
    }

    val exportApkLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/vnd.android.package-archive")
    ) { destUri: Uri? ->
        if (destUri != null) {
            viewModel.exportPendingToUri(destUri)
        } else {
            viewModel.clearPendingExport()
        }
    }

    val notificationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { }

    BackHandler(enabled = wizardStep == 1 && !buildProgress.isBuilding) {
        wizardStep = 0
    }

    BackHandler(enabled = wizardStep == 3) {
        viewModel.clearWizardState()
        onNavigateHome()
    }

    LaunchedEffect(report, isAnalyzing, awaitSourceSelectAdvance) {
        if (awaitSourceSelectAdvance && !isAnalyzing && report != null) {
            awaitSourceSelectAdvance = false
            wizardStep = 1
        }
    }

    LaunchedEffect(buildProgress.isCompleted, buildProgress.isSuccess, buildProgress.completedOutputFile) {
        if (wizardStep == 2 && buildProgress.isCompleted && buildProgress.isSuccess && buildProgress.completedOutputFile != null) {
            wizardStep = 3
        }
    }

    val rep = report
    val pkgKey = if (rep != null) "${rep.packageName}:${rep.versionCode}" else "empty"
    val identitySuggestion = remember(pkgKey) {
        if (rep != null) viewModel.suggestCloneIdentity(rep.packageName, rep.appLabel) else null
    }
    val defaultNumberedLabel = identitySuggestion?.appLabel ?: rep?.let { "${it.appLabel} 1" }.orEmpty()

    val defaultLookMode = remember(userPrefs.lastIconLookMode) {
        runCatching { IconLookMode.valueOf(userPrefs.lastIconLookMode) }.getOrDefault(IconLookMode.SAFE_ZONE_BADGE)
    }
    val defaultShape = remember(userPrefs.lastIconShape) {
        runCatching { IconShape.valueOf(userPrefs.lastIconShape) }.getOrDefault(IconShape.ORIGINAL)
    }
    val optionsState = rememberCloneOptionsState(
        pkgKey = pkgKey,
        initialPackageId = identitySuggestion?.packageId.orEmpty(),
        initialLabel = defaultNumberedLabel,
        initialLookMode = if (defaultLookMode == IconLookMode.CUSTOM_IMAGE) IconLookMode.SAFE_ZONE_BADGE else defaultLookMode,
        initialShape = defaultShape,
        initialAccentHex = userPrefs.lastAccentColorHex,
        initialTintIntensity = userPrefs.lastTintIntensity,
        initialBgHex = userPrefs.lastBgColorHex
    )

    val errOpenSelectedImageMsg = stringResource(R.string.err_open_selected_image)
    val errVerifyPreviewMsg = stringResource(R.string.err_verify_preview)
    val errShareFailedMsg = stringResource(R.string.err_share_failed)

    val customIconPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                viewModel.copyCustomIconFromUri(uri).fold(
                    onSuccess = { path ->
                        optionsState.customIconPath = path
                        actionError = null
                    },
                    onFailure = { t ->
                        actionError = t.toUiError(
                            fallbackMessage = errOpenSelectedImageMsg,
                            fallbackRes = R.string.err_open_selected_image
                        )
                    }
                )
            }
        }
    }

    val activeHexString = if (optionsState.editingBackgroundColor) {
        optionsState.selectedBgHex ?: "#1E293B"
    } else {
        optionsState.selectedAccentHex
    }
    val activeArgb = IconPaletteHelper.parseHexOrNull(activeHexString) ?: 0xFF22D3EE.toInt()
    val (initH, initS, initV) = remember(activeArgb) { IconPaletteHelper.argbToHsv(activeArgb) }
    var sliderH by remember(optionsState.editingBackgroundColor, pkgKey) { mutableFloatStateOf(initH) }
    var sliderS by remember(optionsState.editingBackgroundColor, pkgKey) { mutableFloatStateOf(initS) }
    var sliderV by remember(optionsState.editingBackgroundColor, pkgKey) { mutableFloatStateOf(initV) }

    LaunchedEffect(activeHexString) {
        val parsed = IconPaletteHelper.parseHexOrNull(activeHexString)
        if (parsed != null) {
            val (h, s, v) = IconPaletteHelper.argbToHsv(parsed)
            sliderH = h
            sliderS = s
            sliderV = v
        }
    }

    fun selectPickerHex(newHex: String) {
        val parsed = IconPaletteHelper.parseHexOrNull(newHex) ?: return
        val normalized = IconPaletteHelper.argbToHex(parsed)
        val (h, s, v) = IconPaletteHelper.argbToHsv(parsed)
        sliderH = h
        sliderS = s
        sliderV = v
        if (optionsState.editingBackgroundColor) {
            optionsState.selectedBgHex = normalized
        } else {
            optionsState.selectedAccentHex = normalized
        }
    }

    fun updateFromHsv(h: Float, s: Float, v: Float) {
        sliderH = h
        sliderS = s
        sliderV = v
        val normalized = IconPaletteHelper.argbToHex(IconPaletteHelper.hsvToArgb(h, s, v))
        if (optionsState.editingBackgroundColor) {
            optionsState.selectedBgHex = normalized
        } else {
            optionsState.selectedAccentHex = normalized
        }
    }

    val completedPath = buildProgress.completedOutputFile?.absolutePath
    LaunchedEffect(wizardStep, completedPath) {
        val outFile = buildProgress.completedOutputFile
        if (wizardStep == 3 && outFile != null && outFile.exists()) {
            runCatching {
                viewModel.verifyPostBuildForFile(outFile, optionsState.targetPackageId)
            }.onSuccess { summary ->
                postVerifySummary = summary
            }.onFailure { t ->
                actionError = t.toUiError(
                    fallbackMessage = errVerifyPreviewMsg,
                    fallbackRes = R.string.err_verify_preview
                )
            }
        }
    }

    val packageErrorType = if (rep != null) CloneWizardEngine.validatePackageIdError(optionsState.targetPackageId) else null
    val packageValidationText = when (packageErrorType) {
        CloneWizardEngine.PackageIdError.EMPTY -> stringResource(R.string.clone_pkg_err_empty)
        CloneWizardEngine.PackageIdError.TOO_LONG -> stringResource(R.string.clone_pkg_err_too_long)
        CloneWizardEngine.PackageIdError.FEWER_THAN_TWO_SEGMENTS -> stringResource(R.string.clone_pkg_err_segments)
        CloneWizardEngine.PackageIdError.EMPTY_SEGMENT,
        CloneWizardEngine.PackageIdError.INVALID_SEGMENT_SYNTAX -> stringResource(R.string.clone_pkg_err_syntax)
        null -> null
    }
    val isPackageSameAsOriginal = rep != null && optionsState.targetPackageId == rep.packageName
    val isPackageSameAsSelf = optionsState.targetPackageId.equals(context.packageName, ignoreCase = true)
    val isTargetAlreadyInstalled = remember(optionsState.targetPackageId) {
        if (packageErrorType == null && optionsState.targetPackageId.isNotBlank()) {
            viewModel.isPackageInstalledOnDevice(optionsState.targetPackageId)
        } else {
            false
        }
    }
    val customIconMissing = optionsState.iconLookMode == IconLookMode.CUSTOM_IMAGE && optionsState.customIconPath.isNullOrBlank()
    val isConfigValid = rep != null && packageErrorType == null && !isPackageSameAsOriginal && !isPackageSameAsSelf && !customIconMissing

    val sourceIconBitmap = remember(sourceIconPath) {
        sourceIconPath?.let { path -> runCatching { BitmapFactory.decodeFile(path) }.getOrNull() }
    }
    val customIconBitmap = remember(optionsState.customIconPath) {
        optionsState.customIconPath?.let { path ->
            val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
            runCatching { BitmapFactory.decodeFile(path, opts) }.getOrNull()
        }
    }
    val liveClonePreviewBitmap = remember(
        sourceIconBitmap,
        customIconBitmap,
        optionsState.iconLookMode,
        optionsState.iconShape,
        optionsState.selectedAccentHex,
        optionsState.tintIntensity,
        optionsState.selectedBgHex
    ) {
        val accentInt = IconPaletteHelper.parseHexOrNull(optionsState.selectedAccentHex) ?: 0xFF22D3EE.toInt()
        val bgInt = IconPaletteHelper.parseHexOrNull(optionsState.selectedBgHex)
        IconPaletteHelper.renderLiveCloneIconBitmap(
            sourceBitmap = sourceIconBitmap,
            customBitmap = customIconBitmap,
            mode = optionsState.iconLookMode,
            shape = optionsState.iconShape,
            accentArgb = accentInt,
            tintIntensity = optionsState.tintIntensity,
            backgroundArgb = bgInt,
            sizePx = 192
        )
    }

    val stepTitles = listOf(
        stringResource(R.string.clone_step_1_source),
        stringResource(R.string.clone_step_3_config),
        stringResource(R.string.clone_step_5_build),
        stringResource(R.string.clone_step_6_result)
    )

    fun resetCloneOptions() {
        if (rep == null) return
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        optionsState.targetPackageId = viewModel.suggestClonePackageId(rep.packageName)
        optionsState.targetLabel = rep.appLabel
        optionsState.iconLookMode = IconLookMode.NONE
        optionsState.iconShape = IconShape.ORIGINAL
        optionsState.selectedAccentHex = "#22D3EE"
        optionsState.tintIntensity = 0.72f
        optionsState.selectedBgHex = null
        optionsState.editingBackgroundColor = false
        optionsState.customIconPath = null
    }

    fun triggerExecuteClone(copiesOverride: Int? = null, useSuggestedIdentity: Boolean = false) {
        if (rep == null) return
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        postVerifySummary = null
        actionError = null
        val targetIdentity = if (useSuggestedIdentity) {
            viewModel.suggestCloneIdentity(rep.packageName, rep.appLabel)
        } else null
        val finalPkg = targetIdentity?.packageId ?: optionsState.targetPackageId
        val finalLabel = targetIdentity?.appLabel ?: optionsState.targetLabel.ifBlank { rep.appLabel }
        if (targetIdentity != null) {
            optionsState.setPackageIdProgrammatic(finalPkg)
            optionsState.setLabelProgrammatic(finalLabel)
        }
        val effectiveBadge = when (optionsState.iconLookMode) {
            IconLookMode.NONE, IconLookMode.CUSTOM_IMAGE -> null
            else -> optionsState.selectedAccentHex
        }
        val config = CloneConfig(
            originalPackageId = rep.packageName,
            newPackageId = finalPkg,
            originalLabel = rep.appLabel,
            newLabel = finalLabel,
            originalVersionCode = rep.versionCode,
            newVersionCode = rep.versionCode,
            originalVersionName = rep.versionName,
            newVersionName = rep.versionName,
            badgeColorHex = effectiveBadge,
            tintIntensity = optionsState.tintIntensity,
            backgroundColorHex = optionsState.selectedBgHex,
            customIconPath = if (optionsState.iconLookMode == IconLookMode.CUSTOM_IMAGE) optionsState.customIconPath else null,
            sourceIconPreviewPath = sourceIconPath,
            iconLookMode = optionsState.iconLookMode,
            iconShape = optionsState.iconShape,
            removePermissions = emptySet(),
            rewriteAuthorities = true,
            signingKeyAlias = "",
            enableV1Signing = true,
            enableV2Signing = true,
            enableV3Signing = true,
            enable16KbAlignment = true
        )
        wizardStep = 2
        val effectiveCopies = copiesOverride ?: optionsState.copiesCount
        viewModel.startCloneJob(
            config = config,
            copiesCount = effectiveCopies,
            batchOptions = com.example.apkforge.ui.QuickCloneBatchOptions(
                copiesCount = effectiveCopies,
                startIndex = optionsState.startIndex,
                useDotCloneSuffix = optionsState.useDotCloneSuffix,
                autoVaryHue = optionsState.autoVaryHue,
                sharedKeyForBatch = optionsState.sharedKeyForBatch,
                installAfterBuild = optionsState.installAfterBuild
            )
        )
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val isWideLayout = maxWidth >= 720.dp
        val isCompactHeight = maxHeight < 600.dp
        val maxContentWidth = if (isWideLayout) 960.dp else 680.dp
        val density = LocalDensity.current
        val isImeOpen = WindowInsets.ime.getBottom(density) > 0
        val logListState = rememberLazyListState()
        LaunchedEffect(buildProgress.logs.size) {
            if (wizardStep == 2 && buildProgress.logs.isNotEmpty()) {
                logListState.animateScrollToItem(buildProgress.logs.size - 1)
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxSize()
                .widthIn(max = maxContentWidth)
                .padding(horizontal = 16.dp)
        ) {
            Spacer(modifier = Modifier.height(6.dp))

            // Top bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            if (wizardStep == 3) {
                                viewModel.clearWizardState()
                                onNavigateHome()
                            } else if (wizardStep == 1 && !buildProgress.isBuilding) {
                                wizardStep = 0
                            } else {
                                onNavigateBack()
                            }
                        },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back),
                            tint = cosmic.textPrimary
                        )
                    }
                    Text(
                        text = stringResource(R.string.nav_clone),
                        style = MaterialTheme.typography.titleLarge,
                        color = cosmic.textPrimary
                    )
                }
                if (wizardStep == 1 && rep != null) {
                    TextButton(
                        onClick = { triggerExecuteClone() },
                        enabled = isConfigValid && !buildProgress.isBuilding,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("top_bar_quick_clone_button")
                    ) {
                        Text(
                            text = stringResource(R.string.action_quick_clone),
                            color = if (isConfigValid && !buildProgress.isBuilding) cosmic.gold else cosmic.textMuted,
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp
                        )
                    }
                } else if (wizardStep == 3) {
                    IconButton(
                        onClick = {
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            viewModel.clearWizardState()
                            onNavigateHome()
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("result_home_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Home,
                            contentDescription = stringResource(R.string.action_home),
                            tint = cosmic.cyan
                        )
                    }
                }
            }

            // Guided 4-step stepper
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                stepTitles.forEachIndexed { idx, label ->
                    val isCurrent = wizardStep == idx
                    val isReachable = when (idx) {
                        0 -> !buildProgress.isBuilding
                        1 -> rep != null && !buildProgress.isBuilding
                        2 -> buildProgress.isBuilding || buildProgress.isCompleted
                        3 -> buildProgress.isCompleted && buildProgress.isSuccess && buildProgress.completedOutputFile != null
                        else -> false
                    }
                    val accent = when {
                        isCurrent -> cosmic.gold
                        idx < wizardStep -> cosmic.green
                        else -> cosmic.textMuted
                    }
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = if (isCurrent) cosmic.gold.copy(alpha = 0.20f) else cosmic.glassSurface,
                        border = BorderStroke(
                            width = if (isCurrent) 1.5.dp else 1.dp,
                            color = if (isCurrent) cosmic.gold else cosmic.glassBorder
                        ),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .clickable(enabled = isReachable) {
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                wizardStep = idx
                            }
                            .testTag("wizard_step_pill_$idx")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .background(accent.copy(alpha = 0.20f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (idx < wizardStep && idx != 2) "✓" else "${idx + 1}",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = accent
                                )
                            }
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                color = if (isCurrent) cosmic.textPrimary else cosmic.textSecondary
                            )
                        }
                    }
                }
            }

            if (wizardStep == 1 && rep != null && !isWideLayout) {
                LivePreviewCard(
                    report = rep,
                    sourceIconBitmap = sourceIconBitmap,
                    liveClonePreviewBitmap = liveClonePreviewBitmap,
                    targetLabel = optionsState.targetLabel,
                    targetPackageId = optionsState.targetPackageId,
                    compactOverride = isImeOpen || isCompactHeight,
                    onReset = ::resetCloneOptions
                )
                Spacer(modifier = Modifier.height(if (isCompactHeight) 6.dp else 10.dp))
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (wizardStep == 1 && rep != null && isWideLayout) {
                    Column(
                        modifier = Modifier
                            .width(310.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        LivePreviewCard(
                            report = rep,
                            sourceIconBitmap = sourceIconBitmap,
                            liveClonePreviewBitmap = liveClonePreviewBitmap,
                            targetLabel = optionsState.targetLabel,
                            targetPackageId = optionsState.targetPackageId,
                            compactOverride = false,
                            onReset = ::resetCloneOptions
                        )
                        CloneBottomActionBar(
                            isConfigValid = isConfigValid,
                            isBuilding = buildProgress.isBuilding,
                            copiesCount = optionsState.copiesCount,
                            baseApkBytes = rep.fileSizeBytes,
                            startIndex = optionsState.startIndex,
                            autoVaryHue = optionsState.autoVaryHue,
                            sharedKeyForBatch = optionsState.sharedKeyForBatch,
                            onCopiesCountChanged = { optionsState.copiesCount = it },
                            onStartIndexChanged = { optionsState.startIndex = it },
                            onAutoVaryHueChanged = { optionsState.autoVaryHue = it },
                            onSharedKeyChanged = { optionsState.sharedKeyForBatch = it },
                            onBack = { wizardStep = 0 },
                            onExecuteClone = { triggerExecuteClone() },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize()
                        .testTag("clone_wizard_list"),
                    contentPadding = PaddingValues(bottom = 20.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    when (wizardStep) {
                        0 -> {
                            item {
                                GalaxyGlassCard(accentColor = cosmic.gold, elevated = true) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.AutoAwesome, contentDescription = null, tint = cosmic.gold, modifier = Modifier.size(22.dp))
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Text(stringResource(R.string.clone_step_select), style = MaterialTheme.typography.titleMedium, color = cosmic.textPrimary)
                                    }
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = stringResource(R.string.clone_source_prompt),
                                        fontSize = 13.sp,
                                        color = cosmic.textSecondary,
                                        lineHeight = 18.sp
                                    )
                                    Spacer(modifier = Modifier.height(14.dp))
                                    CosmicPrimaryButton(
                                        text = stringResource(R.string.home_clone_pick_file),
                                        icon = Icons.Default.FileOpen,
                                        containerColor = cosmic.gold,
                                        enabled = !isAnalyzing,
                                        onClick = {
                                            apkImportPicker.launch(
                                                arrayOf(
                                                    "application/vnd.android.package-archive",
                                                    "application/zip",
                                                    "application/octet-stream",
                                                    "*/*"
                                                )
                                            )
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("clone_import_apk_button")
                                    )

                                    if (rep != null) {
                                        Spacer(modifier = Modifier.height(10.dp))
                                        CosmicOutlinedButton(
                                            text = "${rep.appLabel} (${rep.packageName})",
                                            icon = Icons.AutoMirrored.Filled.ArrowForward,
                                            accentColor = cosmic.cyan,
                                            onClick = { wizardStep = 1 },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }

                                    AnimatedVisibility(visible = isAnalyzing) {
                                        Column {
                                            Spacer(modifier = Modifier.height(12.dp))
                                            AnalysisStageCard(
                                                stageLabel = analysisProgress.stageLabel,
                                                elapsedMs = analysisProgress.elapsedMs,
                                                progressFraction = analysisProgress.progressFraction,
                                                showSlowHint = analysisProgress.showSlowHint,
                                                onCancel = {
                                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                                    viewModel.cancelAnalysis()
                                                },
                                                cardTestTag = "wizard_analysis_progress_card",
                                                cancelButtonTestTag = "wizard_cancel_analysis_button"
                                            )
                                        }
                                    }
                                    analysisError?.let { err ->
                                        Spacer(modifier = Modifier.height(10.dp))
                                        UiErrorCard(error = err, onDismiss = { viewModel.clearAnalysisError() })
                                    }
                                }
                            }

                            item {
                                GalaxyGlassCard(accentColor = cosmic.green) {
                                    Text(
                                        text = "${stringResource(R.string.home_clone_pick_installed)} (${installedApps.size})",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = cosmic.textPrimary
                                    )
                                    Spacer(modifier = Modifier.height(10.dp))
                                    CosmicOutlinedButton(
                                        text = stringResource(R.string.installed_apps_picker_title),
                                        icon = Icons.Default.Android,
                                        accentColor = cosmic.green,
                                        enabled = !isAnalyzing,
                                        onClick = {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            showInstalledAppsSheet = true
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("wizard_pick_installed_button")
                                    )
                                }
                            }
                        }

                        1 -> cloneOptionsItems(
                            report = rep,
                            activeSplitSet = activeSplitSet,
                            deepScanState = deepScanState,
                            showCompatDetails = showCompatDetails,
                            onToggleCompatDetails = { showCompatDetails = !showCompatDetails },
                            onGoToSourceStep = { wizardStep = 0 },
                            optionsState = optionsState,
                            defaultNumberedLabel = defaultNumberedLabel,
                            packageValidationText = packageValidationText,
                            isPackageSameAsOriginal = isPackageSameAsOriginal,
                            isTargetAlreadyInstalled = isTargetAlreadyInstalled,
                            pkgCopiedBanner = pkgCopiedBanner,
                            onClearCopiedBanner = { pkgCopiedBanner = false },
                            onPackageCopied = { pkgCopiedBanner = true },
                            onGenerateNewPackageId = {
                                pkgCopiedBanner = false
                                if (rep != null) {
                                    val next = viewModel.suggestCloneIdentity(rep.packageName, rep.appLabel)
                                    optionsState.setPackageIdProgrammatic(next.packageId)
                                }
                            },
                            customIconBitmap = customIconBitmap,
                            customIconMissing = customIconMissing,
                            onPickCustomIcon = {
                                customIconPicker.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            suggestedColors = suggestedColors,
                            recentColors = userPrefs.recentColors,
                            sliderH = sliderH,
                            sliderS = sliderS,
                            sliderV = sliderV,
                            onSelectHex = ::selectPickerHex,
                            onHsvChanged = ::updateFromHsv,
                            actionError = actionError,
                            onDismissActionError = { actionError = null }
                        )

                        2 -> buildStepItems(
                            buildProgress = buildProgress,
                            logListState = logListState,
                            onCancel = { viewModel.cancelActiveJob() },
                            onBack = { wizardStep = 1 },
                            onRetry = { viewModel.retryLastBuildJob() }
                        )

                        3 -> resultStepItems(
                            buildProgress = buildProgress,
                            targetPackageId = optionsState.targetPackageId,
                            targetLabel = optionsState.targetLabel,
                            versionName = rep?.versionName.orEmpty(),
                            versionCode = rep?.versionCode ?: 0L,
                            isUpdateFlow = isActiveBuildUpdate,
                            installSession = installSession,
                            installOutcome = installOutcome,
                            exportResult = exportResult,
                            actionError = actionError,
                            postVerifySummary = postVerifySummary,
                            showVerifyDetails = showVerifyDetails,
                            launchIntentLookup = viewModel::launchInstalledApp,
                            onToggleVerifyDetails = { showVerifyDetails = !showVerifyDetails },
                            onInstall = viewModel::installApk,
                            onExport = { file ->
                                viewModel.preparePendingExport(file)
                                exportApkLauncher.launch(file.name)
                            },
                            onShare = { file ->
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
                            onCloneAgain = if (rep != null) {
                                {
                                    val next = viewModel.suggestCloneIdentity(rep.packageName, rep.appLabel)
                                    optionsState.setPackageIdProgrammatic(next.packageId)
                                    optionsState.setLabelProgrammatic(next.appLabel)
                                    viewModel.resetBuildProgress()
                                    wizardStep = 1
                                }
                            } else null,
                            onQuickCloneBatch = if (rep != null) {
                                { batchCount -> triggerExecuteClone(copiesOverride = batchCount, useSuggestedIdentity = true) }
                            } else null,
                            originalPackageName = rep?.packageName.orEmpty(),
                            onHome = {
                                viewModel.clearWizardState()
                                onNavigateHome()
                            },
                            onAnotherClone = {
                                viewModel.resetBuildProgress()
                                wizardStep = 0
                            },
                            onDismissActionError = { actionError = null },
                            onActionError = { actionError = it },
                            onDismissInstallOutcome = { viewModel.clearInstallOutcome() },
                            onDismissExportResult = { viewModel.clearExportResult() }
                        )
                    }
                }
            }

            if (wizardStep == 1 && rep != null && !isWideLayout) {
                CloneBottomActionBar(
                    isConfigValid = isConfigValid,
                    isBuilding = buildProgress.isBuilding,
                    copiesCount = optionsState.copiesCount,
                    baseApkBytes = rep.fileSizeBytes,
                    startIndex = optionsState.startIndex,
                    autoVaryHue = optionsState.autoVaryHue,
                    sharedKeyForBatch = optionsState.sharedKeyForBatch,
                    onCopiesCountChanged = { optionsState.copiesCount = it },
                    onStartIndexChanged = { optionsState.startIndex = it },
                    onAutoVaryHueChanged = { optionsState.autoVaryHue = it },
                    onSharedKeyChanged = { optionsState.sharedKeyForBatch = it },
                    onBack = { wizardStep = 0 },
                    onExecuteClone = { triggerExecuteClone() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .imePadding()
                )
            }
        }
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

    if (showInstalledAppsSheet) {
        InstalledAppPicker(
            apps = installedApps,
            isLoading = isLoadingInstalledApps,
            errorMessage = installedAppsError?.userMessage,
            onRefresh = { viewModel.loadInstalledApps() },
            onSelectApp = { app ->
                showInstalledAppsSheet = false
                awaitSourceSelectAdvance = true
                viewModel.analyzeInstalledApp(app, targetRouteAfterAnalyze = null)
            },
            onDismiss = { showInstalledAppsSheet = false },
            selectedFilter = userPrefs.appPickerFilter,
            onFilterSelected = viewModel::setAppPickerFilter
        )
    }
}
