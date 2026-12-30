package com.gallery.core.domain.model

import android.content.IntentSender
import android.net.Uri

sealed interface FavoriteSyncResult {
    data class Synced(
        val pushedToSystem: Int = 0,
        val pulledFromSystem: Int = 0,
        val removedFromApp: Int = 0,
        val skippedMissing: Int = 0
    ) : FavoriteSyncResult

    data class NeedsUserConsent(
        val intentSender: IntentSender,
        val targetUris: List<Uri>,
        val isFavorite: Boolean
    ) : FavoriteSyncResult

    data class UnsupportedOrDisabled(val reason: String) : FavoriteSyncResult
    data class Failed(val message: String) : FavoriteSyncResult
}
