package com.example.apkforge.updater

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.BuildConfig
import com.example.apkforge.data.prefs.UserPreferencesRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

class UpdateCheckWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val prefsRepo = UserPreferencesRepository(applicationContext)
            val prefs = prefsRepo.getSnapshot()
            if (!prefs.autoCheckUpdates) return@withContext Result.success()

            val client = GitHubUpdaterClient(
                appVersionName = BuildConfig.VERSION_NAME,
                repoOwner = BuildConfig.UPDATE_REPO_OWNER,
                repoName = BuildConfig.UPDATE_REPO_NAME
            )
            when (val res = client.checkLatestRelease(prefs.updateEtag.ifBlank { null })) {
                is UpdateCheckResult.UpdateAvailable -> {
                    prefsRepo.recordUpdateCheck(System.currentTimeMillis(), res.etag)
                    UpdateStateBus.setAvailable(res.release)
                    Result.success(workDataOf(KEY_AVAILABLE_VERSION to res.release.versionName))
                }
                is UpdateCheckResult.UpToDate -> {
                    prefsRepo.recordUpdateCheck(System.currentTimeMillis(), res.etag)
                    UpdateStateBus.clearAvailable()
                    Result.success()
                }
                is UpdateCheckResult.NotModified -> {
                    prefsRepo.recordUpdateCheck(System.currentTimeMillis(), res.etag)
                    Result.success()
                }
                is UpdateCheckResult.RateLimited -> {
                    Result.retry()
                }
                is UpdateCheckResult.Error -> {
                    Result.failure(workDataOf(KEY_ERROR to res.message))
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(workDataOf(KEY_ERROR to (t.message ?: "Update check failed")))
        }
    }

    companion object {
        const val PERIODIC_WORK_NAME = "apkforge_periodic_update_check"
        const val KEY_AVAILABLE_VERSION = "available_version"
        const val KEY_ERROR = "error"

        fun schedulePeriodic(context: Context, enabled: Boolean) {
            if (!WorkManager.isInitialized()) return
            val wm = WorkManager.getInstance(context)
            if (!enabled) {
                wm.cancelUniqueWork(PERIODIC_WORK_NAME)
                return
            }
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val req = PeriodicWorkRequestBuilder<UpdateCheckWorker>(6, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            wm.enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                req
            )
        }
    }
}

class UpdateDownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val version = inputData.getString(KEY_VERSION).orEmpty()
            val assetName = inputData.getString(KEY_ASSET_NAME).orEmpty().ifBlank { "apkforge-$version.apk" }
            val downloadUrl = inputData.getString(KEY_DOWNLOAD_URL).orEmpty()
            val sizeBytes = inputData.getLong(KEY_SIZE_BYTES, 0L)
            val expectedSha = inputData.getString(KEY_EXPECTED_SHA256)?.takeIf { it.isNotBlank() }
            val shaUrl = inputData.getString(KEY_SHA_ASSET_URL)?.takeIf { it.isNotBlank() }
            if (downloadUrl.isBlank()) return@withContext Result.failure(workDataOf(KEY_ERROR to "Missing download URL"))

            val client = GitHubUpdaterClient(
                appVersionName = BuildConfig.VERSION_NAME,
                repoOwner = BuildConfig.UPDATE_REPO_OWNER,
                repoName = BuildConfig.UPDATE_REPO_NAME
            )
            val updatesDir = File(applicationContext.cacheDir, "updates").apply { mkdirs() }
            val safeName = File(assetName).name.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val destFile = File(updatesDir, safeName)
            val release = GitHubReleaseInfo(
                tagName = "v$version",
                versionName = version,
                changelogShort = "",
                htmlUrl = "",
                apkAssetName = safeName,
                apkDownloadUrl = downloadUrl,
                apkSizeBytes = sizeBytes,
                expectedSha256Hex = expectedSha,
                sha256AssetUrl = shaUrl
            )
            val dl = client.downloadReleaseApk(
                release = release,
                destFile = destFile,
                isCancelled = { isStopped },
                onProgress = { done, total ->
                    val frac = if (total > 0L) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                    UpdateStateBus.setDownloadProgress(frac, done, total)
                    setProgressAsync(workDataOf(KEY_PROGRESS to frac))
                }
            )
            val file = dl.getOrElse { t ->
                UpdateStateBus.setDownloadError(t.message ?: "Download failed")
                return@withContext Result.failure(workDataOf(KEY_ERROR to (t.message ?: "Download failed")))
            }
            val verification = GitHubUpdaterClient.verifyDownloadedApk(applicationContext, file)
            if (!verification.ok) {
                file.delete()
                UpdateStateBus.setDownloadError(verification.reason)
                return@withContext Result.failure(workDataOf(KEY_ERROR to verification.reason))
            }
            UpdateStateBus.setDownloadedFile(file)
            Result.success(workDataOf(KEY_FILE_PATH to file.absolutePath))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            UpdateStateBus.setDownloadError(t.message ?: "Update download failed")
            Result.failure(workDataOf(KEY_ERROR to (t.message ?: "Update download failed")))
        }
    }

    companion object {
        const val UNIQUE_DOWNLOAD_NAME = "apkforge_update_download"
        const val KEY_VERSION = "version"
        const val KEY_ASSET_NAME = "asset_name"
        const val KEY_DOWNLOAD_URL = "download_url"
        const val KEY_SIZE_BYTES = "size_bytes"
        const val KEY_EXPECTED_SHA256 = "expected_sha256"
        const val KEY_SHA_ASSET_URL = "sha_asset_url"
        const val KEY_PROGRESS = "progress"
        const val KEY_FILE_PATH = "file_path"
        const val KEY_ERROR = "error"
    }
}
