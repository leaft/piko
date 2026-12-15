package dev.piko.ui.screens.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.piko.shared.data.PikoDriveRepository
import dev.piko.shared.data.PikoPathBreadcrumb
import dev.piko.shared.i18n.tr
import dev.piko.shared.notice.PikoErrorMapper
import dev.piko.shared.presentation.localizedName
import dev.piko.ui.LocalPikoServices
import dev.piko.ui.components.CompactProgressIndicator
import dev.piko.ui.components.FileItemSelection
import dev.piko.ui.components.FileItemSelectionControl
import dev.piko.ui.components.IslandHeaderSpace
import dev.piko.ui.components.IslandPage
import dev.piko.ui.components.TooltipIconButton
import dev.piko.ui.components.IslandTitle
import dev.piko.ui.components.PikoScaffold
import dev.piko.ui.components.PikoTopBar
import dev.piko.ui.components.WorkspaceTreeRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

internal fun driveFolderSettingsTitle() =
    tr("显示的网盘文件夹", "Visible drive folders", "表示するドライブフォルダー", "표시할 드라이브 폴더", "顯示的雲端硬碟資料夾")

internal fun launchGalleryTitle() =
    tr("启动时打开相册模式", "Open gallery on startup", "起動時にギャラリーを開く", "시작할 때 갤러리 열기", "啟動時開啟相簿模式")

private data class FolderLevel(
    val children: List<PikoPathBreadcrumb> = emptyList(),
    val token: String? = "",
    val expanded: Boolean = false,
    val loading: Boolean = false,
    val error: String? = null,
    val revision: Int = 0,
)

private sealed interface FolderRow {
    val key: String
    val depth: Int

    data class Node(val folder: PikoPathBreadcrumb, val ancestors: List<String>, override val depth: Int) : FolderRow {
        override val key get() = "folder:" + folder.id
    }

    data class Tail(val id: String, val level: FolderLevel, override val depth: Int) : FolderRow {
        override val key get() = "tail:" + id + ":" + level.revision
    }
}

private class FolderSettingsTree(private val repository: PikoDriveRepository, private val account: String, private val scope: CoroutineScope) {
    private val levels = mutableStateMapOf("" to FolderLevel(expanded = true))
    fun level(id: String): FolderLevel = levels[id] ?: FolderLevel()

    fun toggle(id: String) {
        val current = level(id)
        levels[id] = current.copy(expanded = !current.expanded)
        if (!current.expanded && current.token == "" && current.error == null) next(id)
    }

