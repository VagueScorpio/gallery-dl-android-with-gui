package com.gallerydl.android.ui.screens

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import coil3.compose.AsyncImage
import com.gallerydl.android.model.DownloadedMediaItem
import com.gallerydl.android.ui.GalleryDlViewModel
import com.gallerydl.android.util.Formatters
import java.io.File

@Composable
fun GalleryScreen(
    viewModel: GalleryDlViewModel,
    modifier: Modifier = Modifier,
) {
    val media by viewModel.media.collectAsState()
    var selectedCategory by remember { mutableStateOf("All") }
    var searchQuery by remember { mutableStateOf("") }
    var viewerStartIndex by remember { mutableStateOf<Int?>(null) }

    val categories = remember(media) {
        listOf("All") + media.map { it.category.ifBlank { "general" } }.distinct().sorted()
    }

    LaunchedEffect(categories) {
        if (selectedCategory !in categories) {
            selectedCategory = "All"
        }
    }

    val filtered = remember(media, selectedCategory, searchQuery) {
        media.filter { item ->
            val matchesCat = selectedCategory == "All" ||
                item.category.ifBlank { "general" }.equals(selectedCategory, ignoreCase = true)
            val matchesSearch = searchQuery.isBlank() ||
                item.fileName.contains(searchQuery.trim(), ignoreCase = true) ||
                item.category.contains(searchQuery.trim(), ignoreCase = true) ||
                item.sourceUrl.contains(searchQuery.trim(), ignoreCase = true)
            matchesCat && matchesSearch
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        if (media.isNotEmpty()) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search downloaded files or sites...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                categories.forEach { cat ->
                    FilterChip(
                        selected = selectedCategory == cat,
                        onClick = { selectedCategory = cat },
                        label = { Text(cat) },
                    )
                }
            }
        }

        if (filtered.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.PhotoLibrary,
                        contentDescription = null,
                        modifier = Modifier.size(48.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    )
                    Text(
                        text = if (media.isEmpty()) "No downloaded media yet" else "No matching files",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "Downloaded images, videos, and files will appear here and sync to your device Gallery.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 112.dp),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                itemsIndexed(filtered, key = { _, item -> item.id }) { index, item ->
                    MediaThumbnailTile(
                        item = item,
                        onClick = { viewerStartIndex = index },
                    )
                }
            }
        }
    }

    val activeIndex = viewerStartIndex
    if (activeIndex != null && filtered.isNotEmpty()) {
        val safeIndex = activeIndex.coerceIn(0, filtered.lastIndex)
        MediaLightboxDialog(
            items = filtered,
            initialIndex = safeIndex,
            onDismiss = { viewerStartIndex = null },
            onDelete = { item ->
                viewModel.deleteMedia(item)
                if (filtered.size <= 1) {
                    viewerStartIndex = null
                }
            },
            onError = { msg -> viewModel.showMessage(msg) },
        )
    }
}

