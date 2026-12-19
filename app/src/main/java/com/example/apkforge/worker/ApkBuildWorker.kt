package com.example.apkforge.worker

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.example.R
import com.example.apkforge.data.db.ApkForgeDatabase
import com.example.apkforge.data.db.BuildJobEntity
import com.example.apkforge.data.db.OutputFileEntity
import com.example.apkforge.data.keystore.KeyManager
import com.example.apkforge.engine.AndroidIconRasterizer
import com.example.apkforge.engine.AtomicCancellationToken
import com.example.apkforge.engine.CloneWizardEngine
import com.example.apkforge.engine.CountingSeekableByteChannel
import com.example.apkforge.engine.PackageAnalyzer
import com.example.apkforge.engine.SplitMergerEngine
import com.example.apkforge.engine.WorkspaceManager
import com.example.apkforge.model.ArchiveType
import com.example.apkforge.model.CloneConfig
import com.example.apkforge.model.IconLookMode
import com.example.apkforge.model.IconShape
import com.example.apkforge.model.SplitMergeConfig
import com.example.apkforge.toUiError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * In-memory volatile vault so unlocked keystore credentials stay strictly in RAM
 * and are NEVER written to WorkManager's persistent SQLite Data table.
 */
object WorkerKeyVault {
    private val entries = ConcurrentHashMap<String, Pair<PrivateKey, X509Certificate>>()

    fun store(pair: Pair<PrivateKey, X509Certificate>): String {
        val token = UUID.randomUUID().toString()
        entries[token] = pair
        return token
    }

    fun consume(token: String): Pair<PrivateKey, X509Certificate>? {
        return if (token.isBlank()) null else entries.remove(token)
    }
}

@Serializable
data class BuildWorkRequest(
    val jobType: String, // CLONE, CLONE_SPLIT
    val sourcePath: String,
    val appLabel: String,
    val versionName: String,
    val versionCode: Long,
    val signingKeyAlias: String,
    val originalPackageId: String = "",
    val newPackageId: String = "",
    val newLabel: String = "",
    val newVersionCode: Long = 1L,
    val newVersionName: String = "",
    val badgeColorHex: String? = null,
    val tintIntensity: Float = 0.72f,
    val backgroundColorHex: String? = null,
    val iconLookMode: String = IconLookMode.SAFE_ZONE_BADGE.name,
    val iconShape: String = IconShape.ORIGINAL.name,
    val customIconPath: String = "",
    val sourceIconPreviewPath: String = "",
    val removePermissions: List<String> = emptyList(),
    val rewriteAuthorities: Boolean = true,
    val enableV1Signing: Boolean = true,
    val enableV2Signing: Boolean = true,
    val enableV3Signing: Boolean = true,
    val enable16KbAlignment: Boolean = true,
    val splitBasePath: String = "",
    val splitConfigPaths: List<String> = emptyList(),
    val splitFeaturePaths: List<String> = emptyList(),
    val splitRelativePaths: Map<String, String> = emptyMap(),
    val splitSelectedNames: List<String> = emptyList(),
    val splitTargetAbis: List<String> = emptyList(),
    val splitArchiveType: String = ArchiveType.APKS.name,
    val lazyContainerPathOrUri: String = "",
    val lazyConfigSplitEntries: List<String> = emptyList(),
    val lazyFeatureSplitEntries: List<String> = emptyList(),
    val lazySplitAbisByEntry: Map<String, Set<String>> = emptyMap(),
    val keySessionToken: String = "",
    val sourceType: String = "FILE", // "INSTALLED" or "FILE"
    val sourceLastUpdateTime: Long = 0L,
    val persistentCustomIconPath: String = "",
    val isUpdateFlow: Boolean = false
)

class ApkBuildWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val cancelToken = AtomicCancellationToken()

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val jobHandle = coroutineContext[Job]?.invokeOnCompletion {
            cancelToken.cancel()
        }
        val jsonStr = inputData.getString(KEY_REQUEST_JSON)
            ?: return@withContext Result.failure(
                workDataOf(KEY_ERROR to applicationContext.getString(R.string.err_missing_build_request))
            )

        val req = runCatching { JSON.decodeFromString<BuildWorkRequest>(jsonStr) }
            .getOrElse {
                return@withContext Result.failure(
                    workDataOf(KEY_ERROR to truncateUtf8("Invalid build request: ${it.message}", 400))
                )
            }

        val db = ApkForgeDatabase.getInstance(applicationContext)
        val jobUuid = id.toString()
        val sandboxDir = WorkspaceManager.createJobSandbox(applicationContext, jobUuid)
        val outputDir = File(applicationContext.filesDir, "outputs").apply { mkdirs() }
        val startTime = System.currentTimeMillis()
        val logs = mutableListOf<String>()

        fun appendLog(msg: String) {
            val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
            synchronized(logs) {
                logs.add("[$stamp] $msg")
            }
        }

        val initialOutName = "${req.newPackageId.ifBlank { req.originalPackageId }}.apk"
        var jobEntity = BuildJobEntity(
            jobType = req.jobType,
            inputName = req.appLabel.ifBlank { req.originalPackageId },
            outputName = initialOutName,
            status = "RUNNING",
            startTime = startTime
        )
        val jobId = db.buildJobDao().insertJob(jobEntity)
        jobEntity = jobEntity.copy(id = jobId)

        trySetForeground(
            applicationContext.getString(R.string.worker_cloning_fmt, req.appLabel.ifBlank { req.newPackageId }),
            0f
        )

        try {
            val sourceFile = File(req.sourcePath)
            val estSize = if (req.jobType == "CLONE_SPLIT") {
                val baseLen = File(req.splitBasePath).length()
                val splitsLen = (req.splitConfigPaths + req.splitFeaturePaths).sumOf { File(it).length() }
                val lazyLen = if (splitsLen == 0L && req.lazyContainerPathOrUri.isNotBlank()) {
                    val containerFile = File(req.lazyContainerPathOrUri)
                    if (containerFile.exists()) containerFile.length() else (baseLen * 3L)
                } else {
                    0L
                }
                baseLen + splitsLen + lazyLen
            } else {
                sourceFile.length()
            }

            val spaceCheck = WorkspaceManager.checkDiskSpace(applicationContext, estSize)
            appendLog(spaceCheck.diagnostic)
            if (!spaceCheck.hasEnoughSpace) {
                throw IllegalStateException(spaceCheck.diagnostic)
            }

            val memCheck = WorkspaceManager.checkMemoryHeadroom(estSize)
            appendLog(memCheck.diagnostic)

            val keyManager = KeyManager(applicationContext)
            val targetPkgForKey = req.newPackageId.ifBlank { req.originalPackageId }
            val resolvedKeyPair = WorkerKeyVault.consume(req.keySessionToken) ?: run {
                val creds = keyManager.ensureKeyForPackage(targetPkgForKey)
                creds.privateKey to creds.certificate
            }

            val cloneEngine = CloneWizardEngine(AndroidIconRasterizer())

            var lastProgressEmitMs = 0L
            fun publishProgress(stage: String, fraction: Float, details: String) {
                val now = System.currentTimeMillis()
                if (now - lastProgressEmitMs >= 150L || fraction >= 0.99f) {
                    lastProgressEmitMs = now
                    val boundedLogs = synchronized(logs) { boundedLogsForWorkData(logs) }
                    runCatching {
                        setProgressAsync(safeProgressData(stage, fraction, details, boundedLogs))
                    }
                    runCatching { setForegroundAsync(createForegroundInfo(details, fraction)) }
                }
            }

            var finalApk: File
            var finalPkg: String
            var finalLabel: String
            var finalVerName: String
            var finalVerCode: Long
            var finalSize: Long
            var finalSha256: String
            var finalScheme: String

            var preparedSourceApk = sourceFile

            if (req.jobType == "CLONE_SPLIT") {
                val cacheKey = SplitPrepareCache.computeKey(
                    originalPackageId = req.originalPackageId,
                    versionCode = req.versionCode,
                    basePath = req.splitBasePath,
                    splitPaths = req.splitConfigPaths + req.splitFeaturePaths,
                    lazyContainer = req.lazyContainerPathOrUri,
                    lazyEntries = req.lazyConfigSplitEntries + req.lazyFeatureSplitEntries,
                    targetAbis = req.splitTargetAbis
                )
                val cachedMerged = SplitPrepareCache.getCachedApkOrNull(applicationContext, cacheKey)
                val mergedUniversalApk = if (cachedMerged != null) {
                    appendLog("Reusing cached merged universal APK (prepare-once hit).")
                    publishProgress("Reusing Prepared Merge", 0.18f, "Skipping split merge for copy...")
                    cachedMerged
                } else {
                    var splitInfo = SplitMergerEngine.SplitSetInfo(
                        baseApk = File(req.splitBasePath),
                        configSplits = req.splitConfigPaths.map { File(it) },
                        featureSplits = req.splitFeaturePaths.map { File(it) },
                        packageName = req.originalPackageId,
                        versionCode = req.versionCode,
                        availableAbis = emptyList(),
                        archiveType = runCatching { ArchiveType.valueOf(req.splitArchiveType) }.getOrDefault(ArchiveType.APKS),
                        appLabel = req.appLabel,
                        versionName = req.versionName,
                        splitRelativePaths = req.splitRelativePaths,
                        lazyContainerPathOrUri = req.lazyContainerPathOrUri.ifBlank { null },
                        lazyConfigSplitEntries = req.lazyConfigSplitEntries,
                        lazyFeatureSplitEntries = req.lazyFeatureSplitEntries,
                        lazySplitAbisByEntry = req.lazySplitAbisByEntry
                    )
                    if (splitInfo.lazyContainerPathOrUri != null &&
                        (splitInfo.lazyConfigSplitEntries.isNotEmpty() || splitInfo.lazyFeatureSplitEntries.isNotEmpty())
                    ) {
                        appendLog("Extracting matching splits lazily for ${req.splitTargetAbis.ifEmpty { listOf("all") }}...")
                        publishProgress("Preparing Splits", 0.10f, "Loading selected ABI & feature splits...")
                        splitInfo = extractLazyContainerSplits(
                            context = applicationContext,
                            splitInfo = splitInfo,
                            targetAbis = req.splitTargetAbis.toSet(),
                            selectedNames = req.splitSelectedNames.toSet(),
                            sandboxDir = sandboxDir,
                            cancellationToken = cancelToken
                        )
                    }
                    val splitCfg = SplitMergeConfig(
                        sourceArchiveType = splitInfo.archiveType,
                        selectedSplits = req.splitSelectedNames.toSet(),
                        targetAbis = req.splitTargetAbis.toSet(),
                        removeSplitMetadata = true,
                        outputName = "${req.originalPackageId}_merged",
                        signingKeyAlias = req.signingKeyAlias
                    )
                    val tmpMerged = SplitPrepareCache.tempFileFor(applicationContext, cacheKey)
                    appendLog("Merging split bundle once into prepare cache...")
                    try {
                        SplitMergerEngine().mergeToAlignedStagingApk(
                            splitInfo = splitInfo,
                            config = splitCfg,
                            stagingApkOut = tmpMerged,
                            cancellationToken = cancelToken
                        ) { p ->
                            appendLog("Merge: ${p.details}")
                            publishProgress("Consolidating Split Bundle", (p.percentage * 0.45f).coerceIn(0.05f, 0.45f), p.details)
                        }
                        SplitPrepareCache.commitTempFile(applicationContext, cacheKey, tmpMerged)
                    } catch (t: Throwable) {
                        runCatching { tmpMerged.delete() }
                        throw t
                    }
                }
                preparedSourceApk = mergedUniversalApk
            }

            val cloneCfg = req.toCloneConfig()
            appendLog("Cloning ${req.originalPackageId} -> ${req.newPackageId}...")
            val res = cloneEngine.cloneApk(
                sourceApk = preparedSourceApk,
                config = cloneCfg,
                privateKey = resolvedKeyPair.first,
                certificate = resolvedKeyPair.second,
                outputDir = outputDir,
                cancellationToken = cancelToken
            ) { p ->
                appendLog("${p.stageName}: ${p.details}")
                val scaled = if (req.jobType == "CLONE_SPLIT") 0.45f + p.percentage * 0.50f else p.percentage
                publishProgress(p.stageName, scaled.coerceIn(0f, 0.96f), p.details)
            }
            if (res.badgedIconCount > 0) {
                appendLog("Updated ${res.badgedIconCount} launcher icon entries")
            }
            finalApk = res.outputApk
            finalPkg = res.clonedPackageId
            finalLabel = res.newLabel.ifBlank { req.appLabel }
            finalVerName = cloneCfg.newVersionName.ifBlank { req.versionName }
            finalVerCode = cloneCfg.newVersionCode
            finalSize = res.finalSizeBytes
            finalSha256 = res.signerFingerprint
            finalScheme = schemesLabel(res.v1Verified, res.v2Verified, res.v3Verified)
            appendLog("Verified: ${res.verificationMessage}")

            // Verify built APK via device PackageManager & self-heal any colliding authorities/permissions once
            val deviceAnalyzer = PackageAnalyzer(applicationContext)
            var deviceCheck = deviceAnalyzer.verifyOutputAgainstDevice(finalApk, finalPkg)
            appendLog("Device verification: ${deviceCheck.diagnostics}")
            if (deviceCheck.collidingAuthorities.isNotEmpty() || deviceCheck.collidingPermissions.isNotEmpty()) {
                val authRemaps = buildCollisionRemaps(
                    collisions = deviceCheck.collidingAuthorities,
                    taken = deviceCheck.takenAuthoritiesOnDevice,
                    newPackage = finalPkg,
                    kindTag = "auth"
                )
                val permRemaps = buildCollisionRemaps(
                    collisions = deviceCheck.collidingPermissions,
                    taken = deviceCheck.takenPermissionsOnDevice,
                    newPackage = finalPkg,
                    kindTag = "PERM"
                )
                appendLog(
                    "Device collision detected (${deviceCheck.diagnostics}); auto-healing " +
                        "auth=${authRemaps.size}, perm=${permRemaps.size} and rebuilding once..."
                )
                publishProgress("Resolving Device Conflicts", 0.92f, "Rewriting colliding authorities/permissions...")
                val firstCollidingApk = finalApk
                val healedCfg = req.toCloneConfig().copy(
                    forcedAuthorityRemaps = authRemaps,
                    forcedPermissionRemaps = permRemaps
                )
                val healedRes = cloneEngine.cloneApk(
                    sourceApk = preparedSourceApk,
                    config = healedCfg,
                    privateKey = resolvedKeyPair.first,
                    certificate = resolvedKeyPair.second,
                    outputDir = outputDir,
                    cancellationToken = cancelToken
                )
                val healedTmpApk = healedRes.outputApk
                finalSize = healedRes.finalSizeBytes
                finalSha256 = healedRes.signerFingerprint
                finalScheme = schemesLabel(healedRes.v1Verified, healedRes.v2Verified, healedRes.v3Verified)

                deviceCheck = deviceAnalyzer.verifyOutputAgainstDevice(healedTmpApk, finalPkg)
                appendLog("Post-heal device verification: ${deviceCheck.diagnostics}")
                firstCollidingApk.delete()
                finalApk = healedTmpApk
            }
            if (!deviceCheck.isClean) {
                finalApk.delete()
                throw IllegalStateException("Device PackageManager conflict check failed: ${deviceCheck.diagnostics}")
            }

            val nowMs = System.currentTimeMillis()
            val previousEntry = if (req.isUpdateFlow) {
                runCatching { db.outputFileDao().findByPackage(finalPkg).maxByOrNull { it.createdAt } }.getOrNull()
            } else {
                null
            }
            val newOutputId = db.outputFileDao().insertOutput(
                OutputFileEntity(
                    fileName = finalApk.name,
                    filePath = finalApk.absolutePath,
                    packageName = finalPkg,
                    appLabel = finalLabel,
                    versionName = finalVerName,
                    versionCode = finalVerCode,
                    fileSizeBytes = finalSize,
                    sha256 = finalSha256,
                    signedScheme = finalScheme,
                    keyAlias = req.signingKeyAlias,
                    createdAt = previousEntry?.createdAt ?: nowMs,
                    sourcePackage = req.originalPackageId,
                    lastUpdatedAt = if (req.isUpdateFlow) nowMs else 0L,
                    previousVersionName = if (req.isUpdateFlow) previousEntry?.versionName else null,
                    previousVersionCode = if (req.isUpdateFlow) previousEntry?.versionCode else null,
                    accentColorHex = req.badgeColorHex ?: previousEntry?.accentColorHex
                )
            )

            // Tidy old output file entries for this package on update
            if (req.isUpdateFlow) {
                runCatching {
                    val oldEntries = db.outputFileDao().findByPackage(finalPkg).filter { it.id != newOutputId }
                    for (old in oldEntries) {
                        if (old.filePath != finalApk.absolutePath) {
                            runCatching { File(old.filePath).delete() }
                        }
                    }
                    db.outputFileDao().deleteOldForPackage(finalPkg, newOutputId)
                }
            }

            // Persist CloneSnapshot for future one-tap updates
            runCatching {
                val effectiveCustomIcon = req.persistentCustomIconPath.ifBlank {
                    req.customIconPath.takeIf { p ->
                        p.isNotBlank() && File(p).exists() && p.startsWith(applicationContext.filesDir.absolutePath)
                    }.orEmpty()
                }.ifBlank { null }
                db.cloneSnapshotDao().upsert(
                    com.example.apkforge.data.db.CloneSnapshotEntity(
                        clonePackageId = finalPkg,
                        sourceType = req.sourceType.ifBlank { "FILE" },
                        sourcePackage = req.originalPackageId,
                        sourceVersionName = req.versionName,
                        sourceVersionCode = req.versionCode,
                        sourceLastUpdateTime = req.sourceLastUpdateTime,
                        appLabel = finalLabel,
                        iconLookMode = req.iconLookMode,
                        iconShape = req.iconShape,
                        badgeColorHex = req.badgeColorHex,
                        backgroundColorHex = req.backgroundColorHex,
                        tintIntensity = req.tintIntensity,
                        persistentCustomIconPath = effectiveCustomIcon,
                        signingKeyAlias = req.signingKeyAlias,
                        signingKeyFingerprint = finalSha256,
                        cloneVersionCode = finalVerCode,
                        cloneVersionName = finalVerName,
                        outputFileId = newOutputId,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }

            val allLogs = synchronized(logs) { logs.toList() }
            val fullLogText = allLogs.joinToString("\n")
            db.buildJobDao().updateJob(
                jobEntity.copy(
                    outputName = finalApk.name,
                    status = "SUCCESS",
                    finishTime = System.currentTimeMillis(),
                    logText = fullLogText
                )
            )

            val boundedLogs = boundedLogsForWorkData(allLogs)
            Result.success(
                safeSuccessData(
                    outputPath = finalApk.absolutePath,
                    message = applicationContext.getString(R.string.worker_success_fmt, finalScheme, finalApk.name),
                    boundedLogs = boundedLogs,
                    signerFingerprint = finalSha256
                )
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val uiErr = t.toUiError(
                fallbackMessage = applicationContext.getString(R.string.err_clone_build_failed),
                fallbackRes = R.string.err_clone_build_failed
            )
            appendLog("ERROR: ${uiErr.technicalDetails}")
            val allLogs = synchronized(logs) { logs.toList() }
            runCatching {
                db.buildJobDao().updateJob(
                    jobEntity.copy(
                        status = if (cancelToken.isCancelled) "CANCELLED" else "FAILED",
                        finishTime = System.currentTimeMillis(),
                        errorMessage = uiErr.userMessage,
                        logText = allLogs.joinToString("\n")
                    )
                )
            }
            Result.failure(
                safeFailureData(
                    errorMessage = uiErr.userMessage,
                    errorDetails = uiErr.technicalDetails,
                    boundedLogs = boundedLogsForWorkData(allLogs)
                )
            )
        } finally {
            jobHandle?.dispose()
            cancelToken.cancel()
            WorkspaceManager.cleanupSandbox(sandboxDir)
            if (req.customIconPath.isNotBlank()) {
                runCatching {
                    val iconFile = File(req.customIconPath)
                    if (iconFile.absolutePath.startsWith(applicationContext.cacheDir.absolutePath)) {
                        iconFile.delete()
                    }
                }
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return createForegroundInfo(applicationContext.getString(R.string.worker_cloning_generic), 0f)
    }

    private suspend fun trySetForeground(message: String, fraction: Float) {
        runCatching { setForeground(createForegroundInfo(message, fraction)) }
    }

    private fun createForegroundInfo(message: String, fraction: Float): ForegroundInfo {
        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    applicationContext.getString(R.string.notification_channel_builds),
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
        val pct = (fraction * 100f).toInt().coerceIn(0, 100)
        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(applicationContext.getString(R.string.app_name))
            .setContentText(message)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, pct, pct == 0)
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    private fun extractLazyContainerSplits(
        context: Context,
        splitInfo: SplitMergerEngine.SplitSetInfo,
        targetAbis: Set<String>,
        selectedNames: Set<String>,
        sandboxDir: File,
        cancellationToken: AtomicCancellationToken
    ): SplitMergerEngine.SplitSetInfo {
        val ref = splitInfo.lazyContainerPathOrUri ?: return splitInfo
        val splitEngine = SplitMergerEngine()
        val destDir = File(sandboxDir, "lazy_splits").apply { mkdirs() }

        val localFile = File(ref.removePrefix("file://"))
        if (localFile.exists() && localFile.isFile) {
            return FileChannel.open(localFile.toPath(), StandardOpenOption.READ).use { ch ->
                splitEngine.extractLazySplitsForBuild(ch, splitInfo, targetAbis, selectedNames, destDir, cancellationToken)
            }
        }

        val uri = Uri.parse(ref)
        val pfd = runCatching { context.contentResolver.openFileDescriptor(uri, "r") }.getOrNull()
        if (pfd != null) {
            pfd.use {
                val fis = FileInputStream(it.fileDescriptor)
                val ch = fis.channel
                if (CountingSeekableByteChannel.isSeekable(ch)) {
                    return fis.use {
                        splitEngine.extractLazySplitsForBuild(ch, splitInfo, targetAbis, selectedNames, destDir, cancellationToken)
                    }
                }
                fis.close()
            }
        }

        val fallbackFile = File(sandboxDir, "lazy_container_tmp.apks")
        val buf = ByteArray(65536)
        context.contentResolver.openInputStream(uri)?.use { inp ->
            BufferedOutputStream(FileOutputStream(fallbackFile), 65536).use { out ->
                var read: Int
                while (inp.read(buf).also { read = it } != -1) {
                    cancellationToken.throwIfCancelled()
                    out.write(buf, 0, read)
                }
                out.flush()
            }
        } ?: throw IllegalStateException(context.getString(R.string.err_open_source_stream))

        return try {
            FileChannel.open(fallbackFile.toPath(), StandardOpenOption.READ).use { ch ->
                splitEngine.extractLazySplitsForBuild(ch, splitInfo, targetAbis, selectedNames, destDir, cancellationToken)
            }
        } finally {
            fallbackFile.delete()
        }
    }

    private fun buildCollisionRemaps(
        collisions: Set<String>,
        taken: Set<String>,
        newPackage: String,
        kindTag: String
    ): Map<String, String> {
        if (collisions.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>(collisions.size)
        val reserved = HashSet<String>(taken)
        for (item in collisions) {
            val suffix = item.substringAfterLast('.')
                .replace(Regex("[^a-zA-Z0-9_]"), "_")
                .ifBlank { kindTag }
            var idx = 1
            var candidate = "$newPackage.${suffix}_c$idx"
            while (candidate in reserved) {
                idx++
                candidate = "$newPackage.${suffix}_c$idx"
            }
            reserved.add(candidate)
            out[item] = candidate
        }
        return out
    }

    private fun schemesLabel(v1: Boolean, v2: Boolean, v3: Boolean): String {
        return buildList {
            if (v1) add("v1")
            if (v2) add("v2")
            if (v3) add("v3")
        }.joinToString(" + ").ifEmpty { "Verified" }
    }

    private fun BuildWorkRequest.toCloneConfig(): CloneConfig = CloneConfig(
        originalPackageId = originalPackageId,
        newPackageId = newPackageId,
        originalLabel = appLabel,
        newLabel = newLabel,
        originalVersionCode = versionCode,
        newVersionCode = newVersionCode,
        originalVersionName = versionName,
        newVersionName = newVersionName,
        badgeColorHex = badgeColorHex,
        tintIntensity = tintIntensity,
        backgroundColorHex = backgroundColorHex,
        customIconPath = customIconPath.ifBlank { null },
        sourceIconPreviewPath = sourceIconPreviewPath.ifBlank { null },
        removePermissions = removePermissions.toSet(),
        rewriteAuthorities = rewriteAuthorities,
        signingKeyAlias = signingKeyAlias,
        enableV1Signing = enableV1Signing,
        enableV2Signing = enableV2Signing,
        enableV3Signing = enableV3Signing,
        enable16KbAlignment = enable16KbAlignment,
        iconLookMode = runCatching { IconLookMode.valueOf(iconLookMode) }.getOrDefault(IconLookMode.SAFE_ZONE_BADGE),
        iconShape = runCatching { IconShape.valueOf(iconShape) }.getOrDefault(IconShape.ORIGINAL)
    )

    companion object {
        const val UNIQUE_WORK_NAME = "apkforge_active_build"
        const val KEY_REQUEST_JSON = "request_json"
        const val KEY_STAGE = "stage"
        const val KEY_FRACTION = "fraction"
        const val KEY_MESSAGE = "message"
        const val KEY_LOGS = "logs"
        const val KEY_OUTPUT_PATH = "output_path"
        const val KEY_SIGNER_FINGERPRINT = "signer_fingerprint"
        const val KEY_ERROR = "error"
        const val KEY_ERROR_DETAILS = "error_details"
        private const val CHANNEL_ID = "apkforge_builds"
        private const val NOTIFICATION_ID = 4109
        private const val MAX_WORK_DATA_LOGS_BYTES = 3500

        val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun encodeRequest(request: BuildWorkRequest): String = JSON.encodeToString(request)

        fun boundedLogsForWorkData(
            logs: List<String>,
            maxBytes: Int = MAX_WORK_DATA_LOGS_BYTES
        ): Array<String> {
            if (logs.isEmpty() || maxBytes <= 0) return emptyArray()
            val selectedReversed = ArrayList<String>(logs.size.coerceAtMost(40))
            var runningBytes = 0
            for (i in logs.indices.reversed()) {
                val line = truncateUtf8(logs[i], 280)
                val lineCost = line.toByteArray(Charsets.UTF_8).size + 24
                if (selectedReversed.isNotEmpty() && runningBytes + lineCost > maxBytes) break
                if (selectedReversed.isEmpty() && lineCost > maxBytes) {
                    selectedReversed.add(truncateUtf8(line, maxBytes / 2))
                    break
                }
                selectedReversed.add(line)
                runningBytes += lineCost
            }
            return selectedReversed.asReversed().toTypedArray()
        }

        fun truncateUtf8(text: String, maxBytes: Int = 512): String {
            if (text.toByteArray(Charsets.UTF_8).size <= maxBytes) return text
            val sb = StringBuilder()
            var used = 0
            for (ch in text) {
                val chBytes = ch.toString().toByteArray(Charsets.UTF_8).size
                if (used + chBytes + 3 > maxBytes) break
                sb.append(ch)
                used += chBytes
            }
            sb.append("...")
            return sb.toString()
        }

        fun safeProgressData(
            stage: String,
            fraction: Float,
            message: String,
            boundedLogs: Array<String>
        ): Data {
            return runCatching {
                workDataOf(
                    KEY_STAGE to truncateUtf8(stage, 180),
                    KEY_FRACTION to fraction,
                    KEY_MESSAGE to truncateUtf8(message, 400),
                    KEY_LOGS to boundedLogs
                )
            }.getOrElse {
                workDataOf(
                    KEY_STAGE to truncateUtf8(stage, 120),
                    KEY_FRACTION to fraction,
                    KEY_MESSAGE to truncateUtf8(message, 250)
                )
            }
        }

        fun safeSuccessData(
            outputPath: String,
            message: String,
            boundedLogs: Array<String>,
            signerFingerprint: String = ""
        ): Data {
            return runCatching {
                workDataOf(
                    KEY_OUTPUT_PATH to outputPath,
                    KEY_MESSAGE to truncateUtf8(message, 400),
                    KEY_SIGNER_FINGERPRINT to signerFingerprint,
                    KEY_LOGS to boundedLogs
                )
            }.getOrElse {
                workDataOf(
                    KEY_OUTPUT_PATH to outputPath,
                    KEY_MESSAGE to truncateUtf8(message, 300),
                    KEY_SIGNER_FINGERPRINT to signerFingerprint
                )
            }
        }

        fun safeFailureData(
            errorMessage: String,
            errorDetails: String,
            boundedLogs: Array<String>
        ): Data {
            return runCatching {
                workDataOf(
                    KEY_ERROR to truncateUtf8(errorMessage, 400),
                    KEY_ERROR_DETAILS to truncateUtf8(errorDetails, 2000),
                    KEY_LOGS to boundedLogs
                )
            }.getOrElse {
                workDataOf(
                    KEY_ERROR to truncateUtf8(errorMessage, 400),
                    KEY_ERROR_DETAILS to truncateUtf8(errorDetails, 1000)
                )
            }
        }
    }
}
