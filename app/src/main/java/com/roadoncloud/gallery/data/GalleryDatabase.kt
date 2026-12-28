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

@Database(entities = [AlbumMetadata::class, MediaIndexEntity::class], version = 3, exportSchema = false)
abstract class GalleryDatabase : RoomDatabase() {
    abstract fun albumMetadataDao(): AlbumMetadataDao
    abstract fun mediaIndexDao(): MediaIndexDao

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

        @Volatile private var instance: GalleryDatabase? = null

        fun get(context: Context): GalleryDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    GalleryDatabase::class.java,
                    "gallery-local.db"
                ).addMigrations(MIGRATION_1_2, MIGRATION_2_3).build().also { instance = it }
            }
    }
}