@Composable
private fun MediaThumbnailTile(
    item: DownloadedMediaItem,
    onClick: () -> Unit,
) {
    // Avoid synchronous File.exists() on the composition/main thread; Coil decodes asynchronously on IO.
    val imageModel: Any = remember(item.id, item.filePath, item.publicUri) {
        if (item.publicUri.isNotBlank()) Uri.parse(item.publicUri) else File(item.filePath)
    }

    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(onClick = onClick),
    ) {
        if (item.isImage) {
            AsyncImage(
                model = imageModel,
                contentDescription = item.fileName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = if (item.isVideo) Icons.Default.PlayCircle else Icons.Default.Description,
                    contentDescription = null,
                    modifier = Modifier.size(36.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = item.fileName,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Category badge overlay
        Surface(
            color = Color.Black.copy(alpha = 0.55f),
            shape = RoundedCornerShape(4.dp),
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(4.dp),
        ) {
            Text(
                text = item.category.ifBlank { "file" },
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
private fun MediaLightboxDialog(
    items: List<DownloadedMediaItem>,
    initialIndex: Int,
    onDismiss: () -> Unit,
    onDelete: (DownloadedMediaItem) -> Unit,
    onError: (String) -> Unit,
) {
    val context = LocalContext.current
    val pagerState = rememberPagerState(initialPage = initialIndex, pageCount = { items.size })
    var showMetadata by remember { mutableStateOf(false) }
    val currentItem = items.getOrNull(pagerState.currentPage)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            HorizontalPager(
                state = pagerState,
                modifier = Modifier.fillMaxSize(),
            ) { page ->
                val item = items.getOrNull(page) ?: return@HorizontalPager
                val model: Any = remember(item.id, item.filePath, item.publicUri) {
                    if (item.publicUri.isNotBlank()) Uri.parse(item.publicUri) else File(item.filePath)
                }

                var scale by remember(item.id) { mutableFloatStateOf(1f) }
                var offset by remember(item.id) { mutableStateOf(Offset.Zero) }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(item.id) {
                            detectTapGestures(
                                onDoubleTap = {
                                    if (scale > 1f) {
                                        scale = 1f
                                        offset = Offset.Zero
                                    } else {
                                        scale = 2.5f
                                    }
                                }
                            )
                        }
                        .pointerInput(item.id) {
                            // Only consume single-finger drags when zoomed in so HorizontalPager
                            // smoothly handles swipe navigation at 1x scale.
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                do {
                                    val event = awaitPointerEvent()
                                    val pressedCount = event.changes.count { it.pressed }
                                    val zoomChange = event.calculateZoom()
                                    val panChange = event.calculatePan()

                                    if (pressedCount >= 2 || scale > 1f) {
                                        val newScale = (scale * zoomChange).coerceIn(1f, 5f)
                                        scale = newScale
                                        if (newScale > 1f) {
                                            offset += panChange
                                        } else {
                                            offset = Offset.Zero
                                        }
                                        if (pressedCount >= 2 || zoomChange != 1f || scale > 1f) {
                                            event.changes.forEach { it.consume() }
                                        }
                                    }
                                } while (event.changes.any { it.pressed })
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    if (item.isImage) {
                        AsyncImage(
                            model = model,
                            contentDescription = item.fileName,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = scale
                                    scaleY = scale
                                    translationX = offset.x
                                    translationY = offset.y
                                },
                        )
                    } else {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier.padding(24.dp),
                        ) {
                            Icon(
                                imageVector = if (item.isVideo) Icons.Default.PlayCircle else Icons.Default.Description,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(64.dp),
                            )
                            Text(
                                text = item.fileName,
                                color = Color.White,
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text(
                                text = "${item.mimeType} · ${Formatters.formatBytes(item.fileSize)}",
                                color = Color.LightGray,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Text(
                                text = "Tap Open External below to play/view in a dedicated app",
                                color = Color.LightGray,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }

            // Top bar (cutout-safe on Pixel, Samsung & edge-to-edge devices)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.65f))
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 10.dp)
                    .align(Alignment.TopCenter),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = currentItem?.fileName ?: "",
                        color = Color.White,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${pagerState.currentPage + 1} / ${items.size} · ${currentItem?.category ?: ""}",
                        color = Color.LightGray,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                IconButton(onClick = { showMetadata = !showMetadata }) {
                    Icon(Icons.Default.Info, contentDescription = "Info", tint = Color.White)
                }
            }

            // Bottom action bar + metadata sheet (nav-bar safe across gesture & 3-button modes)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.72f))
                    .navigationBarsPadding()
                    .align(Alignment.BottomCenter)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                if (showMetadata && currentItem != null) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(bottom = 10.dp),
                    ) {
                        Text(
                            text = "Site: ${currentItem.category}",
                            color = Color.White,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            text = "Size: ${Formatters.formatBytes(currentItem.fileSize)} (${currentItem.mimeType})",
                            color = Color.LightGray,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            text = "Source: ${currentItem.sourceUrl}",
                            color = Color.LightGray,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "Saved: ${currentItem.publicUri.ifBlank { currentItem.filePath }}",
                            color = Color.LightGray,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                if (currentItem != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                    ) {
                        IconButton(onClick = { shareMediaItem(context, currentItem, onError) }) {
                            Icon(Icons.Default.Share, contentDescription = "Share", tint = Color.White)
                        }
                        IconButton(onClick = { openMediaExternally(context, currentItem, onError) }) {
                            Icon(
                                Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = "Open external",
                                tint = Color.White,
                            )
                        }
                        IconButton(onClick = { onDelete(currentItem) }) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete", tint = Color(0xFFFF8A80))
                        }
                    }
                }
            }
        }
    }
}

private fun resolveShareableUri(context: Context, item: DownloadedMediaItem): Uri? {
    val file = File(item.filePath)
    if (file.exists()) {
        return runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull()
    }
    return item.publicUri.takeIf { it.isNotBlank() }?.let { runCatching { Uri.parse(it) }.getOrNull() }
}

private fun shareMediaItem(context: Context, item: DownloadedMediaItem, onError: (String) -> Unit) {
    val uri = resolveShareableUri(context, item)
    if (uri == null) {
        onError("File is no longer available to share")
        return
    }
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = item.mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(item.fileName, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, "Share ${item.fileName}"))
    }.onFailure {
        onError("Unable to share ${item.fileName}: ${it.message ?: "no compatible app"}")
    }
}

private fun openMediaExternally(context: Context, item: DownloadedMediaItem, onError: (String) -> Unit) {
    val uri = resolveShareableUri(context, item)
    if (uri == null) {
        onError("File is no longer available to open")
        return
    }
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, item.mimeType)
        clipData = ClipData.newRawUri(item.fileName, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, "Open with"))
    }.onFailure {
        onError("No app available to open ${item.fileName}")
    }
}
