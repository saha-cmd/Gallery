package com.gallery.core.domain.usecase

import android.net.Uri
import com.gallery.core.domain.model.FavoriteSyncResult
import com.gallery.core.domain.repository.MediaRepository
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

class ToggleFavoriteUseCase @Inject constructor(
    private val repository: MediaRepository
) {
    suspend operator fun invoke(mediaId: Long): Boolean = repository.toggleFavorite(mediaId)

    suspend fun toggleAndSync(mediaId: Long): FavoriteSyncResult =
        repository.toggleFavoriteAndSync(mediaId)

    suspend fun setFavorites(mediaIds: List<Long>, isFavorite: Boolean) =
        repository.setFavorites(mediaIds, isFavorite)

    suspend fun setFavoritesAndSync(mediaIds: List<Long>, isFavorite: Boolean): FavoriteSyncResult =
        repository.setFavoritesAndSync(mediaIds, isFavorite)

    suspend fun onConsentResult(targetUris: List<Uri>, isFavorite: Boolean, granted: Boolean) =
        repository.onSystemFavoriteConsentResult(targetUris, isFavorite, granted)

    suspend fun reconcileTwoWay(forceFullMerge: Boolean = false): FavoriteSyncResult =
        repository.reconcileFavoritesTwoWay(forceFullMerge)

    fun isFavorite(mediaId: Long): Flow<Boolean> = repository.isFavorite(mediaId)

    fun getAllFavoriteIds(): Flow<List<Long>> = repository.getAllFavoriteIds()
}
