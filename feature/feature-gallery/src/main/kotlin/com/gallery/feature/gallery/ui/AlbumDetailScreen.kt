package com.gallery.feature.gallery.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.IntentSender
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.gallery.core.domain.model.Album
import com.gallery.core.domain.model.MediaItem
import com.gallery.core.ui.components.AddToAlbumDialog
import com.gallery.core.ui.components.AnimatedPinchGridContainer
import com.gallery.core.ui.components.ChangeAlbumCoverDialog
import com.gallery.core.ui.components.CreateAlbumDialog
import com.gallery.core.ui.components.EmptyStateView
import com.gallery.core.ui.components.GridScrollPosition
import com.gallery.core.ui.components.MediaThumbnail
import com.gallery.core.ui.components.MoveAlbumToVaultDialog
import com.gallery.core.ui.components.MoveToAlbumDialog
import com.gallery.core.ui.components.MoveToGroupDialog
import com.gallery.core.ui.components.MoveToVaultAlbumDialog
import com.gallery.core.ui.components.SetWallpaperDialog
import com.gallery.core.ui.components.VerticalFastScrollbar
import com.gallery.core.ui.components.gridThumbnailTargetSize
import com.gallery.core.ui.components.rememberViewportOnlyLazyGridState
import com.gallery.core.ui.util.WallpaperHelper
import com.gallery.core.ui.util.WallpaperTarget
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class AlbumSortOrder(val label: String) {
    NEWEST_FIRST("Newest first"),
    OLDEST_FIRST("Oldest first"),
    NAME_ASC("Name (A–Z)"),
    NAME_DESC("Name (Z–A)"),
    LARGEST_FIRST("Largest first")
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun AlbumDetailScreen(
    album: Album,
    onBack: () -> Unit,
    onMediaClick: (Long, Boolean) -> Unit,
    onMoveItemsToVault: (List<MediaItem>, String) -> Unit = { _, _ -> },
    onDeleteItemsToRecycleBin: (List<MediaItem>) -> Unit = {},
    vaultAlbums: List<String> = emptyList(),
    allMedia: List<MediaItem> = emptyList(),
    customAlbums: List<Album> = emptyList(),
    onToggleFavoritesForSelected: (List<MediaItem>) -> Unit = {},
    onAddSelectedToCustomAlbum: (Long, List<MediaItem>) -> Unit = { _, _ -> },
    onCreateAndAddSelectedToCustomAlbum: (String, List<MediaItem>) -> Unit = { _, _ -> },
    onRemoveSelectedFromAlbum: (Long, List<MediaItem>) -> Unit = { _, _ -> },
    onRenameAlbum: (Album, String) -> Unit = { _, _ -> },
    onChangeCover: (Album, Uri) -> Unit = { _, _ -> },
    onMoveToGroup: (Album, String) -> Unit = { _, _ -> },
    onResetAlbumGroup: (Album) -> Unit = {},
    existingGroupNames: List<String> = emptyList(),
    currentGroupName: String? = null,
    onDeleteAlbum: (Long) -> Unit = {},
    onAddItemsToAlbum: (Long, List<MediaItem>) -> Unit = { _, _ -> },
    albums: List<Album> = emptyList(),
    onMoveItemsToAlbum: (List<MediaItem>, Album?, String?) -> Unit = { _, _, _ -> },
    pendingMoveIntentSender: IntentSender? = null,
    onRetryMoveAfterPermission: () -> Unit = {},
    onClearPendingMoveIntent: () -> Unit = {},
    pendingDeleteIntentSender: IntentSender? = null,
    onConfirmDeleteIntent: () -> Unit = {},
    onCancelDeleteIntent: () -> Unit = {},
    onClearPendingDeleteIntent: () -> Unit = {},
    showDirectTransferPermissionDialog: Boolean = false,
    onDismissDirectTransferDialog: () -> Unit = {},
    getSavedScrollPosition: (String) -> GridScrollPosition = { GridScrollPosition() },
    onSaveScrollPosition: (String, Int, Int) -> Unit = { _, _, _ -> },
    columnCount: Int = 3,
    isSettingWallpaper: Boolean = false,
    onSetWallpaper: (MediaItem.Photo, WallpaperTarget, (Boolean) -> Unit) -> Unit = { _, _, cb -> cb(false) },
    onShowMessage: (String) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scrollKey = "album_${album.id}"
    val savedScroll = remember(album.id) { getSavedScrollPosition(scrollKey) }
    val gridState = rememberViewportOnlyLazyGridState(
        initialFirstVisibleItemIndex = savedScroll.index,
        initialFirstVisibleItemScrollOffset = savedScroll.offset
    )

    // Safety net: if savedScroll.index > 0 and grid starts at 0 while items are available, scroll to saved
    LaunchedEffect(album.items.isNotEmpty()) {
        if (album.items.isNotEmpty() && savedScroll.index > 0 && gridState.firstVisibleItemIndex == 0) {
            gridState.scrollToItem(savedScroll.index, savedScroll.offset)
        }
    }

    var selectedIds by remember { mutableStateOf(emptySet<Long>()) }
    var sortOrder by remember(album.id) { mutableStateOf(AlbumSortOrder.NEWEST_FIRST) }
    var localColumnCount by remember(album.id) { mutableIntStateOf(columnCount.coerceIn(2, 7)) }
    var showMoveToVaultDialog by remember { mutableStateOf(false) }
    var showMoveAlbumToVaultDialog by remember { mutableStateOf(false) }
    var showMoveToAlbumDialog by remember { mutableStateOf(false) }
    var showAddToAlbumDialog by remember { mutableStateOf(false) }
    var showAddItemsSheet by remember { mutableStateOf(false) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var showChangeCoverDialog by remember { mutableStateOf(false) }
    var showMoveToGroupDialog by remember { mutableStateOf(false) }
    var showDeleteAlbumDialog by remember { mutableStateOf(false) }
    var showSortDialog by remember { mutableStateOf(false) }
    var showGridColumnsDialog by remember { mutableStateOf(false) }
    var showAlbumInfoSheet by remember { mutableStateOf(false) }
    var showMenu by remember { mutableStateOf(false) }
    var photoForWallpaper by remember { mutableStateOf<MediaItem.Photo?>(null) }

    val sortedItems = remember(album.items, sortOrder) {
        when (sortOrder) {
            AlbumSortOrder.NEWEST_FIRST -> album.items.sortedByDescending { it.dateAdded }
            AlbumSortOrder.OLDEST_FIRST -> album.items.sortedBy { it.dateAdded }
            AlbumSortOrder.NAME_ASC -> album.items.sortedBy { it.name.lowercase(Locale.getDefault()) }
            AlbumSortOrder.NAME_DESC -> album.items.sortedByDescending { it.name.lowercase(Locale.getDefault()) }
            AlbumSortOrder.LARGEST_FIRST -> album.items.sortedByDescending { it.size }
        }
    }

    val isSelectionMode = selectedIds.isNotEmpty()

    val movePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            onRetryMoveAfterPermission()
        } else {
            onClearPendingMoveIntent()
        }
    }

    LaunchedEffect(pendingMoveIntentSender) {
        pendingMoveIntentSender?.let { sender ->
            movePermissionLauncher.launch(IntentSenderRequest.Builder(sender).build())
        }
    }

    val systemDeleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            onConfirmDeleteIntent()
        } else {
            onCancelDeleteIntent()
        }
    }

    val manageFilesAccessLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        if (com.gallery.core.data.permissions.MediaPermissionManager.canModifyMediaSilently(context)) {
            onDismissDirectTransferDialog()
            onConfirmDeleteIntent()
        }
    }

    if (showDirectTransferPermissionDialog) {
        com.gallery.core.ui.components.DirectVaultTransferPermissionDialog(
            onDismissRequest = {
                onDismissDirectTransferDialog()
                onCancelDeleteIntent()
            },
            onAllowDirectTransfer = {
                onDismissDirectTransferDialog()
                manageFilesAccessLauncher.launch(
                    com.gallery.core.data.permissions.MediaPermissionManager.createManageAllFilesAccessIntent(context)
                )
            },
            onContinueWithSystemPopup = {
                onDismissDirectTransferDialog()
                pendingDeleteIntentSender?.let { sender ->
                    systemDeleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
                    onClearPendingDeleteIntent()
                }
            }
        )
    }

    LaunchedEffect(pendingDeleteIntentSender, showDirectTransferPermissionDialog) {
        if (!showDirectTransferPermissionDialog) {
            pendingDeleteIntentSender?.let { sender ->
                systemDeleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
                onClearPendingDeleteIntent()
            }
        }
    }

    BackHandler(enabled = isSelectionMode) {
        selectedIds = emptySet()
    }
    BackHandler(enabled = !isSelectionMode) {
        onBack()
    }

    val selectedItems = remember(selectedIds, sortedItems) {
        sortedItems.filter { it.id in selectedIds }
    }

    fun shareItems(items: List<MediaItem>, chooserTitle: String) {
        if (items.isEmpty()) return
        val uris = ArrayList(items.map { it.uri })
        val shareIntent = Intent().apply {
            action = if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE
            if (uris.size == 1) {
                putExtra(Intent.EXTRA_STREAM, uris.first())
            } else {
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
            type = when {
                items.all { it is MediaItem.Photo } -> "image/*"
                items.all { it is MediaItem.Video } -> "video/*"
                else -> "*/*"
            }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            context.startActivity(Intent.createChooser(shareIntent, chooserTitle))
        } catch (_: ActivityNotFoundException) {
            onShowMessage("No app available to share items")
        } catch (_: Exception) {
            onShowMessage("Too many items to share at once — select fewer items")
        }
    }

    Scaffold(
        topBar = {
            if (isSelectionMode) {
                var showSelectionMenu by remember { mutableStateOf(false) }

                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = { selectedIds = emptySet() }) {
                            Icon(Icons.Filled.Close, contentDescription = "Clear selection")
                        }
                    },
                    title = {
                        Text(
                            text = "${selectedIds.size} selected",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    actions = {
                        IconButton(onClick = {
                            val allIds = sortedItems.map { it.id }.toSet()
                            selectedIds = if (selectedIds.containsAll(allIds)) emptySet() else allIds
                        }) {
                            Icon(Icons.Outlined.SelectAll, contentDescription = "Select all")
                        }
                        IconButton(onClick = { shareItems(selectedItems, "Share ${selectedItems.size} items") }) {
                            Icon(Icons.Outlined.Share, contentDescription = "Share")
                        }
                        IconButton(onClick = {
                            onDeleteItemsToRecycleBin(selectedItems)
                            selectedIds = emptySet()
                        }) {
                            Icon(
                                imageVector = Icons.Outlined.Delete,
                                contentDescription = "Delete",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                        Box {
                            IconButton(onClick = { showSelectionMenu = true }) {
                                Icon(Icons.Outlined.MoreVert, contentDescription = "More options")
                            }
                            DropdownMenu(
                                expanded = showSelectionMenu,
                                onDismissRequest = { showSelectionMenu = false },
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.85f))
                            ) {
                                DropdownMenuItem(
                                    text = { Text("Add to Favorites") },
                                    leadingIcon = {
                                        Icon(Icons.Outlined.FavoriteBorder, contentDescription = null)
                                    },
                                    onClick = {
                                        showSelectionMenu = false
                                        onToggleFavoritesForSelected(selectedItems)
                                        selectedIds = emptySet()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Add to Album") },
                                    leadingIcon = {
                                        Icon(Icons.Outlined.CreateNewFolder, contentDescription = null)
                                    },
                                    onClick = {
                                        showSelectionMenu = false
                                        showAddToAlbumDialog = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Move to Album") },
                                    leadingIcon = {
                                        Icon(Icons.AutoMirrored.Outlined.DriveFileMove, contentDescription = null)
                                    },
                                    onClick = {
                                        showSelectionMenu = false
                                        showMoveToAlbumDialog = true
                                    }
                                )
                                if (album.isCustom) {
                                    DropdownMenuItem(
                                        text = { Text("Remove from Album") },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Outlined.FolderDelete,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.error
                                            )
                                        },
                                        onClick = {
                                            showSelectionMenu = false
                                            onRemoveSelectedFromAlbum(album.id, selectedItems)
                                            selectedIds = emptySet()
                                        }
                                    )
                                }
                                if (selectedItems.size == 1) {
                                    val singlePhoto = selectedItems.singleOrNull() as? MediaItem.Photo
                                    if (singlePhoto != null) {
                                        DropdownMenuItem(
                                            text = { Text("Set as wallpaper") },
                                            leadingIcon = {
                                                Icon(Icons.Outlined.Wallpaper, contentDescription = null)
                                            },
                                            onClick = {
                                                showSelectionMenu = false
                                                photoForWallpaper = singlePhoto
                                            }
                                        )
                                    }
                                }
                                DropdownMenuItem(
                                    text = { Text("Move to Secure Folder") },
                                    leadingIcon = {
                                        Icon(Icons.Outlined.Lock, contentDescription = null)
                                    },
                                    onClick = {
                                        showSelectionMenu = false
                                        showMoveToVaultDialog = true
                                    }
                                )
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                        titleContentColor = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                )
            } else {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back")
                        }
                    },
                    title = {
                        Column {
                            Text(
                                text = album.name,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "${album.itemCount} items${if (album.isCustom) " · Custom Album" else ""}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    actions = {
                        if (album.isCustom) {
                            IconButton(onClick = { showAddItemsSheet = true }) {
                                Icon(Icons.Filled.AddPhotoAlternate, contentDescription = "Add Items to Album")
                            }
                        }
                        Box {
                            IconButton(onClick = { showMenu = true }) {
                                Icon(Icons.Outlined.MoreVert, contentDescription = "Album options")
                            }
                            DropdownMenu(
                                expanded = showMenu,
                                onDismissRequest = { showMenu = false },
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.85f))
                            ) {
                                // Section A — Selection & View
                                if (album.items.isNotEmpty()) {
                                    DropdownMenuItem(
                                        text = { Text("Select all") },
                                        leadingIcon = { Icon(Icons.Outlined.SelectAll, null) },
                                        onClick = {
                                            showMenu = false
                                            selectedIds = sortedItems.map { it.id }.toSet()
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Sort by") },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Outlined.Sort, null) },
                                    onClick = {
                                        showMenu = false
                                        showSortDialog = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Grid columns") },
                                    leadingIcon = { Icon(Icons.Outlined.GridView, null) },
                                    onClick = {
                                        showMenu = false
                                        showGridColumnsDialog = true
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("Album info") },
                                    leadingIcon = { Icon(Icons.Outlined.Info, null) },
                                    onClick = {
                                        showMenu = false
                                        showAlbumInfoSheet = true
                                    }
                                )

                                // Section B — Organize & Customize
                                if (!album.isSmartAlbum) {
                                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                    if (album.isCustom) {
                                        DropdownMenuItem(
                                            text = { Text("Add items") },
                                            leadingIcon = { Icon(Icons.Outlined.Add, null) },
                                            onClick = {
                                                showMenu = false
                                                showAddItemsSheet = true
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("Rename album") },
                                        leadingIcon = { Icon(Icons.Outlined.Edit, null) },
                                        onClick = {
                                            showMenu = false
                                            showRenameDialog = true
                                        }
                                    )
                                    if (album.items.isNotEmpty()) {
                                        DropdownMenuItem(
                                            text = { Text("Change cover image") },
                                            leadingIcon = { Icon(Icons.Outlined.Image, null) },
                                            onClick = {
                                                showMenu = false
                                                showChangeCoverDialog = true
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("Move to group") },
                                        leadingIcon = { Icon(Icons.AutoMirrored.Outlined.DriveFileMove, null) },
                                        onClick = {
                                            showMenu = false
                                            showMoveToGroupDialog = true
                                        }
                                    )
                                }

                                // Section C — Share, Secure & Delete
                                if (album.items.isNotEmpty() || !album.isSmartAlbum) {
                                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                                }
                                if (album.items.isNotEmpty()) {
                                    DropdownMenuItem(
                                        text = { Text("Share album") },
                                        leadingIcon = { Icon(Icons.Outlined.Share, null) },
                                        onClick = {
                                            showMenu = false
                                            shareItems(sortedItems, "Share \"${album.name}\"")
                                        }
                                    )
                                }
                                if (!album.isSmartAlbum && album.items.isNotEmpty()) {
                                    DropdownMenuItem(
                                        text = { Text("Move to Secure Folder") },
                                        leadingIcon = { Icon(Icons.Outlined.Lock, null) },
                                        onClick = {
                                            showMenu = false
                                            showMoveAlbumToVaultDialog = true
                                        }
                                    )
                                }
                                if (!album.isSmartAlbum) {
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = "Delete album",
                                                color = MaterialTheme.colorScheme.error
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Outlined.Delete,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.error
                                            )
                                        },
                                        onClick = {
                                            showMenu = false
                                            showDeleteAlbumDialog = true
                                        }
                                    )
                                }
                            }
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                )
            }
        }
    ) { paddingValues ->
        Box(
            modifier = modifier
                .padding(paddingValues)
                .fillMaxSize()
        ) {
            if (album.items.isEmpty()) {
                EmptyStateView(
                    icon = Icons.Outlined.PhotoAlbum,
                    title = "Album is Empty",
                    subtitle = if (album.isCustom) "Tap '+' above to add photos and videos to this album" else "No photos or videos found in this folder"
                )
            } else {
                AnimatedPinchGridContainer(
                    currentColumns = localColumnCount,
                    onColumnsChanged = { localColumnCount = it.coerceIn(2, 7) },
                    minColumns = 2,
                    maxColumns = 7,
                    gridState = gridState,
                    initialFirstVisibleItemIndex = savedScroll.index,
                    initialFirstVisibleItemScrollOffset = savedScroll.offset,
                    onScrollPositionChanged = { idx, off ->
                        onSaveScrollPosition(scrollKey, idx, off)
                    },
                    modifier = Modifier.fillMaxSize(),
                    overlayContent = { activeGridState, _ ->
                        VerticalFastScrollbar(
                            gridState = activeGridState,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                ) { layerColumns, layerGridState, isPreviewLayer, tileAspectRatio ->
                    val targetSize = gridThumbnailTargetSize(layerColumns)
                    val isLayerScrolling by remember(layerGridState) {
                        derivedStateOf { layerGridState.isScrollInProgress }
                    }
                    val effectiveScrolling = if (isPreviewLayer) false else isLayerScrolling

                    LazyVerticalGrid(
                        state = layerGridState,
                        columns = GridCells.Fixed(layerColumns),
                        contentPadding = PaddingValues(2.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(sortedItems, key = { it.id }) { mediaItem ->
                            MediaThumbnail(
                                item = mediaItem,
                                onClick = {
                                    if (isSelectionMode) {
                                        selectedIds = if (mediaItem.id in selectedIds) selectedIds - mediaItem.id else selectedIds + mediaItem.id
                                    } else {
                                        onSaveScrollPosition(scrollKey, layerGridState.firstVisibleItemIndex, layerGridState.firstVisibleItemScrollOffset)
                                        onMediaClick(mediaItem.id, mediaItem is MediaItem.Video)
                                    }
                                },
                                onLongClick = {
                                    selectedIds = if (mediaItem.id in selectedIds) selectedIds - mediaItem.id else selectedIds + mediaItem.id
                                },
                                isSelectionMode = isSelectionMode,
                                isSelected = mediaItem.id in selectedIds,
                                isScrolling = effectiveScrolling,
                                forceLoad = isPreviewLayer,
                                targetSize = targetSize,
                                modifier = Modifier.aspectRatio(tileAspectRatio)
                            )
                        }
                    }
                }
            }
        }
    }

    // Move to Vault Dialog
    // Set as Wallpaper Dialog (Album Selection)
    photoForWallpaper?.let { photo ->
        SetWallpaperDialog(
            imageUri = photo.uri,
            isApplying = isSettingWallpaper,
            onDismiss = { photoForWallpaper = null },
            onSelectTarget = { target ->
                onSetWallpaper(photo, target) { success ->
                    photoForWallpaper = null
                    if (success) {
                        selectedIds = emptySet()
                    }
                }
            },
            onOpenSystemPicker = {
                photoForWallpaper = null
                val intent = WallpaperHelper.createSystemWallpaperPickerIntent(
                    context = context,
                    imageUri = photo.uri,
                    mimeType = photo.mimeType
                )
                if (intent != null) {
                    try {
                        context.startActivity(intent)
                    } catch (_: ActivityNotFoundException) {
                        onShowMessage("No system wallpaper picker available")
                    }
                } else {
                    onShowMessage("No system wallpaper picker available")
                }
            }
        )
    }

    if (showMoveToVaultDialog) {
        MoveToVaultAlbumDialog(
            itemCount = selectedIds.size,
            existingAlbums = vaultAlbums,
            onDismiss = { showMoveToVaultDialog = false },
            onConfirm = { albumName ->
                showMoveToVaultDialog = false
                onMoveItemsToVault(selectedItems, albumName)
                selectedIds = emptySet()
            }
        )
    }

    // Move to Album Dialog (for batch selection in AlbumDetailScreen)
    if (showMoveToAlbumDialog) {
        MoveToAlbumDialog(
            itemCount = selectedIds.size,
            albums = albums,
            currentAlbumId = album.id,
            onDismiss = { showMoveToAlbumDialog = false },
            onConfirm = { targetAlbum, newAlbumName ->
                showMoveToAlbumDialog = false
                onMoveItemsToAlbum(selectedItems, targetAlbum, newAlbumName)
                selectedIds = emptySet()
            }
        )
    }

    // Add to Album Dialog (for batch selection in AlbumDetailScreen)
    if (showAddToAlbumDialog) {
        AddToAlbumDialog(
            customAlbums = customAlbums,
            onDismissRequest = { showAddToAlbumDialog = false },
            onSelectAlbum = { targetAlbumId ->
                showAddToAlbumDialog = false
                onAddSelectedToCustomAlbum(targetAlbumId, selectedItems)
                selectedIds = emptySet()
            },
            onCreateNewAlbum = { newName ->
                showAddToAlbumDialog = false
                onCreateAndAddSelectedToCustomAlbum(newName, selectedItems)
                selectedIds = emptySet()
            },
            itemCount = selectedItems.size
        )
    }

    // Rename Album Dialog (Custom & Device albums)
    if (showRenameDialog) {
        CreateAlbumDialog(
            title = "Rename Album",
            initialName = album.name,
            confirmButtonText = "Rename",
            onDismissRequest = { showRenameDialog = false },
            onConfirm = { newName ->
                showRenameDialog = false
                onRenameAlbum(album, newName)
            }
        )
    }

    // Change Album Cover Dialog
    if (showChangeCoverDialog) {
        ChangeAlbumCoverDialog(
            album = album,
            onDismissRequest = { showChangeCoverDialog = false },
            onSelectCover = { uri ->
                showChangeCoverDialog = false
                onChangeCover(album, uri)
            }
        )
    }

    // Move to Group Dialog
    if (showMoveToGroupDialog) {
        MoveToGroupDialog(
            album = album,
            existingGroups = existingGroupNames,
            currentGroupName = currentGroupName,
            onDismissRequest = { showMoveToGroupDialog = false },
            onSelectGroup = { groupName ->
                showMoveToGroupDialog = false
                onMoveToGroup(album, groupName)
            },
            onResetToDefault = {
                showMoveToGroupDialog = false
                onResetAlbumGroup(album)
            }
        )
    }

    // Move Entire Album to Secure Folder Dialog
    if (showMoveAlbumToVaultDialog) {
        MoveAlbumToVaultDialog(
            selectedAlbums = listOf(album),
            existingVaultAlbums = vaultAlbums,
            onDismiss = { showMoveAlbumToVaultDialog = false },
            onConfirm = { _, targetVaultAlbum ->
                showMoveAlbumToVaultDialog = false
                onMoveItemsToVault(album.items, targetVaultAlbum)
            }
        )
    }

    // Delete Album Dialog (type-aware)
    if (showDeleteAlbumDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteAlbumDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            icon = { Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.error) },
            title = { Text("Delete Album?") },
            text = {
                Text(
                    if (album.isCustom) {
                        "\"${album.name}\" will be deleted. Photos and videos inside will NOT be deleted from your device."
                    } else {
                        "All ${album.itemCount} item(s) in \"${album.name}\" will be moved to the Recycle Bin."
                    }
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteAlbumDialog = false
                        if (album.isCustom) {
                            onDeleteAlbum(album.id)
                        } else {
                            onDeleteItemsToRecycleBin(album.items)
                        }
                        onBack()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAlbumDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Sort By Dialog
    if (showSortDialog) {
        AlertDialog(
            onDismissRequest = { showSortDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            icon = { Icon(Icons.AutoMirrored.Outlined.Sort, null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text("Sort by") },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    AlbumSortOrder.entries.forEach { order ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    sortOrder = order
                                    showSortDialog = false
                                }
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = sortOrder == order,
                                onClick = {
                                    sortOrder = order
                                    showSortDialog = false
                                }
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = order.label,
                                style = MaterialTheme.typography.bodyLarge
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showSortDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Grid Columns Dialog
    if (showGridColumnsDialog) {
        AlertDialog(
            onDismissRequest = { showGridColumnsDialog = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 6.dp,
            icon = { Icon(Icons.Outlined.GridView, null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text("Grid columns") },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    listOf(2, 3, 4, 5).forEach { cols ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    localColumnCount = cols
                                    showGridColumnsDialog = false
                                }
                                .padding(vertical = 8.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = localColumnCount == cols,
                                onClick = {
                                    localColumnCount = cols
                                    showGridColumnsDialog = false
                                }
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "$cols columns",
                                style = MaterialTheme.typography.bodyLarge
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { showGridColumnsDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Album Info Bottom Sheet
    if (showAlbumInfoSheet) {
        val photoCount = remember(album.items) { album.items.count { it is MediaItem.Photo } }
        val videoCount = remember(album.items) { album.items.count { it is MediaItem.Video } }
        val totalBytes = remember(album.items) { album.items.sumOf { it.size } }
        val dateRangeText = remember(album.items) {
            val minSec = album.items.minOfOrNull { it.dateAdded }
            val maxSec = album.items.maxOfOrNull { it.dateAdded }
            if (minSec != null && maxSec != null) {
                val fmt = SimpleDateFormat("MMM d, yyyy", Locale.getDefault())
                val startStr = fmt.format(Date(minSec * 1000L))
                val endStr = fmt.format(Date(maxSec * 1000L))
                if (startStr == endStr) startStr else "$startStr → $endStr"
            } else {
                "—"
            }
        }
        val folderPath = remember(album) {
            if (!album.isCustom && !album.isSmartAlbum) {
                album.items.firstNotNullOfOrNull { it.filePath }?.let { File(it).parent }
            } else null
        }
        val albumTypeLabel = when {
            album.isSmartAlbum -> "Smart Album"
            album.isCustom -> "Custom Album"
            else -> "Device Folder"
        }

        ModalBottomSheet(
            onDismissRequest = { showAlbumInfoSheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = album.name,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold
                )
                AlbumInfoRow(label = "Type", value = albumTypeLabel)
                AlbumInfoRow(
                    label = "Items",
                    value = "${album.items.size} total ($photoCount photos, $videoCount videos)"
                )
                AlbumInfoRow(label = "Total size", value = formatAlbumBytes(totalBytes))
                AlbumInfoRow(label = "Date range", value = dateRangeText)
                if (!folderPath.isNullOrBlank()) {
                    AlbumInfoRow(label = "Folder path", value = folderPath)
                }
            }
        }
    }

    // Add Items to Custom Album Multi-Select Sheet
    if (showAddItemsSheet) {
        val existingIds = remember(album.items) { album.items.map { it.id }.toSet() }
        val availableMedia = remember(allMedia, existingIds) {
            allMedia.filter { it.id !in existingIds }
        }
        var sheetSelectedIds by remember { mutableStateOf(emptySet<Long>()) }

        ModalBottomSheet(
            onDismissRequest = { showAddItemsSheet = false },
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 24.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Add to \"${album.name}\"",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (sheetSelectedIds.isEmpty()) "Select photos & videos" else "${sheetSelectedIds.size} selected",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Button(
                        onClick = {
                            val itemsToAdd = availableMedia.filter { it.id in sheetSelectedIds }
                            onAddItemsToAlbum(album.id, itemsToAdd)
                            showAddItemsSheet = false
                        },
                        enabled = sheetSelectedIds.isNotEmpty()
                    ) {
                        Text("Add")
                    }
                }

                if (availableMedia.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(200.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "All photos and videos are already in this album",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    val sheetGridState = rememberViewportOnlyLazyGridState()
                    val isSheetScrolling by remember { derivedStateOf { sheetGridState.isScrollInProgress } }
                    LazyVerticalGrid(
                        state = sheetGridState,
                        columns = GridCells.Fixed(3),
                        contentPadding = PaddingValues(4.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                    ) {
                        items(availableMedia, key = { it.id }) { item ->
                            val isSelected = item.id in sheetSelectedIds
                            MediaThumbnail(
                                item = item,
                                onClick = {
                                    sheetSelectedIds = if (isSelected) sheetSelectedIds - item.id else sheetSelectedIds + item.id
                                },
                                isSelectionMode = true,
                                isSelected = isSelected,
                                isScrolling = isSheetScrolling,
                                targetSize = 160,
                                modifier = Modifier.aspectRatio(1f)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlbumInfoRow(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

private fun formatAlbumBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.getDefault(), "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.getDefault(), "%.1f MB", mb)
    val gb = mb / 1024.0
    return String.format(Locale.getDefault(), "%.2f GB", gb)
}
