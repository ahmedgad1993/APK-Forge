package com.example.apkforge.ui

import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.R
import com.example.apkforge.UiError
import com.example.apkforge.data.db.ApkForgeDatabase
import com.example.apkforge.data.db.BuildJobEntity
import com.example.apkforge.data.db.CachedInstalledAnalysisPayload
import com.example.apkforge.data.db.CachedProviderDto
import com.example.apkforge.data.db.CloneSnapshotEntity
import com.example.apkforge.data.db.InstalledAppCacheEntity
import com.example.apkforge.data.db.OutputFileEntity
import com.example.apkforge.data.keystore.KeyManager
import com.example.apkforge.data.prefs.AppLanguage
import com.example.apkforge.data.prefs.ThemeMode
import com.example.apkforge.data.prefs.UserPreferences
import com.example.apkforge.data.prefs.UserPreferencesRepository
import com.example.apkforge.engine.ApkPostBuildVerifier
import com.example.apkforge.engine.ArchiveDetector
import com.example.apkforge.engine.AtomicCancellationToken
import com.example.apkforge.engine.CloneWizardEngine
import com.example.apkforge.engine.CountingSeekableByteChannel
import com.example.apkforge.engine.DexCompatibilityScanner
import com.example.apkforge.engine.IconPaletteHelper
import com.example.apkforge.engine.InstallSessionBus
import com.example.apkforge.engine.PackageAnalyzer
import com.example.apkforge.engine.PackageInstallerHelper
import com.example.apkforge.engine.SplitMergerEngine
import com.example.apkforge.engine.WorkspaceManager
import com.example.apkforge.model.ApkAnalysisReport
import com.example.apkforge.model.ArchiveType
import com.example.apkforge.model.CloneConfig
import com.example.apkforge.model.ProviderDeclaration
import com.example.apkforge.toUiError
import com.example.apkforge.ui.screens.AppRoute
import com.example.apkforge.worker.ApkBuildWorker
import com.example.apkforge.worker.BuildWorkRequest
import com.example.apkforge.worker.WorkerKeyVault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformWhile
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.channels.SeekableByteChannel
import java.nio.file.StandardOpenOption
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class BuildProgressState(
    val isBuilding: Boolean = false,
    val jobType: String = "",
    val stageName: String = "",
    val progressFraction: Float = 0f,
    val statusMessage: String = "",
    val logs: List<String> = emptyList(),
    val isCompleted: Boolean = false,
    val isSuccess: Boolean = false,
    val completedOutputFile: File? = null,
    val signerFingerprint: String = "",
    val error: UiError? = null,
    val chainTotalCount: Int = 1,
    val chainCurrentIndex: Int = 1,
    val chainOutcomes: List<ChainCopyOutcome> = emptyList()
) {
    val errorMessage: String?
        get() = error?.userMessage
}

sealed class ExportResult {
    data class Success(val fileName: String, val bytesWritten: Long) : ExportResult()
    data class Failure(val error: UiError) : ExportResult()
}

sealed class InstallOutcome {
    data object Started : InstallOutcome()
    data object NeedsUnknownSourcesPermission : InstallOutcome()
    data class Failed(val error: UiError) : InstallOutcome()
}

data class AnalysisProgressState(
    val isAnalyzing: Boolean = false,
    val stageLabel: String = "",
    val progressFraction: Float? = null,
    val elapsedMs: Long = 0L,
    val showSlowHint: Boolean = false
)

data class DeepScanUiState(
    val isScanning: Boolean = false,
    val progressPercent: Int = 0,
    val isPartialScan: Boolean = false,
    val completed: Boolean = false
)

data class UpdateCandidate(
    val clonePackageId: String,
    val sourceType: String,
    val sourcePackage: String,
    val oldVersionName: String,
    val oldVersionCode: Long,
    val newVersionName: String,
    val newVersionCode: Long,
    val sourceLastUpdateTime: Long,
    val sourceUninstalled: Boolean = false,
    val cloneInstalledVersionCode: Long? = null,
    val cloneHasHigherVersion: Boolean = false,
    val keyMissingOrChanged: Boolean = false,
    val hasUpdate: Boolean = false
)

sealed class PendingKeyMismatch {
    data class FromInstalled(val output: OutputFileEntity) : PendingKeyMismatch()
    data class FromFile(val output: OutputFileEntity, val uri: Uri) : PendingKeyMismatch()
}

