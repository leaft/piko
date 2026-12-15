package dev.piko.shared.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class GalleryOrder { SPREAD, NEWEST, OLDEST }

@Serializable
data class DriveGalleryPreferences(
    val excludedFolders: Map<String, List<String>> = emptyMap(),
    val openOnLaunch: Boolean = false,
    val order: GalleryOrder = GalleryOrder.SPREAD,
    val groupByDate: Boolean = false,
    val squarePhotos: Boolean = false,
    val clipOrder: GalleryOrder = GalleryOrder.SPREAD,
    val fullVideos: Boolean = false,
) {
    fun encode(): String = codec.encodeToString(serializer(), this)

    companion object {
        private val codec = Json { ignoreUnknownKeys = true; coerceInputValues = true }

        fun decode(value: String): DriveGalleryPreferences =
            runCatching { codec.decodeFromString(serializer(), value) }.getOrDefault(DriveGalleryPreferences())
    }
}

data class DriveFolderScope(
    val excludedIds: Set<String> = emptySet(),
    val ready: Boolean = true,
    val cloudOnly: Boolean = false,
) {
    fun allowsPath(path: List<PikoPathBreadcrumb>): Boolean = ready && path.none { it.id in excludedIds }

    fun allowsChild(id: String): Boolean = id !in excludedIds && (!cloudOnly || isDriveFolderId(id))
}
