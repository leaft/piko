package dev.piko.shared.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.piko.shared.data.DriveChange
import dev.piko.shared.data.DriveFolderScope
import dev.piko.shared.data.GalleryOrder
import dev.piko.shared.data.GalleryTimelineReader
import dev.piko.shared.data.GalleryTimelineStore
import dev.piko.shared.data.PikoDriveRepository
import dev.piko.shared.data.isDriveFolderId
import dev.piko.shared.data.treeEpochMillis
import dev.piko.shared.data.PikoFileSortOrder
import dev.piko.shared.data.PikoPathBreadcrumb
import dev.piko.shared.data.VaultEntry
import dev.piko.shared.data.isVaulted
import dev.piko.shared.i18n.enCount
import dev.piko.shared.i18n.tr
import dev.piko.shared.log.PikoLog
import dev.piko.shared.log.logFailure
import dev.piko.shared.log.logFolder
import dev.piko.shared.presentation.localizedName
import dev.piko.shared.runtime.PikoWorkloadGovernor
import io.github.nihildigit.pikpak.FileStat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlin.time.TimeSource

/**
 * 浏览页拥有的画廊：换根目录、换号或释放 owner scope 时停止。
 * 分散浏览随视口发现，云盘时间顺序自动补齐持久索引，展示时按本地页读取。
 */