class ApkForgeViewModel @JvmOverloads constructor(
    application: Application,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle()
) : AndroidViewModel(application) {

    private val db = ApkForgeDatabase.getInstance(application)
    private val prefsRepo = UserPreferencesRepository(application)
    private val workManager: WorkManager by lazy { WorkManager.getInstance(application) }

    val keyManager = KeyManager(application)
    val packageAnalyzer = PackageAnalyzer(application)
    val splitEngine = SplitMergerEngine()
    val installerHelper = PackageInstallerHelper(application)

    val buildJobs: StateFlow<List<BuildJobEntity>> = db.buildJobDao().getAllJobs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val outputFiles: StateFlow<List<OutputFileEntity>> = db.outputFileDao().getAllOutputs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val cloneSnapshots: StateFlow<List<CloneSnapshotEntity>> = db.cloneSnapshotDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _updateCandidates = MutableStateFlow<Map<String, UpdateCandidate>>(emptyMap())
    val updateCandidates: StateFlow<Map<String, UpdateCandidate>> = _updateCandidates.asStateFlow()

    private val _availableUpdatesCount = MutableStateFlow(0)
    val availableUpdatesCount: StateFlow<Int> = _availableUpdatesCount.asStateFlow()

    private val _updateError = MutableStateFlow<UiError?>(null)
    val updateError: StateFlow<UiError?> = _updateError.asStateFlow()

    private val _pendingKeyMismatch = MutableStateFlow<PendingKeyMismatch?>(null)
    val pendingKeyMismatch: StateFlow<PendingKeyMismatch?> = _pendingKeyMismatch.asStateFlow()

    val userPreferences: StateFlow<UserPreferences> = prefsRepo.preferencesFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UserPreferences())

    private val _navigationEvents = MutableSharedFlow<AppRoute>(extraBufferCapacity = 16)
    val navigationEvents: SharedFlow<AppRoute> = _navigationEvents.asSharedFlow()

    private val _currentAnalysis = MutableStateFlow<ApkAnalysisReport?>(null)
    val currentAnalysis: StateFlow<ApkAnalysisReport?> = _currentAnalysis.asStateFlow()

    private val _sourceIconPreviewPath = MutableStateFlow<String?>(null)
    val sourceIconPreviewPath: StateFlow<String?> = _sourceIconPreviewPath.asStateFlow()

    private val _suggestedIconColors = MutableStateFlow<List<String>>(emptyList())
    val suggestedIconColors: StateFlow<List<String>> = _suggestedIconColors.asStateFlow()

    private val _isAnalyzing = MutableStateFlow(false)
    val isAnalyzing: StateFlow<Boolean> = _isAnalyzing.asStateFlow()

    private val _analysisProgress = MutableStateFlow(AnalysisProgressState())
    val analysisProgress: StateFlow<AnalysisProgressState> = _analysisProgress.asStateFlow()

    private val _deepScanState = MutableStateFlow(DeepScanUiState())
    val deepScanState: StateFlow<DeepScanUiState> = _deepScanState.asStateFlow()

    private val _analysisError = MutableStateFlow<UiError?>(null)
    val analysisError: StateFlow<UiError?> = _analysisError.asStateFlow()

    private val _installedApps = MutableStateFlow<List<PackageAnalyzer.InstalledAppItem>>(emptyList())
    val installedApps: StateFlow<List<PackageAnalyzer.InstalledAppItem>> = _installedApps.asStateFlow()

    private val _isLoadingInstalledApps = MutableStateFlow(false)
    val isLoadingInstalledApps: StateFlow<Boolean> = _isLoadingInstalledApps.asStateFlow()

    private val _installedAppsError = MutableStateFlow<UiError?>(null)
    val installedAppsError: StateFlow<UiError?> = _installedAppsError.asStateFlow()

    private val _buildProgress = MutableStateFlow(BuildProgressState())
    val buildProgress: StateFlow<BuildProgressState> = _buildProgress.asStateFlow()

    private val _activeSplitSet = MutableStateFlow<SplitMergerEngine.SplitSetInfo?>(null)
    val activeSplitSet: StateFlow<SplitMergerEngine.SplitSetInfo?> = _activeSplitSet.asStateFlow()

    private val _exportResult = MutableStateFlow<ExportResult?>(null)
    val exportResult: StateFlow<ExportResult?> = _exportResult.asStateFlow()

    private val _installOutcome = MutableStateFlow<InstallOutcome?>(null)
    val installOutcome: StateFlow<InstallOutcome?> = _installOutcome.asStateFlow()

    private val _cacheCleanBytes = MutableStateFlow<Long?>(null)
    val cacheCleanBytes: StateFlow<Long?> = _cacheCleanBytes.asStateFlow()

    private val _isActiveBuildUpdate = MutableStateFlow(false)
    val isActiveBuildUpdate: StateFlow<Boolean> = _isActiveBuildUpdate.asStateFlow()

    private val _lastUpdateMessage = MutableStateFlow<String?>(null)
    val lastUpdateMessage: StateFlow<String?> = _lastUpdateMessage.asStateFlow()

    private var activeObserverJob: Job? = null
    private var activeAnalysisJob: Job? = null
    private var activeDexScanJob: Job? = null
    private var activeAnalysisCancelToken: AtomicCancellationToken? = null
    private var activeTempAnalysisFiles: MutableList<File> = java.util.Collections.synchronizedList(mutableListOf())
    private var lastSubmittedRequest: BuildWorkRequest? = null
    private var activeSourceType: String = "FILE"
    private var activeSourceLastUpdateTime: Long = 0L

    @Volatile
    var lastStageABytesRead: Long = 0L
        private set

    @Volatile
    var lastAnalysisCacheHit: Boolean = false
        private set

    private val ioExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        if (throwable is CancellationException) return@CoroutineExceptionHandler
        val app = getApplication<Application>()
        _analysisError.value = throwable.toUiError(
            fallbackMessage = app.getString(R.string.err_unexpected_op),
            fallbackRes = R.string.err_unexpected_op
        )
        _isAnalyzing.value = false
    }

    init {
        viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
            WorkspaceManager.pruneStaleWorkspaces(application)
            runCatching { keyManager.verifyAndRecoverVault() }
            runCatching { keyManager.ensureDefaultKey() }
            loadInstalledApps()
            refreshUpdateStatuses()
        }
    }

    fun navigateTo(route: AppRoute) {
        _navigationEvents.tryEmit(route)
    }

    fun clearAnalysisError() {
        _analysisError.value = null
    }

    fun cancelAnalysis() {
        activeAnalysisCancelToken?.cancel()
        activeAnalysisJob?.cancel()
        activeAnalysisJob = null
        activeDexScanJob?.cancel()
        activeDexScanJob = null
        cleanupActiveAnalysisTemps()
        _isAnalyzing.value = false
        _analysisProgress.value = AnalysisProgressState()
        _deepScanState.value = DeepScanUiState()
    }

    /**
     * Clears all wizard/analysis/result state when returning Home from the Result screen.
     */
    fun clearWizardState() {
        cancelAnalysis()
        _currentAnalysis.value = null
        _activeSplitSet.value = null
        _sourceIconPreviewPath.value = null
        _suggestedIconColors.value = emptyList()
        _analysisError.value = null
        _exportResult.value = null
        _installOutcome.value = null
        activeSourceType = "FILE"
        activeSourceLastUpdateTime = 0L
        if (!_buildProgress.value.isBuilding) {
            _buildProgress.value = BuildProgressState()
            InstallSessionBus.clearState()
        }
    }

    fun clearUpdateError() {
        _updateError.value = null
    }

    fun dismissPendingKeyMismatch() {
        _pendingKeyMismatch.value = null
    }

    private fun isSelfPackage(packageName: String): Boolean {
        val selfPkg = getApplication<Application>().packageName
        return packageName.equals(selfPkg, ignoreCase = true)
    }

    private fun cleanupActiveAnalysisTemps() {
        synchronized(activeTempAnalysisFiles) {
            activeTempAnalysisFiles.forEach { runCatching { it.deleteRecursively() } }
            activeTempAnalysisFiles.clear()
        }
    }

    fun clearExportResult() {
        _exportResult.value = null
    }

    fun clearInstallOutcome() {
        _installOutcome.value = null
    }

    fun clearCacheCleanMessage() {
        _cacheCleanBytes.value = null
    }

    fun clearLastUpdateMessage() {
        _lastUpdateMessage.value = null
    }

    fun exportKeysBackup(passphrase: CharArray, destUri: Uri, onDone: (Result<Int>) -> Unit) {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
            val result = runCatching {
                val out = openTruncatingOutputStream(app, destUri)
                    ?: throw IllegalStateException("Cannot open backup destination")
                out.use { stream -> keyManager.exportEncryptedBackup(passphrase, stream) }
            }
            withContext(Dispatchers.Main) { onDone(result) }
        }
    }

    fun importKeysBackup(passphrase: CharArray, srcUri: Uri, onDone: (Result<Int>) -> Unit) {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
            val result = runCatching {
                val inp = app.contentResolver.openInputStream(srcUri)
                    ?: throw IllegalStateException("Cannot open backup file")
                inp.use { stream -> keyManager.importEncryptedBackup(passphrase, stream) }
            }
            if (result.isSuccess) {
                refreshUpdateStatuses()
            }
            withContext(Dispatchers.Main) { onDone(result) }
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) { prefsRepo.setThemeMode(mode) }
    }

    fun setDynamicColor(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) { prefsRepo.setDynamicColor(enabled) }
    }

    fun setAppLanguage(language: AppLanguage) {
        viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) { prefsRepo.setAppLanguage(language) }
    }

    fun setAppPickerFilter(filter: com.example.apkforge.data.prefs.AppPickerFilter) {
        viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) { prefsRepo.setAppPickerFilter(filter) }
    }

    fun setAutoCheckUpdates(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
            prefsRepo.setAutoCheckUpdates(enabled)
            com.example.apkforge.updater.UpdateCheckWorker.schedulePeriodic(getApplication(), enabled)
        }
    }

    fun checkForAppUpdatesNow() {
        viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
            com.example.apkforge.updater.UpdateActions.checkNow(getApplication(), prefsRepo)
        }
    }

    fun dismissAppUpdateVersion(version: String) {
        viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
            prefsRepo.setDismissedUpdateVersion(version)
        }
    }

    fun startAppUpdateDownload(release: com.example.apkforge.updater.GitHubReleaseInfo) {
        val wifiOnly = userPreferences.value.updateWifiOnly
        com.example.apkforge.updater.UpdateActions.startDownload(getApplication(), release, wifiOnly)
    }

    fun pauseAppUpdateDownload() {
        com.example.apkforge.updater.UpdateActions.pauseDownload(getApplication())
    }

    fun cancelAppUpdateDownload(release: com.example.apkforge.updater.GitHubReleaseInfo? = null) {
        com.example.apkforge.updater.UpdateActions.cancelDownload(getApplication(), release)
    }

    fun setUpdateWifiOnly(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
            prefsRepo.setUpdateWifiOnly(enabled)
        }
    }

    fun setIncludePrereleases(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
            prefsRepo.setIncludePrereleases(enabled)
        }
    }

    fun setDigitStyle(style: com.example.apkforge.data.prefs.DigitStyle) {
        viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
            prefsRepo.setDigitStyle(style)
        }
    }

    fun preparePendingExport(file: File) {
        savedStateHandle[KEY_PENDING_EXPORT_PATH] = file.absolutePath
    }

    fun clearPendingExport() {
        savedStateHandle.remove<String>(KEY_PENDING_EXPORT_PATH)
    }

    fun exportPendingToUri(destUri: Uri) {
        val path = savedStateHandle.get<String>(KEY_PENDING_EXPORT_PATH)
        savedStateHandle.remove<String>(KEY_PENDING_EXPORT_PATH)
        val app = getApplication<Application>()
        if (path.isNullOrBlank()) {
            _exportResult.value = ExportResult.Failure(
                UiError(
                    userMessage = app.getString(R.string.err_export_ref_lost),
                    technicalDetails = "pending_export_path missing from SavedStateHandle",
                    messageRes = R.string.err_export_ref_lost
                )
            )
            return
        }
        val file = File(path)
        viewModelScope.launch {
            _exportResult.value = exportOutputToUri(file, destUri)
        }
    }

    fun installApk(apkFile: File, expectedPackage: String = "") {
        val app = getApplication<Application>()
        if (!apkFile.exists() || apkFile.length() == 0L) {
            _installOutcome.value = InstallOutcome.Failed(
                UiError(
                    userMessage = app.getString(R.string.err_apk_missing),
                    technicalDetails = "Missing file: ${apkFile.absolutePath}",
                    messageRes = R.string.err_apk_missing
                )
            )
            return
        }
        if (!installerHelper.canRequestPackageInstalls()) {
            savedStateHandle[KEY_PENDING_INSTALL_PATH] = apkFile.absolutePath
            savedStateHandle[KEY_PENDING_INSTALL_PKG] = expectedPackage
            _installOutcome.value = InstallOutcome.NeedsUnknownSourcesPermission
            return
        }
        savedStateHandle.remove<String>(KEY_PENDING_INSTALL_PATH)
        savedStateHandle.remove<String>(KEY_PENDING_INSTALL_PKG)
        _installOutcome.value = InstallOutcome.Started
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val dryRun = installerHelper.dryRunPackageArchiveInfo(apkFile)
                if (!dryRun.ok) {
                    _installOutcome.value = InstallOutcome.Failed(
                        dryRun.error ?: UiError(
                            userMessage = app.getString(R.string.err_install_session_start),
                            technicalDetails = "dryRunPackageArchiveInfo failed for ${apkFile.name}",
                            messageRes = R.string.err_install_session_start
                        )
                    )
                    return@launch
                }
                installerHelper.installSingleApkSession(
                    apkFile = apkFile,
                    expectedPackage = expectedPackage,
                    onStatusUpdate = { isComplete, success, _ ->
                        if (isComplete && success && expectedPackage.isNotBlank()) {
                            markChainCopyInstalled(expectedPackage)
                        }
                    }
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _installOutcome.value = InstallOutcome.Failed(
                    t.toUiError(
                        fallbackMessage = app.getString(R.string.err_install_session_start),
                        fallbackRes = R.string.err_install_session_start
                    )
                )
            }
        }
    }

    fun markChainCopyInstalled(packageId: String) {
        val current = _buildProgress.value
        if (current.chainOutcomes.isNotEmpty()) {
            val updated = current.chainOutcomes.map { item ->
                if (item.packageId == packageId) item.copy(installed = true) else item
            }
            _buildProgress.value = current.copy(chainOutcomes = updated)
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { db.cloneQueueDao().markInstalledByPackage(packageId, System.currentTimeMillis()) }
        }
    }

    fun resumePendingInstallIfPermitted() {
        val pendingPath = savedStateHandle.get<String>(KEY_PENDING_INSTALL_PATH) ?: return
        if (!installerHelper.canRequestPackageInstalls()) return
        val pkg = savedStateHandle.get<String>(KEY_PENDING_INSTALL_PKG).orEmpty()
        savedStateHandle.remove<String>(KEY_PENDING_INSTALL_PATH)
        savedStateHandle.remove<String>(KEY_PENDING_INSTALL_PKG)
        val file = File(pendingPath)
        if (file.exists() && file.length() > 0L) {
            installApk(file, pkg)
        }
    }

    fun clearPendingInstall() {
        savedStateHandle.remove<String>(KEY_PENDING_INSTALL_PATH)
        savedStateHandle.remove<String>(KEY_PENDING_INSTALL_PKG)
        _installOutcome.value = null
    }

    fun reconcileInstallSessionsAndUpdates() {
        viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
            runCatching { installerHelper.reconcileStaleSessions() }
            runCatching {
                com.example.apkforge.updater.UpdateActions.reconcileAfterAppUpdate(getApplication(), prefsRepo)
            }
            runCatching {
                com.example.apkforge.updater.UpdateActions.checkOnAppOpenIfNeeded(getApplication(), prefsRepo)
            }
        }
    }

    fun createShareIntent(apkFile: File): Result<Intent> {
        return runCatching {
            val context = getApplication<Application>()
            require(apkFile.exists() && apkFile.length() > 0L) {
                context.getString(R.string.err_apk_missing)
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/vnd.android.package-archive"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri(apkFile.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Intent.createChooser(sendIntent, context.getString(R.string.share_cloned_apk_title)).apply {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
    }

    fun isPackageInstalledOnDevice(packageId: String): Boolean {
        if (packageId.isBlank()) return false
        return try {
            val pm = getApplication<Application>().packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageId, android.content.pm.PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageId, 0)
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun suggestCloneIdentity(basePkg: String, baseLabel: String): CloneNumberingHelper.CloneIdentitySuggestion {
        val existingPkgs = outputFiles.value.map { it.packageName }.toSet()
        val existingLabels = outputFiles.value.map { it.appLabel }.toSet()
        return CloneNumberingHelper.suggestNextIdentity(
            basePackageName = basePkg,
            baseAppLabel = baseLabel,
            selfPackageName = getApplication<Application>().packageName,
            existingPackages = existingPkgs,
            existingLabels = existingLabels,
            isPackageInstalled = ::isPackageInstalledOnDevice
        )
    }

    fun suggestClonePackageId(basePkg: String): String {
        val existingPkgs = outputFiles.value.map { it.packageName }.toSet()
        return CloneNumberingHelper.suggestNextPackageId(
            basePackageName = basePkg,
            selfPackageName = getApplication<Application>().packageName,
            existingPackages = existingPkgs,
            isPackageInstalled = ::isPackageInstalledOnDevice
        )
    }

    fun launchInstalledApp(packageName: String): Intent? {
        return try {
            val pm = getApplication<Application>().packageManager
            pm.getLaunchIntentForPackage(packageName)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun resetBuildProgress() {
        if (!_buildProgress.value.isBuilding) {
            _buildProgress.value = BuildProgressState()
            InstallSessionBus.clearState()
        }
    }

    fun loadInstalledApps() {
        val app = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
            _isLoadingInstalledApps.value = true
            _installedAppsError.value = null
            try {
                val cachedMap = runCatching {
                    db.installedAppCacheDao().getAll().associate { entity ->
                        val payload = runCatching {
                            ApkBuildWorker.JSON.decodeFromString<CachedInstalledAnalysisPayload>(entity.payloadJson)
                        }.getOrNull()
                        val totalSize = if (payload != null && !payload.isSplit) payload.fileSizeBytes else 0L
                        entity.packageName to PackageAnalyzer.CachedAppSummary(
                            versionCode = entity.versionCode,
                            lastUpdateTime = entity.lastUpdateTime,
                            appLabel = payload?.appLabel.orEmpty(),
                            totalSizeBytes = totalSize
                        )
                    }
                }.getOrDefault(emptyMap())
                _installedApps.value = packageAnalyzer.listInstalledApplications(
                    cachedByPackage = cachedMap,
                    excludePackageName = app.packageName
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _installedAppsError.value = t.toUiError(
                    fallbackMessage = app.getString(R.string.err_inspect_installed_failed),
                    fallbackRes = R.string.err_inspect_installed_failed
                )
            } finally {
                _isLoadingInstalledApps.value = false
            }
        }
    }

    fun cancelActiveJob() {
        val app = getApplication<Application>()
        workManager.cancelUniqueWork(ApkBuildWorker.UNIQUE_WORK_NAME)
        activeObserverJob?.cancel()
        _buildProgress.value = _buildProgress.value.copy(
            isBuilding = false,
            isCompleted = true,
            isSuccess = false,
            error = UiError(
                userMessage = app.getString(R.string.err_op_canceled),
                technicalDetails = "WorkManager unique work '${ApkBuildWorker.UNIQUE_WORK_NAME}' cancelled",
                messageRes = R.string.err_op_canceled
            )
        )
    }

    fun retryLastBuildJob() {
        val req = lastSubmittedRequest ?: return
        enqueueBuildWork(req)
    }

    suspend fun copyCustomIconFromUri(uri: Uri): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val context = getApplication<Application>()
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            } ?: throw IllegalArgumentException(context.getString(R.string.err_open_selected_image))
            if (opts.outWidth <= 0 || opts.outHeight <= 0) {
                throw IllegalArgumentException(context.getString(R.string.err_invalid_selected_image))
            }

            val iconDir = File(context.cacheDir, "custom_icons").apply {
                mkdirs()
                listFiles()?.forEach { it.delete() }
            }
            val destFile = File(iconDir, "custom_icon_${System.currentTimeMillis()}.img")
            val buffer = ByteArray(65536)
            context.contentResolver.openInputStream(uri)?.use { input ->
                BufferedOutputStream(FileOutputStream(destFile), 65536).use { out ->
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        out.write(buffer, 0, read)
                    }
                    out.flush()
                }
            } ?: throw IllegalArgumentException(context.getString(R.string.err_open_selected_image))
            destFile.absolutePath
        }
    }

    private fun extractAndStoreSourceIcon(apkFile: File, preExtractedBytes: ByteArray? = null) {
        val context = getApplication<Application>()
        val bmp = IconPaletteHelper.extractSourceIconBitmap(
            context = context,
            apkFile = apkFile,
            preExtractedIconBytes = preExtractedBytes
        )
        storeIconBitmap(bmp)
    }

    private fun extractAndStoreInstalledIcon(packageName: String, apkFile: File, preExtractedBytes: ByteArray? = null) {
        val context = getApplication<Application>()
        val pmBitmap = IconPaletteHelper.decodeBitmapFromBytes(preExtractedBytes) ?: runCatching {
            val drawable = context.packageManager.getApplicationIcon(packageName)
            val size = 192
            val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(out)
            drawable.setBounds(0, 0, size, size)
            drawable.draw(c)
            out
        }.getOrNull()
        val bmp = pmBitmap ?: IconPaletteHelper.extractSourceIconBitmap(context, apkFile)
        storeIconBitmap(bmp)
    }

    private fun storeIconBitmap(bmp: Bitmap?) {
        val context = getApplication<Application>()
        if (bmp != null) {
            val previewDir = File(context.cacheDir, "icon_previews").apply {
                mkdirs()
                listFiles()?.forEach { it.delete() }
            }
            val outFile = File(previewDir, "source_preview_${System.currentTimeMillis()}.png")
            runCatching {
                FileOutputStream(outFile).use { fos ->
                    bmp.compress(Bitmap.CompressFormat.PNG, 95, fos)
                }
                _sourceIconPreviewPath.value = outFile.absolutePath
            }.onFailure {
                _sourceIconPreviewPath.value = null
            }
            _suggestedIconColors.value = IconPaletteHelper.extractSuggestedColors(bmp)
            bmp.recycle()
        } else {
            _sourceIconPreviewPath.value = null
            _suggestedIconColors.value = IconPaletteHelper.extractSuggestedColors(null)
        }
    }

    private fun openSeekableSource(
        app: Application,
        uri: Uri,
        resolvedName: String,
        cacheDir: File,
        cancelToken: AtomicCancellationToken
    ): OpenedSourceChannel = ApkSourceStreamHelper.openSeekableSource(
        app = app,
        uri = uri,
        resolvedName = resolvedName,
        cacheDir = cacheDir,
        cancelToken = cancelToken,
        trackTempFile = { activeTempAnalysisFiles.add(it) }
    )

    private fun startElapsedTicker(startedAtNs: Long): Job = viewModelScope.launch {
        while (isActive) {
            val elapsedMs = (System.nanoTime() - startedAtNs) / 1_000_000L
            _analysisProgress.value = _analysisProgress.value.copy(
                elapsedMs = elapsedMs,
                showSlowHint = elapsedMs >= 5_000L
            )
            delay(400L)
        }
    }

    private fun launchBackgroundDexScan(
        app: Application,
        targetReport: ApkAnalysisReport,
        scanFile: File?,
        contentUri: Uri?
    ) {
        activeDexScanJob?.cancel()
        val scanToken = AtomicCancellationToken()
        _deepScanState.value = DeepScanUiState(isScanning = true, progressPercent = 0, isPartialScan = false, completed = false)
        activeDexScanJob = viewModelScope.launch(Dispatchers.Default) {
            var pfdToClose: android.os.ParcelFileDescriptor? = null
            var fisToClose: FileInputStream? = null
            try {
                val res = if (scanFile != null && scanFile.exists()) {
                    DexCompatibilityScanner.scanAsync(
                        apkFile = scanFile,
                        packageName = targetReport.packageName,
                        hasNativeLibs = targetReport.nativeAbis.isNotEmpty(),
                        cancellationToken = scanToken,
                        onProgress = { pct ->
                            _deepScanState.value = _deepScanState.value.copy(progressPercent = pct)
                        }
                    )
                } else if (contentUri != null) {
                    val opener: () -> SeekableByteChannel? = {
                        val pfd = app.contentResolver.openFileDescriptor(contentUri, "r")
                        pfdToClose = pfd
                        if (pfd != null) {
                            val fis = FileInputStream(pfd.fileDescriptor)
                            fisToClose = fis
                            if (CountingSeekableByteChannel.isSeekable(fis.channel)) fis.channel else null
                        } else null
                    }
                    DexCompatibilityScanner.scanAsyncChannel(
                        channelOpener = opener,
                        displayName = targetReport.packageName,
                        packageName = targetReport.packageName,
                        hasNativeLibs = targetReport.nativeAbis.isNotEmpty(),
                        cancellationToken = scanToken,
                        onProgress = { pct ->
                            _deepScanState.value = _deepScanState.value.copy(progressPercent = pct)
                        }
                    )
                } else {
                    null
                }
                if (res != null) {
                    val latest = _currentAnalysis.value
                    if (latest != null && latest.packageName == targetReport.packageName) {
                        _currentAnalysis.value = packageAnalyzer.mergeStageBRisks(latest, res)
                    }
                    _deepScanState.value = DeepScanUiState(
                        isScanning = false,
                        progressPercent = 100,
                        isPartialScan = res.isPartialScan,
                        completed = true
                    )
                } else {
                    _deepScanState.value = DeepScanUiState(isScanning = false, progressPercent = 100, completed = true)
                }
            } catch (_: CancellationException) {
                scanToken.cancel()
            } catch (_: Throwable) {
                _deepScanState.value = DeepScanUiState(isScanning = false, progressPercent = 100, completed = true)
            } finally {
                runCatching { fisToClose?.close() }
                runCatching { pfdToClose?.close() }
            }
        }
    }

    fun analyzeMultipleUris(
        uris: List<Uri>,
        targetRouteAfterAnalyze: AppRoute? = AppRoute.CloneWizard
    ) {
        if (uris.size == 1) {
            analyzeUri(uris.first(), targetRouteAfterAnalyze = targetRouteAfterAnalyze)
            return
        }
        val app = getApplication<Application>()
        activeAnalysisCancelToken?.cancel()
        activeAnalysisJob?.cancel()
        activeDexScanJob?.cancel()
        val cancelToken = AtomicCancellationToken()
        activeAnalysisCancelToken = cancelToken
        _isAnalyzing.value = true
        _analysisError.value = null
        _analysisProgress.value = AnalysisProgressState(
            isAnalyzing = true,
            stageLabel = app.getString(R.string.analysis_stage_reading_package)
        )
        val tStart = System.nanoTime()
        val ticker = startElapsedTicker(tStart)
        activeAnalysisJob = viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
            var bundledFile: File? = null
            try {
                WorkspaceManager.clearApkCache(app)
                val cacheDir = File(app.cacheDir, "apks").apply { mkdirs() }
                val archive = File(cacheDir, "shared_bundle_${System.currentTimeMillis()}.apks")
                bundledFile = archive
                activeTempAnalysisFiles.add(archive)
                val buf = ByteArray(65536)

                ZipOutputStream(BufferedOutputStream(FileOutputStream(archive), 65536)).use { zos ->
                    uris.forEachIndexed { idx, uri ->
                        cancelToken.throwIfCancelled()
                        val name = ArchiveDetector.resolveDisplayName(app, uri, "part_$idx.apk")
                        zos.putNextEntry(ZipEntry(name))
                        app.contentResolver.openInputStream(uri)?.use { input ->
                            var read: Int
                            while (input.read(buf).also { read = it } != -1) {
                                cancelToken.throwIfCancelled()
                                zos.write(buf, 0, read)
                            }
                        } ?: throw IllegalArgumentException(app.getString(R.string.err_open_source_stream))
                        zos.closeEntry()
                    }
                }
                if (!archive.exists() || archive.length() == 0L) {
                    throw IllegalArgumentException(app.getString(R.string.err_empty_file))
                }

                val workDir = File(cacheDir, "splits_${System.currentTimeMillis()}").apply { mkdirs() }
                val splitInfo = FileChannel.open(archive.toPath(), StandardOpenOption.READ).use { ch ->
                    splitEngine.inspectSplitContainerInPlace(
                        containerChannel = ch,
                        containerDisplayName = archive.name,
                        containerSourceRef = archive.absolutePath,
                        workDir = workDir,
                        detectedType = ArchiveType.APKS,
                        cancellationToken = cancelToken,
                        onSplitProgress = { cur, tot ->
                            _analysisProgress.value = _analysisProgress.value.copy(
                                stageLabel = app.getString(R.string.analysis_stage_reading_splits_fmt, cur, tot),
                                progressFraction = cur.toFloat() / tot.coerceAtLeast(1).toFloat()
                            )
                        }
                    )
                }

                _analysisProgress.value = _analysisProgress.value.copy(
                    stageLabel = app.getString(R.string.analysis_stage_preparing_preview),
                    progressFraction = null
                )
                _activeSplitSet.value = splitInfo
                val fastRes = packageAnalyzer.analyzeFast(splitInfo.baseApk, splitInfo.baseApk.absolutePath, cancelToken)
                if (isSelfPackage(fastRes.report.packageName)) {
                    throw IllegalArgumentException(app.getString(R.string.err_cannot_clone_self))
                }
                activeSourceType = "FILE"
                activeSourceLastUpdateTime = 0L
                extractAndStoreSourceIcon(splitInfo.baseApk, fastRes.iconRasterBytes)
                val baseRisks = fastRes.report.cloneRisks
                val withObbRisks = if (splitInfo.obbFiles.isNotEmpty()) {
                    baseRisks + com.example.apkforge.model.CloneRisk(
                        title = "OBB Expansion Data (${splitInfo.obbFiles.size} file(s))",
                        level = com.example.apkforge.model.RiskLevel.HIGH,
                        description = "This package includes external .obb data (${splitInfo.obbFiles.joinToString { File(it).name }}) that Android binds to the original package folder (/Android/obb/${fastRes.report.packageName}/).",
                        recommendation = "Standalone cloned APKs install cleanly, but games/apps relying on OBB files will look for them under /Android/obb/<new_package>/ unless manually copied."
                    )
                } else {
                    baseRisks
                }
                val finalReport = fastRes.report.copy(
                    archiveType = ArchiveType.APKS,
                    isAntiSplitCandidate = true,
                    isSplit = true,
                    cloneRisks = withObbRisks
                )
                _currentAnalysis.value = finalReport
                targetRouteAfterAnalyze?.let { route ->
                    withContext(Dispatchers.Main) { navigateTo(route) }
                }
                launchBackgroundDexScan(app, finalReport, splitInfo.baseApk, null)
            } catch (ce: CancellationException) {
                runCatching { bundledFile?.delete() }
                throw ce
            } catch (t: Throwable) {
                runCatching { bundledFile?.delete() }
                _analysisError.value = t.toUiError(
                    fallbackMessage = app.getString(R.string.err_analyze_failed),
                    fallbackRes = R.string.err_analyze_failed
                )
            } finally {
                ticker.cancel()
                _isAnalyzing.value = false
                _analysisProgress.value = AnalysisProgressState()
            }
        }
    }

    data class ViewModelAnalysisTimings(
        val copyUriMs: Long = 0L,
        val splitExtractMs: Long = 0L,
        val analyzeApkMs: Long = 0L,
        val iconExtractMs: Long = 0L,
        val totalMs: Long = 0L
    )

    @Volatile
    var lastUriTimings: ViewModelAnalysisTimings = ViewModelAnalysisTimings()
        private set

    fun analyzeUri(
        uri: Uri,
        displayNameHint: String = "",
        targetRouteAfterAnalyze: AppRoute? = AppRoute.CloneWizard
    ) {
        val app = getApplication<Application>()
        activeAnalysisCancelToken?.cancel()
        activeAnalysisJob?.cancel()
        activeDexScanJob?.cancel()
        val cancelToken = AtomicCancellationToken()
        activeAnalysisCancelToken = cancelToken
        lastAnalysisCacheHit = false

        _isAnalyzing.value = true
        _analysisError.value = null
        _deepScanState.value = DeepScanUiState()
        _analysisProgress.value = AnalysisProgressState(
            isAnalyzing = true,
            stageLabel = app.getString(R.string.analysis_stage_reading_package)
        )

        val tStart = System.nanoTime()
        val ticker = startElapsedTicker(tStart)
        activeAnalysisJob = viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
            var tempFileToDeleteOnFailure: File? = null
            var openMs = 0L
            var splitMs = 0L
            var analyzeMs = 0L
            var iconMs = 0L
            try {
                WorkspaceManager.clearApkCache(app)
                val resolvedName = displayNameHint.ifBlank {
                    ArchiveDetector.resolveDisplayName(app, uri, "import_${System.currentTimeMillis()}.apk")
                }
                val cacheDir = File(app.cacheDir, "apks").apply { mkdirs() }

                val tOpen0 = System.nanoTime()
                val opened = openSeekableSource(app, uri, resolvedName, cacheDir, cancelToken)
                tempFileToDeleteOnFailure = opened.copiedTempFile
                openMs = (System.nanoTime() - tOpen0) / 1_000_000L

                var stageBFallbackFile: File? = opened.directLocalFile
                var stageBUri: Uri? = if (opened.directLocalFile == null && uri.scheme == "content") uri else null

                val finalReport = opened.use { src ->
                    val detection = ArchiveDetector.detect(src.countingChannel, resolvedName)
                    if (detection.isAndroidAppBundle || detection.archiveType == ArchiveType.UNKNOWN) {
                        src.copiedTempFile?.delete()
                        tempFileToDeleteOnFailure = null
                        throw IllegalArgumentException(detection.reason)
                    }

                    if (detection.archiveType == ArchiveType.APKS ||
                        detection.archiveType == ArchiveType.APKM ||
                        detection.archiveType == ArchiveType.XAPK ||
                        detection.archiveType == ArchiveType.ZIP
                    ) {
                        val tSplit0 = System.nanoTime()
                        val workDir = File(cacheDir, "splits_${System.currentTimeMillis()}").apply { mkdirs() }
                        val containerRef = opened.copiedTempFile?.absolutePath ?: uri.toString()
                        val splitInfo = splitEngine.inspectSplitContainerInPlace(
                            containerChannel = src.countingChannel,
                            containerDisplayName = resolvedName,
                            containerSourceRef = containerRef,
                            workDir = workDir,
                            detectedType = detection.archiveType,
                            cancellationToken = cancelToken,
                            onSplitProgress = { cur, tot ->
                                _analysisProgress.value = _analysisProgress.value.copy(
                                    stageLabel = app.getString(R.string.analysis_stage_reading_splits_fmt, cur, tot),
                                    progressFraction = cur.toFloat() / tot.coerceAtLeast(1).toFloat()
                                )
                            }
                        )
                        splitMs = (System.nanoTime() - tSplit0) / 1_000_000L

                        _analysisProgress.value = _analysisProgress.value.copy(
                            stageLabel = app.getString(R.string.analysis_stage_preparing_preview),
                            progressFraction = null
                        )
                        _activeSplitSet.value = splitInfo
                        val tAn0 = System.nanoTime()
                        val fastRes = packageAnalyzer.analyzeFast(
                            apkFile = splitInfo.baseApk,
                            originalUriOrPath = splitInfo.baseApk.absolutePath,
                            cancellationToken = cancelToken
                        )
                        analyzeMs = (System.nanoTime() - tAn0) / 1_000_000L
                        val tIc0 = System.nanoTime()
                        extractAndStoreSourceIcon(splitInfo.baseApk, fastRes.iconRasterBytes)
                        iconMs = (System.nanoTime() - tIc0) / 1_000_000L
                        lastStageABytesRead = src.countingChannel.totalBytesRead

                        stageBFallbackFile = splitInfo.baseApk
                        stageBUri = null

                        val withObbRisks = if (splitInfo.obbFiles.isNotEmpty() || detection.containsObb) {
                            fastRes.report.cloneRisks + com.example.apkforge.model.CloneRisk(
                                title = "OBB Expansion Data (${splitInfo.obbFiles.size.coerceAtLeast(1)} file(s))",
                                level = com.example.apkforge.model.RiskLevel.HIGH,
                                description = "This archive contains .obb expansion data${if (splitInfo.obbFiles.isNotEmpty()) " (${splitInfo.obbFiles.joinToString { File(it).name }})" else ""} bound to /Android/obb/${fastRes.report.packageName}/.",
                                recommendation = "The merged APK installs normally, but you may need to copy the .obb file(s) to /Android/obb/<new_package>/."
                            )
                        } else {
                            fastRes.report.cloneRisks
                        }
                        fastRes.report.copy(
                            archiveType = detection.archiveType,
                            isAntiSplitCandidate = true,
                            isSplit = true,
                            cloneRisks = withObbRisks
                        )
                    } else {
                        _activeSplitSet.value = null
                        _analysisProgress.value = _analysisProgress.value.copy(
                            stageLabel = app.getString(R.string.analysis_stage_preparing_preview),
                            progressFraction = null
                        )
                        val tAn0 = System.nanoTime()
                        val srcPathRef = opened.directLocalFile?.absolutePath ?: uri.toString()
                        val fastRes = packageAnalyzer.analyzeFast(
                            channel = src.countingChannel,
                            fileSizeBytes = src.sizeBytes,
                            displayName = resolvedName,
                            originalUriOrPath = srcPathRef,
                            cancellationToken = cancelToken
                        )
                        analyzeMs = (System.nanoTime() - tAn0) / 1_000_000L
                        val tIc0 = System.nanoTime()
                        val preBmp = IconPaletteHelper.decodeBitmapFromBytes(fastRes.iconRasterBytes)
                        if (preBmp != null) {
                            storeIconBitmap(preBmp)
                        } else if (opened.directLocalFile != null) {
                            extractAndStoreSourceIcon(opened.directLocalFile)
                        } else {
                            // XML-only vector icon on a content:// URI: copy to resolve icon via PackageManager once
                            val iconFallbackFile = resolveSourceApk(fastRes.report)
                            stageBFallbackFile = iconFallbackFile
                            stageBUri = null
                            extractAndStoreSourceIcon(iconFallbackFile)
                        }
                        iconMs = (System.nanoTime() - tIc0) / 1_000_000L
                        lastStageABytesRead = src.countingChannel.totalBytesRead
                        fastRes.report
                    }
                }

                if (isSelfPackage(finalReport.packageName)) {
                    _activeSplitSet.value = null
                    tempFileToDeleteOnFailure?.delete()
                    tempFileToDeleteOnFailure = null
                    throw IllegalArgumentException(app.getString(R.string.err_cannot_clone_self))
                }
                activeSourceType = "FILE"
                activeSourceLastUpdateTime = 0L

                val totalMs = (System.nanoTime() - tStart) / 1_000_000L
                lastUriTimings = ViewModelAnalysisTimings(openMs, splitMs, analyzeMs, iconMs, totalMs)
                android.util.Log.i(
                    "ApkForgeTiming",
                    "analyzeUriStageA($resolvedName, read=${lastStageABytesRead / 1024}KB): open=${openMs}ms split=${splitMs}ms fast=${analyzeMs}ms icon=${iconMs}ms total=${totalMs}ms"
                )

                _currentAnalysis.value = finalReport
                targetRouteAfterAnalyze?.let { route ->
                    withContext(Dispatchers.Main) { navigateTo(route) }
                }

                // Stage B: background DEX compatibility scan (non-blocking, cancellable)
                launchBackgroundDexScan(app, finalReport, stageBFallbackFile, stageBUri)
            } catch (ce: CancellationException) {
                runCatching { tempFileToDeleteOnFailure?.delete() }
                throw ce
            } catch (t: Throwable) {
                runCatching { tempFileToDeleteOnFailure?.delete() }
                _analysisError.value = t.toUiError(
                    fallbackMessage = app.getString(R.string.err_analyze_failed),
                    fallbackRes = R.string.err_analyze_failed
                )
            } finally {
                ticker.cancel()
                activeTempAnalysisFiles.clear()
                _isAnalyzing.value = false
                _analysisProgress.value = AnalysisProgressState()
            }
        }
    }

    fun analyzeInstalledApp(
        app: PackageAnalyzer.InstalledAppItem,
        targetRouteAfterAnalyze: AppRoute? = AppRoute.CloneWizard
    ) {
        val context = getApplication<Application>()
        if (isSelfPackage(app.packageName)) {
            _analysisError.value = UiError(
                userMessage = context.getString(R.string.err_cannot_clone_self),
                technicalDetails = "Self-clone blocked for ${app.packageName}",
                messageRes = R.string.err_cannot_clone_self
            )
            return
        }
        activeSourceType = "INSTALLED"
        activeSourceLastUpdateTime = app.lastUpdateTime
        activeAnalysisCancelToken?.cancel()
        activeAnalysisJob?.cancel()
        activeDexScanJob?.cancel()
        val cancelToken = AtomicCancellationToken()
        activeAnalysisCancelToken = cancelToken
        lastAnalysisCacheHit = false

        _isAnalyzing.value = true
        _analysisError.value = null
        _deepScanState.value = DeepScanUiState()
        _analysisProgress.value = AnalysisProgressState(
            isAnalyzing = true,
            stageLabel = context.getString(R.string.analysis_stage_reading_package)
        )
        val tStart = System.nanoTime()
        val ticker = startElapsedTicker(tStart)

        activeAnalysisJob = viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
            try {
                val baseFile = File(app.sourcePath)
                if (!baseFile.exists() || baseFile.length() == 0L) {
                    throw IllegalArgumentException("Installed base APK is unreadable: ${app.packageName}")
                }

                // Check Room analysis cache keyed by (packageName, versionCode, lastUpdateTime)
                val cachedEntity = runCatching {
                    db.installedAppCacheDao().findFresh(app.packageName, app.versionCode, app.lastUpdateTime)
                }.getOrNull()

                if (cachedEntity != null) {
                    val payload = runCatching {
                        ApkBuildWorker.JSON.decodeFromString<CachedInstalledAnalysisPayload>(cachedEntity.payloadJson)
                    }.getOrNull()
                    if (payload != null && File(payload.sourcePath).exists()) {
                        lastAnalysisCacheHit = true
                        val configFiles = payload.configSplitPaths.map { File(it) }.filter { it.exists() }
                        val featureFiles = payload.featureSplitPaths.map { File(it) }.filter { it.exists() }
                        val relMap = (configFiles + featureFiles).associate { it.absolutePath to it.name }
                        val splitSet = if (payload.isSplit && (configFiles.isNotEmpty() || featureFiles.isNotEmpty())) {
                            SplitMergerEngine.SplitSetInfo(
                                baseApk = baseFile,
                                configSplits = configFiles,
                                featureSplits = featureFiles,
                                packageName = app.packageName,
                                versionCode = app.versionCode,
                                availableAbis = payload.nativeAbis,
                                archiveType = ArchiveType.APKS,
                                appLabel = payload.appLabel,
                                versionName = payload.versionName,
                                splitRelativePaths = relMap
                            )
                        } else null

                        _activeSplitSet.value = splitSet
                        extractAndStoreInstalledIcon(app.packageName, baseFile)
                        if (payload.suggestedColors.isNotEmpty()) {
                            _suggestedIconColors.value = payload.suggestedColors
                        }
                        val cachedReport = ApkAnalysisReport(
                            packageName = app.packageName,
                            appLabel = payload.appLabel,
                            versionCode = app.versionCode,
                            versionName = payload.versionName,
                            minSdk = payload.minSdk,
                            targetSdk = payload.targetSdk,
                            splitName = null,
                            isSplit = payload.isSplit,
                            nativeAbis = payload.nativeAbis,
                            permissions = emptyList(),
                            activities = emptyList(),
                            services = emptyList(),
                            providers = payload.providers.map { ProviderDeclaration(it.name, it.authority, it.exported) },
                            receivers = emptyList(),
                            cloneRisks = emptyList(),
                            certificates = emptyList(),
                            fileSizeBytes = payload.fileSizeBytes,
                            totalZipEntries = payload.totalZipEntries,
                            dexCount = payload.dexCount,
                            archiveType = if (splitSet != null) ArchiveType.APKS else ArchiveType.APK,
                            sha256Checksum = "",
                            isCloneable = true,
                            isAntiSplitCandidate = splitSet != null,
                            sourcePathOrUri = baseFile.absolutePath,
                            sharedUserId = payload.sharedUserId,
                            isSplitRequired = payload.isSplitRequired
                        )
                        _currentAnalysis.value = cachedReport
                        targetRouteAfterAnalyze?.let { route ->
                            withContext(Dispatchers.Main) { navigateTo(route) }
                        }
                        launchBackgroundDexScan(context, cachedReport, baseFile, null)
                        return@launch
                    }
                }

                val fastRes = packageAnalyzer.analyzeFast(baseFile, baseFile.absolutePath, cancelToken)
                extractAndStoreInstalledIcon(app.packageName, baseFile, fastRes.iconRasterBytes)

                val finalReport: ApkAnalysisReport
                val splitSet: SplitMergerEngine.SplitSetInfo?
                if (app.isSplitApp && app.splitSourceDirs.isNotEmpty()) {
                    _analysisProgress.value = _analysisProgress.value.copy(
                        stageLabel = context.getString(R.string.analysis_stage_reading_splits_fmt, app.splitSourceDirs.size, app.splitSourceDirs.size)
                    )
                    val splitFiles = app.splitSourceDirs.map { File(it) }.filter { it.exists() }
                    splitSet = splitEngine.buildInstalledSplitSetInfo(
                        baseApk = baseFile,
                        splitApks = splitFiles,
                        packageName = app.packageName,
                        versionCode = app.versionCode,
                        appLabel = app.label,
                        versionName = app.versionName,
                        baseAbis = fastRes.report.nativeAbis
                    )
                    _activeSplitSet.value = splitSet
                    finalReport = fastRes.report.copy(
                        archiveType = ArchiveType.APKS,
                        isAntiSplitCandidate = true,
                        isSplit = true
                    )
                } else {
                    splitSet = null
                    _activeSplitSet.value = null
                    finalReport = fastRes.report
                }

                _currentAnalysis.value = finalReport

                // Persist to Room analysis cache
                runCatching {
                    val payload = CachedInstalledAnalysisPayload(
                        appLabel = finalReport.appLabel,
                        versionName = finalReport.versionName,
                        minSdk = finalReport.minSdk,
                        targetSdk = finalReport.targetSdk,
                        isSplit = finalReport.isSplit,
                        nativeAbis = splitSet?.availableAbis ?: finalReport.nativeAbis,
                        dexCount = finalReport.dexCount,
                        totalZipEntries = finalReport.totalZipEntries,
                        fileSizeBytes = finalReport.fileSizeBytes,
                        sourcePath = baseFile.absolutePath,
                        configSplitPaths = splitSet?.configSplits?.map { it.absolutePath } ?: emptyList(),
                        featureSplitPaths = splitSet?.featureSplits?.map { it.absolutePath } ?: emptyList(),
                        sharedUserId = finalReport.sharedUserId,
                        hasAutoVerifyAppLinks = finalReport.hasAutoVerifyAppLinks,
                        isSplitRequired = finalReport.isSplitRequired,
                        providers = finalReport.providers.map { CachedProviderDto(it.name, it.authority, it.exported) },
                        suggestedColors = _suggestedIconColors.value
                    )
                    db.installedAppCacheDao().upsert(
                        InstalledAppCacheEntity(
                            packageName = app.packageName,
                            versionCode = app.versionCode,
                            lastUpdateTime = app.lastUpdateTime,
                            payloadJson = ApkBuildWorker.JSON.encodeToString(CachedInstalledAnalysisPayload.serializer(), payload),
                            cachedAt = System.currentTimeMillis()
                        )
                    )
                }

                targetRouteAfterAnalyze?.let { route ->
                    withContext(Dispatchers.Main) { navigateTo(route) }
                }
                launchBackgroundDexScan(context, finalReport, baseFile, null)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _analysisError.value = t.toUiError(
                    fallbackMessage = context.getString(R.string.err_inspect_installed_failed),
                    fallbackRes = R.string.err_inspect_installed_failed
                )
            } finally {
                ticker.cancel()
                _isAnalyzing.value = false
                _analysisProgress.value = AnalysisProgressState()
            }
        }
    }

    private fun resolveSourceApk(report: ApkAnalysisReport): File =
        ApkSourceStreamHelper.resolveSourceApk(getApplication(), report)

    private fun enqueueBuildWork(request: BuildWorkRequest) {
        enqueueBuildChain(listOf(request))
    }

    private fun enqueueBuildChain(requests: List<BuildWorkRequest>) {
        if (requests.isEmpty() || _buildProgress.value.isBuilding) return
        val app = getApplication<Application>()
        val total = requests.size
        val batchId = java.util.UUID.randomUUID().toString()
        val nowMs = System.currentTimeMillis()
        lastSubmittedRequest = requests.first()
        _isActiveBuildUpdate.value = requests.first().isUpdateFlow
        _buildProgress.value = BuildProgressState(
            isBuilding = true,
            jobType = if (requests.first().jobType == "CLONE_SPLIT") {
                app.getString(R.string.job_type_split_clone)
            } else {
                app.getString(R.string.job_type_clone)
            },
            stageName = if (total > 1) {
                app.getString(R.string.clone_chain_progress_fmt, 1, total)
            } else {
                app.getString(R.string.worker_stage_queued)
            },
            statusMessage = app.getString(R.string.worker_scheduling),
            logs = listOf(app.getString(R.string.worker_preparing)),
            chainTotalCount = total,
            chainCurrentIndex = 1,
            chainOutcomes = emptyList()
        )

        activeObserverJob?.cancel()
        activeObserverJob = viewModelScope.launch {
            val queueEntities = requests.mapIndexed { idx, r ->
                com.example.apkforge.data.db.CloneQueueItemEntity(
                    batchId = batchId,
                    copyIndex = idx + 1,
                    packageId = r.newPackageId,
                    appLabel = r.newLabel.ifBlank { r.appLabel },
                    status = "PENDING",
                    requestJson = ApkBuildWorker.encodeRequest(r),
                    createdAt = nowMs,
                    updatedAt = nowMs
                )
            }
            val queueIds = withContext(Dispatchers.IO) {
                runCatching { db.cloneQueueDao().insertAll(queueEntities) }.getOrDefault(emptyList())
            }

            val outcomes = ArrayList<ChainCopyOutcome>(total)
            var lastSuccessFile: File? = null
            var lastSuccessFp = ""
            var accumulatedLogs = mutableListOf<String>()

            for ((idx, request) in requests.withIndex()) {
                val copyIndex = idx + 1
                val queueEntity = queueIds.getOrNull(idx)?.let { queueEntities[idx].copy(id = it) }
                if (queueEntity != null) {
                    launch(Dispatchers.IO) {
                        runCatching {
                            db.cloneQueueDao().update(queueEntity.copy(status = "RUNNING", updatedAt = System.currentTimeMillis()))
                        }
                    }
                }
                if (total > 1) {
                    _buildProgress.value = _buildProgress.value.copy(
                        isBuilding = true,
                        chainTotalCount = total,
                        chainCurrentIndex = copyIndex,
                        stageName = app.getString(R.string.clone_chain_progress_fmt, copyIndex, total),
                        statusMessage = request.newLabel.ifBlank { request.newPackageId },
                        chainOutcomes = outcomes.toList()
                    )
                }

                val workRequest = OneTimeWorkRequestBuilder<ApkBuildWorker>()
                    .setInputData(workDataOf(ApkBuildWorker.KEY_REQUEST_JSON to ApkBuildWorker.encodeRequest(request)))
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .build()

                workManager.enqueueUniqueWork(
                    ApkBuildWorker.UNIQUE_WORK_NAME,
                    ExistingWorkPolicy.REPLACE,
                    workRequest
                )

                var wasCancelled = false
                val terminalInfo = workManager.getWorkInfoByIdFlow(workRequest.id)
                    .transformWhile { info ->
                        if (info == null) return@transformWhile true
                        when (info.state) {
                            WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> {
                                _buildProgress.value = _buildProgress.value.copy(
                                    isBuilding = true,
                                    stageName = if (total > 1) {
                                        app.getString(R.string.clone_chain_progress_fmt, copyIndex, total)
                                    } else {
                                        app.getString(R.string.worker_stage_queued)
                                    },
                                    statusMessage = app.getString(R.string.worker_waiting_slot)
                                )
                                true
                            }
                            WorkInfo.State.RUNNING -> {
                                val stage = info.progress.getString(ApkBuildWorker.KEY_STAGE) ?: _buildProgress.value.stageName
                                val copyFraction = info.progress.getFloat(ApkBuildWorker.KEY_FRACTION, 0f).coerceIn(0f, 1f)
                                val overallFraction = ((idx + copyFraction) / total.toFloat()).coerceIn(0f, 1f)
                                val msg = info.progress.getString(ApkBuildWorker.KEY_MESSAGE) ?: _buildProgress.value.statusMessage
                                val logs = info.progress.getStringArray(ApkBuildWorker.KEY_LOGS)?.toList() ?: _buildProgress.value.logs
                                _buildProgress.value = _buildProgress.value.copy(
                                    isBuilding = true,
                                    stageName = if (total > 1) {
                                        "${app.getString(R.string.clone_chain_progress_fmt, copyIndex, total)} • $stage"
                                    } else {
                                        stage
                                    },
                                    progressFraction = overallFraction,
                                    statusMessage = msg,
                                    logs = accumulatedLogs + logs
                                )
                                true
                            }
                            WorkInfo.State.SUCCEEDED,
                            WorkInfo.State.FAILED,
                            WorkInfo.State.CANCELLED -> {
                                emit(info)
                                false
                            }
                        }
                    }
                    .firstOrNull()

                if (terminalInfo != null) {
                    when (terminalInfo.state) {
                        WorkInfo.State.SUCCEEDED -> {
                            val outPath = terminalInfo.outputData.getString(ApkBuildWorker.KEY_OUTPUT_PATH)
                            val outFile = outPath?.let { File(it) }
                            val msg = terminalInfo.outputData.getString(ApkBuildWorker.KEY_MESSAGE) ?: app.getString(R.string.worker_done_generic)
                            val fingerprint = terminalInfo.outputData.getString(ApkBuildWorker.KEY_SIGNER_FINGERPRINT).orEmpty()
                            val logs = terminalInfo.outputData.getStringArray(ApkBuildWorker.KEY_LOGS)?.toList().orEmpty()
                            accumulatedLogs = (accumulatedLogs + logs).takeLast(120).toMutableList()
                            if (queueEntity != null) {
                                launch(Dispatchers.IO) {
                                    runCatching {
                                        db.cloneQueueDao().update(
                                            queueEntity.copy(
                                                status = "SUCCESS",
                                                outputPath = outPath,
                                                signerFingerprint = fingerprint,
                                                updatedAt = System.currentTimeMillis()
                                            )
                                        )
                                    }
                                }
                            }
                            if (outFile != null) {
                                lastSuccessFile = outFile
                                lastSuccessFp = fingerprint
                            }
                            outcomes.add(
                                ChainCopyOutcome(
                                    index = copyIndex,
                                    packageId = request.newPackageId,
                                    appLabel = request.newLabel.ifBlank { request.appLabel },
                                    success = true,
                                    outputFile = outFile,
                                    signerFingerprint = fingerprint
                                )
                            )
                            if (total == 1) {
                                _buildProgress.value = _buildProgress.value.copy(
                                    isBuilding = false,
                                    isCompleted = true,
                                    isSuccess = true,
                                    progressFraction = 1f,
                                    completedOutputFile = outFile,
                                    signerFingerprint = fingerprint,
                                    statusMessage = msg,
                                    logs = accumulatedLogs.toList(),
                                    error = null,
                                    chainOutcomes = outcomes.toList()
                                )
                            } else {
                                _buildProgress.value = _buildProgress.value.copy(
                                    progressFraction = (copyIndex / total.toFloat()).coerceIn(0f, 1f),
                                    logs = accumulatedLogs.toList(),
                                    chainOutcomes = outcomes.toList()
                                )
                            }
                        }
                        WorkInfo.State.FAILED, WorkInfo.State.CANCELLED -> {
                            wasCancelled = terminalInfo.state == WorkInfo.State.CANCELLED
                            val errRes = if (wasCancelled) R.string.err_op_canceled else R.string.err_clone_build_failed
                            val errMsg = terminalInfo.outputData.getString(ApkBuildWorker.KEY_ERROR) ?: app.getString(errRes)
                            val errDetails = terminalInfo.outputData.getString(ApkBuildWorker.KEY_ERROR_DETAILS) ?: errMsg
                            val logs = terminalInfo.outputData.getStringArray(ApkBuildWorker.KEY_LOGS)?.toList().orEmpty()
                            accumulatedLogs = (accumulatedLogs + logs).takeLast(120).toMutableList()
                            if (queueEntity != null) {
                                launch(Dispatchers.IO) {
                                    runCatching {
                                        db.cloneQueueDao().update(
                                            queueEntity.copy(
                                                status = if (wasCancelled) "CANCELLED" else "FAILED",
                                                errorMessage = errMsg,
                                                updatedAt = System.currentTimeMillis()
                                            )
                                        )
                                    }
                                }
                            }
                            outcomes.add(
                                ChainCopyOutcome(
                                    index = copyIndex,
                                    packageId = request.newPackageId,
                                    appLabel = request.newLabel.ifBlank { request.appLabel },
                                    success = false,
                                    errorMessage = errMsg
                                )
                            )
                            if (total == 1 || wasCancelled) {
                                _buildProgress.value = _buildProgress.value.copy(
                                    isBuilding = false,
                                    isCompleted = true,
                                    isSuccess = lastSuccessFile != null && total > 1,
                                    completedOutputFile = if (total > 1) lastSuccessFile else null,
                                    signerFingerprint = if (total > 1) lastSuccessFp else "",
                                    error = UiError(userMessage = errMsg, technicalDetails = errDetails),
                                    logs = accumulatedLogs.toList(),
                                    chainOutcomes = outcomes.toList()
                                )
                            }
                        }
                        else -> Unit
                    }
                }
                if (wasCancelled) break
            }

            if (total > 1) {
                val successCount = outcomes.count { it.success }
                _buildProgress.value = _buildProgress.value.copy(
                    isBuilding = false,
                    isCompleted = true,
                    isSuccess = successCount > 0,
                    progressFraction = 1f,
                    completedOutputFile = lastSuccessFile,
                    signerFingerprint = lastSuccessFp,
                    statusMessage = app.getString(R.string.clone_chain_summary_fmt, successCount, total),
                    logs = accumulatedLogs.toList(),
                    chainOutcomes = outcomes.toList(),
                    error = if (successCount == 0) {
                        UiError(
                            userMessage = outcomes.firstOrNull { !it.success }?.errorMessage
                                ?: app.getString(R.string.err_clone_build_failed),
                            technicalDetails = "All $total batch copies failed"
                        )
                    } else null
                )
            }

            if (requests.first().isUpdateFlow && outcomes.any { it.success }) {
                val req = requests.first()
                _lastUpdateMessage.value = app.getString(
                    R.string.clone_updated_snackbar_fmt,
                    req.newLabel.ifBlank { req.appLabel },
                    req.newVersionName.ifBlank { req.versionName }
                )
            }
            if (outcomes.any { it.success }) {
                refreshUpdateStatuses()
            }
        }
    }

    fun startCloneJob(
        config: CloneConfig,
        copiesCount: Int = 1,
        batchOptions: QuickCloneBatchOptions = QuickCloneBatchOptions(copiesCount = copiesCount)
    ) {
        if (_buildProgress.value.isBuilding) return
        val analysis = _currentAnalysis.value ?: return
        val app = getApplication<Application>()
        val safeCopies = copiesCount.coerceIn(CloneBatchPlanner.MIN_COPIES, CloneBatchPlanner.MAX_COPIES)

        viewModelScope.launch {
            try {
                config.badgeColorHex?.let { hex ->
                    launch(Dispatchers.IO) { prefsRepo.recordRecentColor(hex) }
                }
                config.backgroundColorHex?.let { hex ->
                    launch(Dispatchers.IO) { prefsRepo.recordRecentColor(hex) }
                }
                launch(Dispatchers.IO) {
                    prefsRepo.saveLastIconStyle(
                        lookMode = config.iconLookMode.name,
                        shape = config.iconShape.name,
                        accentHex = config.badgeColorHex,
                        bgHex = config.backgroundColorHex,
                        tintIntensity = config.tintIntensity
                    )
                    if (activeSourceType == "INSTALLED") {
                        prefsRepo.recordLastQuickClone(analysis.packageName, analysis.appLabel)
                    }
                }

                val existingPkgs = outputFiles.value.map { it.packageName }.toSet()
                val existingLabels = outputFiles.value.map { it.appLabel }.toSet()
                val identities = CloneBatchPlanner.planIdentities(
                    basePackageName = analysis.packageName,
                    baseAppLabel = analysis.appLabel,
                    requestedPackageId = config.newPackageId,
                    requestedLabel = config.newLabel.ifBlank { analysis.appLabel },
                    copiesCount = safeCopies,
                    selfPackageName = app.packageName,
                    existingPackages = existingPkgs,
                    existingLabels = existingLabels,
                    isPackageInstalled = ::isPackageInstalledOnDevice,
                    startIndex = batchOptions.startIndex,
                    useDotCloneSuffix = batchOptions.useDotCloneSuffix
                )

                val sourceFile = withContext(Dispatchers.IO) { resolveSourceApk(analysis) }
                val activeSplit = _activeSplitSet.value
                val hasSplits = activeSplit != null && activeSplit.totalSplitCount > 0
                val autoAbis = if (activeSplit != null && activeSplit.availableAbis.isNotEmpty()) {
                    CloneWizardEngine.autoSelectTargetAbis(
                        deviceAbis = Build.SUPPORTED_ABIS.toList(),
                        availableBundleAbis = activeSplit.availableAbis
                    )
                } else {
                    emptySet()
                }

                val requests = withContext(Dispatchers.IO) {
                    val sharedCreds = if (batchOptions.sharedKeyForBatch && identities.size > 1) {
                        keyManager.ensureKeyForPackage(identities.first().packageId)
                    } else null
                    identities.mapIndexed { idx, idSuggestion ->
                        val perPkgCreds = sharedCreds ?: keyManager.ensureKeyForPackage(idSuggestion.packageId)
                        val vaultToken = WorkerKeyVault.store(perPkgCreds.privateKey to perPkgCreds.certificate)
                        val persistentCustomIcon = config.customIconPath?.takeIf { it.isNotBlank() }?.let { srcPath ->
                            copyToPersistentCloneIcon(srcPath, idSuggestion.packageId)
                        }.orEmpty()
                        val copyAccentHex = if (batchOptions.autoVaryHue && identities.size > 1) {
                            CloneBatchPlanner.shiftedAccentHex(config.badgeColorHex, idx, batchOptions.hueStepDegrees)
                        } else {
                            config.badgeColorHex
                        }
                        BuildWorkRequest(
                            jobType = if (hasSplits) "CLONE_SPLIT" else "CLONE",
                            sourcePath = sourceFile.absolutePath,
                            appLabel = analysis.appLabel,
                            versionName = analysis.versionName,
                            versionCode = analysis.versionCode,
                            signingKeyAlias = perPkgCreds.alias,
                            originalPackageId = config.originalPackageId,
                            newPackageId = idSuggestion.packageId,
                            newLabel = idSuggestion.appLabel,
                            newVersionCode = config.newVersionCode,
                            newVersionName = config.newVersionName,
                            badgeColorHex = copyAccentHex,
                            tintIntensity = config.tintIntensity,
                            backgroundColorHex = config.backgroundColorHex,
                            iconLookMode = config.iconLookMode.name,
                            iconShape = config.iconShape.name,
                            customIconPath = persistentCustomIcon.ifBlank { config.customIconPath.orEmpty() },
                            sourceIconPreviewPath = _sourceIconPreviewPath.value.orEmpty(),
                            removePermissions = emptyList(),
                            rewriteAuthorities = true,
                            enableV1Signing = true,
                            enableV2Signing = true,
                            enableV3Signing = true,
                            enable16KbAlignment = true,
                            splitBasePath = activeSplit?.baseApk?.absolutePath ?: "",
                            splitConfigPaths = activeSplit?.configSplits?.map { it.absolutePath } ?: emptyList(),
                            splitFeaturePaths = activeSplit?.featureSplits?.map { it.absolutePath } ?: emptyList(),
                            splitRelativePaths = activeSplit?.splitRelativePaths ?: emptyMap(),
                            splitSelectedNames = activeSplit?.let {
                                (it.configSplits + it.featureSplits).map { f -> f.name } +
                                    it.lazyConfigSplitEntries + it.lazyFeatureSplitEntries
                            } ?: emptyList(),
                            splitTargetAbis = autoAbis.toList(),
                            splitArchiveType = activeSplit?.archiveType?.name ?: ArchiveType.APKS.name,
                            lazyContainerPathOrUri = activeSplit?.lazyContainerPathOrUri.orEmpty(),
                            lazyConfigSplitEntries = activeSplit?.lazyConfigSplitEntries ?: emptyList(),
                            lazyFeatureSplitEntries = activeSplit?.lazyFeatureSplitEntries ?: emptyList(),
                            lazySplitAbisByEntry = activeSplit?.lazySplitAbisByEntry ?: emptyMap(),
                            keySessionToken = vaultToken,
                            sourceType = activeSourceType,
                            sourceLastUpdateTime = activeSourceLastUpdateTime,
                            persistentCustomIconPath = persistentCustomIcon,
                            isUpdateFlow = false
                        )
                    }
                }
                enqueueBuildChain(requests)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _buildProgress.value = BuildProgressState(
                    isBuilding = false,
                    jobType = app.getString(R.string.job_type_clone),
                    isCompleted = true,
                    isSuccess = false,
                    error = t.toUiError(
                        fallbackMessage = app.getString(R.string.err_clone_prep_failed),
                        fallbackRes = R.string.err_clone_prep_failed
                    )
                )
            }
        }
    }

    suspend fun verifyPostBuildForFile(
        apkFile: File,
        expectedPackage: String
    ): ApkPostBuildVerifier.VerificationSummary {
        return withContext(Dispatchers.IO) {
            ApkPostBuildVerifier.verifyOutputApk(apkFile, expectedPackage)
        }
    }

    private fun openTruncatingOutputStream(app: Application, destUri: Uri): java.io.OutputStream? {
        return try {
            app.contentResolver.openOutputStream(destUri, "wt")
        } catch (_: IllegalArgumentException) {
            app.contentResolver.openOutputStream(destUri, "w")
        } catch (_: java.io.FileNotFoundException) {
            app.contentResolver.openOutputStream(destUri, "w")
        }
    }

    suspend fun exportOutputToDownloads(
        sourceFile: File,
        onProgress: (bytesWritten: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): ExportResult = withContext(Dispatchers.IO) {
        val context = getApplication<Application>()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return@withContext ExportResult.Failure(
                UiError(
                    userMessage = context.getString(R.string.err_export_open_dest),
                    technicalDetails = "MediaStore.Downloads requires API 29+",
                    messageRes = R.string.err_export_open_dest
                )
            )
        }
        try {
            if (!sourceFile.exists() || sourceFile.length() == 0L) {
                return@withContext ExportResult.Failure(
                    UiError(
                        userMessage = context.getString(R.string.err_apk_missing),
                        technicalDetails = "Missing or empty source: ${sourceFile.absolutePath}",
                        messageRes = R.string.err_apk_missing
                    )
                )
            }
            val resolver = context.contentResolver
            val values = android.content.ContentValues().apply {
                put(android.provider.MediaStore.Downloads.DISPLAY_NAME, sourceFile.name)
                put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive")
                put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/APK Forge")
                put(android.provider.MediaStore.Downloads.IS_PENDING, 1)
            }
            val destUri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: return@withContext ExportResult.Failure(
                    UiError(
                        userMessage = context.getString(R.string.err_export_open_dest),
                        technicalDetails = "MediaStore.Downloads.insert returned null",
                        messageRes = R.string.err_export_open_dest
                    )
                )
            val result = exportOutputToUri(sourceFile, destUri, onProgress)
            if (result is ExportResult.Success) {
                val done = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Downloads.IS_PENDING, 0)
                }
                runCatching { resolver.update(destUri, done, null, null) }
            } else {
                runCatching { resolver.delete(destUri, null, null) }
            }
            result
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ExportResult.Failure(
                t.toUiError(
                    fallbackMessage = context.getString(R.string.err_export_failed),
                    fallbackRes = R.string.err_export_failed
                )
            )
        }
    }

    suspend fun exportOutputToUri(
        sourceFile: File,
        destUri: Uri,
        onProgress: (bytesWritten: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): ExportResult = withContext(Dispatchers.IO) {
        val context = getApplication<Application>()
        try {
            if (!sourceFile.exists() || sourceFile.length() == 0L) {
                return@withContext ExportResult.Failure(
                    UiError(
                        userMessage = context.getString(R.string.err_apk_missing),
                        technicalDetails = "Missing or empty source: ${sourceFile.absolutePath}",
                        messageRes = R.string.err_apk_missing
                    )
                )
            }
            val totalBytes = sourceFile.length()
            var bytesWritten = 0L
            val rawOut = openTruncatingOutputStream(context, destUri)
                ?: return@withContext ExportResult.Failure(
                    UiError(
                        userMessage = context.getString(R.string.err_export_open_dest),
                        technicalDetails = "openOutputStream(wt) returned null for $destUri",
                        messageRes = R.string.err_export_open_dest
                    )
                )

            rawOut.use { stream ->
                val bos = BufferedOutputStream(stream, 65536)
                FileInputStream(sourceFile).use { input ->
                    val buffer = ByteArray(65536)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        bos.write(buffer, 0, read)
                        bytesWritten += read
                        onProgress(bytesWritten, totalBytes)
                    }
                }
                bos.flush()
                runCatching { (stream as? FileOutputStream)?.fd?.sync() }
            }

            if (bytesWritten == 0L) {
                ExportResult.Failure(
                    UiError(
                        userMessage = context.getString(R.string.err_export_empty),
                        technicalDetails = "0 bytes written to $destUri",
                        messageRes = R.string.err_export_empty
                    )
                )
            } else {
                ExportResult.Success(sourceFile.name, bytesWritten)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ExportResult.Failure(
                t.toUiError(
                    fallbackMessage = context.getString(R.string.err_export_failed),
                    fallbackRes = R.string.err_export_failed
                )
            )
        }
    }

    private fun copyToPersistentCloneIcon(srcPath: String, clonePackageId: String): String =
        ApkSourceStreamHelper.copyToPersistentCloneIcon(getApplication(), srcPath, clonePackageId)

    private fun getInstalledPkgInfoOrNull(packageName: String): android.content.pm.PackageInfo? {
        if (packageName.isBlank()) return null
        return try {
            val pm = getApplication<Application>().packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, 0)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun packageVersionCodeOf(info: android.content.pm.PackageInfo): Long {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode
        else @Suppress("DEPRECATION") info.versionCode.toLong()
    }

    /**
     * Checks all tracked clone snapshots against live PackageManager versions & signing keys.
     */
    fun refreshUpdateStatuses() {
        viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
            try {
                val snapshots = db.cloneSnapshotDao().getAll()
                val map = LinkedHashMap<String, UpdateCandidate>(snapshots.size)
                var count = 0
                for (snap in snapshots) {
                    val cloneInfo = getInstalledPkgInfoOrNull(snap.clonePackageId)
                    val cloneInstalledVer = cloneInfo?.let(::packageVersionCodeOf)
                    val existingKey = runCatching { keyManager.findExistingKeyForPackage(snap.clonePackageId) }.getOrNull()
                    val keyMismatch = existingKey == null || (
                        snap.signingKeyFingerprint.isNotBlank() &&
                            !existingKey.sha256Fingerprint.equals(snap.signingKeyFingerprint, ignoreCase = true)
                        )
                    if (snap.sourceType == "INSTALLED" && snap.sourcePackage.isNotBlank()) {
                        val srcInfo = getInstalledPkgInfoOrNull(snap.sourcePackage)
                        if (srcInfo == null) {
                            map[snap.clonePackageId] = UpdateCandidate(
                                clonePackageId = snap.clonePackageId,
                                sourceType = snap.sourceType,
                                sourcePackage = snap.sourcePackage,
                                oldVersionName = snap.sourceVersionName,
                                oldVersionCode = snap.sourceVersionCode,
                                newVersionName = snap.sourceVersionName,
                                newVersionCode = snap.sourceVersionCode,
                                sourceLastUpdateTime = snap.sourceLastUpdateTime,
                                sourceUninstalled = true,
                                cloneInstalledVersionCode = cloneInstalledVer,
                                keyMissingOrChanged = keyMismatch,
                                hasUpdate = false
                            )
                        } else {
                            val newVerCode = packageVersionCodeOf(srcInfo)
                            val newVerName = srcInfo.versionName ?: snap.sourceVersionName
                            val hasUpdate = newVerCode > snap.sourceVersionCode || (
                                newVerCode == snap.sourceVersionCode &&
                                    snap.sourceLastUpdateTime > 0L &&
                                    srcInfo.lastUpdateTime > snap.sourceLastUpdateTime
                                )
                            val cloneHigher = cloneInstalledVer != null && cloneInstalledVer > newVerCode
                            if (hasUpdate && !cloneHigher) count++
                            map[snap.clonePackageId] = UpdateCandidate(
                                clonePackageId = snap.clonePackageId,
                                sourceType = snap.sourceType,
                                sourcePackage = snap.sourcePackage,
                                oldVersionName = snap.sourceVersionName,
                                oldVersionCode = snap.sourceVersionCode,
                                newVersionName = newVerName,
                                newVersionCode = newVerCode,
                                sourceLastUpdateTime = srcInfo.lastUpdateTime,
                                sourceUninstalled = false,
                                cloneInstalledVersionCode = cloneInstalledVer,
                                cloneHasHigherVersion = cloneHigher,
                                keyMissingOrChanged = keyMismatch,
                                hasUpdate = hasUpdate
                            )
                        }
                    } else {
                        map[snap.clonePackageId] = UpdateCandidate(
                            clonePackageId = snap.clonePackageId,
                            sourceType = snap.sourceType,
                            sourcePackage = snap.sourcePackage,
                            oldVersionName = snap.sourceVersionName,
                            oldVersionCode = snap.sourceVersionCode,
                            newVersionName = snap.sourceVersionName,
                            newVersionCode = snap.sourceVersionCode,
                            sourceLastUpdateTime = snap.sourceLastUpdateTime,
                            sourceUninstalled = false,
                            cloneInstalledVersionCode = cloneInstalledVer,
                            keyMissingOrChanged = keyMismatch,
                            hasUpdate = false
                        )
                    }
                }
                _updateCandidates.value = map
                _availableUpdatesCount.value = count
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * One-tap update for an INSTALLED-source clone reusing all stored clone options,
     * the SAME clonePackageId, and the SAME signing key.
     */
    fun startOneTapUpdate(output: OutputFileEntity, allowReinstallOnKeyMismatch: Boolean = false) {
        if (_buildProgress.value.isBuilding) return
        val app = getApplication<Application>()
        _updateError.value = null
        viewModelScope.launch {
            try {
                val snap = withContext(Dispatchers.IO) {
                    db.cloneSnapshotDao().findByClonePackage(output.packageName)
                }
                val sourcePkg = snap?.sourcePackage?.ifBlank { output.sourcePackage } ?: output.sourcePackage
                if (sourcePkg.isBlank()) {
                    _updateError.value = UiError(
                        userMessage = app.getString(R.string.err_update_source_uninstalled),
                        technicalDetails = "No sourcePackage stored for ${output.packageName}",
                        messageRes = R.string.err_update_source_uninstalled
                    )
                    return@launch
                }
                val srcInfo = getInstalledPkgInfoOrNull(sourcePkg)
                if (srcInfo == null) {
                    _updateError.value = UiError(
                        userMessage = app.getString(R.string.err_update_source_uninstalled),
                        technicalDetails = "Source package not installed: $sourcePkg",
                        messageRes = R.string.err_update_source_uninstalled
                    )
                    return@launch
                }
                val newVerCode = packageVersionCodeOf(srcInfo)
                val newVerName = srcInfo.versionName ?: "1.0"
                val cloneInstalledInfo = getInstalledPkgInfoOrNull(output.packageName)
                val cloneInstalledVer = cloneInstalledInfo?.let(::packageVersionCodeOf)
                if (cloneInstalledVer != null && cloneInstalledVer > newVerCode) {
                    _updateError.value = UiError(
                        userMessage = app.getString(R.string.err_update_clone_higher_fmt, cloneInstalledVer, newVerCode),
                        technicalDetails = "Installed clone versionCode $cloneInstalledVer > source $newVerCode",
                        messageRes = R.string.err_update_clone_higher_fmt
                    )
                    return@launch
                }

                val existingKey = keyManager.findExistingKeyForPackage(output.packageName)
                val expectedFp = snap?.signingKeyFingerprint.orEmpty()
                val keyMismatch = existingKey == null || (
                    expectedFp.isNotBlank() && !existingKey.sha256Fingerprint.equals(expectedFp, ignoreCase = true)
                    )
                if (keyMismatch && !allowReinstallOnKeyMismatch) {
                    _pendingKeyMismatch.value = PendingKeyMismatch.FromInstalled(output)
                    return@launch
                }

                val appInfo = srcInfo.applicationInfo ?: throw IllegalStateException(app.getString(R.string.err_update_source_uninstalled))
                val baseFile = File(appInfo.sourceDir)
                val splitPaths = appInfo.splitSourceDirs?.map { File(it) }?.filter { it.exists() }.orEmpty()
                val requiredBytes = (baseFile.length() + splitPaths.sumOf { it.length() }) * 2L
                val usableBytes = app.filesDir.usableSpace
                if (usableBytes in 1 until requiredBytes) {
                    _updateError.value = UiError(
                        userMessage = app.getString(R.string.err_update_storage_low),
                        technicalDetails = "Usable=$usableBytes required≈$requiredBytes",
                        messageRes = R.string.err_update_storage_low
                    )
                    return@launch
                }

                val (creds, token, splitSet, previewPath) = withContext(Dispatchers.IO) {
                    val keyCreds = if (existingKey != null && !keyMismatch) {
                        existingKey
                    } else {
                        keyManager.ensureKeyForPackage(output.packageName)
                    }
                    val vaultToken = WorkerKeyVault.store(keyCreds.privateKey to keyCreds.certificate)
                    val fastRes = packageAnalyzer.analyzeFast(baseFile, baseFile.absolutePath)
                    val sSet = if (splitPaths.isNotEmpty()) {
                        splitEngine.buildInstalledSplitSetInfo(
                            baseApk = baseFile,
                            splitApks = splitPaths,
                            packageName = sourcePkg,
                            versionCode = newVerCode,
                            appLabel = snap?.appLabel ?: output.appLabel,
                            versionName = newVerName,
                            baseAbis = fastRes.report.nativeAbis
                        )
                    } else null
                    extractAndStoreInstalledIcon(sourcePkg, baseFile, fastRes.iconRasterBytes)
                    Quadruple(keyCreds, vaultToken, sSet, _sourceIconPreviewPath.value.orEmpty())
                }

                val autoAbis = if (splitSet != null && splitSet.availableAbis.isNotEmpty()) {
                    CloneWizardEngine.autoSelectTargetAbis(
                        deviceAbis = Build.SUPPORTED_ABIS.toList(),
                        availableBundleAbis = splitSet.availableAbis
                    )
                } else emptySet()

                val customPath = snap?.persistentCustomIconPath?.takeIf { it.isNotBlank() && File(it).exists() }.orEmpty()
                val req = BuildWorkRequest(
                    jobType = if (splitSet != null && splitSet.totalSplitCount > 0) "CLONE_SPLIT" else "CLONE",
                    sourcePath = baseFile.absolutePath,
                    appLabel = snap?.appLabel ?: output.appLabel,
                    versionName = newVerName,
                    versionCode = newVerCode,
                    signingKeyAlias = creds.alias,
                    originalPackageId = sourcePkg,
                    newPackageId = output.packageName,
                    newLabel = snap?.appLabel ?: output.appLabel,
                    newVersionCode = newVerCode,
                    newVersionName = newVerName,
                    badgeColorHex = snap?.badgeColorHex,
                    tintIntensity = snap?.tintIntensity ?: 0.72f,
                    backgroundColorHex = snap?.backgroundColorHex,
                    iconLookMode = snap?.iconLookMode ?: com.example.apkforge.model.IconLookMode.SAFE_ZONE_BADGE.name,
                    iconShape = snap?.iconShape ?: com.example.apkforge.model.IconShape.ORIGINAL.name,
                    customIconPath = customPath,
                    sourceIconPreviewPath = previewPath,
                    removePermissions = emptyList(),
                    rewriteAuthorities = true,
                    enableV1Signing = true,
                    enableV2Signing = true,
                    enableV3Signing = true,
                    enable16KbAlignment = true,
                    splitBasePath = splitSet?.baseApk?.absolutePath.orEmpty(),
                    splitConfigPaths = splitSet?.configSplits?.map { it.absolutePath } ?: emptyList(),
                    splitFeaturePaths = splitSet?.featureSplits?.map { it.absolutePath } ?: emptyList(),
                    splitRelativePaths = splitSet?.splitRelativePaths ?: emptyMap(),
                    splitSelectedNames = splitSet?.let {
                        (it.configSplits + it.featureSplits).map { f -> f.name } +
                            it.lazyConfigSplitEntries + it.lazyFeatureSplitEntries
                    } ?: emptyList(),
                    splitTargetAbis = autoAbis.toList(),
                    splitArchiveType = splitSet?.archiveType?.name ?: ArchiveType.APKS.name,
                    lazyContainerPathOrUri = splitSet?.lazyContainerPathOrUri.orEmpty(),
                    lazyConfigSplitEntries = splitSet?.lazyConfigSplitEntries ?: emptyList(),
                    lazyFeatureSplitEntries = splitSet?.lazyFeatureSplitEntries ?: emptyList(),
                    lazySplitAbisByEntry = splitSet?.lazySplitAbisByEntry ?: emptyMap(),
                    keySessionToken = token,
                    sourceType = "INSTALLED",
                    sourceLastUpdateTime = srcInfo.lastUpdateTime,
                    persistentCustomIconPath = customPath,
                    isUpdateFlow = true
                )
                _pendingKeyMismatch.value = null
                enqueueBuildWork(req)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _updateError.value = t.toUiError(
                    fallbackMessage = app.getString(R.string.err_clone_prep_failed),
                    fallbackRes = R.string.err_clone_prep_failed
                )
            }
        }
    }

    /**
     * Update a FILE-source clone from a newly picked APK/bundle file, validating package match,
     * versionCode, disk space, and signing key before rebuilding with the stored options.
     */
    fun updateCloneFromFile(
        output: OutputFileEntity,
        uri: Uri,
        allowReinstallOnKeyMismatch: Boolean = false
    ) {
        if (_buildProgress.value.isBuilding) return
        val app = getApplication<Application>()
        _updateError.value = null
        viewModelScope.launch {
            try {
                val snap = withContext(Dispatchers.IO) {
                    db.cloneSnapshotDao().findByClonePackage(output.packageName)
                }
                val expectedSrcPkg = snap?.sourcePackage?.ifBlank { output.sourcePackage } ?: output.sourcePackage
                val resolvedName = ArchiveDetector.resolveDisplayName(app, uri, "update_source.apk")
                val cacheDir = File(app.cacheDir, "apks").apply { mkdirs() }
                val cancelToken = AtomicCancellationToken()

                val prepared = withContext(Dispatchers.IO) {
                    val opened = openSeekableSource(app, uri, resolvedName, cacheDir, cancelToken)
                    opened.use { src ->
                        val detection = ArchiveDetector.detect(src.countingChannel, resolvedName)
                        if (detection.isAndroidAppBundle || detection.archiveType == ArchiveType.UNKNOWN) {
                            throw IllegalArgumentException(detection.reason)
                        }
                        val splitSet = if (detection.archiveType == ArchiveType.APKS ||
                            detection.archiveType == ArchiveType.APKM ||
                            detection.archiveType == ArchiveType.XAPK ||
                            detection.archiveType == ArchiveType.ZIP
                        ) {
                            val workDir = File(cacheDir, "upd_splits_${System.currentTimeMillis()}").apply { mkdirs() }
                            val ref = opened.copiedTempFile?.absolutePath ?: uri.toString()
                            splitEngine.inspectSplitContainerInPlace(
                                containerChannel = src.countingChannel,
                                containerDisplayName = resolvedName,
                                containerSourceRef = ref,
                                workDir = workDir,
                                detectedType = detection.archiveType,
                                cancellationToken = cancelToken
                            )
                        } else null

                        val fastRes = if (splitSet != null) {
                            packageAnalyzer.analyzeFast(splitSet.baseApk, splitSet.baseApk.absolutePath, cancelToken)
                        } else {
                            packageAnalyzer.analyzeFast(
                                channel = src.countingChannel,
                                fileSizeBytes = src.sizeBytes,
                                displayName = resolvedName,
                                originalUriOrPath = opened.directLocalFile?.absolutePath ?: uri.toString(),
                                cancellationToken = cancelToken
                            )
                        }
                        val localFile = splitSet?.baseApk ?: opened.directLocalFile ?: resolveSourceApk(fastRes.report)
                        Triple(fastRes, splitSet, localFile)
                    }
                }

                val (fastRes, splitSet, localFile) = prepared
                if (expectedSrcPkg.isNotBlank() && !fastRes.report.packageName.equals(expectedSrcPkg, ignoreCase = true)) {
                    _updateError.value = UiError(
                        userMessage = app.getString(R.string.err_update_package_mismatch_fmt, fastRes.report.packageName, expectedSrcPkg),
                        technicalDetails = "Expected $expectedSrcPkg, got ${fastRes.report.packageName}",
                        messageRes = R.string.err_update_package_mismatch_fmt
                    )
                    return@launch
                }
                val cloneInstalledVer = getInstalledPkgInfoOrNull(output.packageName)?.let(::packageVersionCodeOf)
                if (cloneInstalledVer != null && cloneInstalledVer > fastRes.report.versionCode) {
                    _updateError.value = UiError(
                        userMessage = app.getString(R.string.err_update_clone_higher_fmt, cloneInstalledVer, fastRes.report.versionCode),
                        technicalDetails = "Installed clone versionCode $cloneInstalledVer > file ${fastRes.report.versionCode}",
                        messageRes = R.string.err_update_clone_higher_fmt
                    )
                    return@launch
                }

                val existingKey = keyManager.findExistingKeyForPackage(output.packageName)
                val expectedFp = snap?.signingKeyFingerprint.orEmpty()
                val keyMismatch = existingKey == null || (
                    expectedFp.isNotBlank() && !existingKey.sha256Fingerprint.equals(expectedFp, ignoreCase = true)
                    )
                if (keyMismatch && !allowReinstallOnKeyMismatch) {
                    _pendingKeyMismatch.value = PendingKeyMismatch.FromFile(output, uri)
                    return@launch
                }

                val requiredBytes = localFile.length() * 2L
                val usableBytes = app.filesDir.usableSpace
                if (usableBytes in 1 until requiredBytes) {
                    _updateError.value = UiError(
                        userMessage = app.getString(R.string.err_update_storage_low),
                        technicalDetails = "Usable=$usableBytes required≈$requiredBytes",
                        messageRes = R.string.err_update_storage_low
                    )
                    return@launch
                }

                val (creds, token) = withContext(Dispatchers.IO) {
                    val keyCreds = if (existingKey != null && !keyMismatch) {
                        existingKey
                    } else {
                        keyManager.ensureKeyForPackage(output.packageName)
                    }
                    extractAndStoreSourceIcon(localFile, fastRes.iconRasterBytes)
                    keyCreds to WorkerKeyVault.store(keyCreds.privateKey to keyCreds.certificate)
                }

                val autoAbis = if (splitSet != null && splitSet.availableAbis.isNotEmpty()) {
                    CloneWizardEngine.autoSelectTargetAbis(
                        deviceAbis = Build.SUPPORTED_ABIS.toList(),
                        availableBundleAbis = splitSet.availableAbis
                    )
                } else emptySet()

                val customPath = snap?.persistentCustomIconPath?.takeIf { it.isNotBlank() && File(it).exists() }.orEmpty()
                val req = BuildWorkRequest(
                    jobType = if (splitSet != null && splitSet.totalSplitCount > 0) "CLONE_SPLIT" else "CLONE",
                    sourcePath = localFile.absolutePath,
                    appLabel = snap?.appLabel ?: output.appLabel,
                    versionName = fastRes.report.versionName,
                    versionCode = fastRes.report.versionCode,
                    signingKeyAlias = creds.alias,
                    originalPackageId = fastRes.report.packageName,
                    newPackageId = output.packageName,
                    newLabel = snap?.appLabel ?: output.appLabel,
                    newVersionCode = fastRes.report.versionCode,
                    newVersionName = fastRes.report.versionName,
                    badgeColorHex = snap?.badgeColorHex,
                    tintIntensity = snap?.tintIntensity ?: 0.72f,
                    backgroundColorHex = snap?.backgroundColorHex,
                    iconLookMode = snap?.iconLookMode ?: com.example.apkforge.model.IconLookMode.SAFE_ZONE_BADGE.name,
                    iconShape = snap?.iconShape ?: com.example.apkforge.model.IconShape.ORIGINAL.name,
                    customIconPath = customPath,
                    sourceIconPreviewPath = _sourceIconPreviewPath.value.orEmpty(),
                    removePermissions = emptyList(),
                    rewriteAuthorities = true,
                    enableV1Signing = true,
                    enableV2Signing = true,
                    enableV3Signing = true,
                    enable16KbAlignment = true,
                    splitBasePath = splitSet?.baseApk?.absolutePath.orEmpty(),
                    splitConfigPaths = splitSet?.configSplits?.map { it.absolutePath } ?: emptyList(),
                    splitFeaturePaths = splitSet?.featureSplits?.map { it.absolutePath } ?: emptyList(),
                    splitRelativePaths = splitSet?.splitRelativePaths ?: emptyMap(),
                    splitSelectedNames = splitSet?.let {
                        (it.configSplits + it.featureSplits).map { f -> f.name } +
                            it.lazyConfigSplitEntries + it.lazyFeatureSplitEntries
                    } ?: emptyList(),
                    splitTargetAbis = autoAbis.toList(),
                    splitArchiveType = splitSet?.archiveType?.name ?: ArchiveType.APKS.name,
                    lazyContainerPathOrUri = splitSet?.lazyContainerPathOrUri.orEmpty(),
                    lazyConfigSplitEntries = splitSet?.lazyConfigSplitEntries ?: emptyList(),
                    lazyFeatureSplitEntries = splitSet?.lazyFeatureSplitEntries ?: emptyList(),
                    lazySplitAbisByEntry = splitSet?.lazySplitAbisByEntry ?: emptyMap(),
                    keySessionToken = token,
                    sourceType = "FILE",
                    sourceLastUpdateTime = 0L,
                    persistentCustomIconPath = customPath,
                    isUpdateFlow = true
                )
                _pendingKeyMismatch.value = null
                enqueueBuildWork(req)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _updateError.value = t.toUiError(
                    fallbackMessage = app.getString(R.string.err_analyze_failed),
                    fallbackRes = R.string.err_analyze_failed
                )
            }
        }
    }

    private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    /**
     * Quick re-clone from an existing clone card in My Clones:
     * reuses the same source and icon style, assigns a new non-colliding package ID & label,
     * and generates a dedicated signing key for the new clone.
     */
    fun cloneAgainFromOutput(
        output: OutputFileEntity,
        newPackageId: String,
        newLabel: String,
        fileUri: Uri? = null
    ) {
        if (_buildProgress.value.isBuilding) return
        val app = getApplication<Application>()
        _updateError.value = null
        viewModelScope.launch {
            try {
                val snap = withContext(Dispatchers.IO) {
                    db.cloneSnapshotDao().findByClonePackage(output.packageName)
                }
                val sourcePkg = snap?.sourcePackage?.ifBlank { output.sourcePackage } ?: output.sourcePackage
                val customPath = snap?.persistentCustomIconPath?.takeIf { it.isNotBlank() && File(it).exists() }.orEmpty()
                val newPersistentCustom = if (customPath.isNotBlank()) {
                    withContext(Dispatchers.IO) { copyToPersistentCloneIcon(customPath, newPackageId) }
                } else ""

                if (fileUri != null) {
                    val resolvedName = ArchiveDetector.resolveDisplayName(app, fileUri, "reclone_source.apk")
                    val cacheDir = File(app.cacheDir, "apks").apply { mkdirs() }
                    val cancelToken = AtomicCancellationToken()
                    val prepared = withContext(Dispatchers.IO) {
                        val opened = openSeekableSource(app, fileUri, resolvedName, cacheDir, cancelToken)
                        opened.use { src ->
                            val detection = ArchiveDetector.detect(src.countingChannel, resolvedName)
                            if (detection.isAndroidAppBundle || detection.archiveType == ArchiveType.UNKNOWN) {
                                throw IllegalArgumentException(detection.reason)
                            }
                            val splitSet = if (detection.archiveType == ArchiveType.APKS ||
                                detection.archiveType == ArchiveType.APKM ||
                                detection.archiveType == ArchiveType.XAPK ||
                                detection.archiveType == ArchiveType.ZIP
                            ) {
                                val workDir = File(cacheDir, "reclone_splits_${System.currentTimeMillis()}").apply { mkdirs() }
                                val ref = opened.copiedTempFile?.absolutePath ?: fileUri.toString()
                                splitEngine.inspectSplitContainerInPlace(
                                    containerChannel = src.countingChannel,
                                    containerDisplayName = resolvedName,
                                    containerSourceRef = ref,
                                    workDir = workDir,
                                    detectedType = detection.archiveType,
                                    cancellationToken = cancelToken
                                )
                            } else null
                            val fastRes = if (splitSet != null) {
                                packageAnalyzer.analyzeFast(splitSet.baseApk, splitSet.baseApk.absolutePath, cancelToken)
                            } else {
                                packageAnalyzer.analyzeFast(
                                    channel = src.countingChannel,
                                    fileSizeBytes = src.sizeBytes,
                                    displayName = resolvedName,
                                    originalUriOrPath = opened.directLocalFile?.absolutePath ?: fileUri.toString(),
                                    cancellationToken = cancelToken
                                )
                            }
                            val localFile = splitSet?.baseApk ?: opened.directLocalFile ?: resolveSourceApk(fastRes.report)
                            Triple(fastRes, splitSet, localFile)
                        }
                    }
                    val (fastRes, splitSet, localFile) = prepared
                    val (creds, token) = withContext(Dispatchers.IO) {
                        val keyCreds = keyManager.ensureKeyForPackage(newPackageId)
                        extractAndStoreSourceIcon(localFile, fastRes.iconRasterBytes)
                        keyCreds to WorkerKeyVault.store(keyCreds.privateKey to keyCreds.certificate)
                    }
                    val autoAbis = if (splitSet != null && splitSet.availableAbis.isNotEmpty()) {
                        CloneWizardEngine.autoSelectTargetAbis(Build.SUPPORTED_ABIS.toList(), splitSet.availableAbis)
                    } else emptySet()
                    val req = BuildWorkRequest(
                        jobType = if (splitSet != null && splitSet.totalSplitCount > 0) "CLONE_SPLIT" else "CLONE",
                        sourcePath = localFile.absolutePath,
                        appLabel = fastRes.report.appLabel,
                        versionName = fastRes.report.versionName,
                        versionCode = fastRes.report.versionCode,
                        signingKeyAlias = creds.alias,
                        originalPackageId = fastRes.report.packageName,
                        newPackageId = newPackageId,
                        newLabel = newLabel,
                        newVersionCode = fastRes.report.versionCode,
                        newVersionName = fastRes.report.versionName,
                        badgeColorHex = snap?.badgeColorHex ?: output.accentColorHex,
                        tintIntensity = snap?.tintIntensity ?: 0.72f,
                        backgroundColorHex = snap?.backgroundColorHex,
                        iconLookMode = snap?.iconLookMode ?: com.example.apkforge.model.IconLookMode.SAFE_ZONE_BADGE.name,
                        iconShape = snap?.iconShape ?: com.example.apkforge.model.IconShape.ORIGINAL.name,
                        customIconPath = newPersistentCustom,
                        sourceIconPreviewPath = _sourceIconPreviewPath.value.orEmpty(),
                        splitBasePath = splitSet?.baseApk?.absolutePath.orEmpty(),
                        splitConfigPaths = splitSet?.configSplits?.map { it.absolutePath } ?: emptyList(),
                        splitFeaturePaths = splitSet?.featureSplits?.map { it.absolutePath } ?: emptyList(),
                        splitRelativePaths = splitSet?.splitRelativePaths ?: emptyMap(),
                        splitSelectedNames = splitSet?.let {
                            (it.configSplits + it.featureSplits).map { f -> f.name } +
                                it.lazyConfigSplitEntries + it.lazyFeatureSplitEntries
                        } ?: emptyList(),
                        splitTargetAbis = autoAbis.toList(),
                        splitArchiveType = splitSet?.archiveType?.name ?: ArchiveType.APKS.name,
                        lazyContainerPathOrUri = splitSet?.lazyContainerPathOrUri.orEmpty(),
                        lazyConfigSplitEntries = splitSet?.lazyConfigSplitEntries ?: emptyList(),
                        lazyFeatureSplitEntries = splitSet?.lazyFeatureSplitEntries ?: emptyList(),
                        lazySplitAbisByEntry = splitSet?.lazySplitAbisByEntry ?: emptyMap(),
                        keySessionToken = token,
                        sourceType = "FILE",
                        sourceLastUpdateTime = 0L,
                        persistentCustomIconPath = newPersistentCustom,
                        isUpdateFlow = false
                    )
                    enqueueBuildWork(req)
                } else {
                    val srcInfo = getInstalledPkgInfoOrNull(sourcePkg)
                    if (srcInfo == null) {
                        _updateError.value = UiError(
                            userMessage = app.getString(R.string.err_update_source_uninstalled),
                            technicalDetails = "Source package not installed: $sourcePkg",
                            messageRes = R.string.err_update_source_uninstalled
                        )
                        return@launch
                    }
                    val appInfo = srcInfo.applicationInfo ?: throw IllegalStateException(app.getString(R.string.err_update_source_uninstalled))
                    val baseFile = File(appInfo.sourceDir)
                    val splitPaths = appInfo.splitSourceDirs?.map { File(it) }?.filter { it.exists() }.orEmpty()
                    val verCode = packageVersionCodeOf(srcInfo)
                    val verName = srcInfo.versionName ?: "1.0"
                    val (creds, token, splitSet, previewPath) = withContext(Dispatchers.IO) {
                        val keyCreds = keyManager.ensureKeyForPackage(newPackageId)
                        val vaultToken = WorkerKeyVault.store(keyCreds.privateKey to keyCreds.certificate)
                        val fastRes = packageAnalyzer.analyzeFast(baseFile, baseFile.absolutePath)
                        val sSet = if (splitPaths.isNotEmpty()) {
                            splitEngine.buildInstalledSplitSetInfo(
                                baseApk = baseFile,
                                splitApks = splitPaths,
                                packageName = sourcePkg,
                                versionCode = verCode,
                                appLabel = newLabel,
                                versionName = verName,
                                baseAbis = fastRes.report.nativeAbis
                            )
                        } else null
                        extractAndStoreInstalledIcon(sourcePkg, baseFile, fastRes.iconRasterBytes)
                        Quadruple(keyCreds, vaultToken, sSet, _sourceIconPreviewPath.value.orEmpty())
                    }
                    val autoAbis = if (splitSet != null && splitSet.availableAbis.isNotEmpty()) {
                        CloneWizardEngine.autoSelectTargetAbis(Build.SUPPORTED_ABIS.toList(), splitSet.availableAbis)
                    } else emptySet()
                    val req = BuildWorkRequest(
                        jobType = if (splitSet != null && splitSet.totalSplitCount > 0) "CLONE_SPLIT" else "CLONE",
                        sourcePath = baseFile.absolutePath,
                        appLabel = newLabel,
                        versionName = verName,
                        versionCode = verCode,
                        signingKeyAlias = creds.alias,
                        originalPackageId = sourcePkg,
                        newPackageId = newPackageId,
                        newLabel = newLabel,
                        newVersionCode = verCode,
                        newVersionName = verName,
                        badgeColorHex = snap?.badgeColorHex ?: output.accentColorHex,
                        tintIntensity = snap?.tintIntensity ?: 0.72f,
                        backgroundColorHex = snap?.backgroundColorHex,
                        iconLookMode = snap?.iconLookMode ?: com.example.apkforge.model.IconLookMode.SAFE_ZONE_BADGE.name,
                        iconShape = snap?.iconShape ?: com.example.apkforge.model.IconShape.ORIGINAL.name,
                        customIconPath = newPersistentCustom,
                        sourceIconPreviewPath = previewPath,
                        splitBasePath = splitSet?.baseApk?.absolutePath.orEmpty(),
                        splitConfigPaths = splitSet?.configSplits?.map { it.absolutePath } ?: emptyList(),
                        splitFeaturePaths = splitSet?.featureSplits?.map { it.absolutePath } ?: emptyList(),
                        splitRelativePaths = splitSet?.splitRelativePaths ?: emptyMap(),
                        splitSelectedNames = splitSet?.let {
                            (it.configSplits + it.featureSplits).map { f -> f.name } +
                                it.lazyConfigSplitEntries + it.lazyFeatureSplitEntries
                        } ?: emptyList(),
                        splitTargetAbis = autoAbis.toList(),
                        splitArchiveType = splitSet?.archiveType?.name ?: ArchiveType.APKS.name,
                        lazyContainerPathOrUri = splitSet?.lazyContainerPathOrUri.orEmpty(),
                        lazyConfigSplitEntries = splitSet?.lazyConfigSplitEntries ?: emptyList(),
                        lazyFeatureSplitEntries = splitSet?.lazyFeatureSplitEntries ?: emptyList(),
                        lazySplitAbisByEntry = splitSet?.lazySplitAbisByEntry ?: emptyMap(),
                        keySessionToken = token,
                        sourceType = "INSTALLED",
                        sourceLastUpdateTime = srcInfo.lastUpdateTime,
                        persistentCustomIconPath = newPersistentCustom,
                        isUpdateFlow = false
                    )
                    enqueueBuildWork(req)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _updateError.value = t.toUiError(
                    fallbackMessage = app.getString(R.string.err_clone_prep_failed),
                    fallbackRes = R.string.err_clone_prep_failed
                )
            }
        }
    }

    fun deleteOutput(output: OutputFileEntity) {
        viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
            runCatching {
                File(output.filePath).delete()
                db.outputFileDao().deleteOutput(output.id)
                db.cloneSnapshotDao().deleteByClonePackage(output.packageName)
                // Only remove the isolated signing key if the clone is NOT currently installed,
                // so users never lose the ability to update an installed clone.
                if (!isPackageInstalledOnDevice(output.packageName)) {
                    keyManager.deleteKeyForPackage(output.packageName)
                }
            }
            refreshUpdateStatuses()
        }
    }

    fun clearTempWorkspace() {
        viewModelScope.launch(Dispatchers.IO + ioExceptionHandler) {
            val app = getApplication<Application>()
            val dirs = listOf(
                File(app.cacheDir, "jobs"),
                File(app.cacheDir, "apks"),
                File(app.cacheDir, "custom_icons"),
                File(app.cacheDir, "icon_previews"),
                File(app.filesDir, "workspace")
            )
            val beforeBytes = dirs.sumOf { directorySize(it) }
            WorkspaceManager.clearAllTempCaches(app)
            _cacheCleanBytes.value = beforeBytes
        }
    }

    private fun directorySize(dir: File): Long = ApkSourceStreamHelper.directorySize(dir)

    companion object {
        private const val KEY_PENDING_EXPORT_PATH = "pending_export_path"
        private const val KEY_PENDING_INSTALL_PATH = "pending_install_path"
        private const val KEY_PENDING_INSTALL_PKG = "pending_install_pkg"
    }
}
