package com.gallery.core.domain.model

import android.content.IntentSender
import android.net.Uri

sealed interface VaultRestoreDestination {
    data class ExistingDeviceAlbum(val album: Album) : VaultRestoreDestination
    data class ExistingCustomAlbum(val album: Album) : VaultRestoreDestination
    data class NewAlbum(val albumName: String) : VaultRestoreDestination
}

sealed interface VaultRestoreItemResult {
    data class RestoredNew(
        val uri: Uri,
        val mediaId: Long,
        val relativePath: String
    ) : VaultRestoreItemResult

    data class MatchedExisting(
        val uri: Uri,
        val mediaId: Long,
        val needsMovePermission: Boolean,
        val targetRelativePath: String
    ) : VaultRestoreItemResult

    data object SkippedDuplicateInBatch : VaultRestoreItemResult
}

data class VaultRestoreBatchResult(
    val restoredCount: Int,
    val deduplicatedCount: Int,
    val failedCount: Int,
    val targetAlbumName: String,
    val permissionIntentSender: IntentSender? = null,
    val matchedExistingUrisToMove: List<Uri> = emptyList(),
    val targetRelativePath: String? = null
)
