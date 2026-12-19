package com.example.apkforge.updater

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.StatFs
import androidx.core.app.NotificationCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.BuildConfig
import com.example.MainActivity
import com.example.R
import com.example.apkforge.data.prefs.UserPreferencesRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

object UpdateNotificationHelper {
    const val CHANNEL_ID = "apkforge_updates"
    const val NOTIF_ID_AVAILABLE = 5101
    const val NOTIF_ID_DOWNLOAD = 5102

    fun ensureChannel(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.updater_notification_channel),
                NotificationManager.IMPORTANCE_DEFAULT
            )
            nm.createNotificationChannel(ch)
        }
    }

    fun postUpdateAvailable(context: Context, release: GitHubReleaseInfo) {
        runCatching {
            ensureChannel(context)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_UPDATE_BANNER, true)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val pi = PendingIntent.getActivity(context, NOTIF_ID_AVAILABLE, openIntent, flags)
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(context.getString(R.string.updater_card_title_fmt, release.versionName))
                .setContentText(
                    release.changelogShort.lines().firstOrNull()?.takeIf { it.isNotBlank() }
                        ?: context.getString(R.string.updater_notification_tap_to_view)
                )
                .setAutoCancel(true)
                .setContentIntent(pi)
                .build()
            nm.notify(NOTIF_ID_AVAILABLE, notification)
        }
    }

    fun buildDownloadForegroundInfo(
        context: Context,
        version: String,
        percent: Int,
        indeterminate: Boolean = false
    ): ForegroundInfo {
        ensureChannel(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(context.getString(R.string.updater_downloading_title_fmt, version))
            .setContentText(if (indeterminate) context.getString(R.string.updater_verifying) else "$percent%")
            .setProgress(100, percent.coerceIn(0, 100), indeterminate)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIF_ID_DOWNLOAD, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIF_ID_DOWNLOAD, notification)
        }
    }

    const val EXTRA_OPEN_UPDATE_BANNER = "extra_open_update_banner"
}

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
                repoName = BuildConfig.UPDATE_REPO_NAME,
                includePrereleases = prefs.includePrereleases
            )
            when (val res = client.checkLatestRelease(prefs.updateEtag.ifBlank { null })) {
                is UpdateCheckResult.UpdateAvailable -> {
                    val encoded = Json.encodeToString(res.release)
                    prefsRepo.saveAvailableUpdateJson(encoded, res.etag, System.currentTimeMillis())
                    UpdateStateBus.setAvailable(res.release)
                    if (res.release.versionName != prefs.dismissedUpdateVersion) {
                        UpdateNotificationHelper.postUpdateAvailable(applicationContext, res.release)
                    }
                    Result.success(workDataOf(KEY_AVAILABLE_VERSION to res.release.versionName))
                }
                is UpdateCheckResult.UpToDate -> {
                    prefsRepo.clearAvailableUpdate(res.etag, System.currentTimeMillis())
                    UpdateStateBus.clearAvailable()
                    Result.success()
                }
                is UpdateCheckResult.NoReleasesYet -> {
                    prefsRepo.clearAvailableUpdate(res.etag, System.currentTimeMillis())
                    UpdateStateBus.clearAvailable()
                    Result.success()
                }
                is UpdateCheckResult.NotModified -> {
                    prefsRepo.recordUpdateCheck(System.currentTimeMillis(), res.etag)
                    val cached = UpdateActions.reevaluateCachedRelease(prefs.cachedAvailableUpdateJson)
                    if (cached != null) {
                        UpdateStateBus.setAvailable(cached)
                    } else {
                        UpdateStateBus.clearAvailable()
                    }
                    Result.success()
                }
                is UpdateCheckResult.RateLimited -> Result.retry()
                is UpdateCheckResult.Error -> {
                    if (res.isTransient) Result.retry() else Result.failure(workDataOf(KEY_ERROR to res.message))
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
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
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
        val prefsRepo = UserPreferencesRepository(applicationContext)
        try {
            val version = inputData.getString(KEY_VERSION).orEmpty()
            val assetName = inputData.getString(KEY_ASSET_NAME).orEmpty().ifBlank { "APK-Forge-$version.apk" }
            val downloadUrl = inputData.getString(KEY_DOWNLOAD_URL).orEmpty()
            val sizeBytes = inputData.getLong(KEY_SIZE_BYTES, 0L)
            val assetId = inputData.getLong(KEY_ASSET_ID, 0L)
            val etag = inputData.getString(KEY_ETAG)?.takeIf { it.isNotBlank() }
            val expectedSha = inputData.getString(KEY_EXPECTED_SHA256)?.takeIf { it.isNotBlank() }
            val shaUrl = inputData.getString(KEY_SHA_ASSET_URL)?.takeIf { it.isNotBlank() }
            if (downloadUrl.isBlank()) {
                val msg = applicationContext.getString(R.string.updater_err_missing_url)
                UpdateStateBus.setDownloadError(msg)
                return@withContext Result.failure(workDataOf(KEY_ERROR to msg))
            }

            runCatching {
                setForeground(UpdateNotificationHelper.buildDownloadForegroundInfo(applicationContext, version, 0))
            }

            val updatesDir = File(applicationContext.cacheDir, "updates").apply { mkdirs() }
            val release = GitHubReleaseInfo(
                tagName = "v$version",
                versionName = version,
                changelogShort = "",
                htmlUrl = "",
                apkAssetName = assetName,
                apkDownloadUrl = downloadUrl,
                apkSizeBytes = sizeBytes,
                expectedSha256Hex = expectedSha,
                sha256AssetUrl = shaUrl,
                assetId = assetId,
                etag = etag
            )
            val versionedName = GitHubUpdaterClient.buildVersionedAssetFileName(release)
            val destFile = File(updatesDir, versionedName)
            // Remove older versions from cache to prevent disk bloat, preserving current .part for resume
            GitHubUpdaterClient.cleanupStaleUpdates(updatesDir, keepPrefix = "v${version.replace(Regex("[^a-zA-Z0-9._-]"), "_")}")

            // Free space check
            if (sizeBytes > 0L) {
                val stat = StatFs(updatesDir.path)
                val free = stat.availableBlocksLong * stat.blockSizeLong
                if (free < (sizeBytes * 1.5).toLong()) {
                    val msg = applicationContext.getString(R.string.updater_err_low_space)
                    UpdateStateBus.setDownloadError(msg)
                    return@withContext Result.failure(workDataOf(KEY_ERROR to msg))
                }
            }

            val client = GitHubUpdaterClient(
                appVersionName = BuildConfig.VERSION_NAME,
                repoOwner = BuildConfig.UPDATE_REPO_OWNER,
                repoName = BuildConfig.UPDATE_REPO_NAME
            )

            var lastEmitMs = 0L
            var lastBytes = 0L
            var lastSpeedBps = 0L
            val dl = client.downloadReleaseApk(
                release = release,
                destFile = destFile,
                isCancelled = { isStopped },
                onProgress = { done, total ->
                    val now = System.currentTimeMillis()
                    if (now - lastEmitMs >= 250L || (total > 0L && done >= total)) {
                        val dt = (now - lastEmitMs).coerceAtLeast(1L)
                        if (lastEmitMs > 0L && done >= lastBytes) {
                            lastSpeedBps = ((done - lastBytes) * 1000L) / dt
                        }
                        lastEmitMs = now
                        lastBytes = done
                        val frac = if (total > 0L) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f) else 0f
                        val etaSec = if (lastSpeedBps > 0L && total > done) ((total - done) / lastSpeedBps) else -1L
                        UpdateStateBus.setDownloadProgress(frac, done, total, lastSpeedBps, etaSec)
                        val pct = (frac * 100f).toInt()
                        setProgressAsync(
                            workDataOf(
                                KEY_PROGRESS to frac,
                                KEY_DONE_BYTES to done,
                                KEY_TOTAL_BYTES to total,
                                KEY_SPEED_BPS to lastSpeedBps,
                                KEY_ETA_SECONDS to etaSec
                            )
                        )
                        runCatching {
                            setForegroundAsync(UpdateNotificationHelper.buildDownloadForegroundInfo(applicationContext, version, pct))
                        }
                    }
                }
            )
            val file = dl.getOrElse { t ->
                if (isStopped) {
                    UpdateStateBus.setPaused()
                    return@withContext Result.failure()
                }
                if (t is IOException && runAttemptCount < 3) {
                    return@withContext Result.retry()
                }
                val msg = t.message?.takeIf { it.isNotBlank() } ?: applicationContext.getString(R.string.updater_err_download_failed)
                UpdateStateBus.setDownloadError(msg)
                return@withContext Result.failure(workDataOf(KEY_ERROR to msg))
            }

            UpdateStateBus.setVerifying()
            runCatching {
                setForegroundAsync(UpdateNotificationHelper.buildDownloadForegroundInfo(applicationContext, version, 100, indeterminate = true))
            }
            val verification = GitHubUpdaterClient.verifyDownloadedApk(applicationContext, file)
            if (!verification.ok) {
                file.delete()
                prefsRepo.clearDownloadedUpdate()
                UpdateStateBus.setDownloadError(verification.reason)
                return@withContext Result.failure(workDataOf(KEY_ERROR to verification.reason))
            }
            prefsRepo.recordDownloadedUpdate(version, file.absolutePath)
            UpdateStateBus.setDownloadedFile(file)
            Result.success(workDataOf(KEY_FILE_PATH to file.absolutePath, KEY_VERSION to version))
        } catch (ce: CancellationException) {
            UpdateStateBus.setPaused()
            throw ce
        } catch (t: Throwable) {
            val msg = t.message?.takeIf { it.isNotBlank() } ?: applicationContext.getString(R.string.updater_err_download_failed)
            UpdateStateBus.setDownloadError(msg)
            Result.failure(workDataOf(KEY_ERROR to msg))
        }
    }

    companion object {
        const val UNIQUE_DOWNLOAD_NAME = "apkforge_update_download"
        const val KEY_VERSION = "version"
        const val KEY_ASSET_NAME = "asset_name"
        const val KEY_DOWNLOAD_URL = "download_url"
        const val KEY_SIZE_BYTES = "size_bytes"
        const val KEY_ASSET_ID = "asset_id"
        const val KEY_ETAG = "etag"
        const val KEY_EXPECTED_SHA256 = "expected_sha256"
        const val KEY_SHA_ASSET_URL = "sha_asset_url"
        const val KEY_PROGRESS = "progress"
        const val KEY_DONE_BYTES = "done_bytes"
        const val KEY_TOTAL_BYTES = "total_bytes"
        const val KEY_SPEED_BPS = "speed_bps"
        const val KEY_ETA_SECONDS = "eta_seconds"
        const val KEY_FILE_PATH = "file_path"
        const val KEY_ERROR = "error"
    }
}
