package com.example.apkforge.data.db

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Update
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Entity(tableName = "build_jobs")
data class BuildJobEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val jobType: String, // CLONE, CLONE_SPLIT, MERGE, RESIGN
    val inputName: String,
    val outputName: String,
    val status: String, // RUNNING, SUCCESS, FAILED, CANCELLED
    val startTime: Long,
    val finishTime: Long = 0,
    val logText: String = "",
    val errorMessage: String? = null
)

@Entity(tableName = "output_files")
data class OutputFileEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val fileName: String,
    val filePath: String,
    val packageName: String,
    val appLabel: String,
    val versionName: String,
    val versionCode: Long,
    val fileSizeBytes: Long,
    val sha256: String,
    val signedScheme: String,
    val keyAlias: String,
    val createdAt: Long,
    val sourcePackage: String = "",
    val lastUpdatedAt: Long = 0L,
    val previousVersionName: String? = null,
    val previousVersionCode: Long? = null,
    val accentColorHex: String? = null
)

@Entity(tableName = "installed_app_cache")
data class InstalledAppCacheEntity(
    @PrimaryKey val packageName: String,
    val versionCode: Long,
    val lastUpdateTime: Long,
    val payloadJson: String,
    val cachedAt: Long
)

@Serializable
data class CachedInstalledAnalysisPayload(
    val appLabel: String,
    val versionName: String,
    val minSdk: Int,
    val targetSdk: Int,
    val isSplit: Boolean,
    val nativeAbis: List<String>,
    val dexCount: Int,
    val totalZipEntries: Int,
    val fileSizeBytes: Long,
    val sourcePath: String,
    val configSplitPaths: List<String>,
    val featureSplitPaths: List<String>,
    val sharedUserId: String? = null,
    val hasAutoVerifyAppLinks: Boolean = false,
    val isSplitRequired: Boolean = false,
    val providers: List<CachedProviderDto> = emptyList(),
    val suggestedColors: List<String> = emptyList()
)

@Serializable
data class CachedProviderDto(
    val name: String,
    val authority: String,
    val exported: Boolean
)

@Entity(tableName = "clone_snapshots")
data class CloneSnapshotEntity(
    @PrimaryKey val clonePackageId: String,
    val sourceType: String, // "INSTALLED" or "FILE"
    val sourcePackage: String,
    val sourceVersionName: String,
    val sourceVersionCode: Long,
    val sourceLastUpdateTime: Long,
    val appLabel: String,
    val iconLookMode: String,
    val iconShape: String,
    val badgeColorHex: String?,
    val backgroundColorHex: String?,
    val tintIntensity: Float,
    val persistentCustomIconPath: String?,
    val signingKeyAlias: String,
    val signingKeyFingerprint: String,
    val cloneVersionCode: Long,
    val cloneVersionName: String,
    val outputFileId: Long,
    val updatedAt: Long
)

@Dao
interface BuildJobDao {
    @Query("SELECT * FROM build_jobs ORDER BY startTime DESC")
    fun getAllJobs(): Flow<List<BuildJobEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertJob(job: BuildJobEntity): Long

    @Update
    suspend fun updateJob(job: BuildJobEntity)

    @Query("DELETE FROM build_jobs WHERE id = :id")
    suspend fun deleteJob(id: Long)

    @Query("DELETE FROM build_jobs")
    suspend fun clearAll()
}

@Dao
interface OutputFileDao {
    @Query("SELECT * FROM output_files ORDER BY createdAt DESC")
    fun getAllOutputs(): Flow<List<OutputFileEntity>>

    @Query("SELECT * FROM output_files WHERE packageName = :packageName")
    suspend fun findByPackage(packageName: String): List<OutputFileEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOutput(output: OutputFileEntity): Long

    @Query("DELETE FROM output_files WHERE id = :id")
    suspend fun deleteOutput(id: Long)

    @Query("DELETE FROM output_files WHERE packageName = :packageName AND id != :keepId")
    suspend fun deleteOldForPackage(packageName: String, keepId: Long)

    @Query("DELETE FROM output_files")
    suspend fun clearAll()
}

@Dao
interface InstalledAppCacheDao {
    @Query(
        "SELECT * FROM installed_app_cache WHERE packageName = :packageName AND versionCode = :versionCode AND lastUpdateTime = :lastUpdateTime LIMIT 1"
    )
    suspend fun findFresh(
        packageName: String,
        versionCode: Long,
        lastUpdateTime: Long
    ): InstalledAppCacheEntity?

    @Query("SELECT * FROM installed_app_cache")
    suspend fun getAll(): List<InstalledAppCacheEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: InstalledAppCacheEntity)

    @Query("DELETE FROM installed_app_cache WHERE packageName = :packageName")
    suspend fun deleteForPackage(packageName: String)

    @Query("DELETE FROM installed_app_cache")
    suspend fun clearAll()
}