    fun next(id: String, retry: Boolean = false) {
        val current = level(id)
        val token = current.token ?: return
        if (!current.expanded || current.loading || current.error != null && !retry) return
        val revision = current.revision + 1
        levels[id] = current.copy(loading = true, error = null, revision = revision)
        scope.launch {
            try {
                val (children, nextToken) = repository.listFolderPage(account, id, token).getOrThrow()
                if (repository.currentAccount != account || level(id).revision != revision) return@launch
                levels[id] = level(id).copy(
                    children = (current.children + children).distinctBy(PikoPathBreadcrumb::id),
                    token = nextToken.takeIf { it.isNotEmpty() && it != token },
                    loading = false,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (repository.currentAccount == account && level(id).revision == revision) {
                    levels[id] = level(id).copy(loading = false, error = PikoErrorMapper.message(error))
                }
            }
        }
    }

    fun invalidate(affected: Set<String>?) {
        levels.keys.toList().filter { affected == null || it in affected }.forEach { id ->
            val old = level(id)
            levels[id] = FolderLevel(expanded = old.expanded, revision = old.revision + 1)
            if (old.expanded) next(id)
        }
    }

    fun rows(): List<FolderRow> = buildList {
        fun append(folder: PikoPathBreadcrumb, ancestors: List<String>) {
            val id = folder.id
            val level = level(id)
            add(FolderRow.Node(folder, ancestors, ancestors.size))
            if (!level.expanded) return
            val path = ancestors + id
            level.children.filterNot { it.id in path }.forEach { append(it, path) }
            if (level.token != null || level.error != null) add(FolderRow.Tail(id, level, path.size))
        }
        append(PikoDriveRepository.ROOT_BREADCRUMB, emptyList())
    }
}

@Composable
fun DriveFolderSettingsScreen(account: String, onBack: () -> Unit) {
    val services = LocalPikoServices.current
    val scope = rememberCoroutineScope()
    val repository = services.driveRepository
    val preferences = services.preferences
    val source = remember(preferences, account) { preferences.driveGalleryPreferencesFor(account) }
    val persisted by source.collectAsStateWithLifecycle(initialValue = null)
    val tree = remember(repository, account) { FolderSettingsTree(repository, account, scope) }
    val scroll = rememberLazyListState()
    val snackbar = remember { SnackbarHostState() }
    var draft by remember(account) { mutableStateOf<Map<String, List<String>>?>(null) }
    var saving by remember(account) { mutableStateOf(false) }
    val rows by remember(tree) { androidx.compose.runtime.derivedStateOf { tree.rows() } }

    LaunchedEffect(persisted) {
        if (draft == null) draft = persisted?.excludedFolders
    }
    LaunchedEffect(tree) {
        tree.next("")
        repository.folderChanges.collect { tree.invalidate(it.folders) }
    }
    LaunchedEffect(tree, scroll) {
        snapshotFlow {
            val visibleKeys = scroll.layoutInfo.visibleItemsInfo.mapTo(HashSet()) { it.key }
            rows.filterIsInstance<FolderRow.Tail>()
                .filter { it.key in visibleKeys && !it.level.loading && it.level.error == null }
        }.collect { tails -> tails.forEach { tree.next(it.id) } }
    }
    val title = driveFolderSettingsTitle()
    val saveLabel = tr("保存", "Save", "保存", "저장", "儲存")
    val save: () -> Unit = save@{
        val value = draft ?: return@save
        if (saving) return@save
        saving = true
        scope.launch {
            try {
                preferences.updateDriveGalleryPreferencesFor(account) { it.copy(excludedFolders = value) }
                onBack()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                snackbar.showSnackbar(PikoErrorMapper.message(error))
            } finally {
                saving = false
            }
        }
    }
    PikoScaffold(
        topBar = {
            PikoTopBar(title = title, onBackClick = onBack, persistentActions = {
                SettingsRowButton(saveLabel, save, enabled = draft != null && !saving)
            })
        },
        island = IslandPage(header = {
            TooltipIconButton(
                Icons.AutoMirrored.Outlined.ArrowBack,
                tr("返回", "Back", "戻る", "뒤로", "返回"),
                onBack,
            )
            IslandTitle(title)
            IslandHeaderSpace()
            SettingsRowButton(saveLabel, save, enabled = draft != null && !saving)
        }),
        snackbarHost = { SnackbarHost(snackbar) },
    ) { insets ->
        LazyColumn(state = scroll, modifier = Modifier.fillMaxSize().padding(insets)) {
            items(rows, key = FolderRow::key) { row ->
                when (row) {
                    is FolderRow.Node -> {
                        val excluded = draft.orEmpty()
                        val id = row.folder.id
                        val inherited = row.ancestors.any { it in excluded }
                        val selected = when {
                            inherited || id in excluded -> ToggleableState.Off
                            excluded.any { (child, savedPath) ->
                                id in (repository.knownLocalPath(child)?.dropLast(1)?.map { it.id } ?: savedPath)
                            } -> ToggleableState.Indeterminate
                            else -> ToggleableState.On
                        }
                        val enabled = draft != null && !inherited && !saving
                        val toggle = {
                            if (enabled) draft = if (id in excluded) excluded - id else excluded + (id to row.ancestors)
                        }
                        val level = tree.level(id)
                        WorkspaceTreeRow(
                            name = row.folder.localizedName,
                            depth = row.depth.coerceAtMost(9),
                            icon = Icons.Outlined.Folder,
                            expanded = level.expanded.takeUnless { level.token == null && level.children.isEmpty() },
                            onExpand = { tree.toggle(id) },
                            onOpen = toggle,
                            leading = { FileItemSelectionControl(FileItemSelection(selected, toggle, enabled)) },
                        )
                    }
                    is FolderRow.Tail -> Box(Modifier.padding(start = 16.dp + 16.dp * row.depth.coerceAtMost(9), top = 8.dp, bottom = 8.dp)) {
                        val error = row.level.error
                        if (error != null) {
                            Column {
                                Text(error)
                                TextButton(onClick = { tree.next(row.id, retry = true) }) {
                                    Text(tr("重试", "Retry", "再試行", "다시 시도", "重試"))
                                }
                            }
                        } else {
                            CompactProgressIndicator(size = 18.dp)
                        }
                    }
                }
            }
        }
    }
}
