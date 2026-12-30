package com.gallery.core.domain.usecase

import com.gallery.core.domain.model.VaultItem
import com.gallery.core.domain.model.VaultRestoreBatchResult
import com.gallery.core.domain.model.VaultRestoreDestination
import com.gallery.core.domain.model.VaultRestoreItemResult
import com.gallery.core.domain.repository.VaultRepository
import javax.inject.Inject

class RestoreFromVaultUseCase @Inject constructor(
    private val repository: VaultRepository
) {
    suspend operator fun invoke(
        vaultItem: VaultItem,
        destination: VaultRestoreDestination,
        avoidDuplicates: Boolean = true
    ): Result<VaultRestoreItemResult> =
        repository.restoreToGallery(vaultItem, destination, avoidDuplicates)

    suspend fun restoreBatch(
        vaultItems: List<VaultItem>,
        destination: VaultRestoreDestination,
        avoidDuplicates: Boolean = true,
        onProgress: (current: Int, total: Int) -> Unit = { _, _ -> }
    ): VaultRestoreBatchResult =
        repository.restoreBatchToGallery(vaultItems, destination, avoidDuplicates, onProgress)
}
