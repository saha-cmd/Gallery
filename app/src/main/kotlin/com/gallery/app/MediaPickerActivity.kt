package com.gallery.app

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import com.gallery.core.domain.model.Album
import com.gallery.core.domain.model.MediaItem
import com.gallery.core.domain.model.ThemeMode
import com.gallery.core.domain.repository.SettingsRepository
import com.gallery.core.domain.usecase.GetAlbumsUseCase
import com.gallery.core.domain.usecase.GetAllMediaUseCase
import com.gallery.core.ui.components.EmptyStateView
import com.gallery.core.ui.components.MediaThumbnail
import com.gallery.core.ui.components.rememberViewportOnlyLazyGridState
import com.gallery.core.ui.theme.GalleryTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

private enum class PickMimeFilter {
    IMAGE_ONLY,
    VIDEO_ONLY,
    ALL
}

private enum class PickerTab(val label: String) {
    TIMELINE("Timeline"),
    ALBUMS("Albums"),
    VIDEOS("Videos")
}

@AndroidEntryPoint
class MediaPickerActivity : FragmentActivity() {

    @Inject lateinit var settingsRepository: SettingsRepository
    @Inject lateinit var getAllMediaUseCase: GetAllMediaUseCase
    @Inject lateinit var getAlbumsUseCase: GetAlbumsUseCase

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val mimeFilter = resolveMimeFilter(intent)
        val allowMultiple = intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)

        setContent {
            val themeMode by settingsRepository.themeMode.collectAsStateWithLifecycle(ThemeMode.SYSTEM)
            val allMedia by getAllMediaUseCase().collectAsStateWithLifecycle(emptyList())
            val allAlbums by getAlbumsUseCase(filterEssential = false).collectAsStateWithLifecycle(emptyList())

            GalleryTheme(themeMode = themeMode) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    MediaPickerContent(
                        mimeFilter = mimeFilter,
                        allowMultiple = allowMultiple,
                        allMedia = allMedia,
                        allAlbums = allAlbums,
                        onCancel = {
                            setResult(Activity.RESULT_CANCELED)
                            finish()
                        },
                        onConfirm = { uris ->
                            returnPickedUris(uris)
                        }
                    )
                }
            }
        }
    }

    private fun resolveMimeFilter(intent: Intent?): PickMimeFilter {
        val rawType = intent?.type?.lowercase().orEmpty()
        val dataStr = intent?.dataString?.lowercase().orEmpty()
        return when {
            rawType == "vnd.android.cursor.dir/image" || rawType.startsWith("image/") || dataStr.contains("/images/") ->
                PickMimeFilter.IMAGE_ONLY
            rawType == "vnd.android.cursor.dir/video" || rawType.startsWith("video/") || dataStr.contains("/video/") ->
                PickMimeFilter.VIDEO_ONLY
            else -> PickMimeFilter.ALL
        }
    }

    private fun returnPickedUris(uris: List<Uri>) {
        if (uris.isEmpty()) {
            setResult(Activity.RESULT_CANCELED)
            finish()
            return
        }
        val resultIntent = Intent().apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (uris.size == 1) {
                data = uris.first()
            } else {
                val clip = ClipData.newUri(contentResolver, "Selected media", uris.first())
                uris.drop(1).forEach { uri ->
                    clip.addItem(ClipData.Item(uri))
                }
                clipData = clip
            }
        }
        setResult(Activity.RESULT_OK, resultIntent)
        finish()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MediaPickerContent(
    mimeFilter: PickMimeFilter,
    allowMultiple: Boolean,
    allMedia: List<MediaItem>,
    allAlbums: List<Album>,
    onCancel: () -> Unit,
    onConfirm: (List<Uri>) -> Unit
) {
    val filteredMedia = remember(allMedia, mimeFilter) {
        when (mimeFilter) {
            PickMimeFilter.IMAGE_ONLY -> allMedia.filterIsInstance<MediaItem.Photo>()
            PickMimeFilter.VIDEO_ONLY -> allMedia.filterIsInstance<MediaItem.Video>()
            PickMimeFilter.ALL -> allMedia
        }
    }

    val filteredAlbums = remember(allAlbums, mimeFilter) {
        allAlbums.mapNotNull { album ->
            val items = when (mimeFilter) {
                PickMimeFilter.IMAGE_ONLY -> album.items.filterIsInstance<MediaItem.Photo>()
                PickMimeFilter.VIDEO_ONLY -> album.items.filterIsInstance<MediaItem.Video>()
                PickMimeFilter.ALL -> album.items
            }
            if (items.isEmpty()) null else album.copy(items = items, itemCount = items.size)
        }
    }

    val tabs = remember(mimeFilter) {
        when (mimeFilter) {
            PickMimeFilter.IMAGE_ONLY -> listOf(PickerTab.TIMELINE, PickerTab.ALBUMS)
            PickMimeFilter.VIDEO_ONLY -> listOf(PickerTab.VIDEOS, PickerTab.ALBUMS)
            PickMimeFilter.ALL -> listOf(PickerTab.TIMELINE, PickerTab.ALBUMS, PickerTab.VIDEOS)
        }
    }

    var selectedTab by remember(tabs) { mutableStateOf(tabs.first()) }
    var openedAlbum by remember { mutableStateOf<Album?>(null) }
    var selectedUris by remember { mutableStateOf<List<Uri>>(emptyList()) }

    BackHandler {
        if (openedAlbum != null) {
            openedAlbum = null
        } else {
            onCancel()
        }
    }

    val headerTitle = when {
        openedAlbum != null -> openedAlbum!!.name
        allowMultiple && selectedUris.isNotEmpty() -> "${selectedUris.size} selected"
        allowMultiple -> "Select items"
        mimeFilter == PickMimeFilter.IMAGE_ONLY -> "Select photo"
        mimeFilter == PickMimeFilter.VIDEO_ONLY -> "Select video"
        else -> "Select media"
    }

    fun handleItemClick(item: MediaItem) {
        if (!allowMultiple) {
            onConfirm(listOf(item.uri))
        } else {
            selectedUris = if (item.uri in selectedUris) {
                selectedUris - item.uri
            } else {
                selectedUris + item.uri
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = {
                        if (openedAlbum != null) openedAlbum = null else onCancel()
                    }) {
                        Icon(
                            imageVector = if (openedAlbum != null) Icons.AutoMirrored.Outlined.ArrowBack else Icons.Filled.Close,
                            contentDescription = if (openedAlbum != null) "Back" else "Cancel"
                        )
                    }
                },
                title = {
                    Text(
                        text = headerTitle,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                actions = {
                    if (allowMultiple && selectedUris.isNotEmpty()) {
                        Button(
                            onClick = { onConfirm(selectedUris) },
                            modifier = Modifier.padding(end = 8.dp)
                        ) {
                            Text("Done")
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            if (openedAlbum == null) {
                TabRow(
                    selectedTabIndex = tabs.indexOf(selectedTab).coerceAtLeast(0),
                    containerColor = MaterialTheme.colorScheme.surface
                ) {
                    tabs.forEach { tab ->
                        Tab(
                            selected = selectedTab == tab,
                            onClick = { selectedTab = tab },
                            text = { Text(tab.label) }
                        )
                    }
                }
            }

            val currentAlbum = openedAlbum
            if (currentAlbum != null) {
                PickerMediaGrid(
                    items = currentAlbum.items,
                    selectedUris = selectedUris,
                    isSelectionMode = allowMultiple,
                    onItemClick = ::handleItemClick
                )
            } else {
                when (selectedTab) {
                    PickerTab.TIMELINE -> PickerMediaGrid(
                        items = filteredMedia,
                        selectedUris = selectedUris,
                        isSelectionMode = allowMultiple,
                        onItemClick = ::handleItemClick
                    )
                    PickerTab.VIDEOS -> PickerMediaGrid(
                        items = filteredMedia.filterIsInstance<MediaItem.Video>(),
                        selectedUris = selectedUris,
                        isSelectionMode = allowMultiple,
                        onItemClick = ::handleItemClick
                    )
                    PickerTab.ALBUMS -> PickerAlbumsGrid(
                        albums = filteredAlbums,
                        onAlbumClick = { openedAlbum = it }
                    )
                }
            }
        }
    }
}

@Composable
private fun PickerMediaGrid(
    items: List<MediaItem>,
    selectedUris: List<Uri>,
    isSelectionMode: Boolean,
    onItemClick: (MediaItem) -> Unit
) {
    if (items.isEmpty()) {
        EmptyStateView(
            icon = Icons.Outlined.Info,
            title = "No media found",
            subtitle = "Nothing available to pick for this filter"
        )
        return
    }
    val gridState = rememberViewportOnlyLazyGridState()
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(4),
        contentPadding = PaddingValues(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        items(items, key = { it.id }) { item ->
            MediaThumbnail(
                item = item,
                onClick = { onItemClick(item) },
                isSelectionMode = isSelectionMode,
                isSelected = item.uri in selectedUris,
                isScrolling = gridState.isScrollInProgress,
                targetSize = 160,
                modifier = Modifier.aspectRatio(1f)
            )
        }
    }
}

@Composable
private fun PickerAlbumsGrid(
    albums: List<Album>,
    onAlbumClick: (Album) -> Unit
) {
    if (albums.isEmpty()) {
        EmptyStateView(
            icon = Icons.Outlined.PlayArrow,
            title = "No albums found",
            subtitle = "Albums matching this media type will appear here"
        )
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        contentPadding = PaddingValues(12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        items(albums, key = { it.id }) { album ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onAlbumClick(album) },
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                )
            ) {
                Column {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        if (album.coverUri != Uri.EMPTY) {
                            AsyncImage(
                                model = album.coverUri,
                                contentDescription = album.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Outlined.Home,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(40.dp)
                            )
                        }
                    }
                    Column(modifier = Modifier.padding(10.dp)) {
                        Text(
                            text = album.name,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${album.itemCount} items" + when {
                                album.isSmartAlbum -> " · Favorites"
                                album.isCustom -> " · Custom"
                                else -> ""
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
