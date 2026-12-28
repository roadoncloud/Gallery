package com.roadoncloud.gallery.data

import android.content.Context
import androidx.room.Dao
import androidx.room.ColumnInfo
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "album_metadata")
data class AlbumMetadata(
    @PrimaryKey val path: String,
    val alias: String = "",
    val coverUri: String = "",
    val manualOrder: Int = Int.MAX_VALUE
)

@Dao
interface AlbumMetadataDao {
    @Query("SELECT * FROM album_metadata ORDER BY manualOrder ASC, path ASC")
    fun observeAll(): Flow<List<AlbumMetadata>>

    @Query("SELECT * FROM album_metadata WHERE path = :path LIMIT 1")
    suspend fun find(path: String): AlbumMetadata?

    @Query("DELETE FROM album_metadata WHERE path = :path")
    suspend fun delete(path: String)

    @Upsert
    suspend fun upsert(metadata: AlbumMetadata)

    @Upsert
    suspend fun upsertAll(metadata: List<AlbumMetadata>)

    @Query("DELETE FROM album_metadata WHERE path NOT IN (:activePaths)")
    suspend fun deleteMissing(activePaths: List<String>)
}


@Entity(tableName = "media_index")
data class MediaIndexEntity(
    @PrimaryKey val uri: String,
    val name: String,
    val relativePath: String,
    val time: Long,
    val video: Boolean,
    val gif: Boolean,
    val size: Long,
    val duration: Long,
    val width: Long,
    val height: Long,
    val mime: String,
    @ColumnInfo(defaultValue = "0") val dateModified: Long,
    @ColumnInfo(defaultValue = "0") val scanGeneration: Long
)

@Dao
interface MediaIndexDao {
    @Query("SELECT * FROM media_index")
    suspend fun getAll(): List<MediaIndexEntity>

    @Query("SELECT COALESCE(MAX(scanGeneration), 0) FROM media_index")
    suspend fun maxGeneration(): Long

    @Query("UPDATE media_index SET scanGeneration = :generation WHERE uri IN (:uris)")
    suspend fun markSeen(uris: List<String>, generation: Long)

    @Query("DELETE FROM media_index WHERE scanGeneration != :generation AND video = :video")
    suspend fun deleteNotSeen(generation: Long, video: Boolean)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<MediaIndexEntity>)
}


@Entity(tableName = "move_jobs")
data class MoveJobEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val targetPath: String,
    val total: Int,
    val completed: Int = 0,
    val succeeded: Int = 0,
    val failed: Int = 0,
    val status: String = "queued",
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "move_job_items",
    foreignKeys = [ForeignKey(entity = MoveJobEntity::class, parentColumns = ["id"], childColumns = ["jobId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("jobId")]
)
data class MoveJobItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val jobId: Long,
    val uri: String,
    val displayName: String,
    val mimeType: String,
    val status: String = "queued"
)

@Dao
interface MoveJobDao {
    @androidx.room.Insert
    suspend fun createJob(job: MoveJobEntity): Long

    @androidx.room.Insert
    suspend fun insertItems(items: List<MoveJobItemEntity>)

    @Query("SELECT * FROM move_job_items WHERE jobId = :jobId ORDER BY id ASC")
    suspend fun getItems(jobId: Long): List<MoveJobItemEntity>

    @Query("UPDATE move_job_items SET status = :status WHERE id = :itemId")
    suspend fun updateItem(itemId: Long, status: String)

    @Query("UPDATE move_jobs SET completed = :completed, succeeded = :succeeded, failed = :failed, status = :status WHERE id = :jobId")
    suspend fun updateProgress(jobId: Long, completed: Int, succeeded: Int, failed: Int, status: String)

    @Query("SELECT * FROM move_jobs WHERE id = :jobId LIMIT 1")
    suspend fun getJob(jobId: Long): MoveJobEntity?
}

@Entity(tableName = "custom_folders")
data class CustomFolderEntity(
    @PrimaryKey val documentUri: String,
    val treeUri: String,
    val displayName: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Dao
interface CustomFolderDao {
    @Query("SELECT * FROM custom_folders ORDER BY displayName COLLATE NOCASE ASC")
    fun observeAll(): Flow<List<CustomFolderEntity>>

    @androidx.room.Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(folder: CustomFolderEntity)

    @Query("DELETE FROM custom_folders WHERE documentUri = :documentUri")
    suspend fun delete(documentUri: String)
}
@Database(entities = [AlbumMetadata::class, MediaIndexEntity::class, MoveJobEntity::class, MoveJobItemEntity::class, CustomFolderEntity::class], version = 5, exportSchema = false)
abstract class GalleryDatabase : RoomDatabase() {
    abstract fun albumMetadataDao(): AlbumMetadataDao
    abstract fun mediaIndexDao(): MediaIndexDao
    abstract fun moveJobDao(): MoveJobDao
    abstract fun customFolderDao(): CustomFolderDao

    companion object {

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "CREATE TABLE IF NOT EXISTS media_index (uri TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, relativePath TEXT NOT NULL, time INTEGER NOT NULL, video INTEGER NOT NULL, gif INTEGER NOT NULL, size INTEGER NOT NULL, duration INTEGER NOT NULL, width INTEGER NOT NULL, height INTEGER NOT NULL, mime TEXT NOT NULL)"
                )
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE media_index ADD COLUMN dateModified INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE media_index ADD COLUMN scanGeneration INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("CREATE TABLE IF NOT EXISTS move_jobs (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, targetPath TEXT NOT NULL, total INTEGER NOT NULL, completed INTEGER NOT NULL, succeeded INTEGER NOT NULL, failed INTEGER NOT NULL, status TEXT NOT NULL, createdAt INTEGER NOT NULL)")
                database.execSQL("CREATE TABLE IF NOT EXISTS move_job_items (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, jobId INTEGER NOT NULL, uri TEXT NOT NULL, displayName TEXT NOT NULL, mimeType TEXT NOT NULL, status TEXT NOT NULL, FOREIGN KEY(jobId) REFERENCES move_jobs(id) ON UPDATE NO ACTION ON DELETE CASCADE)")
                database.execSQL("CREATE INDEX IF NOT EXISTS index_move_job_items_jobId ON move_job_items(jobId)")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("CREATE TABLE IF NOT EXISTS custom_folders (documentUri TEXT NOT NULL PRIMARY KEY, treeUri TEXT NOT NULL, displayName TEXT NOT NULL, createdAt INTEGER NOT NULL)")
            }
        }

        @Volatile private var instance: GalleryDatabase? = null

        fun get(context: Context): GalleryDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    GalleryDatabase::class.java,
                    "gallery-local.db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5).build().also { instance = it }
            }
    }
}
