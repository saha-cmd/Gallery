package com.gallery.core.data.repository

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.gallery.core.data.db.CustomAlbumDao
import com.gallery.core.data.db.CustomAlbumItemEntity
import com.gallery.core.data.db.VaultDao
import com.gallery.core.data.db.VaultItemEntity
import com.gallery.core.data.permissions.MediaPermissionManager
import com.gallery.core.domain.model.Album
import com.gallery.core.domain.model.PendingVaultItem
import com.gallery.core.domain.model.StagedVaultItem
import com.gallery.core.domain.model.VaultItem
import com.gallery.core.domain.model.VaultMoveRequest
import com.gallery.core.domain.model.VaultMoveResult
import com.gallery.core.domain.model.VaultRestoreBatchResult
import com.gallery.core.domain.model.VaultRestoreDestination
import com.gallery.core.domain.model.VaultRestoreItemResult
import com.gallery.core.domain.repository.VaultRepository
import com.gallery.core.security.vault.VaultCryptoManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "vault_prefs")

@Singleton
class VaultRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val vaultDao: VaultDao,
    private val customAlbumDao: CustomAlbumDao,
    private val cryptoManager: VaultCryptoManager
) : VaultRepository {

    companion object {
        private val PIN_KEY = stringPreferencesKey("vault_pin_hash")
        private val itemMutexes = ConcurrentHashMap<String, Mutex>()
    }

    init {
        // Initialize .nomedia markers and clean up any legacy unencrypted thumbnails
        cleanupLegacyThumbnailsAndEnsureNomedia()
    }

    private fun cleanupLegacyThumbnailsAndEnsureNomedia() {
        cryptoManager.ensureNomediaMarkers()
        try {
            val thumbDir = File(context.filesDir, "vault/thumbnails")
            if (thumbDir.exists()) {
                val legacyFiles = thumbDir.listFiles { _, name ->
                    name.endsWith(".jpg", ignoreCase = true) || name.endsWith(".vthumb", ignoreCase = true)
                }
                legacyFiles?.forEach { file ->
                    try {
                        if (file.name.endsWith(".jpg", ignoreCase = true) || file.length() == 0L) {
                            file.delete()
                        }
                    } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {}
    }

    override fun getVaultItems(): Flow<List<VaultItem>> =
        vaultDao.observeAll().map { entities ->
            entities.map { entity ->
                VaultItem(
                    id = entity.id,
                    originalName = entity.originalName,
                    encryptedFilePath = entity.encryptedFilePath,
                    iv = entity.iv,
                    mimeType = entity.mimeType,
                    originalSizeBytes = entity.originalSizeBytes,
                    addedAt = entity.addedAt,
                    isVideo = entity.isVideo,
                    albumName = entity.albumName
                )
            }
        }

    override fun getVaultAlbumNames(): Flow<List<String>> = vaultDao.observeAllAlbumNames()

    override suspend fun getExistingAlbumNames(): List<String> = withContext(Dispatchers.IO) {
        vaultDao.getAllAlbumNames()
    }

    override suspend fun addToVault(
        sourceUri: Uri,
        originalName: String,
        mimeType: String,
        isVideo: Boolean,
        albumName: String,
        mediaId: Long
    ): VaultMoveResult = withContext(Dispatchers.IO) {
        moveMultipleToVault(
            listOf(
                VaultMoveRequest(
                    sourceUri = sourceUri,
                    originalName = originalName,
                    mimeType = mimeType,
                    isVideo = isVideo,
                    albumName = albumName,
                    mediaId = mediaId
                )
            )
        )
    }

    override suspend fun moveMultipleToVault(requests: List<VaultMoveRequest>): VaultMoveResult =
        withContext(Dispatchers.IO) {
            if (requests.isEmpty()) {
                return@withContext VaultMoveResult.Success(emptyList())
            }

            cleanupLegacyThumbnailsAndEnsureNomedia()

            val stagedItems = mutableListOf<StagedVaultItem>()
            val processedEncryptedFiles = mutableListOf<File>()
            val processedThumbFiles = mutableListOf<File>()

            try {
                // Phase 1: Encrypt each media stream into app-private .vault BEFORE touching or deleting anything
                for (req in requests) {
                    val entityId = UUID.randomUUID().toString()
                    val targetAlbum = req.albumName.ifBlank { "Default" }

                    // Query diskPath from MediaStore
                    var diskPath: String? = null
                    try {
                        val projection = arrayOf(MediaStore.MediaColumns.DATA)
                        context.contentResolver.query(req.sourceUri, projection, null, null, null)?.use { cursor ->
                            if (cursor.moveToFirst()) {
                                diskPath = cursor.getString(0)
                            }
                        }
                    } catch (_: Exception) {}

                    // Pre-generate encrypted thumbnail (.vthumb)
                    val thumbDir = File(context.filesDir, "vault/thumbnails").apply { mkdirs() }
                    val vthumbFile = File(thumbDir, "$entityId.vthumb")
                    saveEncryptedThumbnailForUri(req.sourceUri, vthumbFile, req.isVideo)
                    if (vthumbFile.exists() && vthumbFile.length() > 0) {
                        processedThumbFiles.add(vthumbFile)
                    }

                    // Encrypt original media into .vault file
                    val encResult = cryptoManager.encryptToVault(req.sourceUri, req.originalName)
                    val encFile = File(encResult.encryptedFilePath)
                    if (!encFile.exists() || encFile.length() <= 0L) {
                        throw IOException("Encrypted vault file is missing or zero bytes: ${encResult.encryptedFilePath}")
                    }
                    processedEncryptedFiles.add(encFile)

                    val resolvedMediaId = if (req.mediaId > 0L) {
                        req.mediaId
                    } else {
                        try { ContentUris.parseId(req.sourceUri) } catch (_: Exception) { 0L }
                    }

                    stagedItems.add(
                        StagedVaultItem(
                            id = entityId,
                            sourceUri = req.sourceUri,
                            sourceMediaId = resolvedMediaId,
                            originalName = req.originalName,
                            mimeType = req.mimeType,
                            isVideo = req.isVideo,
                            albumName = targetAlbum,
                            encryptedFilePath = encResult.encryptedFilePath,
                            iv = encResult.iv,
                            originalSizeBytes = encResult.originalSize,
                            thumbnailFilePath = if (vthumbFile.exists()) vthumbFile.absolutePath else null,
                            diskPath = diskPath
                        )
                    )
                }

                // Phase 1B: Direct silent deletion if canModifyMediaSilently() is true
                if (canModifyMediaSilently()) {
                    val remainingToDelete = mutableListOf<StagedVaultItem>()
                    for (item in stagedItems) {
                        var deleted = false
                        val diskPath = item.diskPath
                        if (!diskPath.isNullOrEmpty()) {
                            try {
                                val file = File(diskPath)
                                if (!file.exists() || file.delete()) {
                                    deleted = true
                                }
                                android.media.MediaScannerConnection.scanFile(context, arrayOf(diskPath), null, null)
                            } catch (_: SecurityException) {
                                deleted = false
                            }
                        }
                        try {
                            val rows = context.contentResolver.delete(item.sourceUri, null, null)
                            if (rows > 0) deleted = true
                        } catch (_: SecurityException) {
                            deleted = false
                        }
                        if (!deleted) {
                            remainingToDelete.add(item)
                        }
                    }
                    if (remainingToDelete.isEmpty()) {
                        val committedItems = commitPendingItems(stagedItems)
                        return@withContext VaultMoveResult.Success(committedItems)
                    }
                }

                val uris = stagedItems.map { it.sourceUri }

                // Try silent deletion via ContentResolver
                var directDeleteSucceeded = false
                var recoverableIntentSender: IntentSender? = null

                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                    var allDeleted = true
                    for (item in stagedItems) {
                        try {
                            val diskPath = item.diskPath
                            if (!diskPath.isNullOrEmpty()) {
                                val file = File(diskPath)
                                if (file.exists()) file.delete()
                            }
                            val count = context.contentResolver.delete(item.sourceUri, null, null)
                            if (count <= 0) {
                                allDeleted = false
                            }
                        } catch (e: Exception) {
                            allDeleted = false
                            if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q &&
                                e is android.app.RecoverableSecurityException) {
                                recoverableIntentSender = e.userAction.actionIntent.intentSender
                            }
                        }
                    }
                    directDeleteSucceeded = allDeleted
                } else {
                    // Android 11+: Attempt silent delete (succeeds if app owns the MediaStore items)
                    try {
                        var allDeleted = true
                        for (item in stagedItems) {
                            val count = context.contentResolver.delete(item.sourceUri, null, null)
                            if (count <= 0) {
                                allDeleted = false
                                break
                            }
                        }
                        directDeleteSucceeded = allDeleted
                    } catch (_: SecurityException) {
                        directDeleteSucceeded = false
                    } catch (_: Exception) {
                        directDeleteSucceeded = false
                    }
                }

                if (directDeleteSucceeded) {
                    val committedItems = commitPendingItems(stagedItems)
                    return@withContext VaultMoveResult.Success(committedItems)
                }

                // Direct deletion failed or requires user consent
                val deleteIntentSender: IntentSender? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    try {
                        MediaStore.createDeleteRequest(context.contentResolver, uris).intentSender
                    } catch (_: Exception) {
                        null
                    }
                } else {
                    recoverableIntentSender
                }

                if (deleteIntentSender != null) {
                    return@withContext VaultMoveResult.RequiresConsent(
                        intentSender = deleteIntentSender,
                        pendingItems = stagedItems
                    )
                } else {
                    // Cannot delete and cannot request consent; rollback to prevent duplicates
                    rollbackMoveToVault(stagedItems)
                    return@withContext VaultMoveResult.Failure("Cannot delete original files from shared storage")
                }
            } catch (e: Exception) {
                // Rollback on any failure during encryption
                for (f in processedEncryptedFiles) {
                    try { if (f.exists()) f.delete() } catch (_: Exception) {}
                }
                for (f in processedThumbFiles) {
                    try { if (f.exists()) f.delete() } catch (_: Exception) {}
                }
                return@withContext VaultMoveResult.Failure("Failed to secure items: ${e.message}", e)
            }
        }

    private suspend fun commitPendingItems(pendingItems: List<StagedVaultItem>): List<VaultItem> {
        val committed = mutableListOf<VaultItem>()
        val mediaIdsToHide = mutableListOf<Long>()

        for (item in pendingItems) {
            val entity = VaultItemEntity(
                id = item.id,
                originalName = item.originalName,
                encryptedFilePath = item.encryptedFilePath,
                iv = item.iv,
                mimeType = item.mimeType,
                originalSizeBytes = item.originalSizeBytes,
                isVideo = item.isVideo,
                albumName = item.albumName
            )
            vaultDao.insert(entity)

            if (item.sourceMediaId > 0L) {
                mediaIdsToHide.add(item.sourceMediaId)
            } else {
                try {
                    val id = ContentUris.parseId(item.sourceUri)
                    mediaIdsToHide.add(id)
                } catch (_: Exception) {}
            }

            committed.add(
                VaultItem(
                    id = entity.id,
                    originalName = entity.originalName,
                    encryptedFilePath = entity.encryptedFilePath,
                    iv = entity.iv,
                    mimeType = entity.mimeType,
                    originalSizeBytes = entity.originalSizeBytes,
                    addedAt = entity.addedAt,
                    isVideo = entity.isVideo,
                    albumName = entity.albumName
                )
            )
        }

        if (mediaIdsToHide.isNotEmpty()) {
            MediaRepositoryImpl.hideMediaIds(mediaIdsToHide)
        }

        return committed
    }

    override suspend fun finalizeMoveToVault(pendingItems: List<StagedVaultItem>): Result<List<VaultItem>> =
        withContext(Dispatchers.IO) {
            try {
                // Android delete dialog has already deleted the MediaStore item upon user tapping Yes.
                // Finalize cleaning any residual physical disk file if accessible.
                for (item in pendingItems) {
                    val diskPath = item.diskPath
                    if (!diskPath.isNullOrEmpty()) {
                        try {
                            val f = File(diskPath)
                            if (f.exists()) f.delete()
                        } catch (_: Exception) {}
                    }
                }

                val committed = commitPendingItems(pendingItems)
                Result.success(committed)
            } catch (e: Exception) {
                rollbackMoveToVault(pendingItems)
                Result.failure(e)
            }
        }

    override suspend fun rollbackMoveToVault(pendingItems: List<StagedVaultItem>) =
        withContext(Dispatchers.IO) {
            val mediaIdsToUnhide = mutableListOf<Long>()
            for (item in pendingItems) {
                try {
                    val encFile = File(item.encryptedFilePath)
                    if (encFile.exists()) encFile.delete()
                } catch (_: Exception) {}

                try {
                    item.thumbnailFilePath?.let { path ->
                        val thumbFile = File(path)
                        if (thumbFile.exists()) thumbFile.delete()
                    }
                    val vthumb = File(context.filesDir, "vault/thumbnails/${item.id}.vthumb")
                    if (vthumb.exists()) vthumb.delete()
                } catch (_: Exception) {}

                try {
                    vaultDao.deleteById(item.id)
                } catch (_: Exception) {}

                if (item.sourceMediaId > 0L) {
                    mediaIdsToUnhide.add(item.sourceMediaId)
                } else {
                    try {
                        val id = ContentUris.parseId(item.sourceUri)
                        mediaIdsToUnhide.add(id)
                    } catch (_: Exception) {}
                }
            }

            if (mediaIdsToUnhide.isNotEmpty()) {
                MediaRepositoryImpl.unhideMediaIds(mediaIdsToUnhide)
            }
        }

    override suspend fun removeFromVault(vaultItem: VaultItem): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                val entity = VaultItemEntity(
                    id = vaultItem.id,
                    originalName = vaultItem.originalName,
                    encryptedFilePath = vaultItem.encryptedFilePath,
                    iv = vaultItem.iv,
                    mimeType = vaultItem.mimeType,
                    originalSizeBytes = vaultItem.originalSizeBytes,
                    addedAt = vaultItem.addedAt,
                    isVideo = vaultItem.isVideo
                )
                vaultDao.delete(entity)

                // Delete encrypted file
                File(vaultItem.encryptedFilePath).delete()

                // Delete encrypted thumbnail
                val vthumbFile = File(context.filesDir, "vault/thumbnails/${vaultItem.id}.vthumb")
                if (vthumbFile.exists()) vthumbFile.delete()

                // Delete legacy thumbnail if present
                val legacyThumb = File(context.filesDir, "vault/thumbnails/${vaultItem.id}.jpg")
                if (legacyThumb.exists()) legacyThumb.delete()

                // Delete temp viewing file if exists
                val tempJpg = File(context.cacheDir, "vault_secure_temp/vault_temp_${vaultItem.id}.jpg")
                if (tempJpg.exists()) tempJpg.delete()
                val tempMp4 = File(context.cacheDir, "vault_secure_temp/vault_temp_${vaultItem.id}.mp4")
                if (tempMp4.exists()) tempMp4.delete()

                Result.success(Unit)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private data class ExistingMediaRef(
        val id: Long,
        val uri: Uri,
        val displayName: String,
        val relativePath: String,
        val sizeBytes: Long,
        val isVideo: Boolean
    )

    private class MediaStoreLookupIndex(
        val bySizeAndType: Map<Pair<Boolean, Long>, List<ExistingMediaRef>>,
        val namesInFolder: MutableSet<Pair<String, String>>
    )

    private fun sanitizeAlbumName(raw: String): String =
        raw.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifBlank { "Gallery" }

    private fun normalizeRelativePath(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.endsWith("/")) trimmed else "$trimmed/"
    }

    private fun resolveDestinationAlbumName(destination: VaultRestoreDestination): String = when (destination) {
        is VaultRestoreDestination.ExistingDeviceAlbum -> sanitizeAlbumName(destination.album.name)
        is VaultRestoreDestination.ExistingCustomAlbum -> sanitizeAlbumName(destination.album.name)
        is VaultRestoreDestination.NewAlbum -> sanitizeAlbumName(destination.albumName)
    }

    private fun resolveBaseRelativePath(destination: VaultRestoreDestination): String {
        val sanitizedName = resolveDestinationAlbumName(destination)
        return when (destination) {
            is VaultRestoreDestination.NewAlbum,
            is VaultRestoreDestination.ExistingCustomAlbum -> "${Environment.DIRECTORY_DCIM}/$sanitizedName/"
            is VaultRestoreDestination.ExistingDeviceAlbum -> {
                var queriedPath: String? = null
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && destination.album.items.isNotEmpty()) {
                    for (item in destination.album.items) {
                        try {
                            context.contentResolver.query(
                                item.uri,
                                arrayOf(MediaStore.MediaColumns.RELATIVE_PATH),
                                null,
                                null,
                                null
                            )?.use { cursor ->
                                if (cursor.moveToFirst()) {
                                    val col = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                                    if (col >= 0) {
                                        val path = cursor.getString(col)
                                        if (!path.isNullOrBlank()) {
                                            queriedPath = normalizeRelativePath(path)
                                        }
                                    }
                                }
                            }
                        } catch (_: Exception) {}
                        if (queriedPath != null) break
                    }
                }
                queriedPath ?: "${Environment.DIRECTORY_DCIM}/$sanitizedName/"
            }
        }
    }

    private fun resolveItemRelativePath(
        baseRelativePath: String,
        albumName: String,
        isVideo: Boolean
    ): String {
        val normalized = normalizeRelativePath(baseRelativePath)
        val sanitized = sanitizeAlbumName(albumName)
        if (normalized.isEmpty()) return "${Environment.DIRECTORY_DCIM}/$sanitized/"
        val lower = normalized.lowercase()
        return when {
            isVideo && lower.startsWith("pictures/") -> "${Environment.DIRECTORY_DCIM}/$sanitized/"
            !isVideo && lower.startsWith("movies/") -> "${Environment.DIRECTORY_DCIM}/$sanitized/"
            else -> normalized
        }
    }

    private fun buildMediaStoreLookupIndex(): MediaStoreLookupIndex {
        val bySizeAndType = HashMap<Pair<Boolean, Long>, MutableList<ExistingMediaRef>>()
        val namesInFolder = HashSet<Pair<String, String>>()

        fun queryCollection(collectionUri: Uri, isVideo: Boolean) {
            val projection = mutableListOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE
            ).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    add(MediaStore.MediaColumns.RELATIVE_PATH)
                }
            }.toTypedArray()

            try {
                context.contentResolver.query(collectionUri, projection, null, null, null)?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val nameCol = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
                    val sizeCol = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    val relCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                    } else -1

                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        val name = if (nameCol >= 0) cursor.getString(nameCol).orEmpty() else ""
                        val size = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L
                        val relPath = if (relCol >= 0) normalizeRelativePath(cursor.getString(relCol)) else ""
                        val contentUri = ContentUris.withAppendedId(collectionUri, id)
                        if (size > 0L) {
                            bySizeAndType.getOrPut(isVideo to size) { mutableListOf() }
                                .add(ExistingMediaRef(id, contentUri, name, relPath, size, isVideo))
                        }
                        if (name.isNotBlank()) {
                            namesInFolder.add(relPath.lowercase() to name.lowercase())
                        }
                    }
                }
            } catch (_: Exception) {}
        }

        queryCollection(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, isVideo = false)
        queryCollection(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, isVideo = true)
        return MediaStoreLookupIndex(bySizeAndType, namesInFolder)
    }

    private fun computeFileSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        FileInputStream(file).use { input ->
            var read: Int
            while (input.read(buffer).also { read = it } != -1) {
                md.update(buffer, 0, read)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun computeUriSha256(uri: Uri): String? {
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(8192)
            context.contentResolver.openInputStream(uri)?.use { input ->
                var read: Int
                while (input.read(buffer).also { read = it } != -1) {
                    md.update(buffer, 0, read)
                }
            } ?: return null
            md.digest().joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            null
        }
    }

    private fun generateUniqueDisplayName(
        desiredName: String,
        targetRelativePath: String,
        namesInFolder: MutableSet<Pair<String, String>>
    ): String {
        val folderKey = targetRelativePath.lowercase()
        if (!namesInFolder.contains(folderKey to desiredName.lowercase())) {
            return desiredName
        }
        val dotIndex = desiredName.lastIndexOf('.')
        val base = if (dotIndex > 0) desiredName.substring(0, dotIndex) else desiredName
        val ext = if (dotIndex > 0) desiredName.substring(dotIndex) else ""
        var counter = 2
        while (counter < 10_000) {
            val candidate = "${base}_$counter$ext"
            if (!namesInFolder.contains(folderKey to candidate.lowercase())) {
                return candidate
            }
            counter++
        }
        return "${base}_${System.currentTimeMillis()}$ext"
    }

    private suspend fun cleanupRestoredVaultArtifacts(vaultItem: VaultItem) {
        try {
            val encFile = File(vaultItem.encryptedFilePath)
            if (encFile.exists()) encFile.delete()
        } catch (_: Exception) {}
        try {
            val vthumbFile = File(context.filesDir, "vault/thumbnails/${vaultItem.id}.vthumb")
            if (vthumbFile.exists()) vthumbFile.delete()
        } catch (_: Exception) {}
        try {
            val legacyThumb = File(context.filesDir, "vault/thumbnails/${vaultItem.id}.jpg")
            if (legacyThumb.exists()) legacyThumb.delete()
        } catch (_: Exception) {}
        try {
            val tempJpg = File(context.cacheDir, "vault_secure_temp/vault_temp_${vaultItem.id}.jpg")
            if (tempJpg.exists()) tempJpg.delete()
            val tempMp4 = File(context.cacheDir, "vault_secure_temp/vault_temp_${vaultItem.id}.mp4")
            if (tempMp4.exists()) tempMp4.delete()
        } catch (_: Exception) {}
        vaultDao.deleteById(vaultItem.id)
    }

    private suspend fun restoreSingleInternal(
        vaultItem: VaultItem,
        destination: VaultRestoreDestination,
        targetAlbumName: String,
        baseRelativePath: String,
        avoidDuplicates: Boolean,
        index: MediaStoreLookupIndex,
        existingUriHashCache: MutableMap<Uri, String>,
        batchRestoredHashes: MutableSet<String>
    ): Result<VaultRestoreItemResult> {
        val tempDir = File(context.cacheDir, "vault_secure_temp").apply { mkdirs() }
        cryptoManager.ensureNomediaMarkers()
        val ext = if (vaultItem.isVideo) ".mp4" else ".jpg"
        val tempFile = File(tempDir, "restore_tmp_${vaultItem.id}_${System.nanoTime()}$ext")

        return try {
            cryptoManager.decryptToFile(vaultItem.encryptedFilePath, vaultItem.iv, tempFile)
            if (!tempFile.exists() || tempFile.length() <= 0L) {
                return Result.failure(IOException("Decrypted temp file is empty for ${vaultItem.originalName}"))
            }

            val itemTargetRelPath = resolveItemRelativePath(baseRelativePath, targetAlbumName, vaultItem.isVideo)
            val customAlbumDbId = if (destination is VaultRestoreDestination.ExistingCustomAlbum) {
                if (Album.isCustomAlbumId(destination.album.id)) {
                    Album.fromCustomAlbumDisplayId(destination.album.id)
                } else {
                    destination.album.id
                }
            } else null

            val sha256 = if (avoidDuplicates) computeFileSha256(tempFile) else null

            if (avoidDuplicates && sha256 != null) {
                // Case B: Identical copy already restored earlier in this exact same batch
                if (sha256 in batchRestoredHashes) {
                    cleanupRestoredVaultArtifacts(vaultItem)
                    return Result.success(VaultRestoreItemResult.SkippedDuplicateInBatch)
                }

                // Case A: Identical copy already exists in MediaStore (e.g., leaked original)
                val candidates = index.bySizeAndType[vaultItem.isVideo to tempFile.length()].orEmpty()
                for (existing in candidates) {
                    val existingHash = existingUriHashCache.getOrPut(existing.uri) {
                        computeUriSha256(existing.uri).orEmpty()
                    }
                    if (existingHash.isNotEmpty() && existingHash == sha256) {
                        MediaRepositoryImpl.unhideMediaIds(listOf(existing.id))
                        if (customAlbumDbId != null) {
                            customAlbumDao.insertAlbumItems(
                                listOf(CustomAlbumItemEntity(albumId = customAlbumDbId, mediaId = existing.id))
                            )
                        }
                        var needsMovePermission = false
                        if (destination !is VaultRestoreDestination.ExistingCustomAlbum &&
                            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                            !existing.relativePath.equals(itemTargetRelPath, ignoreCase = true)
                        ) {
                            val updateValues = ContentValues().apply {
                                put(MediaStore.MediaColumns.RELATIVE_PATH, itemTargetRelPath)
                            }
                            val updatedRows = try {
                                context.contentResolver.update(existing.uri, updateValues, null, null)
                            } catch (_: SecurityException) {
                                0
                            } catch (_: Exception) {
                                0
                            }
                            if (updatedRows <= 0) {
                                needsMovePermission = true
                            }
                        }
                        batchRestoredHashes.add(sha256)
                        cleanupRestoredVaultArtifacts(vaultItem)
                        return Result.success(
                            VaultRestoreItemResult.MatchedExisting(
                                uri = existing.uri,
                                mediaId = existing.id,
                                needsMovePermission = needsMovePermission,
                                targetRelativePath = itemTargetRelPath
                            )
                        )
                    }
                }
            }

            // Normal restore: insert new MediaStore entry with IS_PENDING = 1
            val rawName = vaultItem.originalName.ifBlank {
                if (vaultItem.isVideo) "VID_RESTORED_${System.currentTimeMillis()}.mp4"
                else "IMG_RESTORED_${System.currentTimeMillis()}.jpg"
            }.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()

            val uniqueName = generateUniqueDisplayName(rawName, itemTargetRelPath, index.namesInFolder)
            val mimeType = vaultItem.mimeType.ifBlank {
                if (vaultItem.isVideo) "video/mp4" else "image/jpeg"
            }
            val nowSec = System.currentTimeMillis() / 1000L
            val dateSec = if (vaultItem.addedAt > 0L) vaultItem.addedAt / 1000L else nowSec

            val targetCollection = if (vaultItem.isVideo) {
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            } else {
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            }

            var actualRelPath = itemTargetRelPath
            fun buildInsertValues(relPath: String): ContentValues = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, uniqueName)
                put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
                put(MediaStore.MediaColumns.DATE_ADDED, dateSec)
                put(MediaStore.MediaColumns.DATE_MODIFIED, nowSec)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
            }

            val restoredUri = try {
                context.contentResolver.insert(targetCollection, buildInsertValues(actualRelPath))
            } catch (e: IllegalArgumentException) {
                // Only fall back to Pictures/ or Movies/ if OS rejects DCIM/ for that MIME type
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val fallbackRoot = if (vaultItem.isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES
                    actualRelPath = "$fallbackRoot/$targetAlbumName/"
                    context.contentResolver.insert(targetCollection, buildInsertValues(actualRelPath))
                } else {
                    throw e
                }
            } ?: return Result.failure(IOException("Failed to create MediaStore entry for $uniqueName"))

            try {
                var writtenBytes = 0L
                val outStream = context.contentResolver.openOutputStream(restoredUri)
                    ?: throw IOException("Failed to open output stream for $restoredUri")
                outStream.use { out ->
                    FileInputStream(tempFile).use { input ->
                        val buffer = ByteArray(8192)
                        var read: Int
                        while (input.read(buffer).also { read = it } != -1) {
                            out.write(buffer, 0, read)
                            writtenBytes += read
                        }
                    }
                    out.flush()
                }
                if (writtenBytes <= 0L || writtenBytes != tempFile.length()) {
                    throw IOException("Written byte count mismatch ($writtenBytes vs ${tempFile.length()})")
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val publishValues = ContentValues().apply {
                        put(MediaStore.MediaColumns.IS_PENDING, 0)
                    }
                    context.contentResolver.update(restoredUri, publishValues, null, null)
                }
            } catch (writeErr: Exception) {
                try {
                    context.contentResolver.delete(restoredUri, null, null)
                } catch (_: Exception) {}
                return Result.failure(writeErr)
            }

            val mediaId = ContentUris.parseId(restoredUri)
            if (customAlbumDbId != null) {
                customAlbumDao.insertAlbumItems(
                    listOf(CustomAlbumItemEntity(albumId = customAlbumDbId, mediaId = mediaId))
                )
            }
            if (sha256 != null) {
                batchRestoredHashes.add(sha256)
            }
            index.namesInFolder.add(actualRelPath.lowercase() to uniqueName.lowercase())
            cleanupRestoredVaultArtifacts(vaultItem)

            Result.success(VaultRestoreItemResult.RestoredNew(restoredUri, mediaId, actualRelPath))
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            try {
                if (tempFile.exists()) tempFile.delete()
            } catch (_: Exception) {}
        }
    }

    override suspend fun restoreToGallery(
        vaultItem: VaultItem,
        destination: VaultRestoreDestination,
        avoidDuplicates: Boolean
    ): Result<VaultRestoreItemResult> = withContext(Dispatchers.IO) {
        val targetAlbumName = resolveDestinationAlbumName(destination)
        val baseRelPath = resolveBaseRelativePath(destination)
        val index = if (avoidDuplicates) buildMediaStoreLookupIndex() else MediaStoreLookupIndex(emptyMap(), hashSetOf())
        restoreSingleInternal(
            vaultItem = vaultItem,
            destination = destination,
            targetAlbumName = targetAlbumName,
            baseRelativePath = baseRelPath,
            avoidDuplicates = avoidDuplicates,
            index = index,
            existingUriHashCache = HashMap(),
            batchRestoredHashes = HashSet()
        )
    }

    override suspend fun restoreBatchToGallery(
        vaultItems: List<VaultItem>,
        destination: VaultRestoreDestination,
        avoidDuplicates: Boolean,
        onProgress: (current: Int, total: Int) -> Unit
    ): VaultRestoreBatchResult = withContext(Dispatchers.IO) {
        val targetAlbumName = resolveDestinationAlbumName(destination)
        val baseRelPath = resolveBaseRelativePath(destination)
        val index = buildMediaStoreLookupIndex()
        val existingUriHashCache = HashMap<Uri, String>()
        val batchRestoredHashes = HashSet<String>()

        var restoredCount = 0
        var deduplicatedCount = 0
        var failedCount = 0
        val matchedUrisToMove = mutableListOf<Uri>()
        var lastTargetRelPath: String? = baseRelPath

        vaultItems.forEachIndexed { idx, item ->
            val res = restoreSingleInternal(
                vaultItem = item,
                destination = destination,
                targetAlbumName = targetAlbumName,
                baseRelativePath = baseRelPath,
                avoidDuplicates = avoidDuplicates,
                index = index,
                existingUriHashCache = existingUriHashCache,
                batchRestoredHashes = batchRestoredHashes
            )
            res.onSuccess { itemRes ->
                when (itemRes) {
                    is VaultRestoreItemResult.RestoredNew -> {
                        restoredCount++
                        lastTargetRelPath = itemRes.relativePath
                    }
                    is VaultRestoreItemResult.MatchedExisting -> {
                        deduplicatedCount++
                        lastTargetRelPath = itemRes.targetRelativePath
                        if (itemRes.needsMovePermission) {
                            matchedUrisToMove.add(itemRes.uri)
                        }
                    }
                    is VaultRestoreItemResult.SkippedDuplicateInBatch -> {
                        deduplicatedCount++
                    }
                }
            }.onFailure {
                failedCount++
            }
            onProgress(idx + 1, vaultItems.size)
        }

        val permissionIntentSender = if (matchedUrisToMove.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                MediaStore.createWriteRequest(context.contentResolver, matchedUrisToMove).intentSender
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }

        VaultRestoreBatchResult(
            restoredCount = restoredCount,
            deduplicatedCount = deduplicatedCount,
            failedCount = failedCount,
            targetAlbumName = targetAlbumName,
            permissionIntentSender = permissionIntentSender,
            matchedExistingUrisToMove = matchedUrisToMove,
            targetRelativePath = lastTargetRelPath
        )
    }

    override suspend fun moveMatchedExistingUrisToRelativePath(
        uris: List<Uri>,
        targetRelativePath: String
    ): Int = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || uris.isEmpty()) return@withContext 0
        val normalized = normalizeRelativePath(targetRelativePath)
        var moved = 0
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.RELATIVE_PATH, normalized)
        }
        for (uri in uris) {
            try {
                if (context.contentResolver.update(uri, values, null, null) > 0) {
                    moved++
                }
            } catch (_: Exception) {}
        }
        moved
    }

    override suspend fun decryptVaultItem(vaultItem: VaultItem): Result<ByteArray> =
        withContext(Dispatchers.IO) {
            try {
                val bytes = cryptoManager.decryptFromVault(vaultItem.encryptedFilePath, vaultItem.iv)
                Result.success(bytes)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    override suspend fun getDecryptedTempFile(vaultItem: VaultItem): Result<File> =
        withContext(Dispatchers.IO) {
            val mutex = itemMutexes.computeIfAbsent(vaultItem.id) { Mutex() }
            mutex.withLock {
                try {
                    val cacheFolder = File(context.cacheDir, "vault_secure_temp").apply { mkdirs() }
                    cryptoManager.ensureNomediaMarkers()
                    val ext = if (vaultItem.isVideo) ".mp4" else ".jpg"
                    val tempFile = File(cacheFolder, "vault_temp_${vaultItem.id}$ext")

                    if (tempFile.exists()) {
                        if (tempFile.length() > 0L) {
                            return@withLock Result.success(tempFile)
                        } else {
                            tempFile.delete()
                        }
                    }

                    val partFile = File(cacheFolder, "vault_temp_${vaultItem.id}_${System.nanoTime()}.part")
                    try {
                        cryptoManager.decryptToFile(vaultItem.encryptedFilePath, vaultItem.iv, partFile)
                        if (!partFile.exists() || partFile.length() <= 0L) {
                            if (partFile.exists()) partFile.delete()
                            return@withLock Result.failure(IOException("Decrypted file was empty"))
                        }
                        if (tempFile.exists()) tempFile.delete()
                        if (!partFile.renameTo(tempFile)) {
                            partFile.copyTo(tempFile, overwrite = true)
                            partFile.delete()
                        }
                        if (tempFile.exists() && tempFile.length() > 0L) {
                            Result.success(tempFile)
                        } else {
                            Result.failure(IOException("Decrypted file missing after move"))
                        }
                    } catch (e: Exception) {
                        if (partFile.exists()) partFile.delete()
                        Result.failure(e)
                    }
                } catch (e: Exception) {
                    Result.failure(e)
                }
            }
        }

    override suspend fun addFileToVault(
        file: File,
        originalName: String,
        mimeType: String,
        isVideo: Boolean,
        albumName: String
    ): Result<VaultItem> = withContext(Dispatchers.IO) {
        try {
            cleanupLegacyThumbnailsAndEnsureNomedia()
            val entityId = UUID.randomUUID().toString()
            val targetAlbum = albumName.ifBlank { "Default" }

            val thumbDir = File(context.filesDir, "vault/thumbnails").apply { mkdirs() }
            val vthumbFile = File(thumbDir, "$entityId.vthumb")
            saveEncryptedThumbnailForFile(file, vthumbFile, isVideo)

            val result = cryptoManager.encryptFileToVault(file, originalName)
            val entity = VaultItemEntity(
                id = entityId,
                originalName = originalName,
                encryptedFilePath = result.encryptedFilePath,
                iv = result.iv,
                mimeType = mimeType,
                originalSizeBytes = result.originalSize,
                isVideo = isVideo,
                albumName = targetAlbum
            )
            vaultDao.insert(entity)
            file.delete()
            Result.success(
                VaultItem(
                    id = entity.id,
                    originalName = entity.originalName,
                    encryptedFilePath = entity.encryptedFilePath,
                    iv = entity.iv,
                    mimeType = entity.mimeType,
                    originalSizeBytes = entity.originalSizeBytes,
                    addedAt = entity.addedAt,
                    isVideo = entity.isVideo,
                    albumName = entity.albumName
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override fun getThumbnailFile(vaultItem: VaultItem): File? {
        val legacyJpg = File(context.filesDir, "vault/thumbnails/${vaultItem.id}.jpg")
        if (legacyJpg.exists()) {
            if (legacyJpg.length() > 0L) {
                return legacyJpg
            } else {
                legacyJpg.delete()
            }
        }
        return null
    }

    override suspend fun getThumbnailBytes(vaultItem: VaultItem): ByteArray? =
        withContext(Dispatchers.IO) {
            try {
                val thumbDir = File(context.filesDir, "vault/thumbnails").apply { mkdirs() }
                val vthumbFile = File(thumbDir, "${vaultItem.id}.vthumb")
                if (vthumbFile.exists()) {
                    if (vthumbFile.length() > 0L) {
                        try {
                            val decrypted = cryptoManager.decryptBytesFromVaultFile(vthumbFile)
                            if (decrypted.isNotEmpty()) {
                                return@withContext decrypted
                            }
                        } catch (_: Exception) {}
                    }
                    try { vthumbFile.delete() } catch (_: Exception) {}
                }

                // If .vthumb does not exist, decrypt safely via getDecryptedTempFile (no OOM on large videos/photos)
                val tempResult = getDecryptedTempFile(vaultItem)
                val tempFile = tempResult.getOrNull()
                if (tempFile != null && tempFile.exists() && tempFile.length() > 0L) {
                    val bmp: Bitmap? = if (vaultItem.isVideo) {
                        extractVideoThumbnail(tempFile)
                    } else {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(tempFile.absolutePath, bounds)
                        var sampleSize = 1
                        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                            while (bounds.outWidth / (sampleSize * 2) >= 320 && bounds.outHeight / (sampleSize * 2) >= 320) {
                                sampleSize *= 2
                            }
                        }
                        val decodeOpts = BitmapFactory.Options().apply {
                            inSampleSize = sampleSize
                            inPreferredConfig = Bitmap.Config.RGB_565
                        }
                        BitmapFactory.decodeFile(tempFile.absolutePath, decodeOpts)
                    }

                    if (bmp != null) {
                        val bos = ByteArrayOutputStream()
                        bmp.compress(Bitmap.CompressFormat.JPEG, 80, bos)
                        val thumbBytes = bos.toByteArray()
                        bmp.recycle()
                        vthumbFile.parentFile?.mkdirs()
                        val partFile = File(thumbDir, "${vaultItem.id}_${System.nanoTime()}.vthumb.part")
                        try {
                            cryptoManager.encryptBytesToVaultFile(thumbBytes, partFile)
                            if (partFile.exists() && partFile.length() > 0L) {
                                if (vthumbFile.exists()) vthumbFile.delete()
                                if (!partFile.renameTo(vthumbFile)) {
                                    partFile.copyTo(vthumbFile, overwrite = true)
                                    partFile.delete()
                                }
                            }
                        } catch (_: Exception) {
                        } finally {
                            if (partFile.exists()) partFile.delete()
                        }
                        return@withContext thumbBytes
                    }
                }
                null
            } catch (_: Exception) {
                null
            }
        }

    override suspend fun clearCorruptedItems(): Int = withContext(Dispatchers.IO) {
        var removedCount = 0
        val allEntities = vaultDao.getAllEntities()
        for (entity in allEntities) {
            val vaultFile = File(entity.encryptedFilePath)
            var isHealthy = false
            if (vaultFile.exists() && vaultFile.length() >= 5) {
                val tempTestFile = File(context.cacheDir, "vault_test_${entity.id}.tmp")
                try {
                    cryptoManager.decryptToFile(entity.encryptedFilePath, entity.iv, tempTestFile)
                    isHealthy = tempTestFile.exists() && tempTestFile.length() > 0
                } catch (_: Exception) {
                    isHealthy = false
                } finally {
                    if (tempTestFile.exists()) tempTestFile.delete()
                }
            }
            if (!isHealthy) {
                vaultDao.deleteById(entity.id)
                if (vaultFile.exists()) vaultFile.delete()
                val vthumb = File(context.filesDir, "vault/thumbnails/${entity.id}.vthumb")
                if (vthumb.exists()) vthumb.delete()
                val legacyThumb = File(context.filesDir, "vault/thumbnails/${entity.id}.jpg")
                if (legacyThumb.exists()) legacyThumb.delete()
                val tempJpg = File(context.cacheDir, "vault_secure_temp/vault_temp_${entity.id}.jpg")
                if (tempJpg.exists()) tempJpg.delete()
                val tempMp4 = File(context.cacheDir, "vault_secure_temp/vault_temp_${entity.id}.mp4")
                if (tempMp4.exists()) tempMp4.delete()
                removedCount++
            }
        }
        removedCount
    }

    override fun canModifyMediaSilently(): Boolean =
        MediaPermissionManager.canModifyMediaSilently(context)

    override suspend fun getPendingDeleteIntentSender(uris: List<Uri>): IntentSender? =
        withContext(Dispatchers.IO) {
            if (canModifyMediaSilently()) {
                return@withContext null
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && uris.isNotEmpty()) {
                try {
                    MediaStore.createDeleteRequest(context.contentResolver, uris).intentSender
                } catch (_: Exception) {
                    null
                }
            } else {
                null
            }
        }

    override suspend fun verifyPin(pin: String): Boolean {
        val storedHash = context.dataStore.data.first()[PIN_KEY] ?: return false
        return hashPin(pin) == storedHash
    }

    override suspend fun setPin(pin: String) {
        context.dataStore.edit { prefs ->
            prefs[PIN_KEY] = hashPin(pin)
        }
    }

    override suspend fun hasPin(): Boolean {
        return context.dataStore.data.first()[PIN_KEY] != null
    }

    private fun hashPin(pin: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val hashBytes = digest.digest(pin.toByteArray(Charsets.UTF_8))
        return hashBytes.joinToString("") { "%02x".format(it) }
    }

    private fun extractVideoThumbnail(file: File): Bitmap? {
        if (!file.exists() || file.length() <= 0L) return null
        var bitmap: Bitmap? = null
        val retriever = MediaMetadataRetriever()
        try {
            FileInputStream(file).use { fis ->
                retriever.setDataSource(fis.fd)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                try {
                    bitmap = retriever.getScaledFrameAtTime(
                        1_000_000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        256,
                        256
                    )
                } catch (_: Exception) {}
            }
            if (bitmap == null) {
                try {
                    bitmap = retriever.getFrameAtTime(
                        1_000_000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    )
                } catch (_: Exception) {}
            }
            if (bitmap == null) {
                try {
                    bitmap = retriever.getFrameAtTime(
                        0L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                    )
                } catch (_: Exception) {}
            }
            if (bitmap == null) {
                try {
                    bitmap = retriever.getFrameAtTime(
                        0L,
                        MediaMetadataRetriever.OPTION_CLOSEST
                    )
                } catch (_: Exception) {}
            }
            if (bitmap == null) {
                try {
                    bitmap = retriever.frameAtTime
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }

        if (bitmap == null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    bitmap = android.media.ThumbnailUtils.createVideoThumbnail(
                        file,
                        android.util.Size(256, 256),
                        null
                    )
                } else {
                    @Suppress("DEPRECATION")
                    bitmap = android.media.ThumbnailUtils.createVideoThumbnail(
                        file.absolutePath,
                        MediaStore.Images.Thumbnails.MINI_KIND
                    )
                }
            } catch (_: Exception) {}
        }

        return bitmap
    }

    private suspend fun saveEncryptedThumbnailForUri(sourceUri: Uri, destinationVthumb: File, isVideo: Boolean) {
        try {
            var thumbBitmap: Bitmap? = null

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                try {
                    thumbBitmap = context.contentResolver.loadThumbnail(sourceUri, android.util.Size(320, 320), null)
                } catch (_: Exception) {}
            }

            if (thumbBitmap == null) {
                if (isVideo) {
                    val retriever = MediaMetadataRetriever()
                    try {
                        context.contentResolver.openFileDescriptor(sourceUri, "r")?.use { pfd ->
                            retriever.setDataSource(pfd.fileDescriptor)
                        } ?: retriever.setDataSource(context, sourceUri)

                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                            try {
                                thumbBitmap = retriever.getScaledFrameAtTime(
                                    1_000_000L,
                                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                                    320,
                                    320
                                )
                            } catch (_: Exception) {}
                        }
                        if (thumbBitmap == null) {
                            thumbBitmap = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        }
                        if (thumbBitmap == null) {
                            thumbBitmap = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        }
                        if (thumbBitmap == null) {
                            thumbBitmap = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST)
                        }
                        if (thumbBitmap == null) {
                            thumbBitmap = retriever.frameAtTime
                        }
                    } catch (_: Exception) {
                    } finally {
                        try { retriever.release() } catch (_: Exception) {}
                    }
                } else {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    context.contentResolver.openInputStream(sourceUri)?.use { input ->
                        BitmapFactory.decodeStream(input, null, bounds)
                    }
                    var sampleSize = 1
                    if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                        while (bounds.outWidth / (sampleSize * 2) >= 320 && bounds.outHeight / (sampleSize * 2) >= 320) {
                            sampleSize *= 2
                        }
                    }
                    val decodeOptions = BitmapFactory.Options().apply {
                        inSampleSize = sampleSize
                        inPreferredConfig = Bitmap.Config.RGB_565
                    }
                    context.contentResolver.openInputStream(sourceUri)?.use { input ->
                        thumbBitmap = BitmapFactory.decodeStream(input, null, decodeOptions)
                    }
                }
            }

            thumbBitmap?.let { bmp ->
                val bos = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 80, bos)
                val bytes = bos.toByteArray()
                bmp.recycle()
                val partFile = File(destinationVthumb.parentFile, "${destinationVthumb.name}_${System.nanoTime()}.part")
                try {
                    cryptoManager.encryptBytesToVaultFile(bytes, partFile)
                    if (partFile.exists() && partFile.length() > 0L) {
                        if (destinationVthumb.exists()) destinationVthumb.delete()
                        if (!partFile.renameTo(destinationVthumb)) {
                            partFile.copyTo(destinationVthumb, overwrite = true)
                            partFile.delete()
                        }
                    }
                } finally {
                    if (partFile.exists()) partFile.delete()
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("VaultRepo", "Encrypted thumbnail error", e)
        }
    }

    private suspend fun saveEncryptedThumbnailForFile(file: File, destinationVthumb: File, isVideo: Boolean) {
        try {
            var thumbBitmap: Bitmap? = if (isVideo) {
                extractVideoThumbnail(file)
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.absolutePath, bounds)
                var sampleSize = 1
                if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                    while (bounds.outWidth / (sampleSize * 2) >= 320 && bounds.outHeight / (sampleSize * 2) >= 320) {
                        sampleSize *= 2
                    }
                }
                val decodeOptions = BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.RGB_565
                }
                BitmapFactory.decodeFile(file.absolutePath, decodeOptions)
            }

            thumbBitmap?.let { bmp ->
                val bos = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.JPEG, 80, bos)
                val bytes = bos.toByteArray()
                bmp.recycle()
                val partFile = File(destinationVthumb.parentFile, "${destinationVthumb.name}_${System.nanoTime()}.part")
                try {
                    cryptoManager.encryptBytesToVaultFile(bytes, partFile)
                    if (partFile.exists() && partFile.length() > 0L) {
                        if (destinationVthumb.exists()) destinationVthumb.delete()
                        if (!partFile.renameTo(destinationVthumb)) {
                            partFile.copyTo(destinationVthumb, overwrite = true)
                            partFile.delete()
                        }
                    }
                } finally {
                    if (partFile.exists()) partFile.delete()
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("VaultRepo", "Encrypted thumbnail file error", e)
        }
    }

    override suspend fun renameVaultItem(vaultItem: VaultItem, newName: String): Result<String> =
        withContext(Dispatchers.IO) {
            try {
                val originalExt = vaultItem.originalName.substringAfterLast('.', "")
                var finalName = newName.trim()
                if (originalExt.isNotBlank() && !finalName.endsWith(".$originalExt", ignoreCase = true)) {
                    finalName = "$finalName.$originalExt"
                }
                finalName = finalName.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim()
                if (finalName.isBlank()) {
                    return@withContext Result.failure(IllegalArgumentException("Invalid filename"))
                }

                // Check for name collision in the same album
                val sameAlbumEntities = vaultDao.getEntitiesByAlbum(vaultItem.albumName)
                val collision = sameAlbumEntities.any { it.id != vaultItem.id && it.originalName.equals(finalName, ignoreCase = true) }
                if (collision) {
                    return@withContext Result.failure(IllegalStateException("An item named '$finalName' already exists in this album"))
                }

                vaultDao.updateOriginalName(vaultItem.id, finalName)
                Result.success(finalName)
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    override suspend fun computeVaultItemSha256(vaultItem: VaultItem): String? =
        withContext(Dispatchers.IO) {
            try {
                val encFile = File(vaultItem.encryptedFilePath)
                if (!encFile.exists() || encFile.length() < 5) return@withContext null
                val md = MessageDigest.getInstance("SHA-256")
                val nullStream = object : java.io.OutputStream() {
                    override fun write(b: Int) {}
                    override fun write(b: ByteArray, off: Int, len: Int) {}
                }
                java.security.DigestOutputStream(nullStream, md).use { digestOut ->
                    cryptoManager.decryptToStream(vaultItem.encryptedFilePath, vaultItem.iv, digestOut)
                }
                md.digest().joinToString("") { "%02x".format(it) }
            } catch (e: Exception) {
                null
            }
        }
}
