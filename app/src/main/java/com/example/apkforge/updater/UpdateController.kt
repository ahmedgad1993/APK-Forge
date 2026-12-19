package com.example.apkforge.updater

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.BuildConfig
import com.example.R
import com.example.apkforge.data.prefs.UserPreferencesRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.TimeUnit

data class AppUpdateUiState(
    val isChecking: Boolean = false,
    val availableRelease: GitHubReleaseInfo? = null,
    val isDownloading: Boolean = false,
    val isPaused: Boolean = false,
    val isVerifying: Boolean = false,
    val downloadFraction: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val speedBytesPerSec: Long = 0L,
    val etaSeconds: Long = -1L,
    val downloadedApkFile: File? = null,
    val statusMessage: String? = null,
    val errorMessage: String? = null
)

object UpdateStateBus {
    private val _state = MutableStateFlow(AppUpdateUiState())
    val state: StateFlow<AppUpdateUiState> = _state.asStateFlow()

    fun setChecking(checking: Boolean) {
        _state.value = _state.value.copy(isChecking = checking, errorMessage = null, statusMessage = null)
    }

    fun setAvailable(release: GitHubReleaseInfo) {
        val currentFile = _state.value.downloadedApkFile
        val keepFile = currentFile?.takeIf {
            it.exists() && it.name.contains(release.versionName.replace(Regex("[^a-zA-Z0-9._-]"), "_"))
        }
        _state.value = _state.value.copy(
            isChecking = false,
            availableRelease = release,
            downloadedApkFile = keepFile,
            errorMessage = null
        )
    }

    fun clearAvailable(message: String? = null) {
        _state.value = _state.value.copy(
            isChecking = false,
            availableRelease = null,
            downloadedApkFile = null,
            isDownloading = false,
            isPaused = false,
            isVerifying = false,
            statusMessage = message,
            errorMessage = null
        )
    }

    fun setCheckMessage(message: String) {
        _state.value = _state.value.copy(isChecking = false, statusMessage = message, errorMessage = null)
    }

    fun setCheckError(message: String) {
        _state.value = _state.value.copy(isChecking = false, errorMessage = message)
    }

    fun setDownloading() {
        _state.value = _state.value.copy(
            isDownloading = true,
            isPaused = false,
            isVerifying = false,
            errorMessage = null,
            downloadedApkFile = null
        )
    }

    fun setDownloadProgress(
        fraction: Float,
        done: Long,
        total: Long,
        speedBps: Long = 0L,
        etaSec: Long = -1L
    ) {
        _state.value = _state.value.copy(
            isDownloading = true,
            isPaused = false,
            isVerifying = false,
            downloadFraction = fraction,
            downloadedBytes = done,
            totalBytes = total,
            speedBytesPerSec = speedBps,
            etaSeconds = etaSec
        )
    }

    fun setVerifying() {
        _state.value = _state.value.copy(
            isDownloading = false,
            isPaused = false,
            isVerifying = true,
            downloadFraction = 1f
        )
    }

    fun setPaused() {
        _state.value = _state.value.copy(isDownloading = false, isPaused = true, isVerifying = false, speedBytesPerSec = 0L, etaSeconds = -1L)
    }

    fun setDownloadedFile(file: File) {
        _state.value = _state.value.copy(
            isDownloading = false,
            isPaused = false,
            isVerifying = false,
            downloadFraction = 1f,
            downloadedApkFile = file,
            errorMessage = null
        )
    }

    fun setDownloadError(message: String) {
        _state.value = _state.value.copy(isDownloading = false, isPaused = false, isVerifying = false, errorMessage = message)
    }

    fun cancelDownload() {
        _state.value = _state.value.copy(
            isDownloading = false,
            isPaused = false,
            isVerifying = false,
            downloadFraction = 0f,
            downloadedBytes = 0L,
            speedBytesPerSec = 0L,
            etaSeconds = -1L
        )
    }

