package com.gallery.core.domain.model

data class GallerySettings(
    val selectEssentialAlbums: Boolean = false,
    val essentialAlbumNames: Set<String> = emptySet(),
    val mergeAlbums: Boolean = false,
    val syncFavoritesWithSystem: Boolean = true,
    val hasCompletedInitialFavoriteMerge: Boolean = false,
    val lastSyncedSystemFavoriteIds: Set<Long> = emptySet(),
    val lastUpdateCheckMillis: Long = 0L,
    val skippedVersionCode: Long = 0L,
    val skippedVersionName: String = "",
    val remindLaterTimestampMillis: Long = 0L
)
