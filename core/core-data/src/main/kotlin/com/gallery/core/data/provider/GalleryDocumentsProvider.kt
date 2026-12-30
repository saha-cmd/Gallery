package com.gallery.core.data.provider

import android.content.ContentUris
import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Point
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import android.provider.MediaStore
import android.util.Size
import com.gallery.core.data.db.AlbumGroupDao
import com.gallery.core.data.db.CustomAlbumDao
import com.gallery.core.data.db.FavoriteDao
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.io.FileNotFoundException

class GalleryDocumentsProvider : DocumentsProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface GalleryDocumentsEntryPoint {
        fun favoriteDao(): FavoriteDao
        fun customAlbumDao(): CustomAlbumDao
        fun albumGroupDao(): AlbumGroupDao
    }

    companion object {
        private const val ROOT_ID = "root"
        private const val DOC_ROOT = "root"
        private const val DOC_FAVORITES = "favorites"
        private const val DOC_CUSTOM_ALBUMS = "custom_albums"
        private const val DOC_ALBUM_GROUPS = "album_groups"

        private const val PREFIX_CUSTOM_ALBUM = "custom_album:"
        private const val PREFIX_GROUP = "group:"
        private const val PREFIX_DEVICE_ALBUM = "device_album:"
        private const val PREFIX_MEDIA_IMG = "media:img:"
        private const val PREFIX_MEDIA_VID = "media:vid:"

        private val DEFAULT_ROOT_PROJECTION = arrayOf(
            DocumentsContract.Root.COLUMN_ROOT_ID,
            DocumentsContract.Root.COLUMN_ICON,
            DocumentsContract.Root.COLUMN_TITLE,
            DocumentsContract.Root.COLUMN_FLAGS,
            DocumentsContract.Root.COLUMN_DOCUMENT_ID,
            DocumentsContract.Root.COLUMN_MIME_TYPES
        )

        private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_FLAGS,
            DocumentsContract.Document.COLUMN_SIZE
        )
    }

    private val entryPoint: GalleryDocumentsEntryPoint?
        get() {
            val ctx = context?.applicationContext ?: return null
            return try {
                EntryPointAccessors.fromApplication(ctx, GalleryDocumentsEntryPoint::class.java)
            } catch (_: Exception) {
                null
            }
        }

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_ROOT_PROJECTION)
        val appLabel = context?.applicationInfo?.loadLabel(context!!.packageManager)?.toString() ?: "Gallery"
        val iconRes = context?.applicationInfo?.icon ?: 0
        result.newRow().apply {
            add(DocumentsContract.Root.COLUMN_ROOT_ID, ROOT_ID)
            add(DocumentsContract.Root.COLUMN_ICON, iconRes)
            add(DocumentsContract.Root.COLUMN_TITLE, appLabel)
            add(DocumentsContract.Root.COLUMN_FLAGS, DocumentsContract.Root.FLAG_LOCAL_ONLY)
            add(DocumentsContract.Root.COLUMN_DOCUMENT_ID, DOC_ROOT)
            add(DocumentsContract.Root.COLUMN_MIME_TYPES, "image/*\nvideo/*")
        }
        return result
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        val ep = entryPoint ?: return result
        try {
            when {
                documentId == DOC_ROOT -> addFolderRow(result, DOC_ROOT, "Gallery")
                documentId == DOC_FAVORITES -> addFolderRow(result, DOC_FAVORITES, "Favorites")
                documentId == DOC_CUSTOM_ALBUMS -> addFolderRow(result, DOC_CUSTOM_ALBUMS, "Custom Albums")
                documentId == DOC_ALBUM_GROUPS -> addFolderRow(result, DOC_ALBUM_GROUPS, "Album Groups")
                documentId.startsWith(PREFIX_CUSTOM_ALBUM) -> {
                    val dbId = documentId.removePrefix(PREFIX_CUSTOM_ALBUM).toLongOrNull() ?: return result
                    val entity = runBlocking { ep.customAlbumDao().getAlbumById(dbId) } ?: return result
                    addFolderRow(result, documentId, entity.name)
                }
                documentId.startsWith(PREFIX_GROUP) -> {
                    val groupId = documentId.removePrefix(PREFIX_GROUP).toLongOrNull() ?: return result
                    val group = runBlocking { ep.albumGroupDao().getGroupById(groupId) } ?: return result
                    addFolderRow(result, documentId, group.groupName)
                }
                documentId.startsWith(PREFIX_DEVICE_ALBUM) -> {
                    val bucketId = documentId.removePrefix(PREFIX_DEVICE_ALBUM).toLongOrNull() ?: return result
                    val folderName = queryDeviceAlbums()[bucketId]?.name ?: "Album"
                    addFolderRow(result, documentId, folderName)
                }
                documentId.startsWith(PREFIX_MEDIA_IMG) || documentId.startsWith(PREFIX_MEDIA_VID) -> {
                    val isVideo = documentId.startsWith(PREFIX_MEDIA_VID)
                    val mediaId = documentId
                        .removePrefix(if (isVideo) PREFIX_MEDIA_VID else PREFIX_MEDIA_IMG)
                        .toLongOrNull() ?: return result
                    val item = querySingleMedia(mediaId, isVideo) ?: return result
                    addMediaRow(result, item)
                }
            }
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
        return result
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val result = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        val ep = entryPoint ?: return result
        try {
            when {
                parentDocumentId == DOC_ROOT -> {
                    addFolderRow(result, DOC_FAVORITES, "Favorites")
                    addFolderRow(result, DOC_CUSTOM_ALBUMS, "Custom Albums")
                    val groups = runBlocking { ep.albumGroupDao().getAllGroups() }
                    if (groups.isNotEmpty()) {
                        addFolderRow(result, DOC_ALBUM_GROUPS, "Album Groups")
                    }
                    queryDeviceAlbums().values
                        .sortedByDescending { it.count }
                        .forEach { album ->
                            addFolderRow(result, "$PREFIX_DEVICE_ALBUM${album.bucketId}", album.name)
                        }
                }
                parentDocumentId == DOC_FAVORITES -> {
                    val favIds = runBlocking { ep.favoriteDao().getAllFavoriteIds().first() }.toSet()
                    if (favIds.isNotEmpty()) {
                        queryAllMedia()
                            .filter { it.id in favIds }
                            .sortedByDescending { it.dateModifiedMillis }
                            .forEach { addMediaRow(result, it) }
                    }
                }
                parentDocumentId == DOC_CUSTOM_ALBUMS -> {
                    val albums = runBlocking { ep.customAlbumDao().getAllAlbums().first() }
                    albums.forEach { album ->
                        addFolderRow(result, "$PREFIX_CUSTOM_ALBUM${album.id}", album.name)
                    }
                }
                parentDocumentId.startsWith(PREFIX_CUSTOM_ALBUM) -> {
                    val dbId = parentDocumentId.removePrefix(PREFIX_CUSTOM_ALBUM).toLongOrNull() ?: return result
                    val mediaIds = runBlocking { ep.customAlbumDao().getItemsForAlbum(dbId).first() }
                        .map { it.mediaId }
                        .toSet()
                    if (mediaIds.isNotEmpty()) {
                        queryAllMedia()
                            .filter { it.id in mediaIds }
                            .sortedByDescending { it.dateModifiedMillis }
                            .forEach { addMediaRow(result, it) }
                    }
                }
                parentDocumentId == DOC_ALBUM_GROUPS -> {
                    val groups = runBlocking { ep.albumGroupDao().getAllGroups() }
                    groups.forEach { group ->
                        addFolderRow(result, "$PREFIX_GROUP${group.groupId}", group.groupName)
                    }
                }
                parentDocumentId.startsWith(PREFIX_GROUP) -> {
                    val groupId = parentDocumentId.removePrefix(PREFIX_GROUP).toLongOrNull() ?: return result
                    val members = runBlocking { ep.albumGroupDao().getMembersForGroup(groupId) }
                    val deviceAlbums = queryDeviceAlbums()
                    val customAlbums = runBlocking { ep.customAlbumDao().getAllAlbums().first() }
                    members.forEach { member ->
                        val rawId = member.albumKey.removePrefix("album_").toLongOrNull() ?: return@forEach
                        if (rawId <= -100L) {
                            val dbId = (-rawId) - 100L
                            customAlbums.find { it.id == dbId }?.let { alb ->
                                addFolderRow(result, "$PREFIX_CUSTOM_ALBUM${alb.id}", alb.name)
                            }
                        } else if (rawId > 0L) {
                            deviceAlbums[rawId]?.let { alb ->
                                addFolderRow(result, "$PREFIX_DEVICE_ALBUM${alb.bucketId}", alb.name)
                            }
                        }
                    }
                }
                parentDocumentId.startsWith(PREFIX_DEVICE_ALBUM) -> {
                    val bucketId = parentDocumentId.removePrefix(PREFIX_DEVICE_ALBUM).toLongOrNull() ?: return result
                    queryAllMedia(bucketIdFilter = bucketId)
                        .sortedByDescending { it.dateModifiedMillis }
                        .forEach { addMediaRow(result, it) }
                }
            }
        } catch (_: SecurityException) {
        } catch (_: Exception) {
        }
        return result
    }

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?
    ): ParcelFileDescriptor {
        if (mode.contains("w")) {
            throw FileNotFoundException("Gallery documents are read-only")
        }
        val mediaUri = resolveMediaUri(documentId)
            ?: throw FileNotFoundException("Document not found: $documentId")
        val resolver = context?.contentResolver
            ?: throw FileNotFoundException("ContentResolver unavailable")
        return try {
            resolver.openFileDescriptor(mediaUri, "r", signal)
                ?: throw FileNotFoundException("Unable to open file descriptor for $documentId")
        } catch (e: SecurityException) {
            throw FileNotFoundException("Permission denied for $documentId: ${e.message}")
        }
    }

    override fun openDocumentThumbnail(
        documentId: String,
        sizeHint: Point,
        signal: CancellationSignal?
    ): AssetFileDescriptor {
        val mediaUri = resolveMediaUri(documentId)
            ?: throw FileNotFoundException("Document not found: $documentId")
        val resolver = context?.contentResolver
            ?: throw FileNotFoundException("ContentResolver unavailable")

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                val width = sizeHint.x.coerceIn(64, 512)
                val height = sizeHint.y.coerceIn(64, 512)
                val bitmap = resolver.loadThumbnail(mediaUri, Size(width, height), signal)
                val pipe = ParcelFileDescriptor.createPipe()
                val readFd = pipe[0]
                val writeFd = pipe[1]
                Thread {
                    try {
                        ParcelFileDescriptor.AutoCloseOutputStream(writeFd).use { out ->
                            bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
                        }
                    } catch (_: Exception) {
                    } finally {
                        if (!bitmap.isRecycled) bitmap.recycle()
                    }
                }.start()
                return AssetFileDescriptor(readFd, 0, AssetFileDescriptor.UNKNOWN_LENGTH)
            } catch (_: Exception) {
            }
        }
        throw FileNotFoundException("Thumbnail unavailable for $documentId")
    }

    private fun resolveMediaUri(documentId: String): Uri? {
        return when {
            documentId.startsWith(PREFIX_MEDIA_IMG) -> {
                val id = documentId.removePrefix(PREFIX_MEDIA_IMG).toLongOrNull() ?: return null
                ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
            }
            documentId.startsWith(PREFIX_MEDIA_VID) -> {
                val id = documentId.removePrefix(PREFIX_MEDIA_VID).toLongOrNull() ?: return null
                ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
            }
            else -> null
        }
    }

    private fun addFolderRow(cursor: MatrixCursor, docId: String, name: String) {
        cursor.newRow().apply {
            add(DocumentsContract.Document.COLUMN_DOCUMENT_ID, docId)
            add(DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.MIME_TYPE_DIR)
            add(DocumentsContract.Document.COLUMN_DISPLAY_NAME, name)
            add(DocumentsContract.Document.COLUMN_LAST_MODIFIED, null)
            add(DocumentsContract.Document.COLUMN_FLAGS, 0)
            add(DocumentsContract.Document.COLUMN_SIZE, null)
        }
    }

    private fun addMediaRow(cursor: MatrixCursor, item: MediaDoc) {
        val docId = if (item.isVideo) "$PREFIX_MEDIA_VID${item.id}" else "$PREFIX_MEDIA_IMG${item.id}"
        cursor.newRow().apply {
            add(DocumentsContract.Document.COLUMN_DOCUMENT_ID, docId)
            add(DocumentsContract.Document.COLUMN_MIME_TYPE, item.mimeType)
            add(DocumentsContract.Document.COLUMN_DISPLAY_NAME, item.displayName)
            add(DocumentsContract.Document.COLUMN_LAST_MODIFIED, item.dateModifiedMillis)
            add(DocumentsContract.Document.COLUMN_FLAGS, DocumentsContract.Document.FLAG_SUPPORTS_THUMBNAIL)
            add(DocumentsContract.Document.COLUMN_SIZE, item.sizeBytes)
        }
    }

    private data class MediaDoc(
        val id: Long,
        val displayName: String,
        val mimeType: String,
        val sizeBytes: Long,
        val dateModifiedMillis: Long,
        val bucketId: Long,
        val bucketName: String,
        val isVideo: Boolean
    )

    private data class DeviceAlbumInfo(
        val bucketId: Long,
        val name: String,
        val count: Int
    )

    private fun queryDeviceAlbums(): Map<Long, DeviceAlbumInfo> {
        val counts = HashMap<Long, DeviceAlbumInfo>()
        queryAllMedia().forEach { item ->
            val existing = counts[item.bucketId]
            if (existing == null) {
                counts[item.bucketId] = DeviceAlbumInfo(item.bucketId, item.bucketName, 1)
            } else {
                counts[item.bucketId] = existing.copy(count = existing.count + 1)
            }
        }
        return counts
    }

    private fun querySingleMedia(mediaId: Long, isVideo: Boolean): MediaDoc? {
        val collection = if (isVideo) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }
        val uri = ContentUris.withAppendedId(collection, mediaId)
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.BUCKET_ID,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME
        )
        return try {
            context?.contentResolver?.query(uri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) readMediaDoc(cursor, isVideo) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun queryAllMedia(bucketIdFilter: Long? = null): List<MediaDoc> {
        val list = ArrayList<MediaDoc>()
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.BUCKET_ID,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME
        )
        val selectionParts = mutableListOf<String>()
        val selectionArgs = mutableListOf<String>()
        if (bucketIdFilter != null) {
            selectionParts.add("${MediaStore.MediaColumns.BUCKET_ID} = ?")
            selectionArgs.add(bucketIdFilter.toString())
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            selectionParts.add("(${MediaStore.MediaColumns.IS_PENDING} IS NULL OR ${MediaStore.MediaColumns.IS_PENDING} = 0)")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            selectionParts.add("(${MediaStore.MediaColumns.IS_TRASHED} IS NULL OR ${MediaStore.MediaColumns.IS_TRASHED} = 0)")
        }
        val selection = selectionParts.takeIf { it.isNotEmpty() }?.joinToString(" AND ")
        val args = selectionArgs.takeIf { it.isNotEmpty() }?.toTypedArray()

        fun queryCollection(collection: Uri, isVideo: Boolean) {
            try {
                context?.contentResolver?.query(collection, projection, selection, args, null)?.use { cursor ->
                    while (cursor.moveToNext()) {
                        list.add(readMediaDoc(cursor, isVideo))
                    }
                }
            } catch (_: Exception) {
            }
        }

        queryCollection(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, isVideo = false)
        queryCollection(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, isVideo = true)
        return list
    }

    private fun readMediaDoc(cursor: Cursor, isVideo: Boolean): MediaDoc {
        val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
        val nameCol = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
        val mimeCol = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
        val sizeCol = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
        val dateCol = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
        val bucketIdCol = cursor.getColumnIndex(MediaStore.MediaColumns.BUCKET_ID)
        val bucketNameCol = cursor.getColumnIndex(MediaStore.MediaColumns.BUCKET_DISPLAY_NAME)

        val id = cursor.getLong(idCol)
        val name = if (nameCol >= 0) cursor.getString(nameCol).orEmpty() else "media_$id"
        val mime = if (mimeCol >= 0) cursor.getString(mimeCol).orEmpty() else ""
        val size = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L
        val dateModSec = if (dateCol >= 0) cursor.getLong(dateCol) else 0L
        val bucketId = if (bucketIdCol >= 0) cursor.getLong(bucketIdCol) else 0L
        val bucketName = if (bucketNameCol >= 0) cursor.getString(bucketNameCol).orEmpty() else "Other"

        return MediaDoc(
            id = id,
            displayName = name.ifBlank { "media_$id" },
            mimeType = mime.ifBlank { if (isVideo) "video/mp4" else "image/jpeg" },
            sizeBytes = size,
            dateModifiedMillis = dateModSec * 1000L,
            bucketId = bucketId,
            bucketName = bucketName.ifBlank { "Other" },
            isVideo = isVideo
        )
    }
}