    internal fun resetForTests() {
        _state.value = AppUpdateUiState()
    }
}

object UpdateActions {
    private const val APP_OPEN_CHECK_MIN_INTERVAL_MS = 30L * 60L * 1000L
    private val json = Json { ignoreUnknownKeys = true }

    fun reevaluateCachedRelease(cachedJson: String): GitHubReleaseInfo? {
        if (cachedJson.isBlank()) return null
        val release = runCatching { json.decodeFromString<GitHubReleaseInfo>(cachedJson) }.getOrNull() ?: return null
        return if (GitHubUpdaterClient.compareSemVer(release.versionName, BuildConfig.VERSION_NAME) > 0) {
            release
        } else {
            null
        }
    }

    /**
     * Hydrates UpdateStateBus from persisted DataStore and reconciles after a successful self-update.
     */
    suspend fun reconcileAfterAppUpdate(context: Context, prefsRepo: UserPreferencesRepository) = withContext(Dispatchers.IO) {
        val prefs = prefsRepo.getSnapshot()
        val currentCode = BuildConfig.VERSION_CODE.toLong()
        if (prefs.lastInstalledVersionCode in 1 until currentCode) {
            GitHubUpdaterClient.cleanupStaleUpdates(File(context.cacheDir, "updates"))
            prefsRepo.clearAvailableUpdate(etag = null, timestampMs = prefs.lastUpdateCheckMs)
            prefsRepo.setLastInstalledVersionCode(currentCode)
            UpdateStateBus.clearAvailable(context.getString(R.string.updater_updated_success_fmt, BuildConfig.VERSION_NAME))
            return@withContext
        }
        if (prefs.lastInstalledVersionCode == 0L) {
            prefsRepo.setLastInstalledVersionCode(currentCode)
        }
        // Hydrate cached release + verified APK if they survived process death
        val cached = reevaluateCachedRelease(prefs.cachedAvailableUpdateJson)
        if (cached != null) {
            UpdateStateBus.setAvailable(cached)
            val savedPath = prefs.downloadedUpdateApkPath
            if (savedPath.isNotBlank() && prefs.downloadedUpdateVersion == cached.versionName) {
                val apk = File(savedPath)
                if (apk.exists() && apk.length() > 0L) {
                    UpdateStateBus.setDownloadedFile(apk)
                } else {
                    prefsRepo.clearDownloadedUpdate()
                }
            }
        }
    }

    suspend fun checkOnAppOpenIfNeeded(context: Context, prefsRepo: UserPreferencesRepository) {
        val prefs = prefsRepo.getSnapshot()
        if (!prefs.autoCheckUpdates) return
        if (!isNetworkConnected(context)) return
        val age = System.currentTimeMillis() - prefs.lastUpdateCheckMs
        if (prefs.lastUpdateCheckMs > 0L && age < APP_OPEN_CHECK_MIN_INTERVAL_MS) return
        checkNow(context, prefsRepo)
    }

