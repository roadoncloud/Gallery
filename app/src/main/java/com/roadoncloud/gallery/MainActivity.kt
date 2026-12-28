package com.roadoncloud.gallery

import android.Manifest
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import androidx.media3.common.MediaItem as PlayerItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private data class Media(val uri: Uri, val name: String, val path: String, val folder: String, val time: Long, val video: Boolean)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { GalleryApp() }
    }
}

private fun mediaPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

private fun hasMediaPermission(c: android.content.Context): Boolean {
    return mediaPermissions().any { ContextCompat.checkSelfPermission(c, it) == PackageManager.PERMISSION_GRANTED }
}

private fun queryMedia(c: android.content.Context): List<Media> {
    val result = mutableListOf<Media>()
    fun read(collection: Uri, video: Boolean) {
        val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_MODIFIED)
        c.contentResolver.query(collection, columns, null, null, MediaStore.MediaColumns.DATE_MODIFIED + " DESC")?.use { cursor ->
            while (cursor.moveToNext()) {
                val uri = ContentUris.withAppendedId(collection, cursor.getLong(0))
                val path = cursor.getString(2).orEmpty()
                val fallback = cursor.getLong(4) * 1000L
                var time = cursor.getLong(3)
                if (time <= 0L && !video) try {
                    c.contentResolver.openInputStream(uri)?.use { stream ->
                        val exif = ExifInterface(stream)
                        val dateText = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                            ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
                        time = dateText?.let {
                            try { SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).parse(it)?.time ?: 0L }
                            catch (_: Exception) { 0L }
                        } ?: 0L
                    }
                } catch (_: Exception) { }
                if (time <= 0L) time = fallback
                result.add(Media(uri, cursor.getString(1) ?: "未命名", path, path.trimEnd('/').substringAfterLast('/').ifBlank { "未分类" }, time, video))
            }
        }
    }
    read(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false)
    read(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
    return result.sortedByDescending { it.time }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun GalleryApp() {
    val context = LocalContext.current
    var permission by remember { mutableStateOf(hasMediaPermission(context)) }
    var media by remember { mutableStateOf(emptyList<Media>()) }
    var tab by remember { mutableIntStateOf(0) }
    var folder by remember { mutableStateOf<String?>(null) }
    var search by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(setOf<Uri>()) }
    var viewer by remember { mutableStateOf<Media?>(null) }
    val prefs = remember { context.getSharedPreferences("gallery", 0) }
    var pinned by remember { mutableStateOf(prefs.getStringSet("pinned", emptySet()) ?: emptySet()) }
    fun refresh() { media = queryMedia(context) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permission = hasMediaPermission(context)
        if (permission) refresh()
    }
    val trashLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        selected = emptySet()
        refresh()
    }
    LaunchedEffect(permission) { if (permission) refresh() }

    MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF315F50), background = Color(0xFFF7F7F5))) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Column {
                        Text(if (selected.isEmpty()) if (tab == 0) "全部照片" else "相册" else "已选择 " + selected.size + " 项")
                        Text(media.size.toString() + " 张照片和视频", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
                    } },
                    actions = {
                        if (selected.isNotEmpty()) {
                            IconButton(onClick = {
                                val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                                    type = "*/*"
                                    putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(selected.toList()))
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(intent, "分享"))
                            }) { Icon(Icons.Default.Share, "分享") }
                            IconButton(onClick = {
                                if (Build.VERSION.SDK_INT >= 30) {
                                    val req = MediaStore.createTrashRequest(context.contentResolver, selected.toList(), true)
                                    trashLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(req).build())
                                }
                            }) { Icon(Icons.Default.Delete, "移至最近删除") }
                            TextButton(onClick = { selected = emptySet() }) { Text("取消") }
                        } else if (tab == 0) IconButton(onClick = { refresh() }) { Icon(Icons.Default.Refresh, "刷新") }
                    }
                )
            },
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(selected = tab == 0, onClick = { tab = 0; folder = null }, icon = { Icon(Icons.Default.PhotoLibrary, null) }, label = { Text("全部照片") })
                    NavigationBarItem(selected = tab == 1, onClick = { tab = 1; folder = null }, icon = { Icon(Icons.Default.Folder, null) }, label = { Text("相册") })
                }
            }
        ) { padding ->
            when {
                !permission -> Column(Modifier.fillMaxSize().padding(padding).padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.PhotoLibrary, null, Modifier.size(56.dp))
                    Text("允许访问本机照片和视频后即可浏览", Modifier.padding(16.dp))
                    Button(onClick = { permissionLauncher.launch(mediaPermissions()) }) { Text("授予权限") }
                }
                tab == 0 || folder != null -> Timeline(
                    Modifier.padding(padding), if (folder == null) media else media.filter { it.path == folder },
                    selected, { item -> selected = if (selected.contains(item.uri)) selected - item.uri else selected + item.uri },
                    { viewer = it }
                )
                else -> AlbumPage(Modifier.padding(padding), media, search, { search = it }, pinned,
                    { path ->
                        pinned = if (pinned.contains(path)) pinned - path else pinned + path
                        prefs.edit().putStringSet("pinned", pinned).apply()
                    },
                    { path -> folder = path; tab = 0 })
            }
        }
    }
    viewer?.let { item ->
        MediaViewer(item, { viewer = null }, {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = if (item.video) "video/*" else "image/*"
                putExtra(Intent.EXTRA_STREAM, item.uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(intent, "分享"))
        }, {
            if (Build.VERSION.SDK_INT >= 30) {
                val req = MediaStore.createTrashRequest(context.contentResolver, listOf(item.uri), true)
                trashLauncher.launch(androidx.activity.result.IntentSenderRequest.Builder(req).build())
                viewer = null
            }
        })
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Timeline(modifier: Modifier, media: List<Media>, selected: Set<Uri>, select: (Media) -> Unit, open: (Media) -> Unit) {
    val formatter = remember { SimpleDateFormat("yyyy年M月d日 EEEE", Locale.CHINA) }
    val groups = remember(media) { media.groupBy { formatter.format(Date(it.time)) to it.path } }
    if (media.isEmpty()) Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text("没有找到照片或视频") }
    else LazyColumn(modifier.fillMaxSize().then(modifier), contentPadding = PaddingValues(bottom = 12.dp)) {
        groups.forEach { (key, entries) ->
            item {
                Column(Modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp)) {
                    Text(key.first, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(key.second.trimEnd('/').substringAfterLast('/').ifBlank { "未分类" } + " · " + entries.size + " 项", style = MaterialTheme.typography.labelMedium, color = Color.Gray)
                }
            }
            items(entries.chunked(3)) { row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { item ->
                        Box(Modifier.weight(1f).aspectRatio(1f).padding(1.dp)) {
                            AsyncImage(item.uri, item.name, Modifier.fillMaxSize().clip(RoundedCornerShape(3.dp)))
                            if (item.video) Icon(Icons.Default.PlayCircle, null, Modifier.align(Alignment.Center), tint = Color.White)
                            if (selected.contains(item.uri)) Box(Modifier.fillMaxSize().background(Color(0x55315F50)))
                            Box(Modifier.fillMaxSize().combinedClickable(
                                onClick = { if (selected.isEmpty()) open(item) else select(item) },
                                onLongClick = { select(item) }
                            ))
                        }
                    }
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumPage(modifier: Modifier, media: List<Media>, search: String, changeSearch: (String) -> Unit, pinned: Set<String>, togglePin: (String) -> Unit, open: (String) -> Unit) {
    val albums = remember(media) { media.groupBy { it.path }.map { (path, items) -> Triple(path, path.trimEnd('/').substringAfterLast('/').ifBlank { "未分类" }, items) } }
    val visible = albums.filter { it.first.contains(search, true) || it.second.contains(search, true) }
    val top = visible.filter { pinned.contains(it.first) }
    val normal = visible.filterNot { pinned.contains(it.first) }
    Column(modifier.fillMaxSize()) {
        OutlinedTextField(search, changeSearch, Modifier.fillMaxWidth().padding(12.dp), placeholder = { Text("搜索相册或文件夹") }, leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true)
        LazyColumn {
            item { Text("置顶相册", Modifier.padding(16.dp), fontWeight = FontWeight.Bold) }
            items(top, key = { "p" + it.first }) { AlbumRow(it, true, open, togglePin) }
            item { Text("快捷入口", Modifier.padding(16.dp), fontWeight = FontWeight.Bold) }
            item { SpecialRow("全部照片", "按日期和来源文件夹查看所有媒体", Icons.Default.Collections) { open("") } }
            item { SpecialRow("最近删除", "系统回收站中的项目", Icons.Default.DeleteOutline) { } }
            item { Text("所有相册", Modifier.padding(16.dp), fontWeight = FontWeight.Bold) }
            items(normal, key = { "n" + it.first }) { AlbumRow(it, false, open, togglePin) }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumRow(album: Triple<String, String, List<Media>>, isPinned: Boolean, open: (String) -> Unit, pin: (String) -> Unit) {
    Row(Modifier.fillMaxWidth().combinedClickable(onClick = { open(album.first) }, onLongClick = { pin(album.first) }).padding(horizontal = 16.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        AsyncImage(album.third.firstOrNull()?.uri, album.second, Modifier.size(68.dp).clip(RoundedCornerShape(8.dp)))
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(album.second, fontWeight = FontWeight.Medium)
            Text(album.third.size.toString() + " 项", color = Color.Gray, style = MaterialTheme.typography.labelSmall)
        }
        IconButton(onClick = { pin(album.first) }) { Icon(Icons.Default.PushPin, null, tint = if (isPinned) MaterialTheme.colorScheme.primary else Color.LightGray) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SpecialRow(title: String, subtitle: String, icon: androidx.compose.ui.graphics.vector.ImageVector, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().combinedClickable(onClick = click).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.padding(start = 12.dp)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.labelSmall, color = Color.Gray)
        }
    }
}

@Composable
private fun MediaViewer(item: Media, close: () -> Unit, share: () -> Unit, delete: () -> Unit) {
    val context = LocalContext.current
    val player = remember(item.uri) {
        if (item.video) ExoPlayer.Builder(context).build().apply {
            setMediaItem(PlayerItem.fromUri(item.uri))
            prepare()
            playWhenReady = true
        } else null
    }
    DisposableEffect(player) { onDispose { player?.release() } }
    Dialog(onDismissRequest = close) {
        Surface(Modifier.fillMaxSize(), color = Color.Black) {
            Box(Modifier.fillMaxSize()) {
                if (player != null) AndroidView(factory = { PlayerView(it).apply { this.player = player } }, modifier = Modifier.fillMaxSize())
                else AsyncImage(item.uri, item.name, Modifier.fillMaxSize())
                Row(Modifier.align(Alignment.TopStart).fillMaxWidth().background(Color(0x66000000)), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = close) { Icon(Icons.Default.ArrowBack, null, tint = Color.White) }
                    Text(item.name, Modifier.weight(1f), color = Color.White, maxLines = 1)
                    IconButton(onClick = share) { Icon(Icons.Default.Share, null, tint = Color.White) }
                    IconButton(onClick = delete) { Icon(Icons.Default.Delete, null, tint = Color.White) }
                }
            }
        }
    }
}
