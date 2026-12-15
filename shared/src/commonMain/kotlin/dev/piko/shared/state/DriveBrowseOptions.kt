package dev.piko.shared.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.piko.data.auth.PikoUserPreferences
import dev.piko.shared.data.DriveFolderScope
import dev.piko.shared.data.DriveGalleryPreferences
import dev.piko.shared.data.GalleryOrder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class DriveBrowseOptions(
    private val account: String,
    private val preferences: PikoUserPreferences,
    private val scope: CoroutineScope,
) {
    var settings by mutableStateOf(preferences.currentDriveGalleryPreferences(account))
        private set
    var showAll by mutableStateOf(false)
        private set

    val folderScope: DriveFolderScope
        get() = DriveFolderScope(
            excludedIds = if (showAll) emptySet() else settings?.excludedFolders?.keys.orEmpty(),
            ready = settings != null,
        )

    init {
        scope.launch { preferences.driveGalleryPreferencesFor(account).collect { settings = it } }
    }

    fun changeFolderScope(enabled: Boolean) { showAll = enabled }

    fun setSquarePhotos(enabled: Boolean) = update { it.copy(squarePhotos = enabled) }

    fun setOrder(order: GalleryOrder) = update {
        it.copy(order = order, groupByDate = it.groupByDate && order != GalleryOrder.SPREAD)
    }

    fun setDateGrouping(enabled: Boolean) = update {
        it.copy(
            groupByDate = enabled,
            order = if (enabled && it.order == GalleryOrder.SPREAD) GalleryOrder.NEWEST else it.order,
        )
    }

    private fun update(transform: (DriveGalleryPreferences) -> DriveGalleryPreferences) {
        scope.launch { preferences.updateDriveGalleryPreferencesFor(account, transform) }
    }
}