    suspend fun checkNow(context: Context, prefsRepo: UserPreferencesRepository) = withContext(Dispatchers.IO) {
        UpdateStateBus.setChecking(true)
        try {
            val prefs = prefsRepo.getSnapshot()
            val client = GitHubUpdaterClient(
                appVersionName = BuildConfig.VERSION_NAME,
                repoOwner = BuildConfig.UPDATE_REPO_OWNER,
                repoName = BuildConfig.UPDATE_REPO_NAME,
                includePrereleases = prefs.includePrereleases
            )
            when (val res = client.checkLatestRelease(prefs.updateEtag.ifBlank { null })) {
                is UpdateCheckResult.UpdateAvailable -> {
                    prefsRepo.saveAvailableUpdateJson(json.encodeToString(res.release), res.etag, System.currentTimeMillis())
                    UpdateStateBus.setAvailable(res.release)
                }
                is UpdateCheckResult.UpToDate -> {
                    prefsRepo.clearAvailableUpdate(res.etag, System.currentTimeMillis())
                    UpdateStateBus.clearAvailable(context.getString(R.string.updater_up_to_date_fmt, BuildConfig.VERSION_NAME))
                }
                is UpdateCheckResult.NoReleasesYet -> {
                    prefsRepo.clearAvailableUpdate(res.etag, System.currentTimeMillis())
                    UpdateStateBus.clearAvailable(context.getString(R.string.updater_no_releases_yet))
                }
                is UpdateCheckResult.NotModified -> {
                    prefsRepo.recordUpdateCheck(System.currentTimeMillis(), res.etag)
                    val cached = reevaluateCachedRelease(prefs.cachedAvailableUpdateJson)
                    if (cached != null) {
                        UpdateStateBus.setAvailable(cached)
                        UpdateStateBus.setCheckMessage(context.getString(R.string.updater_card_title_fmt, cached.versionName))
                    } else {
                        UpdateStateBus.clearAvailable(context.getString(R.string.updater_up_to_date_fmt, BuildConfig.VERSION_NAME))
                    }
                }
                is UpdateCheckResult.RateLimited -> {
                    UpdateStateBus.setCheckError(context.getString(R.string.updater_err_rate_limited_fmt, res.retryAfterSeconds))
                }
                is UpdateCheckResult.Error -> {
                    UpdateStateBus.setCheckError(context.getString(R.string.updater_err_check_failed_fmt, res.message))
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            UpdateStateBus.setCheckError(
                t.message?.takeIf { it.isNotBlank() }
                    ?: context.getString(R.string.updater_err_check_failed_generic)
            )
        }
    }

    fun startDownload(context: Context, release: GitHubReleaseInfo, wifiOnly: Boolean = false) {
        if (!WorkManager.isInitialized()) return
        UpdateStateBus.setDownloading()
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED)
            .build()
        val req = OneTimeWorkRequestBuilder<UpdateDownloadWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .setInputData(
                workDataOf(
                    UpdateDownloadWorker.KEY_VERSION to release.versionName,
                    UpdateDownloadWorker.KEY_ASSET_NAME to release.apkAssetName,
                    UpdateDownloadWorker.KEY_DOWNLOAD_URL to release.apkDownloadUrl,
                    UpdateDownloadWorker.KEY_SIZE_BYTES to release.apkSizeBytes,
                    UpdateDownloadWorker.KEY_ASSET_ID to release.assetId,
                    UpdateDownloadWorker.KEY_ETAG to (release.etag ?: ""),
                    UpdateDownloadWorker.KEY_EXPECTED_SHA256 to (release.expectedSha256Hex ?: ""),
                    UpdateDownloadWorker.KEY_SHA_ASSET_URL to (release.sha256AssetUrl ?: "")
                )
            )
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            UpdateDownloadWorker.UNIQUE_DOWNLOAD_NAME,
            ExistingWorkPolicy.REPLACE,
            req
        )
    }

    fun pauseDownload(context: Context) {
        if (WorkManager.isInitialized()) {
            WorkManager.getInstance(context).cancelUniqueWork(UpdateDownloadWorker.UNIQUE_DOWNLOAD_NAME)
        }
        UpdateStateBus.setPaused()
    }

    fun cancelDownload(context: Context, release: GitHubReleaseInfo? = null) {
        if (WorkManager.isInitialized()) {
            WorkManager.getInstance(context).cancelUniqueWork(UpdateDownloadWorker.UNIQUE_DOWNLOAD_NAME)
        }
        if (release != null) {
            val updatesDir = File(context.cacheDir, "updates")
            val name = GitHubUpdaterClient.buildVersionedAssetFileName(release)
            runCatching { File(updatesDir, "$name.part").delete() }
            runCatching { File(updatesDir, name).delete() }
        }
        UpdateStateBus.cancelDownload()
    }

    private fun isNetworkConnected(context: Context): Boolean {
        return runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(false)
    }
}
