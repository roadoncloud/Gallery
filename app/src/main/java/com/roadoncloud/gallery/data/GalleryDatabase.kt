package com.roadoncloud.gallery.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Upsert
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

@Database(entities = [AlbumMetadata::class], version = 1, exportSchema = false)
abstract class GalleryDatabase : RoomDatabase() {
    abstract fun albumMetadataDao(): AlbumMetadataDao

    companion object {
        @Volatile private var instance: GalleryDatabase? = null

        fun get(context: Context): GalleryDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    GalleryDatabase::class.java,
                    "gallery-local.db"
                ).build().also { instance = it }
            }
    }
}
