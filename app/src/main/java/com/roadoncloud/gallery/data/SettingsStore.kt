package com.roadoncloud.gallery.data

import android.content.Context
import androidx.datastore.migrations.SharedPreferencesMigration
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore

/**
 * Migrates the legacy SharedPreferences values without changing their types.
 * Unsupported values are ignored; Gallery only writes the primitive types below.
 */
private fun MutablePreferences.putTypedValue(key: String, value: Any?) {
    when (value) {
        is Boolean -> this[booleanPreferencesKey(key)] = value
        is Int -> this[intPreferencesKey(key)] = value
        is Long -> this[longPreferencesKey(key)] = value
        is Float -> this[floatPreferencesKey(key)] = value
        is Double -> this[doublePreferencesKey(key)] = value
        is String -> this[stringPreferencesKey(key)] = value
        is Set<*> -> this[stringSetPreferencesKey(key)] = value.filterIsInstance<String>().toSet()
    }
}

private fun legacyPreferencesMigration(context: Context, name: String) =
    SharedPreferencesMigration<Preferences>(
        context = context,
        sharedPreferencesName = name,
        migrate = { legacy, current ->
            mutablePreferencesOf().apply {
                // Preserve values migrated from the previous source when migrations run in sequence.
                current.asMap().forEach { (key, value) -> putTypedValue(key.name, value) }
                legacy.getAll().forEach { (key, value) ->
                    if (!contains(booleanPreferencesKey(key)) &&
                        !contains(intPreferencesKey(key)) &&
                        !contains(longPreferencesKey(key)) &&
                        !contains(floatPreferencesKey(key)) &&
                        !contains(doublePreferencesKey(key)) &&
                        !contains(stringPreferencesKey(key)) &&
                        !contains(stringSetPreferencesKey(key))
                    ) putTypedValue(key, value)
                }
            }
        }
    )

val Context.gallerySettings by preferencesDataStore(
    name = "gallery_settings",
    produceMigrations = { context ->
        listOf(
            legacyPreferencesMigration(context, "gallery_v14"),
            legacyPreferencesMigration(context, "timeline_state")
        )
    }
)

object GallerySettingKeys {
    val recentMoveTargets = stringPreferencesKey("recent_move_targets")
    val albumGrid = intPreferencesKey("album_grid")
    val albumList = booleanPreferencesKey("album_list")
    val pinned = stringSetPreferencesKey("pinned")
    val protectedPaths = stringSetPreferencesKey("protected_paths")
    val albumSort = stringPreferencesKey("album_sort")
    val theme = stringPreferencesKey("theme")
    val albumAliases = stringPreferencesKey("album_aliases")
    val albumCovers = stringPreferencesKey("album_covers")
    val albumManualOrder = stringPreferencesKey("album_manual_order")
    val activeTab = intPreferencesKey("active_tab")
    val activeAlbumPath = stringPreferencesKey("active_album_path")
    val activeSpecial = stringPreferencesKey("active_special")
    val showAllPhotosFromAlbums = booleanPreferencesKey("show_all_photos_from_albums")
    val activeMoveWorkId = stringPreferencesKey("active_move_work_id")

    fun timelineColumns(key: String) = intPreferencesKey("cols_$key")
    fun timelineIndex(key: String) = intPreferencesKey("index_$key")
    fun timelineOffset(key: String) = intPreferencesKey("offset_$key")
}