@Dao
interface CloneSnapshotDao {
    @Query("SELECT * FROM clone_snapshots ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<CloneSnapshotEntity>>

    @Query("SELECT * FROM clone_snapshots")
    suspend fun getAll(): List<CloneSnapshotEntity>

    @Query("SELECT * FROM clone_snapshots WHERE clonePackageId = :clonePackageId LIMIT 1")
    suspend fun findByClonePackage(clonePackageId: String): CloneSnapshotEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(snapshot: CloneSnapshotEntity)

    @Query("DELETE FROM clone_snapshots WHERE clonePackageId = :clonePackageId")
    suspend fun deleteByClonePackage(clonePackageId: String)

    @Query("DELETE FROM clone_snapshots")
    suspend fun clearAll()
}

@Entity(tableName = "clone_queue_items")
data class CloneQueueItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val batchId: String,
    val copyIndex: Int,
    val packageId: String,
    val appLabel: String,
    val status: String, // PENDING, RUNNING, SUCCESS, FAILED, CANCELLED
    val requestJson: String,
    val outputPath: String? = null,
    val signerFingerprint: String = "",
    val errorMessage: String? = null,
    val installed: Boolean = false,
    val createdAt: Long,
    val updatedAt: Long
)

@Dao
interface CloneQueueDao {
    @Query("SELECT * FROM clone_queue_items WHERE batchId = :batchId ORDER BY copyIndex ASC")
    fun observeBatch(batchId: String): Flow<List<CloneQueueItemEntity>>

    @Query("SELECT * FROM clone_queue_items ORDER BY updatedAt DESC")
    suspend fun getAll(): List<CloneQueueItemEntity>

    @Query("SELECT * FROM clone_queue_items WHERE status IN ('PENDING', 'RUNNING') ORDER BY createdAt ASC, copyIndex ASC")
    suspend fun getPendingItems(): List<CloneQueueItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<CloneQueueItemEntity>): List<Long>

    @Update
    suspend fun update(item: CloneQueueItemEntity)

    @Query("UPDATE clone_queue_items SET installed = 1, updatedAt = :now WHERE packageId = :packageId")
    suspend fun markInstalledByPackage(packageId: String, now: Long)

    @Query("DELETE FROM clone_queue_items WHERE batchId = :batchId")
    suspend fun deleteBatch(batchId: String)

    @Query("DELETE FROM clone_queue_items")
    suspend fun clearAll()
}

@Database(
    entities = [
        BuildJobEntity::class,
        OutputFileEntity::class,
        InstalledAppCacheEntity::class,
        CloneSnapshotEntity::class,
        CloneQueueItemEntity::class
    ],
    version = 6,
    exportSchema = true
)
abstract class ApkForgeDatabase : RoomDatabase() {
    abstract fun buildJobDao(): BuildJobDao
    abstract fun outputFileDao(): OutputFileDao
    abstract fun installedAppCacheDao(): InstalledAppCacheDao
    abstract fun cloneSnapshotDao(): CloneSnapshotDao
    abstract fun cloneQueueDao(): CloneQueueDao

    companion object {
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE output_files ADD COLUMN sourcePackage TEXT NOT NULL DEFAULT ''"
                )
            }
        }

        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `installed_app_cache` (
                        `packageName` TEXT NOT NULL,
                        `versionCode` INTEGER NOT NULL,
                        `lastUpdateTime` INTEGER NOT NULL,
                        `payloadJson` TEXT NOT NULL,
                        `cachedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`packageName`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_3_4: Migration = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `clone_snapshots` (
                        `clonePackageId` TEXT NOT NULL,
                        `sourceType` TEXT NOT NULL,
                        `sourcePackage` TEXT NOT NULL,
                        `sourceVersionName` TEXT NOT NULL,
                        `sourceVersionCode` INTEGER NOT NULL,
                        `sourceLastUpdateTime` INTEGER NOT NULL,
                        `appLabel` TEXT NOT NULL,
                        `iconLookMode` TEXT NOT NULL,
                        `iconShape` TEXT NOT NULL,
                        `badgeColorHex` TEXT,
                        `backgroundColorHex` TEXT,
                        `tintIntensity` REAL NOT NULL,
                        `persistentCustomIconPath` TEXT,
                        `signingKeyAlias` TEXT NOT NULL,
                        `signingKeyFingerprint` TEXT NOT NULL,
                        `cloneVersionCode` INTEGER NOT NULL,
                        `cloneVersionName` TEXT NOT NULL,
                        `outputFileId` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL,
                        PRIMARY KEY(`clonePackageId`)
                    )
                    """.trimIndent()
                )
            }
        }

        val MIGRATION_4_5: Migration = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE output_files ADD COLUMN lastUpdatedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE output_files ADD COLUMN previousVersionName TEXT")
                db.execSQL("ALTER TABLE output_files ADD COLUMN previousVersionCode INTEGER")
                db.execSQL("ALTER TABLE output_files ADD COLUMN accentColorHex TEXT")
            }
        }

        val MIGRATION_5_6: Migration = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `clone_queue_items` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `batchId` TEXT NOT NULL,
                        `copyIndex` INTEGER NOT NULL,
                        `packageId` TEXT NOT NULL,
                        `appLabel` TEXT NOT NULL,
                        `status` TEXT NOT NULL,
                        `requestJson` TEXT NOT NULL,
                        `outputPath` TEXT,
                        `signerFingerprint` TEXT NOT NULL DEFAULT '',
                        `errorMessage` TEXT,
                        `installed` INTEGER NOT NULL DEFAULT 0,
                        `createdAt` INTEGER NOT NULL,
                        `updatedAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
            }
        }

        @Volatile
        private var INSTANCE: ApkForgeDatabase? = null

        fun getInstance(context: android.content.Context): ApkForgeDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: androidx.room.Room.databaseBuilder(
                    context.applicationContext,
                    ApkForgeDatabase::class.java,
                    "apk_forge.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
