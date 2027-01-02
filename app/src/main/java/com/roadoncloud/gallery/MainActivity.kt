package com.roadoncloud.gallery

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.exifinterface.media.ExifInterface
import androidx.media3.common.MediaItem as PlayerItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.compose.ui.viewinterop.AndroidView
import coil3.compose.AsyncImage
import com.roadoncloud.gallery.data.MediaMoveTransaction
import com.roadoncloud.gallery.data.MoveOutcome
import com.roadoncloud.gallery.data.gallerySettings
import com.roadoncloud.gallery.data.GallerySettingKeys
import com.roadoncloud.gallery.data.GalleryDatabase
import com.roadoncloud.gallery.data.AlbumMetadata
import com.roadoncloud.gallery.data.MediaIndexEntity
import com.roadoncloud.gallery.data.CustomFolderEntity
import com.roadoncloud.gallery.data.MoveJobEntity
import com.roadoncloud.gallery.data.MoveJobItemEntity
import com.roadoncloud.gallery.data.MediaMoveWorker
import androidx.work.WorkManager
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.ExistingWorkPolicy
import androidx.work.workDataOf
import java.util.UUID
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import org.json.JSONObject
import kotlin.math.roundToInt
import kotlin.math.abs

private data class MediaEntry(
    val uri: Uri, val name: String, val relativePath: String, val fullPath: String,
    val time: Long, val video: Boolean, val gif: Boolean, val size: Long, val duration: Long,
    val width: Long, val height: Long, val mime: String, val dateModified: Long
)

private fun isProtectedPath(path: String, protectedPaths: Set<String>): Boolean {
    val normalized = path.trim('/').let { if (it.isBlank()) "" else "$it/" }
    return normalized.isNotBlank() && protectedPaths.any { protected ->
        val protectedPrefix = protected.trim('/').let { if (it.isBlank()) "" else "$it/" }
        protectedPrefix.isNotBlank() && normalized.startsWith(protectedPrefix)
    }
}

private enum class SpecialAlbum { ALL, VIDEO, GIF, TRASH }
private enum class TimelineLevel { DAY, MONTH, YEAR }
private val gridStops = listOf(3, 4, 6, 8, 10, 12)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= 29) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }
        setContent { GalleryApp() }
    }
}

private fun requestedPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(
        Manifest.permission.READ_MEDIA_IMAGES,
        Manifest.permission.READ_MEDIA_VIDEO,
        Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
    )
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

private fun hasAnyMediaAccess(context: Context): Boolean = requestedPermissions().any {
    ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
}

private fun hasFullMediaAccess(context: Context): Boolean = if (Build.VERSION.SDK_INT >= 33) {
    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_IMAGES) == PackageManager.PERMISSION_GRANTED &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED
} else {
    ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
}

private fun captureTime(context: Context, uri: Uri, taken: Long, modified: Long, video: Boolean): Long {
    // MediaStore DATE_TAKEN is normally populated from the image metadata.
    // Use it first to avoid opening every original file during a cold-start scan.
    if (taken > 0L) return taken
    // Only fall back to EXIF when MediaStore has no capture timestamp.
    if (!video) {
        try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val value = ExifInterface(stream).getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                if (!value.isNullOrBlank()) {
                    val parsed = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(value)?.time
                    if (parsed != null) return parsed
                }
            }
        } catch (_: Exception) { }
    }
    return if (modified > 0L) modified * 1000L else 0L
}

private data class MediaScanResult(val entries: List<MediaEntry>, val imagesComplete: Boolean, val videosComplete: Boolean)

private fun scanMedia(context: Context, trashed: Boolean = false, cachedByUri: Map<String, MediaIndexEntity> = emptyMap()): MediaScanResult {
    val output = mutableListOf<MediaEntry>()
    var imagesComplete = true
    var videosComplete = true
    fun read(collection: Uri, isVideo: Boolean) {
        val columns = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.MIME_TYPE, MediaStore.Video.VideoColumns.DURATION,
            MediaStore.MediaColumns.WIDTH, MediaStore.MediaColumns.HEIGHT
        )
        val selection: String?
        val args: Array<String>?
        if (Build.VERSION.SDK_INT >= 30) {
            selection = "${MediaStore.MediaColumns.IS_TRASHED}=?"
            args = arrayOf(if (trashed) "1" else "0")
        } else {
            if (trashed) return
            selection = null
            args = null
        }
        try {
            val cursor = context.contentResolver.query(
                collection, columns, selection, args,
                MediaStore.MediaColumns.DATE_MODIFIED + " DESC"
            )
            if (cursor == null) {
                if (isVideo) videosComplete = false else imagesComplete = false
            } else cursor.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    val uri = ContentUris.withAppendedId(collection, id)
                    val name = cursor.getString(1) ?: "未命名"
                    val path = cursor.getString(2).orEmpty()
                    val taken = cursor.getLong(3)
                    val modified = cursor.getLong(4)
                    val size = cursor.getLong(5)
                    val mime = cursor.getString(6).orEmpty()
                    val duration = cursor.getLong(7)
                    val width = cursor.getLong(8)
                    val height = cursor.getLong(9)
                    val previous = if (!trashed) cachedByUri[uri.toString()] else null
                    val unchanged = previous != null &&
                        previous.dateModified == modified && previous.size == size &&
                        previous.relativePath == path && previous.name == name &&
                        previous.width == width && previous.height == height &&
                        previous.mime == mime && previous.video == isVideo
                    // Reuse the cached capture time for unchanged files to avoid repeated EXIF reads.
                    val time = if (unchanged) previous!!.time else captureTime(context, uri, taken, modified, isVideo)
                    output += MediaEntry(
                        uri, name, path, path + name, time, isVideo,
                        !isVideo && (mime.equals("image/gif", true) || name.endsWith(".gif", true)),
                        size, if (isVideo) duration else 0L, width, height, mime, modified
                    )
                }
            }
        } catch (_: SecurityException) {
            // Partial media access may deny one collection while allowing the other.
            // Never prune cached rows when either collection could not be queried.
            if (isVideo) videosComplete = false else imagesComplete = false
        } catch (_: Exception) {
            if (isVideo) videosComplete = false else imagesComplete = false
        }
    }
    read(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false)
    read(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
    return MediaScanResult(
        output.sortedWith(compareByDescending<MediaEntry> { it.time }.thenBy { naturalKey(it.name) }.thenBy { it.fullPath }),
        imagesComplete,
        videosComplete
    )
}

private fun naturalKey(value: String): String = value.lowercase(Locale.ROOT).replace(Regex("\\d+")) {
    it.value.toLongOrNull()?.toString()?.padStart(20, '0') ?: it.value
}

private fun dayKey(time: Long) = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(time))
private fun monthKey(time: Long) = SimpleDateFormat("yyyy-MM", Locale.getDefault()).format(Date(time))
private fun yearKey(time: Long) = SimpleDateFormat("yyyy", Locale.getDefault()).format(Date(time))
private fun prettyDay(key: String): String = try {
    SimpleDateFormat("yyyy年M月d日 EEEE", Locale.CHINA).format(SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(key)!!)
} catch (_: Exception) { key }

private fun formatChineseTimeOfDay(cal: Calendar): String {
    val hour24 = cal.get(Calendar.HOUR_OF_DAY)
    val minute = cal.get(Calendar.MINUTE)
    val period = when (hour24) {
        in 0..5 -> "凌晨"
        in 6..11 -> "上午"
        in 12..13 -> "中午"
        in 14..17 -> "下午"
        else -> "晚上"
    }
    val hour12 = if (hour24 % 12 == 0) 12 else hour24 % 12
    return "$period$hour12:${minute.toString().padStart(2, '0')}"
}

private fun weekdayShortZh(dayOfWeek: Int): String = when (dayOfWeek) {
    Calendar.SUNDAY -> "周日"
    Calendar.MONDAY -> "周一"
    Calendar.TUESDAY -> "周二"
    Calendar.WEDNESDAY -> "周三"
    Calendar.THURSDAY -> "周四"
    Calendar.FRIDAY -> "周五"
    Calendar.SATURDAY -> "周六"
    else -> ""
}

