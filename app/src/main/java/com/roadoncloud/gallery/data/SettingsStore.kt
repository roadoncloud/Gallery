package com.roadoncloud.gallery.data

import android.content.Context
import androidx.datastore.migrations.SharedPreferencesMigration
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore

/**
 * One local preferences store for app settings and per-timeline view state.
 *
 * The migrations preserve settings written by earlier Gallery builds before
 * the app switches from SharedPreferences to DataStore.
 */
val Context.gallerySettings by preferencesDataStore(
    name = "gallery_settings",
    produceMigrations = { context ->
        listOf(
            SharedPreferencesMigration<Preferences>(context, "gallery_v14"),
            SharedPreferencesMigration<Preferences>(context, "timeline_state")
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

    fun timelineColumns(key: String) = intPreferencesKey("cols_$key")
    fun timelineIndex(key: String) = intPreferencesKey("index_$key")
    fun timelineOffset(key: String) = intPreferencesKey("offset_$key")
}
