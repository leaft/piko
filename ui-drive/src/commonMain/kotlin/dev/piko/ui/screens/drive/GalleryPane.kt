package dev.piko.ui.screens.drive

import dev.piko.shared.i18n.tr

import dev.piko.ui.resources.*
import dev.piko.ui.i18n.stringResource

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Surface
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import dev.piko.shared.data.PikoDriveRepository.TreeSyncCompletion
import dev.piko.shared.data.PikoDriveRepository.TreeSyncOutcome
import dev.piko.ui.components.RefreshBox
import kotlinx.coroutines.delay
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.piko.ui.components.PikoEmptyState
import dev.piko.ui.components.PikoLoadingIndicator
import dev.piko.ui.components.rememberLoadingVisible
import io.github.nihildigit.pikpak.FileStat

@Composable
internal fun GalleryPane(
    files: List<FileStat>,
    tileSize: TileSize,
    onTileSizeChange: (TileSize) -> Unit,
    viewMode: DriveViewMode,
    showViewSwitcher: Boolean,
    onViewModeChange: (DriveViewMode) -> Unit,
    onZoom: (Boolean) -> Unit,
    loading: Boolean,
    syncing: Boolean,
    syncCompletion: TreeSyncCompletion?,
    onCloudRefresh: (() -> Unit)?,
    onSyncNoticeShown: (TreeSyncCompletion) -> Unit,
    preparingTimeOrder: Boolean,
    complete: Boolean,
    hasMore: Boolean,
    failureCount: Int,
    onRetry: () -> Unit,
    onRequestMore: () -> Unit,
    onThumbnailResult: ((String?) -> Unit)?,
    onVisibleFilesChanged: (Set<String>) -> Unit,
    onUserScroll: () -> Unit = {},
    squarePhotos: Boolean = false,
    dateGroups: Map<String, Long>? = null,
    indexedDays: Map<String, String> = emptyMap(),
    indexedDayZone: String? = null,
    isBlurred: (FileStat) -> Boolean,
    isSelectionMode: Boolean,
    selectedIds: Set<String>,
    highlightedIds: Set<String> = emptySet(),
    downloadedFileIds: Set<String> = emptySet(),
    downloadingFileIds: Set<String> = emptySet(),
    callbacks: DriveItemCallbacks,
    folderName: (String) -> String?,
    rootKey: Any,
    showImages: Boolean = true,
    onShowImagesChange: ((Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val latestFiles by rememberUpdatedState(files)
    val latestLoading by rememberUpdatedState(loading)
    val latestHasMore by rememberUpdatedState(hasMore)
    val latestFailureCount by rememberUpdatedState(failureCount)
    val latestRequestMore by rememberUpdatedState(onRequestMore)
    val timeOrderMessage = if (preparingTimeOrder) {
        tr("正在准备按时间排序", "Preparing time order", "日時順を準備中", "시간순 정렬 준비 중", "正在準備依時間排序")
    } else null
    val inlineTimeOrderProgress = timeOrderMessage.takeIf { files.isNotEmpty() && failureCount == 0 }
    fun checkRequestMore(visibleIds: Set<String>) {
        if (!latestLoading && latestHasMore && latestFailureCount == 0) {
            val current = latestFiles
            if (current.isEmpty() || current.takeLast(36).any { it.id in visibleIds }) {
                latestRequestMore()
            }
        }
    }
    LaunchedEffect(loading, hasMore, failureCount, files.size) {
        if (!loading && hasMore && failureCount == 0 && files.isEmpty()) {
            onRequestMore()
        }
    }
    Column(modifier) {
        if (showViewSwitcher || failureCount > 0 || inlineTimeOrderProgress != null) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (failureCount > 0 && !loading) {
                    Text(
                        stringResource(Res.string.text_some_folders_could_not_be_read),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onRetry) { Text(stringResource(Res.string.common_retry)) }
                } else if (inlineTimeOrderProgress != null) {
                    Text(inlineTimeOrderProgress, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
                } else {
                    Spacer(Modifier.weight(1f))
                }
                if (showViewSwitcher) ViewSwitcher(
                    viewMode = viewMode,
                    onViewModeChange = onViewModeChange,
                    tileSize = tileSize,
                    onTileSizeChange = onTileSizeChange,
                    feedShown = false,
                    onFeedShownChange = null,
                    galleryShown = true,
                    galleryShowImages = showImages,
                    onGalleryShowImagesChange = onShowImagesChange,
                )
            }
        }
        key(rootKey, squarePhotos) {
            GalleryRefreshBox(Modifier.weight(1f).fillMaxWidth(), syncing, onCloudRefresh) {
                // Even a completely empty album needs a nested scroll source for the pull gesture.
                if (files.isEmpty() && onCloudRefresh != null) {
                    Box(Modifier.fillMaxSize().scrollable(rememberScrollableState { 0f }, Orientation.Vertical))
                }
                if (files.isNotEmpty() || (!loading && onCloudRefresh == null)) {
                    GalleryCanvas(
                        files = files,
                        tileSize = tileSize,
                        isBlurred = isBlurred,
                        callbacks = callbacks,
                        modifier = Modifier.fillMaxSize(),
                        isSelectionMode = isSelectionMode,
                        selectedIds = selectedIds,
                        highlightedIds = highlightedIds,
                        downloadedFileIds = downloadedFileIds,
                        downloadingFileIds = downloadingFileIds,
                        onZoom = onZoom,
                        locationLabel = { folderName(it.parentId) },
                        squarePhotos = squarePhotos,
                        dateGroups = dateGroups,
                        indexedDays = indexedDays,
                        indexedDayZone = indexedDayZone,
                        onUserScroll = onUserScroll,
                        onThumbnailResult = onThumbnailResult,
                        onVisibleFilesChanged = { ids ->
                            checkRequestMore(ids)
                            onVisibleFilesChanged(ids)
                        },
                    )
                }
                if (loading && files.isEmpty()) {
                    if (rememberLoadingVisible()) {
                        Column(
                            Modifier.align(Alignment.Center).padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            PikoLoadingIndicator(size = 56.dp)
                            Text(
                                timeOrderMessage ?: stringResource(Res.string.text_preparing),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                } else if (files.isEmpty() && complete && failureCount == 0) {
                    PikoEmptyState(
                        title = if (showImages) {
                            tr("此范围内没有可浏览的视频或图片", "No videos or images to browse in this scope", "この範囲に閲覧できる動画や画像はありません", "이 범위에 볼 수 있는 동영상이나 이미지가 없습니다", "此範圍內沒有可瀏覽的影片或圖片")
                        } else {
                            tr("此范围内没有可浏览的视频", "No videos to browse in this scope", "この範囲に閲覧できる動画はありません", "이 범위에 볼 수 있는 동영상이 없습니다", "此範圍內沒有可瀏覽的影片")
                        },
                        icon = Icons.Outlined.PhotoLibrary,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
                if (onCloudRefresh != null && failureCount == 0 && !preparingTimeOrder) {
                    GallerySyncNotice(
                        syncing, loading, syncCompletion, onCloudRefresh, onSyncNoticeShown,
                        Modifier.align(Alignment.BottomCenter).padding(12.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun GalleryRefreshBox(
    modifier: Modifier,
    syncing: Boolean,
    onRefresh: (() -> Unit)?,
    content: @Composable BoxScope.() -> Unit,
) {
    if (onRefresh == null) Box(modifier, content = content)
    else RefreshBox(isRefreshing = syncing, onRefresh = onRefresh, modifier = modifier, content = content)
}

@Composable
private fun GallerySyncNotice(
    syncing: Boolean,
    loading: Boolean,
    completion: TreeSyncCompletion?,
    onRefresh: () -> Unit,
    onShown: (TreeSyncCompletion) -> Unit,
    modifier: Modifier,
) {
    val outcome = completion?.outcome
    val message = when {
        syncing -> tr("正在同步网盘…", "Syncing drive…", "ドライブを同期中…", "드라이브 동기화 중…", "正在同步雲端硬碟…")
        outcome == TreeSyncOutcome.FAILED -> tr("网盘同步失败", "Drive sync failed", "ドライブの同期に失敗しました", "드라이브 동기화 실패", "雲端硬碟同步失敗")
        outcome == TreeSyncOutcome.DEFERRED -> tr("文件操作中，同步已暂缓", "Sync deferred during file changes", "ファイル操作中のため同期を保留しました", "파일 작업 중으로 동기화 보류", "檔案操作中，同步已暫緩")
        outcome == null || loading -> return
        else -> tr("网盘同步完成", "Drive synced", "ドライブを同期しました", "드라이브 동기화 완료", "雲端硬碟同步完成")
    }
    val retry = outcome == TreeSyncOutcome.FAILED || outcome == TreeSyncOutcome.DEFERRED
    if (completion != null && !retry) {
        LaunchedEffect(completion) {
            delay(2500)
            onShown(completion)
        }
    }
    Surface(
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shadowElevation = 3.dp,
    ) {
        Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(message, Modifier.weight(1f, fill = false).padding(vertical = 10.dp), style = MaterialTheme.typography.labelLarge)
            if (retry) TextButton(onClick = onRefresh) { Text(stringResource(Res.string.common_retry)) }
        }
    }
}