private fun formatGroupTime(time: Long, nowMs: Long): String {
    if (time <= 0L) return "未知时间"
    val diffMs = nowMs - time
    if (diffMs in 0L until 60_000L) return "刚刚"
    if (diffMs in 60_000L until 3_600_000L) return "${(diffMs / 60_000L).coerceAtLeast(1)}分钟前"
    val nowCal = Calendar.getInstance().apply { timeInMillis = nowMs }
    val itemCal = Calendar.getInstance().apply { timeInMillis = time }
    val nowDayStart = Calendar.getInstance().apply {
        timeInMillis = nowMs
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val itemDayStart = Calendar.getInstance().apply {
        timeInMillis = time
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val daysAgo = ((nowDayStart - itemDayStart) / 86_400_000L).toInt()
    val timeOfDay = formatChineseTimeOfDay(itemCal)
    return when {
        daysAgo == 0 -> "今天 $timeOfDay"
        daysAgo == 1 -> "昨天 $timeOfDay"
        daysAgo in 2..6 -> "${weekdayShortZh(itemCal.get(Calendar.DAY_OF_WEEK))} $timeOfDay"
        nowCal.get(Calendar.YEAR) == itemCal.get(Calendar.YEAR) ->
            "${itemCal.get(Calendar.MONTH) + 1}月${itemCal.get(Calendar.DAY_OF_MONTH)}日"
        else ->
            "${itemCal.get(Calendar.YEAR)}年${itemCal.get(Calendar.MONTH) + 1}月${itemCal.get(Calendar.DAY_OF_MONTH)}日"
    }
}

private fun formatGroupCount(entries: List<MediaEntry>): String {
    val videos = entries.count { it.video }
    return when {
        videos == 0 -> "共${entries.size}张"
        videos == entries.size -> "共${entries.size}个视频"
        else -> "共${entries.size}项"
    }
}

private fun albumDisplayName(path: String, aliases: Map<String, String>): String =
    aliases[path]?.takeIf { it.isNotBlank() }
        ?: path.trimEnd('/').substringAfterLast('/').ifBlank { "根目录" }

private sealed interface TimelineItem {
    val key: String
    data class Header(
        override val key: String,
        val title: String,
        val countLabel: String,
        val entries: List<MediaEntry>,
        val folderPath: String?,
        val folderLabel: String?,
        val railLabel: String
    ) : TimelineItem

    data class PhotoRow(
        override val key: String,
        val items: List<MediaEntry>
    ) : TimelineItem
}

private data class TimelineData(
    val items: List<TimelineItem> = emptyList(),
    val headerIndices: List<Pair<Int, String>> = emptyList(),
    val orderedUris: List<Uri> = emptyList(),
    val uriOrderIndex: Map<Uri, Int> = emptyMap()
)

private fun buildTimelineData(
    media: List<MediaEntry>,
    level: TimelineLevel,
    columns: Int,
    showSourceAlbum: Boolean,
    albumAliases: Map<String, String>,
    nowMs: Long
): TimelineData {
    val result = mutableListOf<TimelineItem>()
    if (media.isNotEmpty()) {
        when (level) {
            TimelineLevel.DAY -> {
                val runs = mutableListOf<Triple<String, String, MutableList<MediaEntry>>>()
                for (entry in media) {
                    val day = dayKey(entry.time)
                    val path = entry.relativePath
                    val last = runs.lastOrNull()
                    if (last != null && last.first == day && last.second == path) {
                        last.third += entry
                    } else {
                        runs += Triple(day, path, mutableListOf(entry))
                    }
                }
                runs.forEachIndexed { runIdx, (day, path, entries) ->
                    val newestTime = entries.maxOfOrNull { it.time } ?: 0L
                    val label = if (path.isNotBlank()) albumDisplayName(path, albumAliases) else null
                    result += TimelineItem.Header(
                        key = "h_${day}_${path}_$runIdx",
                        title = formatGroupTime(newestTime, nowMs),
                        countLabel = formatGroupCount(entries),
                        entries = entries,
                        folderPath = if (showSourceAlbum && path.isNotBlank()) path else null,
                        folderLabel = if (showSourceAlbum) label else null,
                        railLabel = prettyDay(day)
                    )
                    entries.chunked(columns).forEach { row ->
                        result += TimelineItem.PhotoRow(key = "r_${runIdx}_${row.first().uri}", items = row)
                    }
                }
            }
            TimelineLevel.MONTH -> {
                val grouped = media.groupBy { monthKey(it.time) }.toSortedMap(compareByDescending { it })
                grouped.forEach { (period, entries) ->
                    val title = period.replace("-", "年") + "月"
                    result += TimelineItem.Header(
                        key = "hm_$period", title = title, countLabel = formatGroupCount(entries),
                        entries = entries, folderPath = null, folderLabel = null, railLabel = title
                    )
                    entries.chunked(columns).forEach { row ->
                        result += TimelineItem.PhotoRow(key = "rm_${period}_${row.first().uri}", items = row)
                    }
                }
            }
            TimelineLevel.YEAR -> {
                val grouped = media.groupBy { yearKey(it.time) }.toSortedMap(compareByDescending { it })
                grouped.forEach { (period, entries) ->
                    val title = "${period}年"
                    result += TimelineItem.Header(
                        key = "hy_$period", title = title, countLabel = formatGroupCount(entries),
                        entries = entries, folderPath = null, folderLabel = null, railLabel = title
                    )
                    entries.chunked(columns).forEach { row ->
                        result += TimelineItem.PhotoRow(key = "ry_${period}_${row.first().uri}", items = row)
                    }
                }
            }
        }
    }
    val headers = result.mapIndexedNotNull { index, item ->
        if (item is TimelineItem.Header) index to item.railLabel else null
    }
    val uris = buildList {
        result.forEach { item -> if (item is TimelineItem.PhotoRow) item.items.forEach { add(it.uri) } }
    }
    val uriIndex = HashMap<Uri, Int>(uris.size)
    uris.forEachIndexed { index, uri -> uriIndex[uri] = index }
    return TimelineData(result, headers, uris, uriIndex)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun GalleryApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pageStateHolder = rememberSaveableStateHolder()
    val timelineCache = remember { LinkedHashMap<String, TimelineData>(8, 0.75f, true) }
    val albumIndexCache = remember { LinkedHashMap<String, AlbumPageIndex>(4, 0.75f, true) }
    var mediaRevision by remember { mutableLongStateOf(0L) }
    val galleryDatabase = remember { GalleryDatabase.get(context) }
    val mediaIndexDao = remember { galleryDatabase.mediaIndexDao() }
    val settings by context.gallerySettings.data.collectAsState(initial = null as Preferences?)
    var permission by remember { mutableStateOf(hasAnyMediaAccess(context)) }
    var media by remember { mutableStateOf(emptyList<MediaEntry>()) }
    var trash by remember { mutableStateOf(emptyList<MediaEntry>()) }
    var hasLoadedMedia by remember { mutableStateOf(false) }
    var tab by remember { mutableIntStateOf(0) }
    var albumPath by remember { mutableStateOf<String?>(null) }
    var special by remember { mutableStateOf(SpecialAlbum.ALL) }
    var showAllPhotosFromAlbums by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(setOf<Uri>()) }
    var viewerIndex by remember { mutableIntStateOf(-1) }
    var showMoveDialog by remember { mutableStateOf(false) }
    var moveBusy by remember { mutableStateOf(false) }
    var activeMoveWorkId by remember { mutableStateOf<UUID?>(null) }
    var refreshJob by remember { mutableStateOf<Job?>(null) }
    var moveProgress by remember { mutableFloatStateOf(0f) }
    var moveProgressText by remember { mutableStateOf("") }
    var moveMessage by remember { mutableStateOf("") }
    var pendingMoveTarget by remember { mutableStateOf<String?>(null) }
    var pendingMoveEntries by remember { mutableStateOf(emptyList<MediaEntry>()) }
    var legacyDeleteActions by remember { mutableStateOf(emptyList<android.content.IntentSender>()) }
    var nextLegacyDeleteAction by remember { mutableStateOf<android.content.IntentSender?>(null) }
    var recentMoveTargets by remember { mutableStateOf(emptyList<String>()) }
    var albumGrid by remember { mutableIntStateOf(3) }
    var albumListMode by remember { mutableStateOf(false) }
    var pinned by remember { mutableStateOf(emptySet<String>()) }
    var protectedPaths by remember { mutableStateOf(emptySet<String>()) }
    var sortMode by remember { mutableStateOf("manual") }
    var themeMode by remember { mutableStateOf("system") }
    var routeRestored by remember { mutableStateOf(false) }
    LaunchedEffect(settings) {
        val stored = settings ?: return@LaunchedEffect
        recentMoveTargets = stored[GallerySettingKeys.recentMoveTargets].orEmpty().split("\n").filter { it.isNotBlank() }
        albumGrid = (stored[GallerySettingKeys.albumGrid] ?: 3).coerceIn(2, 4)
        albumListMode = stored[GallerySettingKeys.albumList] ?: false
        pinned = stored[GallerySettingKeys.pinned] ?: emptySet()
        protectedPaths = stored[GallerySettingKeys.protectedPaths] ?: emptySet()
        sortMode = stored[GallerySettingKeys.albumSort] ?: "manual"
        themeMode = stored[GallerySettingKeys.theme] ?: "system"
        if (activeMoveWorkId == null) {
            val savedWorkId = stored[GallerySettingKeys.activeMoveWorkId]
            val restoredWorkId = savedWorkId?.let { runCatching { UUID.fromString(it) }.getOrNull() }
            if (restoredWorkId != null) {
                activeMoveWorkId = restoredWorkId
                moveBusy = true
                showMoveDialog = true
                moveMessage = "正在恢复后台移动任务状态…"
            }
        }
        if (!routeRestored) {
            tab = (stored[GallerySettingKeys.activeTab] ?: 0).coerceIn(0, 1)
            albumPath = stored[GallerySettingKeys.activeAlbumPath]
            special = runCatching {
                SpecialAlbum.valueOf(stored[GallerySettingKeys.activeSpecial] ?: SpecialAlbum.ALL.name)
            }.getOrDefault(SpecialAlbum.ALL)
            // Do not restore the expensive all-photos subpage after process death.
            // Keep the primary tab usable even when a previous full-library build was interrupted.
            showAllPhotosFromAlbums = false
            routeRestored = true
        }
    }
    LaunchedEffect(routeRestored, tab, albumPath, special, showAllPhotosFromAlbums) {
        if (!routeRestored) return@LaunchedEffect
        context.gallerySettings.edit { stored ->
            stored[GallerySettingKeys.activeTab] = tab
            if (albumPath == null) stored.remove(GallerySettingKeys.activeAlbumPath)
            else stored[GallerySettingKeys.activeAlbumPath] = albumPath!!
            stored[GallerySettingKeys.activeSpecial] = special.name
            // This route is transient; restoring it can hide the tab bar after a slow or interrupted load.
            stored.remove(GallerySettingKeys.showAllPhotosFromAlbums)
        }
    }
    fun refresh() {
        if (!permission) return
        // Permission grant, ON_RESUME and MediaStore observers can fire together.
        // Collapse bursts into one scan instead of launching several full EXIF passes.
        refreshJob?.cancel()
        refreshJob = scope.launch {
            try {
                val isColdStart = !hasLoadedMedia && media.isEmpty()
                // On cold start, publish the last Room snapshot before querying MediaStore.
                val cached = withContext(Dispatchers.IO) { mediaIndexDao.getAll() }
                if (media.isEmpty() && cached.isNotEmpty() && hasFullMediaAccess(context)) {
                    val cachedSnapshot = withContext(Dispatchers.Default) {
                        cached.map { row ->
                            val path = row.relativePath
                            MediaEntry(
                                Uri.parse(row.uri), row.name, path, path + row.name, row.time,
                                row.video, row.gif, row.size, row.duration, row.width, row.height, row.mime, row.dateModified
                            )
                        }.sortedWith(compareByDescending<MediaEntry> { it.time }.thenBy { naturalKey(it.name) }.thenBy { it.fullPath })
                    }
                    media = cachedSnapshot
                    timelineCache.clear()
                    albumIndexCache.clear()
                    mediaRevision++
                    hasLoadedMedia = true
                }
                if (!isColdStart) delay(120L)
                val cachedByUri = withContext(Dispatchers.Default) { cached.associateBy { it.uri } }
                val generation = withContext(Dispatchers.IO) { mediaIndexDao.maxGeneration() + 1L }

                // Load and display the main library first. Trash is secondary and must
                // not keep the main timeline showing its startup spinner.
                val mainResult = withContext(Dispatchers.IO) {
                    scanMedia(context, cachedByUri = cachedByUri)
                }
                media = mainResult.entries
                timelineCache.clear()
                albumIndexCache.clear()
                mediaRevision++
                hasLoadedMedia = true

                if (mainResult.imagesComplete || mainResult.videosComplete) withContext(Dispatchers.IO) {
                    // Mark existing rows in bounded batches so large libraries never exceed
                    // SQLite's bind-parameter limit. Only changed/new rows are rewritten.
                    mainResult.entries.map { it.uri.toString() }.chunked(400).forEach { batch ->
                        mediaIndexDao.markSeen(batch, generation)
                    }
                    val changedRows = mainResult.entries.filter { entry ->
                        val old = cachedByUri[entry.uri.toString()]
                        old == null || old.name != entry.name || old.relativePath != entry.relativePath ||
                            old.time != entry.time || old.video != entry.video || old.gif != entry.gif ||
                            old.size != entry.size || old.duration != entry.duration ||
                            old.width != entry.width || old.height != entry.height ||
                            old.mime != entry.mime || old.dateModified != entry.dateModified
                    }
                    if (changedRows.isNotEmpty()) {
                        mediaIndexDao.insertAll(changedRows.map { entry ->
                            MediaIndexEntity(
                                entry.uri.toString(), entry.name, entry.relativePath, entry.time,
                                entry.video, entry.gif, entry.size, entry.duration,
                                entry.width, entry.height, entry.mime, entry.dateModified, generation
                            )
                        })
                    }
                    if (mainResult.imagesComplete) mediaIndexDao.deleteNotSeen(generation, false)
                    if (mainResult.videosComplete) mediaIndexDao.deleteNotSeen(generation, true)
                }

                // Refresh the trash list after the primary gallery is already usable.
                val trashResult = withContext(Dispatchers.IO) { scanMedia(context, true) }
                trash = trashResult.entries
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Never leave the UI in an endless loading state after a scan/database error.
                hasLoadedMedia = true
            }
        }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permission = hasAnyMediaAccess(context)
        if (permission) refresh()
    }
    val trashLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        refresh()
        selected = emptySet()
    }
    val moveWriteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val target = pendingMoveTarget
        val entries = pendingMoveEntries
        pendingMoveTarget = null
        pendingMoveEntries = emptyList()
        if (result.resultCode == android.app.Activity.RESULT_OK && !target.isNullOrBlank() && entries.isNotEmpty()) {
            scope.launch {
                try {
                    val dao = GalleryDatabase.get(context).moveJobDao()
                    val jobId = dao.createJob(MoveJobEntity(targetPath = target, total = entries.size))
                    dao.insertItems(entries.map { entry ->
                        MoveJobItemEntity(jobId = jobId, uri = entry.uri.toString(), displayName = entry.name, mimeType = entry.mime)
                    })
                    val request = OneTimeWorkRequestBuilder<MediaMoveWorker>()
                        .setInputData(workDataOf(MediaMoveWorker.KEY_JOB_ID to jobId))
                        .addTag("gallery-media-move")
                        .build()
                    WorkManager.getInstance(context).enqueueUniqueWork("gallery-media-move-" + jobId, ExistingWorkPolicy.KEEP, request)
                    activeMoveWorkId = request.id
                    moveBusy = true
                    moveProgress = 0f
                    moveProgressText = "正在等待后台任务启动…"
                    recentMoveTargets = (listOf(target.trim().trim('/') + "/") + recentMoveTargets).distinct().take(8)
                    context.gallerySettings.edit { prefs ->
                        prefs[GallerySettingKeys.recentMoveTargets] = recentMoveTargets.joinToString("\n")
                        prefs[GallerySettingKeys.activeMoveWorkId] = request.id.toString()
                    }
                    selected = emptySet()
                    moveMessage = "已提交后台移动任务，共 " + entries.size + " 项。可在此窗口查看实时进度。"
                } catch (error: Exception) {
                    moveMessage = "后台任务创建失败：" + (error.message ?: "未知错误")
                }
            }
        } else {
            moveMessage = "系统未授予移动权限，文件未修改。"
        }
    }
    val legacyDeleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            if (legacyDeleteActions.isNotEmpty()) {
                nextLegacyDeleteAction = legacyDeleteActions.first()
                legacyDeleteActions = legacyDeleteActions.drop(1)
            } else {
                selected = emptySet()
                refresh()
            }
        } else {
            legacyDeleteActions = emptyList()
            nextLegacyDeleteAction = null
            refresh()
        }
    }
    LaunchedEffect(nextLegacyDeleteAction) {
        val action = nextLegacyDeleteAction ?: return@LaunchedEffect
        nextLegacyDeleteAction = null
        try {
            legacyDeleteLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(action).build())
        } catch (_: Exception) {
            legacyDeleteActions = emptyList()
            refresh()
        }
    }
    LaunchedEffect(activeMoveWorkId) {
        val workId = activeMoveWorkId ?: return@LaunchedEffect
        while (true) {
            val info = runCatching {
                withContext(Dispatchers.IO) {
                    WorkManager.getInstance(context).getWorkInfoById(workId).get()
                }
            }.getOrNull()
            if (info == null) {
                moveBusy = false
                moveMessage = "后台移动任务记录不存在，原文件不会因此被删除。"
                activeMoveWorkId = null
                context.gallerySettings.edit { it.remove(GallerySettingKeys.activeMoveWorkId) }
                break
            }
            val completed = info.progress.getInt("completed", 0)
            val total = info.progress.getInt("total", 0)
            if (total > 0) {
                moveProgress = completed.toFloat() / total.coerceAtLeast(1)
                moveProgressText = "后台移动进度：$completed/$total"
            } else if (!info.state.isFinished) {
                moveProgressText = "正在等待后台任务启动…"
            }
            if (info.state.isFinished) {
                moveBusy = false
                if (info.state == androidx.work.WorkInfo.State.SUCCEEDED) {
                    val succeeded = info.outputData.getInt("succeeded", 0)
                    val failed = info.outputData.getInt("failed", 0)
                    moveProgress = 1f
                    moveProgressText = "处理完成：成功 $succeeded 项，失败 $failed 项"
                    moveMessage = "后台移动完成：成功 $succeeded 项，失败 $failed 项。"
                } else {
                    moveMessage = "后台移动任务未能完成（${info.state}）。未成功移动的原文件会保留，请检查权限后重试。"
                }
                activeMoveWorkId = null
                context.gallerySettings.edit { it.remove(GallerySettingKeys.activeMoveWorkId) }
                refresh()
                break
            }
            delay(400L)
        }
    }

    LaunchedEffect(permission) { if (permission) refresh() }

    DisposableEffect(permission, context) {
        if (!permission) return@DisposableEffect onDispose { }
        val handler = Handler(Looper.getMainLooper())
        val refreshTask = Runnable { refresh() }
        val observer = object : ContentObserver(handler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                handler.removeCallbacks(refreshTask)
                handler.postDelayed(refreshTask, 650L)
            }
        }
        context.contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, observer)
        context.contentResolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer)
        onDispose {
            handler.removeCallbacks(refreshTask)
            context.contentResolver.unregisterContentObserver(observer)
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(permission, lifecycleOwner) {
        if (!permission) return@DisposableEffect onDispose { }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val albumMetadata by remember(galleryDatabase) {
        galleryDatabase.albumMetadataDao().observeAll()
    }.collectAsState(initial = emptyList())
    val albumAliases = remember(albumMetadata) {
        albumMetadata.filter { it.alias.isNotBlank() }.associate { it.path to it.alias }
    }
    var albumOpenedFromAllPhotos by remember { mutableStateOf(false) }
    var albumOriginSpecial by remember { mutableStateOf(SpecialAlbum.ALL) }
    val selectionMode = selected.isNotEmpty()
    val inSubPage = albumPath != null || special != SpecialAlbum.ALL || showAllPhotosFromAlbums

    val navigateBack: () -> Unit = {
        when {
            selectionMode -> selected = emptySet()
            albumPath != null -> {
                albumPath = null
                if (albumOpenedFromAllPhotos) {
                    special = albumOriginSpecial
                    albumOpenedFromAllPhotos = false
                } else {
                    special = SpecialAlbum.ALL
                }
            }
            special != SpecialAlbum.ALL || showAllPhotosFromAlbums -> {
                special = SpecialAlbum.ALL
                showAllPhotosFromAlbums = false
            }
        }
    }

    BackHandler(enabled = viewerIndex < 0 && (selectionMode || inSubPage)) {
        navigateBack()
    }

    val currentItems = when {
        special == SpecialAlbum.TRASH -> trash
        special == SpecialAlbum.VIDEO -> media.filter { it.video }
        special == SpecialAlbum.GIF -> media.filter { it.gif }
        albumPath != null -> media.filter { it.relativePath == albumPath }
        else -> media
    }
    val selectedTrashTargets = media.filter { selected.contains(it.uri) && !isProtectedPath(it.relativePath, protectedPaths) }.map { it.uri }
    val dark = when (themeMode) {
        "dark" -> true
        "light" -> false
        else -> androidx.compose.foundation.isSystemInDarkTheme()
    }
    val colors = if (dark) darkColorScheme(primary = Color(0xFF9CCDB8), background = Color.Black, surface = Color(0xFF080808))
        else lightColorScheme(primary = Color(0xFF315F50), background = Color.White, surface = Color.White)

    MaterialTheme(colorScheme = colors) {
        Scaffold(
            containerColor = colors.background,
            topBar = {
                val pageTitle = when {
                    selectionMode -> "已选择 ${selected.size} 项"
                    special == SpecialAlbum.TRASH -> "最近删除"
                    albumPath != null -> albumDisplayName(albumPath!!, albumAliases)
                    special == SpecialAlbum.VIDEO -> "全部视频"
                    special == SpecialAlbum.GIF -> "全部动图"
                    tab == 0 || showAllPhotosFromAlbums -> "全部照片"
                    else -> "相册"
                }
                if (selectionMode) {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.surface),
                        navigationIcon = {
                            IconButton(onClick = { selected = emptySet() }) {
                                Icon(Icons.Default.Close, "取消选择")
                            }
                        },
                        title = { Text(pageTitle, fontWeight = FontWeight.Medium) },
                        actions = {
                            if (special != SpecialAlbum.TRASH) {
                                IconButton(onClick = {
                                    val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                                        type = "*/*"
                                        putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(selected.toList()))
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(intent, "分享"))
                                }) { Icon(Icons.Default.Share, "分享") }
                                if (selectedTrashTargets.isNotEmpty()) IconButton(onClick = { moveMessage = ""; showMoveDialog = true }) {
                                    Icon(Icons.Default.DriveFileMove, "移动到文件夹")
                                }
                                if (Build.VERSION.SDK_INT >= 30 && selectedTrashTargets.isNotEmpty()) IconButton(onClick = {
                                    val request = MediaStore.createTrashRequest(context.contentResolver, selectedTrashTargets, true)
                                    trashLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(request).build())
                                }) { Icon(Icons.Default.Delete, "移至最近删除") }
                            }
                        }
                    )
                } else {
                    CenterAlignedTopAppBar(
                        colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = colors.background),
                        title = {
                            Text(
                                pageTitle,
                                fontSize = 19.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        navigationIcon = {
                            if (inSubPage) {
                                IconButton(onClick = navigateBack) {
                                    Icon(Icons.Default.ArrowBack, "返回")
                                }
                            }
                        },
                        actions = {
                            if (inSubPage) {
                                IconButton(onClick = { refresh() }) {
                                    Icon(Icons.Default.Refresh, "刷新")
                                }
                            }
                        }
                    )
                }
            },
            bottomBar = {
                if (!inSubPage && !selectionMode) NavigationBar(containerColor = colors.surface) {
                    NavigationBarItem(selected = tab == 0, onClick = { tab = 0 }, icon = { Icon(Icons.Default.PhotoLibrary, null) }, label = { Text("全部照片") })
                    NavigationBarItem(selected = tab == 1, onClick = { tab = 1 }, icon = { Icon(Icons.Default.Folder, null) }, label = { Text("相册") })
                }
            }
        ) { padding ->
            val pageStateKey = when {
                !permission -> "permission"
                special == SpecialAlbum.TRASH -> "special:trash"
                albumPath != null -> "folder:$albumPath"
                special != SpecialAlbum.ALL -> "special:${special.name}"
                tab == 1 && !showAllPhotosFromAlbums -> "albums"
                else -> "timeline:all"
            }
            pageStateHolder.SaveableStateProvider(pageStateKey) {
            when {
                !permission -> Column(Modifier.fillMaxSize().padding(padding).padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.PhotoLibrary, null, Modifier.size(56.dp))
                    Text("允许访问本机照片和视频后即可浏览", Modifier.padding(16.dp))
                    Button(onClick = { permissionLauncher.launch(requestedPermissions()) }) { Text("授予媒体权限") }
                }
                special == SpecialAlbum.TRASH -> TrashPage(Modifier.padding(padding), trash, selected, { selected = toggle(selected, it.uri) }, { refresh() }, trashLauncher, protectedPaths)
                tab == 0 || albumPath != null || special != SpecialAlbum.ALL || showAllPhotosFromAlbums -> Timeline(
                    Modifier.padding(padding),
                    currentItems,
                    key = albumPath ?: special.name,
                    isLoading = !hasLoadedMedia && media.isEmpty(),
                    selected = selected,
                    selectionMode = selectionMode,
                    showSourceAlbum = albumPath == null,
                    albumAliases = albumAliases,
                    timelineCache = timelineCache,
                    mediaRevision = mediaRevision,
                    onSelect = { selected = toggle(selected, it.uri) },
                    onSetSelected = { selected = it },
                    onToggleGroup = { group ->
                        val ids = group.map { it.uri }.toSet()
                        selected = if (ids.isNotEmpty() && ids.all { selected.contains(it) }) selected - ids else selected + ids
                    },
                    onOpen = { item -> viewerIndex = currentItems.indexOf(item) },
                    onOpenFolder = { path ->
                        if (path.isNotBlank()) {
                            albumOriginSpecial = special
                            albumOpenedFromAllPhotos = true
                            albumPath = path
                            special = SpecialAlbum.ALL
                            selected = emptySet()
                        }
                    }
                )
                else -> AlbumsPage(
                    Modifier.padding(padding), media, search, { search = it }, pinned,
                    onPin = { path -> pinned = if (pinned.contains(path)) pinned - path else pinned + path
                        scope.launch { context.gallerySettings.edit { it[GallerySettingKeys.pinned] = pinned } } },
                    onOpen = { path ->
                        albumOpenedFromAllPhotos = false
                        albumOriginSpecial = SpecialAlbum.ALL
                        albumPath = path
                        special = SpecialAlbum.ALL
                    },
                    onSpecial = { chosen ->
                        selected = emptySet()
                        albumPath = null
                        albumOpenedFromAllPhotos = false
                        special = chosen
                        // All photos is the primary tab, so keep navigation available while it loads.
                        showAllPhotosFromAlbums = false
                        if (chosen == SpecialAlbum.ALL) tab = 0
                    },
                    grid = albumGrid, onGrid = { albumGrid = it; scope.launch { context.gallerySettings.edit { p -> p[GallerySettingKeys.albumGrid] = it } } },
                    listMode = albumListMode, onListMode = { albumListMode = it; scope.launch { context.gallerySettings.edit { p -> p[GallerySettingKeys.albumList] = it } } },
                    sort = sortMode, onSort = { sortMode = it; scope.launch { context.gallerySettings.edit { p -> p[GallerySettingKeys.albumSort] = it } } },
                    onTheme = { themeMode = it; scope.launch { context.gallerySettings.edit { p -> p[GallerySettingKeys.theme] = it } } },
                    protectedPaths = protectedPaths,
                    onProtectionChange = { path, protect ->
                        protectedPaths = if (protect) protectedPaths + path else protectedPaths - path
                        scope.launch { context.gallerySettings.edit { it[GallerySettingKeys.protectedPaths] = protectedPaths } }
                    },
                    onFolderChanged = { refresh() },
                    onFolderRenamed = { oldPath, newPath ->
                        fun remap(paths: Set<String>) = paths.mapTo(mutableSetOf()) { path ->
                            if (path.startsWith(oldPath)) newPath + path.removePrefix(oldPath) else path
                        }
                        pinned = remap(pinned)
                        protectedPaths = remap(protectedPaths)
                        recentMoveTargets = recentMoveTargets.map { path ->
                            if (path.startsWith(oldPath)) newPath + path.removePrefix(oldPath) else path
                        }.distinct().take(8)
                        scope.launch {
                            context.gallerySettings.edit { prefs ->
                                prefs[GallerySettingKeys.pinned] = pinned
                                prefs[GallerySettingKeys.protectedPaths] = protectedPaths
                                prefs[GallerySettingKeys.recentMoveTargets] = recentMoveTargets.joinToString("\n")
                            }
                        }
                    },
                    albumIndexCache = albumIndexCache,
                    mediaRevision = mediaRevision
                )
            }
            }
        }
    }

    if (showMoveDialog) {
        val selectedEntries = media.filter { selected.contains(it.uri) && !isProtectedPath(it.relativePath, protectedPaths) }
        MoveTargetDialog(
            folders = media.map { it.relativePath }.filter { it.isNotBlank() && !isProtectedPath(it, protectedPaths) }.distinct().sorted(),
            recentFolders = recentMoveTargets.filterNot { isProtectedPath(it, protectedPaths) },
            protectedPaths = protectedPaths,
            busy = moveBusy,
            message = moveMessage,
            progress = moveProgress,
            progressText = moveProgressText,
            onDismiss = { if (!moveBusy) showMoveDialog = false },
            onMove = { target ->
                if (isProtectedPath(target, protectedPaths)) {
                    moveMessage = "该目标位于受保护文件夹中，不能移动到此处。"
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !moveBusy && selectedEntries.isNotEmpty()) {
                    pendingMoveTarget = target
                    pendingMoveEntries = selectedEntries
                    try {
                        val request = MediaStore.createWriteRequest(context.contentResolver, selectedEntries.map { it.uri })
                        moveWriteLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(request).build())
                    } catch (error: Exception) {
                        pendingMoveTarget = null
                        pendingMoveEntries = emptyList()
                        moveMessage = "无法申请系统移动权限：" + (error.message ?: "未知错误")
                    }
                } else if (!moveBusy && selectedEntries.isNotEmpty()) scope.launch {
                    moveBusy = true
                    moveProgress = 0f
                    moveProgressText = "准备移动 ${selectedEntries.size} 项"
                    var movedCount = 0
                    var partialCount = 0
                    var failedCount = 0
                    var skippedCount = 0
                    val keepSelected = mutableSetOf<Uri>()
                    val partialSources = mutableListOf<Uri>()
                    val legacyActions = mutableListOf<android.content.IntentSender>()
                    val transaction = MediaMoveTransaction(context)
                    selectedEntries.forEachIndexed { index, entry ->
                        moveProgressText = "正在移动 ${index + 1}/${selectedEntries.size}：${entry.name}"
                        when (val outcome = transaction.move(entry.uri, entry.name, entry.mime, target)) {
                            is MoveOutcome.Moved -> movedCount++
                            is MoveOutcome.Partial -> {
                                partialCount++
                                keepSelected += entry.uri
                                partialSources += outcome.source
                                outcome.userAction?.let { legacyActions += it }
                            }
                            is MoveOutcome.Failed -> { failedCount++; keepSelected += entry.uri }
                            is MoveOutcome.Skipped -> skippedCount++
                        }
                        moveProgress = (index + 1).toFloat() / selectedEntries.size.coerceAtLeast(1)
                    }
                    moveProgressText = "处理完成，正在整理媒体索引。"
                    recentMoveTargets = (listOf(target.trim().trim('/') + "/") + recentMoveTargets).distinct().take(8)
                    context.gallerySettings.edit { it[GallerySettingKeys.recentMoveTargets] = recentMoveTargets.joinToString("\n") }
                    refresh()
                    selected = keepSelected
                    moveMessage = "移动完成：成功 $movedCount 项，待系统授权删除源文件 $partialCount 项，已在目标文件夹 $skippedCount 项，失败 $failedCount 项。"
                    moveBusy = false
                    if (partialSources.isNotEmpty() && Build.VERSION.SDK_INT >= 30) {
                        showMoveDialog = false
                        try {
                            val request = MediaStore.createDeleteRequest(context.contentResolver, partialSources)
                            trashLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(request).build())
                        } catch (_: Exception) {
                            moveMessage = "目标副本已校验，但系统删除授权未能启动；原文件仍保留。"
                        }
                    } else if (legacyActions.isNotEmpty()) {
                        showMoveDialog = false
                        legacyDeleteActions = legacyActions.drop(1)
                        nextLegacyDeleteAction = legacyActions.first()
                    } else if (keepSelected.isEmpty()) {
                        showMoveDialog = false
                    }
                }
            }
        )
    }

    if (viewerIndex >= 0 && viewerIndex < currentItems.size) {
        MediaViewer(
            items = currentItems,
            startIndex = viewerIndex,
            darkTheme = dark,
            onClose = { viewerIndex = -1 },
            onShare = { item ->
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = if (item.video) "video/*" else "image/*"; putExtra(Intent.EXTRA_STREAM, item.uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(intent, "分享"))
            },
            onMove = { item ->
                if (isProtectedPath(item.relativePath, protectedPaths)) {
                    Toast.makeText(context, "该媒体位于受保护文件夹中，不能移动。", Toast.LENGTH_SHORT).show()
                } else {
                    selected = setOf(item.uri)
                    moveMessage = ""
                    viewerIndex = -1
                    showMoveDialog = true
                }
            },
            onDelete = { item ->
                when {
                    isProtectedPath(item.relativePath, protectedPaths) -> {
                        Toast.makeText(context, "该媒体位于受保护文件夹中，不能删除。", Toast.LENGTH_SHORT).show()
                    }
                    Build.VERSION.SDK_INT >= 30 -> {
                        val request = MediaStore.createTrashRequest(context.contentResolver, listOf(item.uri), true)
                        trashLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(request).build())
                        viewerIndex = -1
                    }
                    else -> {
                        Toast.makeText(context, "当前 Android 版本不支持系统最近删除，已阻止直接删除。", Toast.LENGTH_LONG).show()
                    }
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoveTargetDialog(
    folders: List<String>,
    recentFolders: List<String>,
    protectedPaths: Set<String>,
    busy: Boolean,
    message: String,
    progress: Float,
    progressText: String,
    onDismiss: () -> Unit,
    onMove: (String) -> Unit
) {
    var searchText by remember { mutableStateOf("") }
    var targetPath by remember(recentFolders, protectedPaths) {
        mutableStateOf(recentFolders.firstOrNull { !isProtectedPath(it, protectedPaths) }.orEmpty())
    }
    var selectedTab by remember { mutableIntStateOf(if (recentFolders.isNotEmpty()) 0 else 1) }
    var browsePath by remember { mutableStateOf("") }

    val safeFolders = remember(folders, protectedPaths) {
        folders.map { it.trim().trim('/') + "/" }
            .filter { it != "/" && !isProtectedPath(it, protectedPaths) }
            .distinct()
            .sorted()
    }
    val safeRecent = remember(recentFolders, protectedPaths, safeFolders) {
        recentFolders.map { it.trim().trim('/') + "/" }
            .filter { it in safeFolders && !isProtectedPath(it, protectedPaths) }
            .distinct()
            .take(8)
    }
    val allDirectories = remember(safeFolders) {
        safeFolders.flatMap { folder ->
            val parts = folder.trim('/').split('/').filter { it.isNotBlank() }
            parts.indices.map { index -> parts.take(index + 1).joinToString("/") + "/" }
        }.distinct().sorted()
    }
    val visibleChildren = remember(allDirectories, browsePath) {
        val prefix = browsePath.trim('/').let { if (it.isBlank()) "" else "$it/" }
        allDirectories
            .filter { it.startsWith(prefix) && it != prefix }
            .mapNotNull { path ->
                path.removePrefix(prefix).substringBefore('/').takeIf { it.isNotBlank() }
            }
            .distinct()
            .sorted()
    }
    val searchResults = remember(safeFolders, searchText) {
        if (searchText.isBlank()) emptyList()
        else safeFolders.filter { it.contains(searchText.trim(), ignoreCase = true) }
    }
    val prefix = browsePath.trim('/').let { if (it.isBlank()) "" else "$it/" }

    Dialog(
        onDismissRequest = { if (!busy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
            shape = RoundedCornerShape(0.dp)
        ) {
            Column(
                Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.dp, top = 8.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss, enabled = !busy) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                    Column(Modifier.weight(1f)) {
                        Text("选择目标相册", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                        Text("选择照片或视频要移动到的位置", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (busy) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    }
                }

                OutlinedTextField(
                    value = searchText,
                    onValueChange = { searchText = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    placeholder = { Text("搜索文件夹名称或路径") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchText.isNotBlank()) {
                            IconButton(onClick = { searchText = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "清除搜索")
                            }
                        }
                    }
                )

                if (searchText.isBlank()) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                            .padding(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        listOf("最近使用", "浏览全部").forEachIndexed { index, label ->
                            val active = selectedTab == index
                            Box(
                                Modifier.weight(1f)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(if (active) MaterialTheme.colorScheme.surface else Color.Transparent)
                                    .clickable {
                                        selectedTab = index
                                        if (index == 1) browsePath = ""
                                    }
                                    .padding(vertical = 10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                                )
                            }
                        }
                    }
                }

                when {
                    searchText.isNotBlank() -> {
                        Text(
                            "搜索结果 · ${searchResults.size}",
                            Modifier.padding(start = 20.dp, top = 4.dp, bottom = 8.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 12.dp)) {
                            items(searchResults, key = { "search:$it" }) { folder ->
                                MoveFolderRow(
                                    folder = folder,
                                    selected = targetPath == folder,
                                    subtitle = folder.removeSuffix("/").substringBeforeLast("/", "内部存储"),
                                    onClick = { targetPath = folder }
                                )
                            }
                            if (searchResults.isEmpty()) item {
                                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                                    Text("没有找到匹配的文件夹", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    selectedTab == 0 -> {
                        if (safeRecent.isEmpty()) {
                            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(Icons.Default.History, null, Modifier.size(42.dp), tint = MaterialTheme.colorScheme.outline)
                                    Spacer(Modifier.height(10.dp))
                                    Text("还没有最近使用的文件夹", style = MaterialTheme.typography.titleSmall)
                                    Text("移动照片后，常用目标会显示在这里", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    TextButton(onClick = { selectedTab = 1 }) { Text("浏览全部文件夹") }
                                }
                            }
                        } else {
                            Text(
                                "最近移动到",
                                Modifier.padding(start = 20.dp, top = 4.dp, bottom = 8.dp),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            LazyColumn(
                                Modifier.weight(1f),
                                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                items(safeRecent, key = { "recent:$it" }) { folder ->
                                    val active = targetPath == folder
                                    Surface(
                                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable { targetPath = folder },
                                        shape = RoundedCornerShape(16.dp),
                                        color = if (active) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                                        tonalElevation = if (active) 1.dp else 0.dp
                                    ) {
                                        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                                            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                                                Text(folder.trimEnd('/').substringAfterLast('/').ifBlank { "内部存储" }, fontWeight = FontWeight.SemiBold)
                                                Text(folder, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            }
                                            if (active) Icon(Icons.Default.CheckCircle, "已选择", tint = MaterialTheme.colorScheme.primary)
                                            else Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    else -> {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (browsePath.isNotBlank()) {
                                TextButton(onClick = {
                                    browsePath = browsePath.trimEnd('/').substringBeforeLast('/', "").let { if (it.isBlank()) "" else "$it/" }
                                }) {
                                    Icon(Icons.Default.ArrowBack, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("上一级")
                                }
                            }
                            Column(Modifier.weight(1f)) {
                                Text("内部存储" + if (browsePath.isBlank()) "" else " / " + browsePath.trim('/').replace("/", " / "), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${visibleChildren.size} 个文件夹", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 12.dp)) {
                            items(visibleChildren, key = { "child:$prefix$it" }) { name ->
                                val childPath = prefix + name + "/"
                                val hasChildren = allDirectories.any { it.startsWith(childPath) && it != childPath }
                                val active = targetPath == childPath
                                Row(
                                    Modifier.fillMaxWidth().clickable {
                                        targetPath = childPath
                                        if (hasChildren) browsePath = childPath
                                    }.padding(horizontal = 20.dp, vertical = 13.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                                    Column(Modifier.weight(1f).padding(start = 14.dp)) {
                                        Text(name, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium)
                                        Text(childPath, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    if (active) Icon(Icons.Default.CheckCircle, "已选择", tint = MaterialTheme.colorScheme.primary)
                                    else if (hasChildren) Icon(Icons.Default.ChevronRight, "进入文件夹", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    else Icon(Icons.Default.RadioButtonUnchecked, null, tint = MaterialTheme.colorScheme.outline)
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
                            }
                            if (visibleChildren.isEmpty()) item {
                                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                                    Text("当前层级没有子文件夹", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(
                    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 16.dp, vertical = 12.dp)
                ) {
                    Text("目标位置", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    OutlinedTextField(
                        value = targetPath,
                        onValueChange = { targetPath = it },
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        placeholder = { Text("例如 Pictures/旅行/") },
                        textStyle = MaterialTheme.typography.bodyMedium
                    )
                    if (message.isNotBlank()) {
                        Text(message, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    if (busy) {
                        LinearProgressIndicator(progress = { progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                        Text(progressText.ifBlank { "正在移动，请勿关闭应用。" }, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Button(
                        onClick = { onMove(targetPath) },
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(50.dp),
                        enabled = !busy && targetPath.isNotBlank() && targetPath.split('/').none { it == ".." || it == "." },
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Icon(Icons.Default.DriveFileMove, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (busy) "正在移动…" else "移动到此文件夹")
                    }
                }
            }
        }
    }
}

@Composable
private fun MoveFolderRow(
    folder: String,
    selected: Boolean,
    subtitle: String,
    onClick: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(folder.trimEnd('/').substringAfterLast('/').ifBlank { "内部存储" }, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (selected) Icon(Icons.Default.CheckCircle, "已选择", tint = MaterialTheme.colorScheme.primary)
        else Icon(Icons.Default.RadioButtonUnchecked, null, tint = MaterialTheme.colorScheme.outline)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
}

private fun toggle(old: Set<Uri>, uri: Uri): Set<Uri> = if (old.contains(uri)) old - uri else old + uri

@OptIn(ExperimentalFoundationApi::class, FlowPreview::class)
@Composable
private fun Timeline(
    modifier: Modifier,
    media: List<MediaEntry>,
    key: String,
    isLoading: Boolean = false,
    selected: Set<Uri>,
    selectionMode: Boolean,
    showSourceAlbum: Boolean,
    albumAliases: Map<String, String>,
    timelineCache: MutableMap<String, TimelineData>,
    mediaRevision: Long,
    onSelect: (MediaEntry) -> Unit,
    onSetSelected: (Set<Uri>) -> Unit,
    onToggleGroup: (List<MediaEntry>) -> Unit,
    onOpen: (MediaEntry) -> Unit,
    onOpenFolder: (String) -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val timelineSettings by context.gallerySettings.data.collectAsState(initial = null as Preferences?)
    var timelineRestored by remember(key) { mutableStateOf(false) }
    var columns by remember(key) { mutableIntStateOf(4) }
    val level = when (columns) { 3, 4 -> TimelineLevel.DAY; 6, 8 -> TimelineLevel.MONTH; else -> TimelineLevel.YEAR }
    val listState = rememberLazyListState()
    LaunchedEffect(timelineSettings, key) {
        if (timelineRestored) return@LaunchedEffect
        val stored = timelineSettings ?: return@LaunchedEffect
        columns = (stored[GallerySettingKeys.timelineColumns(key)] ?: 4).let { saved ->
            gridStops.minByOrNull { stop -> abs(stop - saved) } ?: 4
        }
        val savedIndex = (stored[GallerySettingKeys.timelineIndex(key)] ?: 0).coerceAtLeast(0)
        val savedOffset = (stored[GallerySettingKeys.timelineOffset(key)] ?: 0).coerceAtLeast(0)
        if (savedIndex > 0 || savedOffset > 0) listState.scrollToItem(savedIndex, savedOffset)
        timelineRestored = true
    }

    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(key, media.size) {
        nowMs = System.currentTimeMillis()
    }

    var pauseThumbnails by remember(key) { mutableStateOf(false) }
    var zoomGestureTick by remember(key) { mutableIntStateOf(0) }
    var showZoomBadge by remember(key) { mutableStateOf(false) }
    var previewScale by remember(key) { mutableFloatStateOf(1f) }
    var isPinching by remember(key) { mutableStateOf(false) }

    LaunchedEffect(zoomGestureTick) {
        if (zoomGestureTick > 0) {
            pauseThumbnails = true
            showZoomBadge = true
            delay(180L)
            pauseThumbnails = false
            delay(750L)
            showZoomBadge = false
        }
    }

    var timelineData by remember(key) { mutableStateOf(TimelineData()) }
    val timelineCacheKey = remember(mediaRevision, key, level, columns, showSourceAlbum, albumAliases, nowMs) {
        "${mediaRevision}|${key}|${level.name}|${columns}|${showSourceAlbum}|${albumAliases.hashCode()}|${dayKey(nowMs)}"
    }
    LaunchedEffect(timelineCacheKey) {
        val cached = timelineCache[timelineCacheKey]
        if (cached != null) {
            timelineData = cached
        } else {
            val built = withContext(Dispatchers.Default) {
                buildTimelineData(media, level, columns, showSourceAlbum, albumAliases, nowMs)
            }
            timelineCache[timelineCacheKey] = built
            while (timelineCache.size > 4) {
                val oldestKey = timelineCache.keys.firstOrNull() ?: break
                timelineCache.remove(oldestKey)
            }
            timelineData = built
        }
    }
    val timelineItems = timelineData.items
    val headerIndices = timelineData.headerIndices
    val orderedUris = timelineData.orderedUris
    val uriOrderIndex = timelineData.uriOrderIndex

    val currentColumnsState = rememberUpdatedState(columns)
    val currentItemsState = rememberUpdatedState(timelineItems)
    val currentOrderedUris by rememberUpdatedState(orderedUris)
    val currentUriOrderIndex by rememberUpdatedState(uriOrderIndex)
    val currentSelected by rememberUpdatedState(selected)
    val currentOnSetSelected by rememberUpdatedState(onSetSelected)

    var dragAutoScrollSpeed by remember(key) { mutableFloatStateOf(0f) }
    LaunchedEffect(dragAutoScrollSpeed) {
        while (dragAutoScrollSpeed != 0f) {
            listState.scrollBy(dragAutoScrollSpeed)
            delay(16L)
        }
    }

    fun hitTestUri(offset: androidx.compose.ui.geometry.Offset): Uri? {
        val layout = listState.layoutInfo
        val itemInfo = layout.visibleItemsInfo.firstOrNull { info ->
            offset.y >= info.offset && offset.y < info.offset + info.size
        } ?: return null
        val row = currentItemsState.value.getOrNull(itemInfo.index) as? TimelineItem.PhotoRow
            ?: return null
        val cols = currentColumnsState.value.coerceAtLeast(1)
        val colWidth = layout.viewportSize.width.toFloat() / cols
        if (colWidth <= 0f) return null
        val col = (offset.x / colWidth).toInt().coerceIn(0, row.items.lastIndex)
        return row.items.getOrNull(col)?.uri
    }
    var pendingAnchorUri by remember(key) { mutableStateOf<String?>(null) }
    var pendingAnchorOffset by remember(key) { mutableIntStateOf(0) }

    fun changeColumns(next: Int) {
        if (next == currentColumnsState.value) return
        val itemsSnapshot = currentItemsState.value
        val anchorUri = listState.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { info ->
            val row = itemsSnapshot.getOrNull(info.index) as? TimelineItem.PhotoRow
            row?.items?.firstOrNull()?.uri?.toString()
        }
        pendingAnchorUri = anchorUri
        pendingAnchorOffset = listState.firstVisibleItemScrollOffset
        columns = next
    }

    LaunchedEffect(timelineRestored, key) {
        if (!timelineRestored) return@LaunchedEffect
        snapshotFlow {
            Triple(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset, columns)
        }
            .distinctUntilChanged()
            .debounce(300L)
            .collect { (index, offset, cols) ->
                context.gallerySettings.edit { stored ->
                    stored[GallerySettingKeys.timelineIndex(key)] = index
                    stored[GallerySettingKeys.timelineOffset(key)] = offset
                    stored[GallerySettingKeys.timelineColumns(key)] = cols
                }
            }
    }

    LaunchedEffect(timelineItems, columns) {
        val anchorUri = pendingAnchorUri ?: return@LaunchedEffect
        val targetIndex = timelineItems.indexOfFirst { item ->
            item is TimelineItem.PhotoRow && item.items.any { it.uri.toString() == anchorUri }
        }
        if (targetIndex >= 0) {
            listState.scrollToItem(targetIndex, pendingAnchorOffset)
        }
        pendingAnchorUri = null
    }

    val animatedPreviewScale by animateFloatAsState(
        targetValue = if (isPinching) previewScale else 1f,
        label = "timeline_pinch_scale"
    )
    val scrollScope = rememberCoroutineScope()

    Box(
        modifier
            .fillMaxSize()
            .pointerInput(key) {
                // Intercept multi-touch pinch gestures on PointerEventPass.Initial so
                // pinching works smoothly anywhere over photos, headers, or whitespace
                // while single-finger taps, long-presses, and vertical scrolling pass straight through.
                awaitEachGesture {
                    var activePinch = false
                    var accumulatedZoom = 1f
                    var previousSpan = 0f
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val pressed = event.changes.filter { it.pressed }
                        if (pressed.isEmpty()) {
                            if (activePinch) {
                                previewScale = 1f
                                isPinching = false
                            }
                            break
                        }
                        if (pressed.size >= 2) {
                            val span = (pressed[0].position - pressed[1].position).getDistance()
                            if (!activePinch) {
                                activePinch = true
                                isPinching = true
                                previousSpan = span
                                accumulatedZoom = 1f
                            } else if (previousSpan > 0f && span > 0f) {
                                accumulatedZoom *= (span / previousSpan)
                                previousSpan = span
                                previewScale = accumulatedZoom.coerceIn(0.88f, 1.14f)
                                zoomGestureTick++
                                val currentCols = currentColumnsState.value
                                if (accumulatedZoom < 0.80f) {
                                    val nextCols = gridStops.firstOrNull { it > currentCols }
                                    if (nextCols != null) {
                                        changeColumns(nextCols)
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                    accumulatedZoom = 1f
                                    previewScale = 1f
                                } else if (accumulatedZoom > 1.25f) {
                                    val nextCols = gridStops.lastOrNull { it < currentCols }
                                    if (nextCols != null) {
                                        changeColumns(nextCols)
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                    accumulatedZoom = 1f
                                    previewScale = 1f
                                }
                            }
                            event.changes.forEach { it.consume() }
                        } else if (activePinch) {
                            // Hold consumption until the remaining finger lifts to avoid stray taps or flings.
                            event.changes.forEach { it.consume() }
                        }
                    }
                }
            }
    ) {
        if (media.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (isLoading) {
                    CircularProgressIndicator(strokeWidth = 2.5.dp, modifier = Modifier.size(32.dp))
                } else {
                    Text("没有找到媒体", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = animatedPreviewScale
                        scaleY = animatedPreviewScale
                    }
                    .pointerInput(key) {
                        var startIdx = -1
                        var selectTarget = true
                        var baseSelected = emptySet<Uri>()
                        val edgePx = 64.dp.toPx()
                        val maxScrollPx = 18.dp.toPx()

                        fun updateRange(position: androidx.compose.ui.geometry.Offset) {
                            if (startIdx < 0) return
                            val currentUri = hitTestUri(position) ?: return
                            val currentIdx = currentUriOrderIndex[currentUri] ?: return
                            val list = currentOrderedUris
                            val from = minOf(startIdx, currentIdx).coerceIn(0, (list.size - 1).coerceAtLeast(0))
                            val to = maxOf(startIdx, currentIdx).coerceIn(0, (list.size - 1).coerceAtLeast(0))
                            if (from <= to && list.isNotEmpty()) {
                                val range = list.subList(from, to + 1)
                                currentOnSetSelected(
                                    if (selectTarget) baseSelected + range else baseSelected - range
                                )
                            }
                        }

                        detectDragGesturesAfterLongPress(
                            onDragStart = { startOffset ->
                                val uri = hitTestUri(startOffset)
                                val idx = uri?.let { currentUriOrderIndex[it] }
                                if (uri != null && idx != null) {
                                    startIdx = idx
                                    baseSelected = currentSelected
                                    selectTarget = !baseSelected.contains(uri)
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    updateRange(startOffset)
                                }
                            },
                            onDragEnd = {
                                startIdx = -1
                                dragAutoScrollSpeed = 0f
                            },
                            onDragCancel = {
                                startIdx = -1
                                dragAutoScrollSpeed = 0f
                            },
                            onDrag = { change, _ ->
                                if (startIdx >= 0) {
                                    change.consume()
                                    val y = change.position.y
                                    val height = listState.layoutInfo.viewportSize.height.toFloat()
                                    dragAutoScrollSpeed = when {
                                        y < edgePx -> -maxScrollPx * ((edgePx - y) / edgePx).coerceIn(0.25f, 1f)
                                        y > height - edgePx -> maxScrollPx * ((y - (height - edgePx)) / edgePx).coerceIn(0.25f, 1f)
                                        else -> 0f
                                    }
                                    updateRange(change.position)
                                }
                            }
                        )
                    },
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                if (timelineItems.isEmpty() && media.isNotEmpty()) {
                    item {
                        Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(strokeWidth = 2.5.dp, modifier = Modifier.size(32.dp))
                        }
                    }
                }
                items(
                    items = timelineItems,
                    key = { it.key },
                    contentType = { if (it is TimelineItem.Header) 0 else 1 }
                ) { rowItem ->
                    when (rowItem) {
                        is TimelineItem.Header -> {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, end = 12.dp, top = 16.dp, bottom = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        rowItem.title,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onBackground,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "  |  ",
                                        fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.outlineVariant
                                    )
                                    Text(
                                        rowItem.countLabel,
                                        fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }
                                if (selectionMode) {
                                    val state = when {
                                        rowItem.entries.all { selected.contains(it.uri) } ->
                                            androidx.compose.ui.state.ToggleableState.On
                                        rowItem.entries.any { selected.contains(it.uri) } ->
                                            androidx.compose.ui.state.ToggleableState.Indeterminate
                                        else -> androidx.compose.ui.state.ToggleableState.Off
                                    }
                                    TriStateCheckbox(
                                        state = state,
                                        onClick = { onToggleGroup(rowItem.entries) },
                                        modifier = Modifier.size(28.dp)
                                    )
                                } else if (rowItem.folderPath != null && !rowItem.folderLabel.isNullOrBlank()) {
                                    Row(
                                        Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable { onOpenFolder(rowItem.folderPath) }
                                            .padding(start = 8.dp, top = 4.dp, bottom = 4.dp, end = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            "来自${rowItem.folderLabel}",
                                            fontSize = 13.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Icon(
                                            Icons.Default.ChevronRight,
                                            contentDescription = "打开相册",
                                            modifier = Modifier.size(16.dp),
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                        is TimelineItem.PhotoRow -> {
                            MediaGridRow(
                                row = rowItem.items,
                                columns = columns,
                                selected = selected,
                                selectionMode = selectionMode,
                                pauseThumbnails = pauseThumbnails,
                                onSelect = onSelect,
                                onOpen = onOpen
                            )
                        }
                    }
                }
            }

            if (!selectionMode) {
                TimelineFastScrollbar(
                    modifier = Modifier.align(Alignment.CenterEnd),
                    listState = listState,
                    totalItems = timelineItems.size,
                    headerIndices = headerIndices,
                    onScrollTo = { index ->
                        scrollScope.launch { listState.scrollToItem(index) }
                    }
                )
            }
        }

        AnimatedVisibility(
            visible = showZoomBadge,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.85f)
            ) {
                Text(
                    "${columns} 列 · ${when (level) { TimelineLevel.DAY -> "日"; TimelineLevel.MONTH -> "月"; TimelineLevel.YEAR -> "年" }}视图",
                    Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    color = MaterialTheme.colorScheme.inverseOnSurface,
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }
    }
}

@Composable
private fun TimelineFastScrollbar(
    modifier: Modifier,
    listState: LazyListState,
    totalItems: Int,
    headerIndices: List<Pair<Int, String>>,
    onScrollTo: (Int) -> Unit
) {
    val density = LocalDensity.current
    var trackHeightPx by remember { mutableIntStateOf(0) }
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var showBubble by remember { mutableStateOf(false) }
    var activeLabel by remember { mutableStateOf("") }
    var hideBubbleTick by remember { mutableIntStateOf(0) }
    var scrollbarVisible by remember { mutableStateOf(false) }

    LaunchedEffect(listState.isScrollInProgress, isDragging) {
        if (listState.isScrollInProgress || isDragging) {
            scrollbarVisible = true
        } else if (scrollbarVisible) {
            delay(1200L)
            scrollbarVisible = false
        }
    }

    LaunchedEffect(hideBubbleTick, isDragging) {
        if (!isDragging && hideBubbleTick > 0) {
            delay(650L)
            showBubble = false
        }
    }

    val canScroll by remember(totalItems) {
        derivedStateOf {
            totalItems > 1 && listState.layoutInfo.totalItemsCount > listState.layoutInfo.visibleItemsInfo.size
        }
    }
    if (!canScroll) return

    val scrollFraction by remember(totalItems) {
        derivedStateOf {
            val layout = listState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
            val maxIndex = (layout.totalItemsCount - 1).coerceAtLeast(1)
            (listState.firstVisibleItemIndex.toFloat() / maxIndex).coerceIn(0f, 1f)
        }
    }

    val thumbHeightDp = if (isDragging) 52.dp else 44.dp
    val thumbHeightPx = with(density) { thumbHeightDp.toPx() }
    val maxThumbTop = (trackHeightPx - thumbHeightPx).coerceAtLeast(1f)
    val displayFraction = if (isDragging) dragFraction else scrollFraction
    val thumbTopPx = (displayFraction * maxThumbTop).roundToInt()
    val currentTotalItems by rememberUpdatedState(totalItems)
    val currentHeaders by rememberUpdatedState(headerIndices)

    fun jumpToY(yPx: Float) {
        if (trackHeightPx <= 0 || currentTotalItems <= 0) return
        val fraction = ((yPx - thumbHeightPx / 2f) / maxThumbTop).coerceIn(0f, 1f)
        dragFraction = fraction
        val target = (fraction * (currentTotalItems - 1).coerceAtLeast(0))
            .roundToInt().coerceIn(0, currentTotalItems - 1)
        onScrollTo(target)
        activeLabel = currentHeaders.lastOrNull { it.first <= target }?.second
            ?: currentHeaders.firstOrNull()?.second.orEmpty()
        showBubble = activeLabel.isNotBlank()
    }

    // Keep this full-height hit area composed even while the visual scrollbar is hidden.
    Box(modifier = modifier.fillMaxHeight()) {
        Box(
            Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(36.dp)
                .onSizeChanged { trackHeightPx = it.height }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        jumpToY(offset.y)
                        hideBubbleTick++
                    }
                }
                .pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onDragStart = { offset ->
                            isDragging = true
                            jumpToY(offset.y)
                        },
                        onDragEnd = {
                            isDragging = false
                            hideBubbleTick++
                        },
                        onDragCancel = {
                            isDragging = false
                            hideBubbleTick++
                        },
                        onVerticalDrag = { change, _ ->
                            change.consume()
                            jumpToY(change.position.y)
                        }
                    )
                }
        ) {
            AnimatedVisibility(
                visible = scrollbarVisible || isDragging,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier.fillMaxSize()
            ) {
                Box(Modifier.fillMaxSize()) {
                    Box(
                        Modifier
                            .align(Alignment.CenterEnd)
                            .padding(end = 5.dp, top = 4.dp, bottom = 4.dp)
                            .fillMaxHeight()
                            .width(if (isDragging) 3.dp else 2.dp)
                            .clip(CircleShape)
                            .background(
                                MaterialTheme.colorScheme.onSurface.copy(
                                    alpha = if (isDragging) 0.16f else 0.08f
                                )
                            )
                    )
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .offset { IntOffset(x = 0, y = thumbTopPx) }
                            .padding(end = if (isDragging) 3.dp else 4.dp)
                            .width(if (isDragging) 7.dp else 4.dp)
                            .height(thumbHeightDp)
                            .clip(CircleShape)
                            .background(
                                if (isDragging) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.42f)
                            )
                    )
                }
            }

            AnimatedVisibility(
                visible = showBubble && activeLabel.isNotBlank() && (scrollbarVisible || isDragging),
                enter = fadeIn(),
                exit = fadeOut()
            ) {
                Surface(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset {
                            val bubbleHeight = with(density) { 36.dp.toPx() }
                            val y = (thumbTopPx + thumbHeightPx / 2f - bubbleHeight / 2f)
                                .coerceIn(0f, (trackHeightPx - bubbleHeight).coerceAtLeast(0f))
                            IntOffset(x = -with(density) { 42.dp.toPx() }.roundToInt(), y = y.roundToInt())
                        },
                    shape = RoundedCornerShape(18.dp),
                    color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.92f),
                    shadowElevation = 3.dp
                ) {
                    Text(
                        activeLabel,
                        Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        color = MaterialTheme.colorScheme.inverseOnSurface,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaGridRow(
    row: List<MediaEntry>,
    columns: Int,
    selected: Set<Uri>,
    selectionMode: Boolean,
    pauseThumbnails: Boolean,
    onSelect: (MediaEntry) -> Unit,
    onOpen: (MediaEntry) -> Unit
) {
    val haptic = LocalHapticFeedback.current
    Row(Modifier.fillMaxWidth()) {
        row.forEach { item ->
            val isSelected = selected.contains(item.uri)
            val tileScale by animateFloatAsState(
                targetValue = if (isSelected) 0.92f else 1f,
                label = "media_tile_scale"
            )
            Box(
                Modifier
                    .weight(1f)
                    .aspectRatio(1f)
                    .padding(0.75.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
                    .combinedClickable(
                        onClick = { if (selectionMode) onSelect(item) else onOpen(item) },
                        onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onSelect(item)
                        }
                    )
            ) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = tileScale
                            scaleY = tileScale
                        }
                ) {
                    if (pauseThumbnails) {
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant))
                    } else {
                        AsyncImage(
                            model = item.uri,
                            contentDescription = item.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    if (item.video && columns <= 6) {
                        Surface(
                            Modifier.align(Alignment.BottomEnd).padding(3.dp),
                            color = Color.Black.copy(alpha = 0.58f),
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text(
                                "▶ ${formatDuration(item.duration)}",
                                Modifier.padding(horizontal = 4.dp, vertical = 1.5.dp),
                                color = Color.White,
                                fontSize = 10.sp
                            )
                        }
                    } else if (item.gif && columns <= 6) {
                        Surface(
                            Modifier.align(Alignment.BottomEnd).padding(3.dp),
                            color = Color.Black.copy(alpha = 0.58f),
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text(
                                "GIF",
                                Modifier.padding(horizontal = 4.dp, vertical = 1.5.dp),
                                color = Color.White,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                    if (isSelected) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.22f))
                                .border(2.dp, MaterialTheme.colorScheme.primary)
                        )
                    }
                }
                if (selectionMode) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(5.dp)
                            .size(21.dp)
                            .clip(CircleShape)
                            .background(
                                if (isSelected) MaterialTheme.colorScheme.primary
                                else Color.Black.copy(alpha = 0.28f)
                            )
                            .border(
                                width = 1.5.dp,
                                color = if (isSelected) MaterialTheme.colorScheme.primary else Color.White,
                                shape = CircleShape
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        if (isSelected) {
                            Icon(
                                Icons.Default.Check,
                                contentDescription = "已选中",
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }
        }
        repeat((columns - row.size).coerceAtLeast(0)) { Spacer(Modifier.weight(1f)) }
    }
}

private fun formatDuration(ms: Long): String {
    val sec = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(sec / 60, sec % 60)
}

private typealias AlbumListEntry = Triple<String, String, List<MediaEntry>>

private class AlbumPageIndex(
    val albums: List<AlbumListEntry> = emptyList(),
    val pinned: List<AlbumListEntry> = emptyList(),
    val normal: List<AlbumListEntry> = emptyList()
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumsPage(
    modifier: Modifier, media: List<MediaEntry>, search: String, onSearch: (String) -> Unit,
    pinned: Set<String>, onPin: (String) -> Unit, onOpen: (String) -> Unit,
    onSpecial: (SpecialAlbum) -> Unit, grid: Int, onGrid: (Int) -> Unit,
    listMode: Boolean, onListMode: (Boolean) -> Unit, sort: String, onSort: (String) -> Unit,
    onTheme: (String) -> Unit,
    protectedPaths: Set<String>, onProtectionChange: (String, Boolean) -> Unit,
    onFolderChanged: () -> Unit, onFolderRenamed: (String, String) -> Unit,
    albumIndexCache: MutableMap<String, AlbumPageIndex>, mediaRevision: Long
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val albumDao = remember(context) { GalleryDatabase.get(context).albumMetadataDao() }
    val customFolderDao = remember(context) { GalleryDatabase.get(context).customFolderDao() }
    val albumMetadata by albumDao.observeAll().collectAsState(initial = emptyList())
    val customFolders by customFolderDao.observeAll().collectAsState(initial = emptyList())
    val filteredCustomFolders = customFolders.filter { it.displayName.contains(search, true) || it.documentUri.contains(search, true) }
    var customFolderRenameTarget by remember { mutableStateOf<CustomFolderEntity?>(null) }
    var customFolderRenameDraft by remember { mutableStateOf("") }
    var customFolderDeleteTarget by remember { mutableStateOf<CustomFolderEntity?>(null) }
    var showSort by remember { mutableStateOf(false) }
    var showProtection by remember { mutableStateOf(false) }
    var showCreateFolder by remember { mutableStateOf(false) }
    var createFolderName by remember { mutableStateOf("") }
    var deleteTargetPath by remember { mutableStateOf<String?>(null) }
    var folderActionStatus by remember { mutableStateOf("") }
    val folderDeleteLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        onFolderChanged()
        deleteTargetPath = null
    }
    val folderParentLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { treeUri ->
        if (treeUri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                val name = createFolderName.trim()
                if (name.isNotBlank() && !name.contains('/') && !name.contains('\\')) {
                    val created = android.provider.DocumentsContract.createDocument(
                        context.contentResolver, treeUri,
                        android.provider.DocumentsContract.Document.MIME_TYPE_DIR, name
                    )
                    if (created != null) {
                        scope.launch { customFolderDao.upsert(CustomFolderEntity(created.toString(), treeUri.toString(), name)) }
                        folderActionStatus = "文件夹已创建并保存到本地列表。"
                    } else {
                        folderActionStatus = "创建失败，请检查所选位置是否支持新建目录。"
                    }
                } else folderActionStatus = "文件夹名称不能为空，也不能包含路径分隔符。"
            } catch (e: Exception) {
                folderActionStatus = "创建失败：${e.message ?: "无法访问所选位置"}"
            }
        }
        showCreateFolder = true
    }
    var physicalRenamePath by remember { mutableStateOf<String?>(null) }
    var physicalRenameDraft by remember { mutableStateOf("") }
    var pendingRenameEntries by remember { mutableStateOf<List<MediaEntry>>(emptyList()) }
    var renameStatus by remember { mutableStateOf("") }
    val folderRenameLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val oldPath = physicalRenamePath
            val newName = physicalRenameDraft.trim().trim('/')
            if (oldPath != null && newName.isNotBlank()) {
                val parent = oldPath.trimEnd('/').substringBeforeLast('/', "")
                val newPath = if (parent.isBlank()) "$newName/" else "$parent/$newName/"
                val movedEntries = mutableListOf<MediaEntry>()
                var failed = 0
                pendingRenameEntries.forEach { entry ->
                    try {
                        val values = ContentValues().apply { put(MediaStore.MediaColumns.RELATIVE_PATH, newPath) }
                        if (context.contentResolver.update(entry.uri, values, null, null) > 0) {
                            movedEntries += entry
                        } else {
                            failed++
                        }
                    } catch (_: Exception) {
                        failed++
                    }
                }
                if (failed == 0) {
                    scope.launch {
                        val oldMetadata = albumDao.find(oldPath)
                        val newMetadata = albumDao.find(newPath)
                        if (oldMetadata != null) {
                            albumDao.upsert(
                                (newMetadata ?: oldMetadata).copy(
                                    path = newPath,
                                    alias = oldMetadata.alias.ifBlank { newMetadata?.alias.orEmpty() },
                                    coverUri = oldMetadata.coverUri.ifBlank { newMetadata?.coverUri.orEmpty() },
                                    manualOrder = if (oldMetadata.manualOrder != Int.MAX_VALUE) oldMetadata.manualOrder else newMetadata?.manualOrder ?: Int.MAX_VALUE
                                )
                            )
                            albumDao.delete(oldPath)
                        }
                    }
                    onFolderRenamed(oldPath, newPath)
                    renameStatus = "已重命名文件夹，成功更新 ${movedEntries.size} 项。"
                } else {
                    var rollbackFailed = 0
                    movedEntries.asReversed().forEach { entry ->
                        try {
                            val rollback = ContentValues().apply {
                                put(MediaStore.MediaColumns.RELATIVE_PATH, oldPath)
                            }
                            if (context.contentResolver.update(entry.uri, rollback, null, null) <= 0) {
                                rollbackFailed++
                            }
                        } catch (_: Exception) {
                            rollbackFailed++
                        }
                    }
                    renameStatus = if (rollbackFailed == 0) {
                        "重命名失败，已回滚 ${movedEntries.size} 项；另有 $failed 项未修改。"
                    } else {
                        "重命名部分失败：${movedEntries.size - rollbackFailed} 项已回滚，$rollbackFailed 项回滚失败，$failed 项未修改。请检查文件夹。"
                    }
                }
                onFolderChanged()
            }
        } else {
            renameStatus = "系统未授予文件夹重命名权限，原文件未修改。"
        }
    }
    val albumSettings by context.gallerySettings.data.collectAsState(initial = null as Preferences?)
    var aliases by remember { mutableStateOf(emptyMap<String, String>()) }
    var renamePath by remember { mutableStateOf<String?>(null) }
    var aliasDraft by remember { mutableStateOf("") }
    var coverTargetPath by remember { mutableStateOf<String?>(null) }
    var manualOrder by remember { mutableStateOf(emptyList<String>()) }
    var covers by remember { mutableStateOf(emptyMap<String, String>()) }
    LaunchedEffect(albumMetadata) {
        aliases = albumMetadata.filter { it.alias.isNotBlank() }.associate { it.path to it.alias }
        covers = albumMetadata.filter { it.coverUri.isNotBlank() }.associate { it.path to it.coverUri }
        manualOrder = albumMetadata.filter { it.manualOrder != Int.MAX_VALUE }.sortedBy { it.manualOrder }.map { it.path }
    }
    LaunchedEffect(albumSettings) {
        val stored = albumSettings ?: return@LaunchedEffect
        val existing = albumDao.observeAll().first()
        if (existing.isEmpty()) {
            fun decodeMap(raw: String): Map<String, String> = runCatching {
                val json = JSONObject(raw)
                buildMap { val keys = json.keys(); while (keys.hasNext()) { val key = keys.next(); put(key, json.optString(key)) } }
            }.getOrDefault(emptyMap())
            val oldAliases = decodeMap(stored[GallerySettingKeys.albumAliases] ?: "{}")
            val oldCovers = decodeMap(stored[GallerySettingKeys.albumCovers] ?: "{}")
            val oldOrder = stored[GallerySettingKeys.albumManualOrder].orEmpty().split("\n").filter { it.isNotBlank() }
            val paths = (oldAliases.keys + oldCovers.keys + oldOrder).distinct()
            if (paths.isNotEmpty()) albumDao.upsertAll(paths.map { path ->
                AlbumMetadata(path, oldAliases[path].orEmpty(), oldCovers[path].orEmpty(), oldOrder.indexOf(path).let { if (it < 0) Int.MAX_VALUE else it })
            })
        }
    }
    fun saveAlias(path: String, alias: String) {
        val updated = aliases.toMutableMap()
        if (alias.isBlank()) updated.remove(path) else updated[path] = alias.trim()
        aliases = updated
        val json = JSONObject()
        updated.forEach { (key, value) -> json.put(key, value) }
        scope.launch {
            val existing = albumDao.find(path) ?: AlbumMetadata(path)
            albumDao.upsert(existing.copy(alias = updated[path].orEmpty()))
        }
    }
    fun saveCover(path: String, uri: String) {
        val updated = covers.toMutableMap()
        updated[path] = uri
        covers = updated
        val json = JSONObject()
        updated.forEach { (key, value) -> json.put(key, value) }
        scope.launch {
            val existing = albumDao.find(path) ?: AlbumMetadata(path)
            albumDao.upsert(existing.copy(coverUri = uri))
        }
    }
    fun moveAlbum(path: String, direction: Int) {
        val ranks = manualOrder.withIndex().associate { it.value to it.index }
        val paths = media.map { it.relativePath }.distinct().sortedBy { ranks[it] ?: Int.MAX_VALUE }.toMutableList()
        val index = paths.indexOf(path)
        val next = index + direction
        if (index < 0 || next !in paths.indices) return
        val value = paths.removeAt(index)
        paths.add(next, value)
        manualOrder = paths
        scope.launch {
            paths.forEachIndexed { index, folderPath ->
                val existing = albumDao.find(folderPath) ?: AlbumMetadata(folderPath)
                albumDao.upsert(existing.copy(manualOrder = index))
            }
        }
    }
    val albumIndexCacheKey = remember(mediaRevision, aliases, search, sort, manualOrder, pinned) {
        val aliasKey = aliases.entries.sortedBy { it.key }.joinToString("\u0001") { "${it.key}\u0000${it.value}" }
        "${mediaRevision}|${search}|${sort}|${aliasKey}|${manualOrder.joinToString("\u0001")}|${pinned.sorted().joinToString("\u0001")}"
    }
    var albumPageIndex by remember(albumIndexCacheKey) {
        mutableStateOf(albumIndexCache[albumIndexCacheKey] ?: AlbumPageIndex())
    }
    var albumIndexLoading by remember { mutableStateOf(false) }
    LaunchedEffect(albumIndexCacheKey) {
        val cached = albumIndexCache[albumIndexCacheKey]
        if (cached != null) {
            albumPageIndex = cached
            albumIndexLoading = false
        } else {
            albumIndexLoading = true
            val result = withContext(Dispatchers.Default) {
                val allAlbums = media.groupBy { it.relativePath }.map { (path, entries) ->
                    Triple(path, aliases[path] ?: path.trimEnd('/').substringAfterLast('/').ifBlank { "根目录" }, entries)
                }
                val filteredAlbums = allAlbums.filter { album ->
                    album.first.contains(search, true) ||
                        album.second.contains(search, true) ||
                        album.third.any { item -> item.name.contains(search, true) }
                }
                val orderedAlbums = when (sort) {
                    "count_desc" -> filteredAlbums.sortedByDescending { it.third.size }
                    "count_asc" -> filteredAlbums.sortedBy { it.third.size }
                    "name_asc" -> filteredAlbums.sortedBy { it.second.lowercase(Locale.ROOT) }
                    "name_desc" -> filteredAlbums.sortedByDescending { it.second.lowercase(Locale.ROOT) }
                    else -> {
                        val ranks = manualOrder.withIndex().associate { it.value to it.index }
                        filteredAlbums.sortedBy { ranks[it.first] ?: Int.MAX_VALUE }
                    }
                }
                AlbumPageIndex(
                    albums = allAlbums,
                    pinned = orderedAlbums.filter { it.first in pinned },
                    normal = orderedAlbums.filterNot { it.first in pinned }
                )
            }
            albumIndexCache[albumIndexCacheKey] = result
            while (albumIndexCache.size > 3) {
                val oldestKey = albumIndexCache.keys.firstOrNull() ?: break
                albumIndexCache.remove(oldestKey)
            }
            albumPageIndex = result
            albumIndexLoading = false
        }
    }
    val albums = albumPageIndex.albums
    val top = albumPageIndex.pinned
    val normal = albumPageIndex.normal
    Column(modifier.fillMaxSize()) {
        OutlinedTextField(search, onSearch, Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), placeholder = { Text("搜索相册、文件夹或文件名") }, leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true, shape = RoundedCornerShape(28.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("置顶相册", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            IconButton(onClick = { showProtection = true }) { Icon(Icons.Default.Shield, "文件夹保护") }
            IconButton(onClick = { showCreateFolder = true; createFolderName = ""; folderActionStatus = "" }) { Icon(Icons.Default.CreateNewFolder, "新建文件夹") }
            IconButton(onClick = { showSort = true }) { Icon(Icons.Default.Sort, "排序") }
            IconButton(onClick = { onListMode(!listMode) }) { Icon(if (listMode) Icons.Default.GridView else Icons.Default.ViewList, "切换布局") }
        }
        LazyColumn(contentPadding = PaddingValues(bottom = 18.dp)) {
            if (albumIndexLoading && media.isNotEmpty()) {
                item(key = "album_index_loading") {
                    Box(
                        Modifier.fillMaxWidth().padding(vertical = 18.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(strokeWidth = 2.5.dp, modifier = Modifier.size(24.dp))
                    }
                }
            }
            if (filteredCustomFolders.isNotEmpty()) {
                item { Text("自建文件夹", Modifier.padding(start = 16.dp, top = 14.dp, bottom = 6.dp), fontWeight = FontWeight.SemiBold) }
                items(filteredCustomFolders, key = { "custom_" + it.documentUri }) { folder ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Folder, null, Modifier.padding(horizontal = 8.dp), tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f)) {
                            Text(folder.displayName, maxLines = 1)
                            Text("用户创建的本地目录", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = {
                            try {
                                val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(folder.documentUri), android.provider.DocumentsContract.Document.MIME_TYPE_DIR)
                                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                                context.startActivity(intent)
                            } catch (_: Exception) {
                                android.widget.Toast.makeText(context, "当前设备没有可打开此目录的文件管理器。", android.widget.Toast.LENGTH_LONG).show()
                            }
                        }) { Icon(Icons.Default.FolderOpen, "打开自建文件夹") }
                        IconButton(onClick = { customFolderRenameTarget = folder; customFolderRenameDraft = folder.displayName }) { Icon(Icons.Default.Edit, "重命名自建文件夹") }
                        IconButton(onClick = { customFolderDeleteTarget = folder }) { Icon(Icons.Default.DeleteOutline, "删除自建文件夹") }
                    }
                }
            }
            if (top.isNotEmpty()) {
                if (listMode) items(top, key = { "p_${it.first}" }) { AlbumRow(it, true, onOpen, onPin, { path ->
                    renamePath = path
                    aliasDraft = aliases[path].orEmpty()
                }, { path -> coverTargetPath = path }, { path -> deleteTargetPath = path }, { path, direction -> moveAlbum(path, direction) }, covers[it.first]) }
                else items(top.chunked(grid)) { row -> AlbumCoverRow(row, grid, onOpen, onPin, pinned, { path ->
                    renamePath = path
                    aliasDraft = aliases[path].orEmpty()
                }, { path -> coverTargetPath = path }, { path -> deleteTargetPath = path }, { path, direction -> moveAlbum(path, direction) }, covers) }
            }
            item { Text("快捷入口", Modifier.padding(start = 16.dp, top = 18.dp, bottom = 8.dp), fontWeight = FontWeight.SemiBold) }
            item { SpecialRow("全部照片", "按日期和来源文件夹查看", Icons.Default.Collections) { onSpecial(SpecialAlbum.ALL) } }
            item { SpecialRow("全部视频", "视频媒体", Icons.Default.Videocam) { onSpecial(SpecialAlbum.VIDEO) } }
            item { SpecialRow("全部动图", "GIF 等独立动图", Icons.Default.Gif) { onSpecial(SpecialAlbum.GIF) } }
            item { SpecialRow("最近删除", "系统媒体回收站", Icons.Default.DeleteOutline) { onSpecial(SpecialAlbum.TRASH) } }
            item {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("全部相册", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = { onGrid(if (grid == 4) 2 else grid + 1) }) { Text("${grid}列") }
                }
            }
            if (listMode) items(normal, key = { "n_${it.first}" }) { AlbumRow(it, false, onOpen, onPin, { path ->
                renamePath = path
                aliasDraft = aliases[path].orEmpty()
            }, { path -> coverTargetPath = path }, { path -> deleteTargetPath = path }, { path, direction -> moveAlbum(path, direction) }, covers[it.first]) }
            else items(normal.chunked(grid)) { row -> AlbumCoverRow(row, grid, onOpen, onPin, pinned, { path ->
                renamePath = path
                aliasDraft = aliases[path].orEmpty()
            }, { path -> coverTargetPath = path }, { path -> deleteTargetPath = path }, { path, direction -> moveAlbum(path, direction) }, covers) }
            item {
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { onTheme("light") }) { Text("浅色") }
                    TextButton(onClick = { onTheme("dark") }) { Text("深色") }
                    TextButton(onClick = { onTheme("system") }) { Text("跟随系统") }
                }
            }
        }
    }
    if (renamePath != null) {
        AlertDialog(
            onDismissRequest = { renamePath = null },
            title = { Text("设置相册别名") },
            text = {
                Column {
                    Text("原始路径：${renamePath}")
                    if (isProtectedPath(renamePath.orEmpty(), protectedPaths)) {
                        Text("该文件夹或其上级目录已受保护，不能重命名。", color = MaterialTheme.colorScheme.error)
                    } else {
                        TextButton(onClick = {
                            physicalRenamePath = renamePath
                            physicalRenameDraft = renamePath?.trimEnd('/')?.substringAfterLast('/').orEmpty()
                            renameStatus = ""
                            renamePath = null
                        }) { Text("重命名实际文件夹") }
                    }
                    OutlinedTextField(
                        value = aliasDraft,
                        onValueChange = { aliasDraft = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("留空则使用文件夹原名") }
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    renamePath?.let { saveAlias(it, aliasDraft) }
                    renamePath = null
                }) { Text("保存") }
            },
            dismissButton = { TextButton(onClick = { renamePath = null }) { Text("取消") } }
        )
    }
    if (customFolderRenameTarget != null) AlertDialog(
        onDismissRequest = { customFolderRenameTarget = null },
        title = { Text("重命名自建文件夹") },
        text = { OutlinedTextField(value = customFolderRenameDraft, onValueChange = { customFolderRenameDraft = it }, singleLine = true, label = { Text("新名称") }) },
        confirmButton = {
            TextButton(enabled = customFolderRenameDraft.isNotBlank(), onClick = {
                val target = customFolderRenameTarget
                if (target != null) scope.launch {
                    try {
                        val renamed = android.provider.DocumentsContract.renameDocument(context.contentResolver, Uri.parse(target.documentUri), customFolderRenameDraft.trim())
                        if (renamed != null) {
                            customFolderDao.upsert(CustomFolderEntity(renamed.toString(), target.treeUri, customFolderRenameDraft.trim(), target.createdAt))
                            customFolderDao.delete(target.documentUri)
                        } else folderActionStatus = "系统文件提供方未能重命名该目录。"
                    } catch (error: Exception) { folderActionStatus = "重命名失败：" + (error.message ?: "无法访问目录") }
                }
                customFolderRenameTarget = null
            }) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = { customFolderRenameTarget = null }) { Text("取消") } }
    )
    if (customFolderDeleteTarget != null) AlertDialog(
        onDismissRequest = { customFolderDeleteTarget = null },
        title = { Text("删除自建文件夹") },
        text = { Text("为避免误删媒体，只允许删除空文件夹。请先在文件管理器中移走其中的文件。") },
        confirmButton = {
            TextButton(onClick = {
                val target = customFolderDeleteTarget
                if (target != null) scope.launch {
                    try {
                        val tree = Uri.parse(target.treeUri)
                        val document = Uri.parse(target.documentUri)
                        val children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, android.provider.DocumentsContract.getDocumentId(document))
                        val hasChildren = context.contentResolver.query(children, arrayOf(android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { it.moveToFirst() } ?: true
                        if (hasChildren) {
                            folderActionStatus = "该目录非空或无法确认是否为空，已阻止删除。"
                        } else if (android.provider.DocumentsContract.deleteDocument(context.contentResolver, document)) {
                            customFolderDao.delete(target.documentUri)
                            folderActionStatus = "空文件夹已删除。"
                        } else folderActionStatus = "系统文件提供方未能删除该目录。"
                    } catch (error: Exception) { folderActionStatus = "删除失败：" + (error.message ?: "无法访问目录") }
                }
                customFolderDeleteTarget = null
            }) { Text("删除空文件夹") }
        },
        dismissButton = { TextButton(onClick = { customFolderDeleteTarget = null }) { Text("取消") } }
    )
    if (folderActionStatus.isNotBlank() && !showCreateFolder) {
        LaunchedEffect(folderActionStatus) {
            android.widget.Toast.makeText(context, folderActionStatus, android.widget.Toast.LENGTH_LONG).show()
        }
    }
    if (showCreateFolder) AlertDialog(
        onDismissRequest = { showCreateFolder = false; folderActionStatus = "" },
        title = { Text("新建文件夹") },
        text = {
            Column {
                Text("选择一个存储位置作为父目录，然后在其中创建新文件夹。")
                OutlinedTextField(
                    value = createFolderName, onValueChange = { createFolderName = it },
                    singleLine = true, label = { Text("文件夹名称") },
                    modifier = Modifier.fillMaxWidth()
                )
                if (folderActionStatus.isNotBlank()) Text(folderActionStatus, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = createFolderName.isNotBlank(), onClick = {
                folderActionStatus = ""
                folderParentLauncher.launch(null)
            }) { Text("选择父目录并创建") }
        },
        dismissButton = { TextButton(onClick = { showCreateFolder = false }) { Text("取消") } }
    )
    if (deleteTargetPath != null) {
        val target = albums.firstOrNull { it.first == deleteTargetPath }
        AlertDialog(
            onDismissRequest = { deleteTargetPath = null },
            title = { Text("删除文件夹内容") },
            text = {
                Column {
                    Text("文件夹：$deleteTargetPath")
                    Text("此操作会将其中 ${target?.third?.size ?: 0} 项媒体移入系统最近删除，不会直接永久删除。")
                    if (isProtectedPath(deleteTargetPath.orEmpty(), protectedPaths)) Text("该文件夹或其上级目录已受保护，不能删除。", color = MaterialTheme.colorScheme.error)
                    if (Build.VERSION.SDK_INT < 30) Text("当前 Android 版本不支持此应用内回收站操作。")
                }
            },
            confirmButton = {
                TextButton(
                    enabled = target != null && target.third.isNotEmpty() && !isProtectedPath(deleteTargetPath.orEmpty(), protectedPaths) && Build.VERSION.SDK_INT >= 30,
                    onClick = {
                        val entries = target?.third.orEmpty()
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            try {
                                val request = MediaStore.createTrashRequest(context.contentResolver, entries.map { it.uri }, true)
                                folderDeleteLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(request).build())
                            } catch (e: Exception) {
                                folderActionStatus = "无法请求系统回收站权限：${e.message ?: "未知错误"}"
                            }
                        } else {
                            folderActionStatus = "Android 11 以下版本不支持系统最近删除功能。"
                        }
                    }
                ) { Text("移入最近删除") }
            },
            dismissButton = { TextButton(onClick = { deleteTargetPath = null }) { Text("取消") } }
        )
    }
    if (physicalRenamePath != null) {
        AlertDialog(
            onDismissRequest = { physicalRenamePath = null; renameStatus = "" },
            title = { Text("重命名实际文件夹") },
            text = {
                Column {
                    Text("原路径：$physicalRenamePath", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = physicalRenameDraft,
                        onValueChange = { physicalRenameDraft = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("新的文件夹名称") }
                    )
                    if (renameStatus.isNotBlank()) Text(renameStatus, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                    Text("此操作需要 Android 11 或更高版本的系统授权，并逐项更新该文件夹内媒体的存储路径。", Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(
                    enabled = Build.VERSION.SDK_INT >= 30 && physicalRenameDraft.isNotBlank() && renameStatus.isBlank(),
                    onClick = {
                        val oldPath = physicalRenamePath
                        val newName = physicalRenameDraft.trim().trim('/')
                        if (oldPath != null && newName.isNotBlank()) {
                            val parent = oldPath.trimEnd('/').substringBeforeLast('/', "")
                            val newPath = if (parent.isBlank()) "$newName/" else "$parent/$newName/"
                            if (media.any { it.relativePath == newPath }) {
                                renameStatus = "目标文件夹已存在，请更换名称。"
                            } else {
                                pendingRenameEntries = albums.firstOrNull { it.first == oldPath }?.third.orEmpty()
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    try {
                                        val request = MediaStore.createWriteRequest(context.contentResolver, pendingRenameEntries.map { it.uri })
                                        folderRenameLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(request).build())
                                    } catch (_: Exception) {
                                        renameStatus = "无法发起系统授权请求，原文件未修改。"
                                    }
                                } else {
                                    renameStatus = "Android 11 以下版本不支持此文件夹重命名授权方式。"
                                }
                            }
                        }
                    }
                ) { Text("请求授权并重命名") }
            },
            dismissButton = { TextButton(onClick = { physicalRenamePath = null; renameStatus = "" }) { Text("关闭") } }
        )
    }
    if (coverTargetPath != null) {
        val targetAlbum = albums.firstOrNull { it.first == coverTargetPath }
        AlertDialog(
            onDismissRequest = { coverTargetPath = null },
            title = { Text("选择相册封面") },
            text = {
                if (targetAlbum == null) Text("相册内容已发生变化。")
                else LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(targetAlbum.third, key = { it.uri.toString() }) { entry ->
                        Row(
                            Modifier.fillMaxWidth().combinedClickable(
                                onClick = { saveCover(targetAlbum.first, entry.uri.toString()); coverTargetPath = null }
                            ).padding(vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AsyncImage(
                                model = entry.uri,
                                contentDescription = entry.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(58.dp).clip(RoundedCornerShape(8.dp))
                            )
                            Text(entry.name, Modifier.weight(1f).padding(start = 10.dp), maxLines = 1)
                            if (covers[targetAlbum.first] == entry.uri.toString()) Icon(Icons.Default.Check, "当前封面")
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { coverTargetPath = null }) { Text("关闭") } }
        )
    }
    if (showProtection) AlertDialog(
        onDismissRequest = { showProtection = false },
        title = { Text("文件夹白名单保护") },
        text = {
            Column {
                Text("勾选后，该文件夹中的媒体不会参与批量移动或批量移入回收站。保护仅作用于本应用的批量操作，不会修改系统文件权限。", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(10.dp))
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(albums, key = { it.first }) { album ->
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                onProtectionChange(album.first, album.first !in protectedPaths)
                            }.padding(vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = album.first in protectedPaths,
                                onCheckedChange = { onProtectionChange(album.first, it) }
                            )
                            Column(Modifier.weight(1f)) {
                                Text(album.second, maxLines = 1)
                                Text(album.first, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                            }
                            Text("${album.third.size}", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (albums.isEmpty()) item { Text("当前没有可保护的文件夹。", Modifier.padding(12.dp)) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { showProtection = false }) { Text("完成") } }
    )
    if (showSort) AlertDialog(
        onDismissRequest = { showSort = false }, title = { Text("相册排序") },
        text = { Column {
            listOf("manual" to "手动排序", "count_desc" to "数量多 → 少", "count_asc" to "数量少 → 多", "name_asc" to "名称 A–Z", "name_desc" to "名称 Z–A").forEach { (value, label) ->
                TextButton(onClick = { onSort(value); showSort = false }) { Text(if (sort == value) "✓  $label" else label) }
            }
        } }, confirmButton = { TextButton(onClick = { showSort = false }) { Text("关闭") } }
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumActionsMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    isPinned: Boolean,
    onPin: () -> Unit,
    onRename: () -> Unit,
    onChooseCover: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(if (isPinned) "取消置顶" else "置顶相册") },
            leadingIcon = { Icon(Icons.Default.PushPin, null) },
            onClick = { onDismiss(); onPin() }
        )
        DropdownMenuItem(
            text = { Text("别名 / 重命名") },
            leadingIcon = { Icon(Icons.Default.Edit, null) },
            onClick = { onDismiss(); onRename() }
        )
        DropdownMenuItem(
            text = { Text("更换封面") },
            leadingIcon = { Icon(Icons.Default.Image, null) },
            onClick = { onDismiss(); onChooseCover() }
        )
        DropdownMenuItem(
            text = { Text("上移") },
            leadingIcon = { Icon(Icons.Default.KeyboardArrowUp, null) },
            onClick = { onDismiss(); onMoveUp() }
        )
        DropdownMenuItem(
            text = { Text("下移") },
            leadingIcon = { Icon(Icons.Default.KeyboardArrowDown, null) },
            onClick = { onDismiss(); onMoveDown() }
        )
        HorizontalDivider()
        DropdownMenuItem(
            text = { Text("删除文件夹内容", color = MaterialTheme.colorScheme.error) },
            leadingIcon = { Icon(Icons.Default.DeleteOutline, null, tint = MaterialTheme.colorScheme.error) },
            onClick = { onDismiss(); onDelete() }
        )
    }
}

@Composable
private fun AlbumCoverRow(
    row: List<Triple<String, String, List<MediaEntry>>>, columns: Int,
    open: (String) -> Unit, pin: (String) -> Unit, pinned: Set<String>,
    rename: (String) -> Unit, chooseCover: (String) -> Unit, delete: (String) -> Unit,
    move: (String, Int) -> Unit, covers: Map<String, String>
) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        row.forEach { album ->
            val isPinned = pinned.contains(album.first)
            var menuExpanded by remember(album.first) { mutableStateOf(false) }
            Column(
                Modifier.weight(1f).padding(6.dp)
                    .clickable { open(album.first) }
                    .pointerInput(album.first, columns) {
                        var dragX = 0f
                        var dragY = 0f
                        detectDragGesturesAfterLongPress(
                            onDragEnd = {
                                if (abs(dragX) > 40f || abs(dragY) > 40f) {
                                    val delta = if (abs(dragX) > abs(dragY)) {
                                        if (dragX > 0f) 1 else -1
                                    } else if (dragY > 0f) columns else -columns
                                    move(album.first, delta)
                                }
                                dragX = 0f
                                dragY = 0f
                            },
                            onDragCancel = { dragX = 0f; dragY = 0f }
                        ) { change, amount ->
                            dragX += amount.x
                            dragY += amount.y
                            change.consume()
                        }
                    }
            ) {
                Box {
                    AsyncImage(
                        model = album.third.firstOrNull { it.uri.toString() == covers[album.first] }?.uri ?: album.third.firstOrNull()?.uri,
                        contentDescription = album.second,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(14.dp))
                    )
                    if (isPinned) {
                        Surface(
                            Modifier.align(Alignment.TopStart).padding(6.dp),
                            shape = CircleShape,
                            color = Color.Black.copy(alpha = 0.48f)
                        ) {
                            Icon(
                                Icons.Default.PushPin,
                                contentDescription = "已置顶",
                                tint = Color.White,
                                modifier = Modifier.padding(4.dp).size(12.dp)
                            )
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            album.second,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontWeight = FontWeight.Medium,
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            "${album.third.size}",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1
                        )
                    }
                    Box {
                        IconButton(
                            onClick = { menuExpanded = true },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(
                                Icons.Default.MoreVert,
                                contentDescription = "更多操作",
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        AlbumActionsMenu(
                            expanded = menuExpanded,
                            onDismiss = { menuExpanded = false },
                            isPinned = isPinned,
                            onPin = { pin(album.first) },
                            onRename = { rename(album.first) },
                            onChooseCover = { chooseCover(album.first) },
                            onMoveUp = { move(album.first, -1) },
                            onMoveDown = { move(album.first, 1) },
                            onDelete = { delete(album.first) }
                        )
                    }
                }
            }
        }
        repeat((columns - row.size).coerceAtLeast(0)) { Spacer(Modifier.weight(1f).padding(6.dp)) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumRow(
    album: Triple<String, String, List<MediaEntry>>, isPinned: Boolean,
    open: (String) -> Unit, pin: (String) -> Unit, rename: (String) -> Unit,
    chooseCover: (String) -> Unit, delete: (String) -> Unit, move: (String, Int) -> Unit, cover: String?
) {
    var menuExpanded by remember(album.first) { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth()
            .clickable { open(album.first) }
            .pointerInput(album.first) {
                var dragY = 0f
                detectDragGesturesAfterLongPress(
                    onDragEnd = {
                        if (abs(dragY) > 40f) move(album.first, if (dragY > 0f) 1 else -1)
                        dragY = 0f
                    },
                    onDragCancel = { dragY = 0f }
                ) { change, amount -> dragY += amount.y; change.consume() }
            }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AsyncImage(
            model = album.third.firstOrNull { it.uri.toString() == cover }?.uri ?: album.third.firstOrNull()?.uri,
            contentDescription = album.second,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(68.dp).clip(RoundedCornerShape(14.dp))
        )
        Column(Modifier.weight(1f).padding(start = 16.dp, end = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    album.second,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (isPinned) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Default.PushPin,
                        contentDescription = "已置顶",
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "${album.third.size}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                maxLines = 1
            )
        }
        Box {
            IconButton(onClick = { menuExpanded = true }) {
                Icon(
                    Icons.Default.MoreVert,
                    contentDescription = "更多操作",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            AlbumActionsMenu(
                expanded = menuExpanded,
                onDismiss = { menuExpanded = false },
                isPinned = isPinned,
                onPin = { pin(album.first) },
                onRename = { rename(album.first) },
                onChooseCover = { chooseCover(album.first) },
                onMoveUp = { move(album.first, -1) },
                onMoveDown = { move(album.first, 1) },
                onDelete = { delete(album.first) }
            )
        }
        Icon(
            Icons.Default.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.size(20.dp)
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SpecialRow(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().combinedClickable(onClick = click).padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(34.dp), tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.padding(start = 12.dp)) {
            Text(title, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TrashPage(modifier: Modifier, items: List<MediaEntry>, selected: Set<Uri>, select: (MediaEntry) -> Unit, refresh: () -> Unit, launcher: androidx.activity.compose.ManagedActivityResultLauncher<androidx.activity.result.IntentSenderRequest, androidx.activity.result.ActivityResult>, protectedPaths: Set<String>) {
    val context = LocalContext.current
    val deletableItems = items.filterNot { isProtectedPath(it.relativePath, protectedPaths) }
    val deletableUris = deletableItems.map { it.uri }.toSet()
    val selectedDeletable = selected.filter { it in deletableUris }
    var confirmDelete by remember { mutableStateOf(false) }
    var deleteAll by remember { mutableStateOf(false) }
    Column(modifier.fillMaxSize()) {
        Text("最近删除由 Android 系统媒体回收站管理，通常保留 30 天，到期后由系统自动清理；也可以提前恢复或永久删除。", Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
        if (deletableItems.size != items.size) Text("有 ${items.size - deletableItems.size} 项来自受保护文件夹，已排除在永久删除和清空操作之外。", Modifier.padding(horizontal = 12.dp, vertical = 4.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        if (Build.VERSION.SDK_INT < 30) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("Android 10 不提供 MediaStore 原生回收站接口") }
        } else if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("最近删除为空") }
        } else {
            LazyColumn(Modifier.weight(1f)) {
                items(items, key = { it.uri.toString() }) { item ->
                    Row(Modifier.fillMaxWidth().combinedClickable(onClick = { select(item) }, onLongClick = { select(item) }).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        AsyncImage(
                            model = item.uri,
                            contentDescription = item.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(64.dp).clip(RoundedCornerShape(8.dp))
                        )
                        Column(Modifier.weight(1f).padding(start = 12.dp)) { Text(item.name); Text("已移入系统回收站", style = MaterialTheme.typography.labelSmall) }
                        Checkbox(selected.contains(item.uri), { select(item) })
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val req = MediaStore.createTrashRequest(context.contentResolver, selected.toList(), false)
                    launcher.launch(androidx.activity.result.IntentSenderRequest.Builder(req).build())
                }, enabled = selected.isNotEmpty()) { Text("恢复所选") }
                OutlinedButton(onClick = { deleteAll = false; confirmDelete = true }, enabled = selectedDeletable.isNotEmpty()) {
                    Text("永久删除所选")
                }
                OutlinedButton(onClick = { refresh() }) { Text("刷新") }
            }
            TextButton(
                onClick = { deleteAll = true; confirmDelete = true },
                enabled = deletableItems.isNotEmpty(),
                modifier = Modifier.align(Alignment.End).padding(end = 12.dp)
            ) { Text("清空可删除项目") }
        }
    }
    if (confirmDelete && Build.VERSION.SDK_INT >= 30) {
        val targets = if (deleteAll) deletableItems.map { it.uri } else selectedDeletable
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(if (deleteAll) "清空最近删除？" else "永久删除所选项目？") },
            text = { Text(if (deleteAll) "将永久删除所有未受保护的回收站媒体，受保护目录中的项目会保留。此操作不可撤销。" else "将永久删除所选且未受保护的媒体。此操作不可撤销。") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    if (targets.isNotEmpty()) {
                        val request = MediaStore.createDeleteRequest(context.contentResolver, targets)
                        launcher.launch(androidx.activity.result.IntentSenderRequest.Builder(request).build())
                    }
                }) { Text("继续") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } }
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MediaViewer(
    items: List<MediaEntry>,
    startIndex: Int,
    darkTheme: Boolean,
    onClose: () -> Unit,
    onShare: (MediaEntry) -> Unit,
    onMove: (MediaEntry) -> Unit,
    onDelete: (MediaEntry) -> Unit
) {
    var index by remember { mutableIntStateOf(startIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0))) }
    val item = items.getOrNull(index) ?: return
    val context = LocalContext.current
    var showBars by remember { mutableStateOf(true) }
    var showDetails by remember { mutableStateOf(false) }
    var exifSummary by remember(item.uri) { mutableStateOf("读取中…") }
    LaunchedEffect(item.uri) {
        exifSummary = withContext(Dispatchers.IO) {
            if (item.video) "视频文件无照片 EXIF 信息" else try {
                context.contentResolver.openInputStream(item.uri)?.use { stream ->
                    val exif = ExifInterface(stream)
                    listOf(
                        "拍摄设备" to exif.getAttribute(ExifInterface.TAG_MODEL),
                        "镜头制造商" to exif.getAttribute(ExifInterface.TAG_LENS_MAKE),
                        "拍摄时间" to (exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: exif.getAttribute(ExifInterface.TAG_DATETIME)),
                        "曝光时间" to exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME),
                        "光圈" to exif.getAttribute(ExifInterface.TAG_F_NUMBER),
                        "ISO" to exif.getAttribute(ExifInterface.TAG_ISO_SPEED_RATINGS),
                        "焦距" to exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH)
                    ).filter { !it.second.isNullOrBlank() }
                        .joinToString("\n") { "${it.first}：${it.second}" }
                        .ifBlank { "未读取到可用的 EXIF 信息" }
                } ?: "无法读取照片元数据"
            } catch (_: Exception) { "EXIF 信息读取失败或文件不包含 EXIF" }
        }
    }
    var scale by remember(item.uri) { mutableFloatStateOf(1f) }
    var offsetX by remember(item.uri) { mutableFloatStateOf(0f) }
    var offsetY by remember(item.uri) { mutableFloatStateOf(0f) }
    var swipeX by remember(item.uri) { mutableFloatStateOf(0f) }
    var swipeY by remember(item.uri) { mutableFloatStateOf(0f) }
    var swipeHandled by remember(item.uri) { mutableStateOf(false) }

    val viewerDateText = remember(item.time) {
        SimpleDateFormat("yyyy年M月d日", Locale.CHINA).format(Date(item.time))
    }
    val viewerTimeText = remember(item.time) {
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(item.time))
    }

    val useDarkChrome = darkTheme || !showBars
    val viewerBg = if (useDarkChrome) Color.Black else Color.White
    val barBg = if (darkTheme) Color(0xFF0A0A0A) else Color.White
    val chromeFg = if (darkTheme) Color.White else Color(0xFF1A1A1A)
    val chromeSubFg = if (darkTheme) Color(0xFFB0B0B0) else Color(0xFF6E6E6E)

    val player = remember(item.uri) {
        if (item.video) ExoPlayer.Builder(context).build().apply {
            setMediaItem(PlayerItem.fromUri(item.uri))
            prepare()
            playWhenReady = true
        } else null
    }
    DisposableEffect(player) { onDispose { player?.release() } }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(Modifier.fillMaxSize(), color = viewerBg) {
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(index, item.uri) {
                        // Reset accumulated swipe offsets when all fingers lift so
                        // separate small drags never accumulate into accidental switches.
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            do {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                            } while (event.changes.any { it.pressed })
                            swipeX = 0f
                            swipeY = 0f
                            swipeHandled = false
                        }
                    }
                    .pointerInput(index, item.uri) {
                        detectTransformGestures { centroid, pan, zoomChange, _ ->
                            if (item.video) {
                                swipeX += pan.x
                                swipeY += pan.y
                                if (!swipeHandled && abs(swipeX) > 95f && abs(swipeX) > abs(swipeY) * 1.2f) {
                                    index = (index + if (swipeX < 0f) 1 else -1).coerceIn(0, items.lastIndex)
                                    swipeHandled = true
                                } else if (!swipeHandled && swipeY > 135f && swipeY > abs(swipeX) * 1.2f) {
                                    onClose()
                                    swipeHandled = true
                                }
                                return@detectTransformGestures
                            }
                            val oldScale = scale
                            val newScale = (oldScale * zoomChange).coerceIn(1f, 5f)
                            if (newScale > 1.015f || oldScale > 1.015f) {
                                val center = androidx.compose.ui.geometry.Offset(size.width / 2f, size.height / 2f)
                                val focal = centroid - center
                                val ratio = newScale / oldScale
                                var nextX = (offsetX + focal.x) * ratio - focal.x + pan.x
                                var nextY = (offsetY + focal.y) * ratio - focal.y + pan.y
                                val maxX = (size.width * (newScale - 1f) / 2f).coerceAtLeast(0f)
                                val maxY = (size.height * (newScale - 1f) / 2f).coerceAtLeast(0f)
                                nextX = nextX.coerceIn(-maxX, maxX)
                                nextY = nextY.coerceIn(-maxY, maxY)
                                scale = newScale
                                offsetX = if (newScale <= 1.015f) 0f else nextX
                                offsetY = if (newScale <= 1.015f) 0f else nextY
                                swipeX = 0f
                                swipeY = 0f
                                swipeHandled = false
                            } else {
                                swipeX += pan.x
                                swipeY += pan.y
                                if (!swipeHandled && abs(swipeX) > 95f && abs(swipeX) > abs(swipeY) * 1.2f) {
                                    index = (index + if (swipeX < 0f) 1 else -1).coerceIn(0, items.lastIndex)
                                    swipeHandled = true
                                } else if (!swipeHandled && swipeY > 135f && swipeY > abs(swipeX) * 1.2f) {
                                    onClose()
                                    swipeHandled = true
                                }
                            }
                        }
                    }
            ) {
                if (player != null) {
                    AndroidView(
                        factory = { PlayerView(it).apply { this.player = player; useController = true } },
                        modifier = Modifier.fillMaxSize()
                    )
                    Box(Modifier.align(Alignment.Center).padding(top = 54.dp).size(1.dp))
                } else {
                    AsyncImage(
                        model = item.uri,
                        contentDescription = item.name,
                        modifier = Modifier.fillMaxSize()
                            .graphicsLayer {
                                scaleX = scale
                                scaleY = scale
                                translationX = offsetX
                                translationY = offsetY
                            }
                            .pointerInput(item.uri) {
                                detectTapGestures(
                                    onTap = { showBars = !showBars },
                                    onDoubleTap = {
                                        if (scale > 1.015f) {
                                            scale = 1f
                                            offsetX = 0f
                                            offsetY = 0f
                                        } else {
                                            scale = 2f
                                            offsetX = 0f
                                            offsetY = 0f
                                        }
                                    }
                                )
                            }
                    )
                }

                AnimatedVisibility(
                    visible = showBars,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.TopCenter)
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(barBg)
                            .statusBarsPadding()
                            .padding(horizontal = 4.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onClose) {
                            Icon(Icons.Default.ArrowBack, contentDescription = "返回", tint = chromeFg)
                        }
                        Column(Modifier.weight(1f).padding(start = 4.dp)) {
                            Text(
                                viewerDateText,
                                color = chromeFg,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1
                            )
                            Text(
                                viewerTimeText,
                                color = chromeSubFg,
                                fontSize = 12.sp,
                                maxLines = 1
                            )
                        }
                        IconButton(onClick = { showDetails = true }) {
                            Icon(Icons.Default.Info, contentDescription = "详情", tint = chromeFg)
                        }
                    }
                }

                AnimatedVisibility(
                    visible = showBars,
                    enter = fadeIn(),
                    exit = fadeOut(),
                    modifier = Modifier.align(Alignment.BottomCenter)
                ) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(barBg)
                            .navigationBarsPadding()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        ViewerBottomAction(Icons.Default.Share, "发送", chromeFg) { onShare(item) }
                        ViewerBottomAction(Icons.Default.DriveFileMove, "移动", chromeFg) { onMove(item) }
                        ViewerBottomAction(Icons.Default.DeleteOutline, "删除", chromeFg) { onDelete(item) }
                        ViewerBottomAction(Icons.Default.MoreHoriz, "更多", chromeFg) { showDetails = true }
                    }
                }

                if (!item.video && scale > 1.015f && showBars) {
                    Text(
                        "${(scale * 100).toInt()}%",
                        Modifier.align(Alignment.BottomCenter).padding(bottom = 86.dp)
                            .background(Color(0x99000000), RoundedCornerShape(12.dp))
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall
                    )
                }
            }
        }
    }
    if (showDetails) {
        AlertDialog(
            onDismissRequest = { showDetails = false },
            title = { Text("媒体详情") },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    Text(item.name, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(8.dp))
                    Text("完整路径：${item.fullPath}")
                    Text("文件大小：${String.format(Locale.getDefault(), "%.2f MB", item.size / 1024.0 / 1024.0)}")
                    Text("媒体类型：${item.mime.ifBlank { "未知" }}")
                    Text("拍摄/修改时间：${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(item.time))}")
                    if (item.video) Text("视频时长：${item.duration / 1000 / 60}分${(item.duration / 1000) % 60}秒")
                    if (item.width > 0L && item.height > 0L) Text("分辨率：${item.width} × ${item.height}")
                    Spacer(Modifier.height(12.dp))
                    Text("EXIF / 拍摄参数", fontWeight = FontWeight.SemiBold)
                    Text(exifSummary)
                }
            },
            confirmButton = { TextButton(onClick = { showDetails = false }) { Text("关闭") } }
        )
    }
}

@Composable
private fun ViewerBottomAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Column(
        Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(3.dp))
        Text(label, color = tint, fontSize = 11.sp, maxLines = 1)
    }
}