@OptIn(FlowPreview::class)
class GallerySession(
    private val driveRepo: PikoDriveRepository,
    ownerScope: CoroutineScope,
    initialRange: DriveFolderScope = DriveFolderScope(),
) {
    private val scope = CoroutineScope(ownerScope.coroutineContext + SupervisorJob(ownerScope.coroutineContext[Job]))
    private var startup: GalleryStartup? = null
    val thumbnailReporter: ((String?) -> Unit)? get() = startup?.let { it::thumbnail }

    var root by mutableStateOf<PikoPathBreadcrumb?>(null)
        private set
    var shown by mutableStateOf(false)
        private set
    var includeImages by mutableStateOf(true)
        private set
    var selectedVideoCount by mutableStateOf<Int?>(null)
        private set
    private var selectedImageCount by mutableStateOf(0)
    private var selectedMediaTotal by mutableStateOf<Int?>(null)
    val scopeLabel: String
        get() {
            val total = selectedMediaTotal ?: return root?.localizedName.orEmpty()
            val videos = selectedVideoCount ?: 0
            val images = selectedImageCount
            return when {
                images == 0 -> tr("已选 $videos 个视频", "Selected ${enCount(videos, "video", "videos")}", "$videos 件の動画を選択", "동영상 ${videos}개 선택됨", "已選 $videos 部影片")
                videos == 0 -> tr("已选 $images 张图片", "Selected ${enCount(images, "image", "images")}", "$images 枚の画像を選択", "이미지 ${images}장 선택됨", "已選 $images 張圖片")
                else -> tr("已选 $total 项媒体", "Selected ${enCount(total, "media item", "media items")}", "$total 件のメディアを選択", "미디어 ${total}개 선택됨", "已選 $total 項媒體")
            }
        }
    var account by mutableStateOf<String?>(null)
        private set
    var files by mutableStateOf<List<FileStat>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var isComplete by mutableStateOf(false)
        private set
    var hasMore by mutableStateOf(false)
        private set
    var failedFolders by mutableStateOf<Map<String, Throwable>>(emptyMap())
        private set

    private var folderScope = initialRange
    private var order = GalleryOrder.SPREAD
    private var openedSelection: List<FileStat>? = null
    private var hasScrolled = false
    private var orderedMedia: List<FileStat>? = null
    private var orderedOffset = 0
    private var timeSnapshotStale = false
    var showingTimeOrder by mutableStateOf(false)
        private set
    var timeOrderReady by mutableStateOf(false)
        private set
    var timeOrderPending by mutableStateOf(false)
        private set
    var layoutRevision by mutableStateOf(0)
        private set
    var mediaTimes by mutableStateOf<Map<String, Long>>(emptyMap())
        private set
    var mediaDays by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    var mediaDayZone by mutableStateOf<String?>(null)
        private set

    private var timeline: GalleryTimelineReader? = null
    private var timelineView: GalleryTimelineStore.View? = null
    private var timelineCursor: GalleryTimelineStore.Cursor? = null
    private var timelineRevision: Long? = null
    private var timelineUpdatePending = false

    private var selectedIds: Set<String>? = null
    private var selectedVaultEntryIds: Set<String> = emptySet()
    private var selectedParentIds: Set<String> = emptySet()
    private var rootPath = emptyList<PikoPathBreadcrumb>()
    private var folders by mutableStateOf(driveRepo.folderIndex.flow.value)
    private var discovery: VideoDiscovery? = null
    private var scanJob: Job? = null
    private var syncObserver: Job? = null
    var syncing by mutableStateOf(false)
        private set
    var syncCompletion by mutableStateOf<PikoDriveRepository.TreeSyncCompletion?>(null)
        private set
    val canSync: Boolean get() = syncObserver != null
    private var generation = 0L
    private val pool = linkedMapOf<String, FileStat>()
    private val emitted = hashSetOf<String>()
    private val folderVideos = linkedMapOf<String, List<FileStat>>()
    private val discoveredFolders = hashSetOf<String>()
    private val pendingRefresh = linkedSetOf<String>()
    private val workOf = hashMapOf<String, String>()
    private var requestedAtSize = -1
    private var visibleIds = emptySet<String>()

    init {
        scope.launch { driveRepo.folderIndex.flow.collect { folders = it } }
        scope.launch {
            driveRepo.accountChanges.collect { current ->
                if (root != null && current != account) close()
            }
        }
        scope.launch {
            driveRepo.observeTreeCacheReady().debounce(150L).collect {
                val reader = timeline ?: return@collect
                val view = timelineView ?: return@collect
                if (failedFolders.isNotEmpty()) return@collect
                val dirty = withContext(Dispatchers.IO) {
                    runCatching { reader.needsUpdate(view, TimeZone.currentSystemDefault()) }.getOrDefault(false)
                }
                if (dirty && reader === timeline) {
                    if (loading) timelineUpdatePending = true else loadTimeline(update = true)
                }
            }
        }
        scope.launch {
            driveRepo.folderChanges.collect { change ->
                if (timeline != null) {
                    if (loading) timelineUpdatePending = true else loadTimeline(update = true)
                    return@collect
                }
                if (root != null && orderedMedia != null &&
                    (change.folders == null || change.folders.orEmpty().any { it in discoveredFolders })
                ) {
                    invalidateTimeSnapshot(change)
                    return@collect
                }
                if (root != null && selectedIds == null && folderScope.excludedIds.isNotEmpty() &&
                    (change is DriveChange.Moved || change is DriveChange.Restored || change is DriveChange.Trashed || change is DriveChange.Deleted)
                ) {
                    restart()
                    return@collect
                }
                if (root != null && (change.folders == null || change.folders.orEmpty().any { it in discoveredFolders })) {
                    refreshFolders(change.folders?.intersect(discoveredFolders) ?: (folderVideos.keys + requireNotNull(root).id))
                }
            }
        }
    }

    private fun rangeFor(path: List<PikoPathBreadcrumb>): DriveFolderScope =
        if (path.all { isDriveFolderId(it.id) }) folderScope else DriveFolderScope()

    private fun folderAllowed(id: String): Boolean {
        val range = rangeFor(rootPath)
        if (!range.allowsChild(id)) return false
        if (range.excludedIds.isEmpty()) return range.ready
        // Traversal may know the edge before the repository publishes it. Known ancestor moves must still win.
        val knownPath = driveRepo.folderIndex.pathTo(id)
        return knownPath == null || range.allowsPath(knownPath)
    }

    fun updateBrowseOptions(range: DriveFolderScope, sort: GalleryOrder) {
        if (folderScope == range && order == sort) return
        folderScope = range
        order = sort
        restart()
    }

    fun markScrolled() { hasScrolled = true }

    private fun restart() {
        if (!shown) return
        val path = root?.let { driveRepo.folderIndex.pathTo(it.id) }?.takeIf { it.lastOrNull()?.id == root?.id } ?: rootPath
        val selection = openedSelection
        close()
        open(path, selection, includeImages)
    }

    fun updateIncludeImages(enabled: Boolean) {
        if (includeImages == enabled) return
        includeImages = enabled
        if (root == null) return
        if (order != GalleryOrder.SPREAD) {
            restart()
            return
        }
        rebuildCandidates()
        val traversal = discovery
        if (enabled) {
            appendCandidates(if (selectedIds != null) Int.MAX_VALUE else FILES_PER_REQUEST)
        }
        if (traversal != null) {
            updateProgress(traversal)
            requestedAtSize = -1
            onVisibleFilesChanged(visibleIds)
            if (files.isEmpty() && hasMore && !loading) requestMore()
        }
    }

    fun open(path: List<PikoPathBreadcrumb>, selected: List<FileStat>? = null, showImages: Boolean = includeImages) {
        includeImages = showImages
        val folder = path.lastOrNull() ?: return close()
        val owner = driveRepo.currentAccount ?: return close()
        val selection = selected?.filter { it.isDiscoverableGalleryMedia(showImages) && it.hasGalleryCover() }?.distinctBy { it.id }?.toList()
        val ids = selection?.mapTo(HashSet()) { it.id }
        if (root?.id == folder.id && account == owner && selectedIds == ids) {
            rootPath = path
            root = folder
            shown = true
            return
        }
        close()
        includeImages = showImages
        shown = true
        rootPath = path
        root = folder
        account = owner
        startup = GalleryStartup().also {
            it.event("start order=$order images=$showImages selected=${selection != null} depth=${path.size}")
        }
        openedSelection = selected
        selectedIds = ids
        layoutRevision++
        if (!rangeFor(path).allowsPath(path)) {
            startup?.event("scope blocked ready=${rangeFor(path).ready}")
            isComplete = rangeFor(path).ready
            return
        }
        selectedVaultEntryIds = selection?.mapNotNullTo(HashSet()) { VaultEntry.entryIdOf(it.id) }.orEmpty()
        selectedParentIds = selection?.mapTo(LinkedHashSet()) { it.parentId }.orEmpty()
        selectedMediaTotal = selection?.size
        selectedVideoCount = selection?.count { it.isDiscoverableVideo() }
        selectedImageCount = selection?.count { !it.isDiscoverableVideo() && it.isDiscoverableImage() } ?: 0
        if (selection != null) {
            timeOrderPending = order != GalleryOrder.SPREAD
            discoveredFolders += selectedParentIds
            val request = ++generation
            loading = true
            scanJob = scope.launch {
                try {
                    selection.groupBy { it.parentId }.forEach { (folderId, items) ->
                        val batch = analyzeVideoFolder(folderId, items)
                        if (request != generation) return@launch
                        discoveredFolders += folderId
                        folderVideos[folderId] = items
                        workOf.putAll(batch.workOf)
                    }
                    rebuildCandidates()
                    if (order == GalleryOrder.SPREAD) appendCandidates(Int.MAX_VALUE)
                    else {
                        prepareTimeOrder(request)
                        if (request != generation) return@launch
                    }
                    hasMore = false
                    isComplete = true
                } finally {
                    if (request == generation) loading = false
                }
            }
            return
        }
        if (path.all { isDriveFolderId(it.id) }) observeDriveSync(owner)
        if (order != GalleryOrder.SPREAD && canSync) {
            val request = ++generation
            loading = true
            scanJob = scope.launch {
                val wait = TimeSource.Monotonic.markNow()
                val reader = withContext(Dispatchers.IO) { driveRepo.galleryTimelineReader(owner) }
                if (request != generation || driveRepo.currentAccount != owner) return@launch
                loading = false
                startup?.event("reader available=${reader != null} waitMs=${wait.elapsedNow().inWholeMilliseconds}")
                if (reader == null) startDiscovery(owner, folder.id)
                else {
                    timeline = reader
                    timelineView = GalleryTimelineStore.View(folder.id, rangeFor(path), showImages)
                    loadTimeline(update = true)
                }
            }
            return
        }
        startDiscovery(owner, folder.id)
    }

    private fun startDiscovery(owner: String, folderId: String) {
        timeOrderPending = order != GalleryOrder.SPREAD
        startup?.event("discovery start order=$order")
        discovery = VideoDiscovery(
            driveRepo, owner, folderId, includeImages = true,
            folderAllowed = { folderAllowed(it.id) },
            canReadFolder = ::folderAllowed,
        )
        discoveredFolders += folderId
        hasMore = true
        requestMore()
    }

    private fun invalidateTimeSnapshot(change: DriveChange) {
        val changedIds = when (change) {
            is DriveChange.Moved -> change.ids.toSet()
            is DriveChange.Trashed -> change.ids.toSet()
            is DriveChange.Deleted -> change.ids.toSet()
            else -> emptySet()
        }
        files = files.filter { file ->
            file.id !in changedIds && file.parentId !in changedIds && folderAllowed(file.parentId) &&
                pathTo(file.parentId)?.none { it.id in changedIds } != false
        }
        orderedMedia = null
        timeSnapshotStale = true
        timeOrderReady = true
        hasMore = false
    }

    private fun observeDriveSync(owner: String) {
        val progress = driveRepo.treeBuildProgressFlow
        var last = progress.value.completion
        syncing = progress.value.syncing
        syncObserver = scope.launch {
            progress.collect { state ->
                if (account != owner || driveRepo.currentAccount != owner) return@collect
                syncing = state.syncing
                if (syncing) syncCompletion = null
                val completed = state.completion ?: return@collect
                if (syncing || completed === last) return@collect
                last = completed
                // Directory changes handle spread mode. Reconcile the local timeline even when
                // a full tree build finished before its revision notification was delivered.
                if (completed.outcome == PikoDriveRepository.TreeSyncOutcome.COMPLETE && timeline != null) {
                    refresh()
                }
                syncCompletion = completed
            }
        }
    }

    fun dismissSyncNotice(completion: PikoDriveRepository.TreeSyncCompletion) {
        if (syncCompletion === completion) syncCompletion = null
    }

    /** Pull-to-refresh uses the same account-wide reconciliation as the root file list. */
    fun requestCloudRefresh() {
        if (!canSync || syncing || account != driveRepo.currentAccount) return
        syncCompletion = null
        syncing = true
        driveRepo.onRootPullRefresh()
    }

    fun refresh() {
        val rootId = root?.id ?: return
        if (timeline != null) {
            if (loading) timelineUpdatePending = true else loadTimeline(update = true)
            return
        }
        if (timeSnapshotStale) {
            restart()
            return
        }
        if (orderedMedia != null && !showingTimeOrder) {
            applyTimeOrder()
            return
        }
        if (showingTimeOrder) {
            restart()
            return
        }
        refreshFolders(if (selectedIds != null) selectedParentIds else folderVideos.keys + rootId)
    }

    fun requestMore() {
        if (loading || !hasMore) return
        if (timeline != null) {
            loadTimeline(update = false)
            return
        }
        if (showingTimeOrder) {
            appendTimePage()
            return
        }
        val traversal = discovery ?: return
        loading = true
        val request = ++generation
        scanJob = scope.launch {
            val previousSize = files.size
            try {
                var listed = 0
                while (traversal.hasPending && listed < FOLDERS_PER_REQUEST) {
                    // 先看几个来源，再排这一批；后续有足够的已发现候选时无需继续扫描。
                    if (order == GalleryOrder.SPREAD && (files.isNotEmpty() || listed >= OPENING_FOLDERS)) {
                        val uniquePending = folderVideos.values.asSequence().flatten()
                            .filter { it.isDiscoverableGalleryMedia(includeImages) }
                            .map { it.clipContentKey() }.distinct().count { it !in emitted }
                        if (uniquePending >= FILES_PER_REQUEST) break
                    }
                    val allowedConcurrency = PikoWorkloadGovernor.Shared.awaitDiscoveryConcurrency(DISCOVERY_CONCURRENCY)
                    if (discovery !== traversal || request != generation) return@launch
                    val budget = if (files.isEmpty() && listed < OPENING_FOLDERS) {
                        (OPENING_FOLDERS - listed).coerceAtMost(allowedConcurrency)
                    } else {
                        (FOLDERS_PER_REQUEST - listed).coerceAtMost(allowedConcurrency)
                    }
                    val batches = traversal.nextBatch(budget, allowedConcurrency)
                    if (discovery !== traversal || request != generation) return@launch
                    if (batches.isEmpty()) break
                    listed += batches.size
                    batches.forEach(::rememberBatch)
                }
                if (discovery !== traversal || request != generation) return@launch
                if (order == GalleryOrder.SPREAD || files.isEmpty() || files.takeLast(LOAD_AHEAD_FILES).any { it.id in visibleIds }) {
                    rebuildCandidates()
                    appendCandidates()
                }
                updateProgress(traversal)
                startup?.scan(listed, files.size, traversal.hasPending, traversal.failedFolders.size)
                if (order != GalleryOrder.SPREAD && traversal.isComplete && orderedMedia == null) {
                    prepareTimeOrder(request)
                }
            } catch (error: CancellationException) {
                throw error
            } finally {
                if (discovery === traversal && request == generation) {
                    loading = false
                    if (order != GalleryOrder.SPREAD && traversal.hasPending && traversal.failedFolders.isEmpty()) {
                        scope.launch {
                            yield()
                            if (discovery === traversal && request == generation) requestMore()
                        }
                    } else if (files.size > previousSize) onVisibleFilesChanged(visibleIds)
                }
            }
        }
    }

    /** 同一批未增加结果时不自动重扫，让空树与失败目录的后续请求保持可控。 */
    fun onVisibleFilesChanged(ids: Set<String>) {
        startup?.viewport(ids.size, timeOrderPending)
        visibleIds = ids
        if (loading || files.isEmpty() || requestedAtSize == files.size) return
        if (files.takeLast(LOAD_AHEAD_FILES).none { it.id in ids }) return
        requestedAtSize = files.size
        requestMore()
    }

    fun retry() {
        if (loading) return
        if (timeline != null) {
            loadTimeline(update = true)
            return
        }
        val traversal = discovery
        if (traversal == null) {
            if (selectedIds != null && failedFolders.isNotEmpty()) refreshFolders(failedFolders.keys.toList())
            return
        }
        traversal.retryFailed()
        updateProgress(traversal)
        requestMore()
    }

    fun folderName(folderId: String): String? =
        driveRepo.knownLocalPath(folderId)?.lastOrNull()?.name ?: folders.nodes[folderId]?.name ?: root?.takeIf { it.id == folderId }?.name

    fun pathTo(folderId: String): List<PikoPathBreadcrumb>? {
        driveRepo.knownLocalPath(folderId)?.let { return it }
        val rootId = root?.id ?: return null
        val chain = ArrayDeque<PikoPathBreadcrumb>()
        val visited = hashSetOf<String>()
        var id = folderId
        while (id != rootId) {
            if (!visited.add(id)) return null
            val node = folders.nodes[id] ?: return null
            chain.addFirst(PikoPathBreadcrumb(id, node.name))
            id = node.parentId ?: return null
        }
        return rootPath.map { crumb -> folders.nodes[crumb.id]?.let { crumb.copy(name = it.name) } ?: crumb } + chain
    }

    fun close() {
        startup?.event("close loading=$loading rows=${files.size}")
        startup = null
        generation++
        scanJob?.cancel()
        scanJob = null
        syncObserver?.cancel()
        syncObserver = null
        syncing = false
        syncCompletion = null
        discovery = null
        shown = false
        root = null
        selectedIds = null
        openedSelection = null
        hasScrolled = false
        orderedMedia = null
        orderedOffset = 0
        timeSnapshotStale = false
        showingTimeOrder = false
        timeOrderReady = false
        timeOrderPending = false
        mediaTimes = emptyMap()
        mediaDays = emptyMap()
        mediaDayZone = null
        timeline = null
        timelineView = null
        timelineCursor = null
        timelineRevision = null
        timelineUpdatePending = false
        selectedVaultEntryIds = emptySet()
        selectedParentIds = emptySet()
        selectedVideoCount = null
        selectedImageCount = 0
        selectedMediaTotal = null
        account = null
        rootPath = emptyList()
        files = emptyList()
        pool.clear()
        emitted.clear()
        folderVideos.clear()
        discoveredFolders.clear()
        pendingRefresh.clear()
        workOf.clear()
        loading = false
        isComplete = false
        hasMore = false
        failedFolders = emptyMap()
        requestedAtSize = -1
        visibleIds = emptySet()
    }

    fun dispose() {
        close()
        scope.cancel()
    }

    private fun loadTimeline(update: Boolean) {
        val reader = timeline ?: return
        val view = timelineView ?: return
        val currentPath = driveRepo.folderIndex.pathTo(view.root) ?: rootPath
        if (!view.range.allowsPath(currentPath)) {
            files = emptyList()
            mediaTimes = emptyMap()
            mediaDays = emptyMap()
            timelineCursor = null
            timelineRevision = null
            hasMore = false
            isComplete = true
            timeOrderPending = false
            return
        }
        val request = ++generation
        val sort = order
        val zone = TimeZone.currentSystemDefault()
        val trace = startup.takeIf { update && timelineRevision == null }
        val before = timelineCursor
        val loaded = files.size
        loading = true
        scanJob = scope.launch {
            try {
                if (update) {
                    if (timelineRevision == null) {
                        val query = TimeSource.Monotonic.markNow()
                        val existing = withContext(Dispatchers.IO) { reader.page(view, sort, FILES_PER_REQUEST) }
                        if (request != generation) return@launch
                        trace?.event("firstPage hit=${existing != null} rows=${existing?.rows?.size ?: 0} queryMs=${query.elapsedNow().inWholeMilliseconds}")
                        if (existing == null) timeOrderPending = true
                        else showTimelinePage(existing, append = false)
                    }
                    val failures = withContext(Dispatchers.IO) { reader.prepare(view, zone, trace?.let { it::event }) }
                    if (request != generation) return@launch
                    failedFolders = failures
                    if (failures.isNotEmpty()) return@launch
                }
                val revision = timelineRevision
                val replace = update || before == null
                val page = withContext(Dispatchers.IO) {
                    val next = reader.page(
                        view, sort,
                        limit = if (replace) maxOf(FILES_PER_REQUEST, loaded) else FILES_PER_REQUEST,
                        after = before.takeUnless { replace },
                        through = before.takeIf { replace },
                        unchanged = revision.takeIf { replace },
                    )
                    // Another tab may have published an update between two page reads.
                    if (!replace && next != null && next.revision != revision) {
                        reader.page(view, sort, loaded + FILES_PER_REQUEST, through = before)
                    } else next
                }
                if (request != generation) return@launch
                if (page != null && (!replace || page.revision != revision)) {
                    trace?.event("published rows=${page.rows.size}")
                    showTimelinePage(page, append = !replace && page.revision == revision)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (request == generation) {
                    PikoLog.w(TAG, "Failed to open gallery timeline for ${logFolder(view.root)}", error)
                    failedFolders = mapOf(view.root to error)
                }
            } finally {
                if (request == generation) {
                    loading = false
                    timeOrderPending = false
                    val pending = timelineUpdatePending
                    timelineUpdatePending = false
                    if (pending && failedFolders.isEmpty()) loadTimeline(update = true)
                    else if (files.size > loaded) onVisibleFilesChanged(visibleIds)
                }
            }
        }
    }

    private fun showTimelinePage(page: GalleryTimelineStore.Page, append: Boolean) {
        val pageFiles = page.rows.map { it.file }
        val times = page.rows.filter { it.cursor.missing == 0L }.associate { it.file.id to it.cursor.time }
        val days = page.rows.associate { it.file.id to it.day }
        files = if (append) files + pageFiles else pageFiles
        mediaTimes = if (append) mediaTimes + times else times
        mediaDays = if (append) mediaDays + days else days
        mediaDayZone = page.zone
        timelineCursor = page.rows.lastOrNull()?.cursor ?: timelineCursor.takeIf { append }
        timelineRevision = page.revision
        showingTimeOrder = true
        timeOrderPending = false
        hasMore = page.more
        isComplete = !page.more
        requestedAtSize = -1
    }

    private suspend fun prepareTimeOrder(request: Long) {
        val sorting = TimeSource.Monotonic.markNow()
        val batches = folderVideos.values.toList()
        val sort = order
        val images = includeImages
        val (times, sorted) = withContext(Dispatchers.Default) {
            val representatives = HashMap<String, FileStat>()
            for (batch in batches) {
                for (file in batch) {
                    if (!file.isDiscoverableGalleryMedia(images) || !file.hasGalleryCover()) continue
                    val key = file.clipContentKey()
                    val prior = representatives[key]
                    if (prior == null || prior.isVaulted && !file.isVaulted ||
                        prior.isVaulted == file.isVaulted && file.id < prior.id
                    ) representatives[key] = file
                }
            }
            val items = representatives.values
            driveRepo.sortBySavedTime(items, sort)
        }
        if (request != generation) return
        mediaTimes = times
        startup?.event("sorted rows=${sorted.size} sortMs=${sorting.elapsedNow().inWholeMilliseconds}")
        orderedMedia = sorted
        timeOrderPending = false
        timeOrderReady = true
        if (!hasScrolled || selectedIds != null) applyTimeOrder()
    }

    private fun applyTimeOrder() {
        showingTimeOrder = true
        timeOrderReady = false
        orderedOffset = 0
        files = emptyList()
        requestedAtSize = -1
        layoutRevision++
        appendTimePage()
    }

    private fun appendTimePage() {
        val items = orderedMedia ?: return
        val end = (orderedOffset + FILES_PER_REQUEST).coerceAtMost(items.size)
        files = files + items.subList(orderedOffset, end)
        orderedOffset = end
        hasMore = end < items.size
        isComplete = !hasMore
    }

    private fun appendCandidates(limit: Int = FILES_PER_REQUEST) {
        fun candidate(file: FileStat) = FeedCandidate(
            file.id, file.parentId, workOf[file.id] ?: "id:${file.id}", file.clipContentKey(),
        )
        val byId = pool.values.associateBy { it.id }
        val selected = selectSpreadCandidates(
            pool = pool.values.filter { it.clipContentKey() !in emitted }.map(::candidate),
            queued = emptyList(),
            watched = files.takeLast(50).map(::candidate),
            counts = emptyMap(),
            limit = limit,
        ).mapNotNull { byId[it.id] }
        emitted += selected.map { it.clipContentKey() }
        files = files + selected
    }

    private fun rememberBatch(batch: VideoFolderBatch) {
        discoveredFolders += batch.folderId
        batch.failure?.let { error ->
            PikoLog.w(TAG, "Failed to list gallery folder ${logFolder(batch.folderId)} during discovery (retryable)", error)
            return
        }
        discoveredFolders += batch.files.filter { it.isFolder && folderAllowed(it.id) }.map { it.id }
        folderVideos[batch.folderId].orEmpty().forEach { workOf.remove(it.id) }
        folderVideos[batch.folderId] = batch.files.filter { it.isDiscoverableGalleryMedia(includeImages = true) && it.hasGalleryCover() }
        workOf.putAll(batch.workOf)
    }

    private fun rebuildCandidates() {
        val byContent = folderVideos.values.asSequence().flatten()
            .filter { it.isDiscoverableGalleryMedia(includeImages) && it.hasGalleryCover() }
            .distinctBy { it.id }.groupBy { it.clipContentKey() }
        val updated = linkedMapOf<String, FileStat>()
        for ((content, copies) in byContent) {
            updated[content] = copies.firstOrNull { it.id == pool[content]?.id }
                ?: copies.firstOrNull { !it.isVaulted } ?: copies.first()
        }
        pool.clear()
        pool.putAll(updated)
        files = files.mapNotNull { updated[it.clipContentKey()] }.distinctBy { it.clipContentKey() }
        emitted.clear()
        emitted += files.map { it.clipContentKey() }
    }

    private fun refreshFolders(ids: Collection<String>) {
        val traversal = discovery
        val selectedVideoIds = selectedIds.orEmpty()
        if (traversal == null && selectedVideoIds.isEmpty()) return
        if (showingTimeOrder || orderedMedia != null || timeSnapshotStale) {
            restart()
            return
        }
        pendingRefresh += if (traversal == null) ids else ids.filter(::folderAllowed)
        if (pendingRefresh.isEmpty()) return
        val resumeOpening = loading && files.isEmpty()
        val previousJob = scanJob
        previousJob?.cancel()
        val request = ++generation
        loading = true
        val wasComplete = isComplete
        scanJob = scope.launch {
            val previousSize = files.size
            try {
                previousJob?.join()
                if (traversal == null) {
                    // 初始分析可能被刷新取消，尚未分析的父目录也必须补齐。
                    val targets = selectedParentIds.filter { it in pendingRefresh || it !in folderVideos }
                    for (parentId in targets) {
                        val listing = driveRepo.listBrowsable(parentId, PikoFileSortOrder.NAME_ASC)
                        if (request != generation) return@launch
                        listing.onSuccess { latest ->
                            val media = latest.filter { item ->
                                (item.id in selectedVideoIds || VaultEntry.entryIdOf(item.id)?.let { it in selectedVaultEntryIds } == true) &&
                                    item.isDiscoverableGalleryMedia(includeImages = true) && item.hasGalleryCover()
                            }
                            val batch = analyzeVideoFolder(parentId, media)
                            if (request != generation) return@launch
                            folderVideos[parentId].orEmpty().forEach { workOf.remove(it.id) }
                            folderVideos[parentId] = media
                            workOf.putAll(batch.workOf)
                            failedFolders = failedFolders - parentId
                        }.logFailure(TAG, "Failed to refresh selected gallery parent folder ${logFolder(parentId)}")
                            .onFailure { failedFolders = failedFolders + (parentId to it) }
                    }
                    pendingRefresh.removeAll(targets.toSet())
                    rebuildCandidates()
                    appendCandidates(Int.MAX_VALUE)
                    hasMore = false
                    isComplete = failedFolders.isEmpty()
                    return@launch
                }
                traversal.rebind(driveRepo, account ?: throw CancellationException("Account changed"), includeImages = true)
                val batches = mutableListOf<VideoFolderBatch>()
                val targets = pendingRefresh.toList()
                // 先重列所有受影响层，再判断目录是否移出范围，避免同一子树在范围内移动时短暂消失。
                for (id in targets) {
                    if (!folderAllowed(id)) continue
                    batches += traversal.refreshFolder(id)
                }
                if (discovery !== traversal || request != generation) return@launch
                batches.forEach(::rememberBatch)
                pendingRefresh.removeAll(targets.toSet())
                folders = driveRepo.folderIndex.flow.value
                val rootId = root?.id
                val removed = traversal.folderIds.filterTo(hashSetOf()) { it != rootId && (pathTo(it) == null || !folderAllowed(it)) }
                traversal.forgetFolders(removed)
                removed.forEach(folderVideos::remove)
                discoveredFolders.removeAll(removed)
                rebuildCandidates()
                // 更新元数据不重新挑已显示项；删除后的缺口补在尾部。原本已列完时，新内容也留在尾部。
                appendCandidates(if (wasComplete || previousSize == 0) FILES_PER_REQUEST else (previousSize - files.size).coerceAtLeast(0))
                updateProgress(traversal)
                if (order != GalleryOrder.SPREAD && traversal.isComplete) prepareTimeOrder(request)
            } catch (error: CancellationException) {
                throw error
            } finally {
                if (discovery === traversal && request == generation) {
                    loading = false
                    requestedAtSize = -1
                    onVisibleFilesChanged(visibleIds)
                    if (resumeOpening && files.isEmpty() && hasMore) requestMore()
                }
            }
        }
    }

    private fun updateProgress(traversal: VideoDiscovery) {
        failedFolders = traversal.failedFolders
        hasMore = traversal.hasPending || pool.values.any { it.clipContentKey() !in emitted }
        isComplete = !hasMore && failedFolders.isEmpty()
    }

    private companion object {
        const val TAG = "GallerySession"
        const val FILES_PER_REQUEST = 48
        const val FOLDERS_PER_REQUEST = 16
        const val OPENING_FOLDERS = 6
        const val DISCOVERY_CONCURRENCY = 6
        const val LOAD_AHEAD_FILES = 24
    }
}


internal fun PikoDriveRepository.sortBySavedTime(
    items: Collection<FileStat>,
    sort: GalleryOrder,
): Pair<Map<String, Long>, List<FileStat>> {
    val originalTimes = originalCreatedAtMillisBatch(items.map { it.id })
    val times = items.mapNotNull { file ->
        val time = file.params["piko_original_created_at"]?.toLongOrNull()
            ?: originalTimes[file.id] ?: treeEpochMillis(file.createdTime)
        time?.let { file.id to it }
    }.toMap()
    val sorted = items.sortedWith(
        compareBy<FileStat> { times[it.id] == null }.thenComparator { left, right ->
            val a = times[left.id] ?: 0L
            val b = times[right.id] ?: 0L
            if (sort == GalleryOrder.NEWEST) b.compareTo(a) else a.compareTo(b)
        }.thenBy(FileStat::id),
    )
    return times to sorted
}
