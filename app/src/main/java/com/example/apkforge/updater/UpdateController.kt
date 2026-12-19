package com.example.apkforge.updater

import android.content.Context
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.BuildConfig
import com.example.apkforge.data.prefs.UserPreferencesRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

data class AppUpdateUiState(
    val isChecking: Boolean = false,
    val availableRelease: GitHubReleaseInfo? = null,
    val isDownloading: Boolean = false,
    val downloadFraction: Float = 0f,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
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
        _state.value = _state.value.copy(isChecking = false, availableRelease = release, errorMessage = null)
    }

    fun clearAvailable(message: String? = null) {
        _state.value = _state.value.copy(isChecking = false, availableRelease = null, statusMessage = message, errorMessage = null)
    }

    fun setCheckMessage(message: String) {
        _state.value = _state.value.copy(isChecking = false, statusMessage = message, errorMessage = null)
    }

    fun setCheckError(message: String) {
        _state.value = _state.value.copy(isChecking = false, errorMessage = message)
    }

    fun setDownloading() {
        _state.value = _state.value.copy(isDownloading = true, errorMessage = null, downloadedApkFile = null, downloadFraction = 0f)
    }

    fun setDownloadProgress(fraction: Float, done: Long, total: Long) {
        _state.value = _state.value.copy(
            isDownloading = true,
            downloadFraction = fraction,
            downloadedBytes = done,
            totalBytes = total
        )
    }

    fun setDownloadedFile(file: File) {
        _state.value = _state.value.copy(
            isDownloading = false,
            downloadFraction = 1f,
            downloadedApkFile = file,
            errorMessage = null
        )
    }

    fun setDownloadError(message: String) {
        _state.value = _state.value.copy(isDownloading = false, errorMessage = message)
    }

    fun cancelDownload() {
        _state.value = _state.value.copy(isDownloading = false, downloadFraction = 0f)
    }
}

object UpdateActions {
    suspend fun checkNow(context: Context, prefsRepo: UserPreferencesRepository) = withContext(Dispatchers.IO) {
        UpdateStateBus.setChecking(true)
        try {
            val prefs = prefsRepo.getSnapshot()
            val client = GitHubUpdaterClient(
                appVersionName = BuildConfig.VERSION_NAME,
                repoOwner = BuildConfig.UPDATE_REPO_OWNER,
                repoName = BuildConfig.UPDATE_REPO_NAME
            )
            when (val res = client.checkLatestRelease(prefs.updateEtag.ifBlank { null })) {
                is UpdateCheckResult.UpdateAvailable -> {
                    prefsRepo.recordUpdateCheck(System.currentTimeMillis(), res.etag)
                    UpdateStateBus.setAvailable(res.release)
                }
                is UpdateCheckResult.UpToDate -> {
                    prefsRepo.recordUpdateCheck(System.currentTimeMillis(), res.etag)
                    UpdateStateBus.clearAvailable("You are on the latest version (v${BuildConfig.VERSION_NAME}).")
                }
                is UpdateCheckResult.NotModified -> {
                    prefsRepo.recordUpdateCheck(System.currentTimeMillis(), res.etag)
                    UpdateStateBus.setCheckMessage("Already up to date (v${BuildConfig.VERSION_NAME}).")
                }
                is UpdateCheckResult.RateLimited -> {
                    UpdateStateBus.setCheckError(res.message)
                }
                is UpdateCheckResult.Error -> {
                    UpdateStateBus.setCheckError(res.message)
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            UpdateStateBus.setCheckError(t.message ?: "Update check failed.")
        }
    }

    fun startDownload(context: Context, release: GitHubReleaseInfo) {
        UpdateStateBus.setDownloading()
        val req = OneTimeWorkRequestBuilder<UpdateDownloadWorker>()
            .setInputData(
                workDataOf(
                    UpdateDownloadWorker.KEY_VERSION to release.versionName,
                    UpdateDownloadWorker.KEY_ASSET_NAME to release.apkAssetName,
                    UpdateDownloadWorker.KEY_DOWNLOAD_URL to release.apkDownloadUrl,
                    UpdateDownloadWorker.KEY_SIZE_BYTES to release.apkSizeBytes,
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

    fun cancelDownload(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(UpdateDownloadWorker.UNIQUE_DOWNLOAD_NAME)
        UpdateStateBus.cancelDownload()
    }
}
