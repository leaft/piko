package dev.piko.shared.state

import dev.piko.shared.data.DesktopPikoTreeDatabaseFactory
import dev.piko.shared.data.DriveFolderScope
import dev.piko.shared.data.GalleryOrder
import dev.piko.shared.data.PikoClientProvider
import dev.piko.shared.data.PikoDriveRepository
import dev.piko.shared.data.PikoPathBreadcrumb
import dev.piko.shared.smoke.FakePikPakServer
import dev.piko.shared.smoke.awaitUntil
import dev.piko.shared.smoke.smoke
import io.github.nihildigit.pikpak.InMemorySessionStore
import io.github.nihildigit.pikpak.PikPakClient
import io.github.nihildigit.pikpak.PikPakException
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.plugin
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GallerySessionTest {
    @Test fun emptyAlbumReceivesFirstUploadAndKeepsItAcrossFailureAndRetry() = smoke { scope ->
        val dir = createTempDirectory("gallery-retry").toFile()
        val server = FakePikPakServer()
        val fail = AtomicBoolean(false)
        val http = server.httpClient()
        http.plugin(HttpSend).intercept { request ->
            if (fail.get() && request.url.parameters["with_audit"] == "true") {
                throw PikPakException(7, "permission_denied", httpStatus = 403)
            }
            execute(request)
        }
        val client = PikPakClient("smoke@piko.dev", "pw", sessionStore = InMemorySessionStore(), httpClient = http)
        val repo = PikoDriveRepository(server.provider(client), treeDatabaseFactory = DesktopPikoTreeDatabaseFactory(dir))
        val session = GallerySession(repo, scope)
        try {
            repo.warmDriveTree().getOrThrow()
            session.updateBrowseOptions(DriveFolderScope(), GalleryOrder.NEWEST)
            session.open(listOf(PikoDriveRepository.ROOT_BREADCRUMB))
            awaitUntil("empty timeline ready") { !session.loading && session.showingTimeOrder }
            assertTrue(session.files.isEmpty())
            val photo = server.addFile("first.jpg", hash = "first")
            session.requestCloudRefresh()
            awaitUntil("first photo") { !session.loading && !session.syncing && session.files.singleOrNull()?.id == photo.id }
            fail.set(true)
            session.requestCloudRefresh()
            awaitUntil("failure notice") { session.syncCompletion?.outcome == PikoDriveRepository.TreeSyncOutcome.FAILED }
            assertEquals(photo.id, session.files.single().id)
            val failure = requireNotNull(session.syncCompletion)
            fail.set(false)
            session.requestCloudRefresh()
            awaitUntil("retry with no remote changes") {
                session.syncCompletion?.outcome == PikoDriveRepository.TreeSyncOutcome.COMPLETE && !session.loading
            }
            session.dismissSyncNotice(failure)
            assertTrue(session.syncCompletion != null)
            session.dismissSyncNotice(requireNotNull(session.syncCompletion))
            assertNull(session.syncCompletion)
        } finally {
            session.dispose()
            repo.enterAccount(null)
            http.close()
            dir.deleteRecursively()
        }
    }

    @Test fun cloudRefreshAndAutomaticDeltaUpdateAnOpenNestedAlbum() = smoke { scope ->
        val dir = createTempDirectory("gallery-cloud").toFile()
        val server = FakePikPakServer()
        val album = server.addFolder("album")
        val nested = server.addFolder("nested", album.id)
        val hidden = server.addFolder("hidden", album.id)
        fun upload(name: String, time: Long, parent: String = nested.id) =
            server.addFile("$name.jpg", parent, hash = name).apply {
                createdTime = java.time.Instant.ofEpochMilli(1_800_000_000_000L + time).toString()
            }
        val original = upload("first", 1000L)
        val repo = PikoDriveRepository(server.provider(), treeDatabaseFactory = DesktopPikoTreeDatabaseFactory(dir))
        val session = GallerySession(repo, scope)
        try {
            repo.warmDriveTree().getOrThrow()
            session.updateBrowseOptions(DriveFolderScope(excludedIds = setOf(hidden.id)), GalleryOrder.NEWEST)
            session.open(listOf(PikoDriveRepository.ROOT_BREADCRUMB, PikoPathBreadcrumb(album.id, "album")))
            awaitUntil("indexed") { !session.loading && session.showingTimeOrder }
            assertEquals(listOf(original.id), session.files.map { it.id })
            assertNull(session.syncCompletion)
            val revision = session.layoutRevision
            val added = upload("second", 2000L)
            upload("hidden", 3000L, hidden.id)
            session.requestCloudRefresh()
            session.requestCloudRefresh()
            awaitUntil("manual refresh") {
                !session.syncing && !session.loading && session.syncCompletion != null && session.files.firstOrNull()?.id == added.id
            }
            assertEquals(PikoDriveRepository.TreeSyncOutcome.COMPLETE, session.syncCompletion?.outcome)
            assertEquals(listOf(added.id, original.id), session.files.map { it.id })
            val first = session.syncCompletion
            val third = upload("third", 4000L)
            repo.probeRemoteChanges(force = true).getOrThrow()
            awaitUntil("repository sync without a second pull") {
                !session.loading && session.syncCompletion != null && session.syncCompletion !== first &&
                    session.files.firstOrNull()?.id == third.id
            }
            assertEquals(revision, session.layoutRevision)
            session.close()
            assertFalse(session.syncing)
            assertNull(session.syncCompletion)
        } finally {
            session.dispose()
            repo.enterAccount(null)
            dir.deleteRecursively()
        }
    }

    @Test fun viewportDemandReceivedDuringLoadingIsRecheckedAfterThePageArrives() = smoke { scope ->
        val server = FakePikPakServer()
        val videos = (1..62).map { server.addVideo("video-$it.mkv") }
        val session = GallerySession(PikoDriveRepository(server.provider()), scope)
        session.open(listOf(PikoDriveRepository.ROOT_BREADCRUMB))
        session.onVisibleFilesChanged(videos.map { it.id }.toSet())
        awaitUntil("加载中收到的视口需求继续补齐") { !session.loading && session.isComplete }
        assertEquals(62, session.files.size)
        session.dispose()
    }

    @Test fun pagesAppendOnceAndContentCopiesAreDeduplicated() = smoke { scope ->
        val server = FakePikPakServer()
        repeat(120) { server.addVideo("video-$it.mkv", durationSeconds = 5.0) }
        server.addFile("first-copy.mkv", hash = "same")
        server.addFile("second-copy.mkv", hash = "SAME")
        val repo = PikoDriveRepository(server.provider())
        val session = GallerySession(repo, scope)
        session.open(listOf(PikoDriveRepository.ROOT_BREADCRUMB))
        awaitUntil("画廊第一页") { !session.loading }
        assertEquals(48, session.files.size)
        assertTrue(session.hasMore)
        val firstPage = session.files.toList()
        val listCalls = server.count("GET /drive/v1/files")
        session.requestMore()
        awaitUntil("画廊第二页") { !session.loading }
        assertEquals(96, session.files.size)
        assertEquals(firstPage, session.files.take(firstPage.size))
        session.requestMore()
        awaitUntil("画廊全部候选") { !session.loading }
        assertEquals(121, session.files.size)
        assertEquals(121, session.files.map { it.clipContentKey() }.distinct().size)
        assertTrue(session.isComplete)
        assertFalse(session.hasMore)
        assertEquals(listCalls, server.count("GET /drive/v1/files"), "已有候选无需再次列目录")
        session.dispose()
    }

    @Test fun aSparseTreeStopsAtTheRequestBudgetAndCanContinueExplicitly() = smoke { scope ->
        val server = FakePikPakServer()
        var parent = ""
        repeat(20) { parent = server.addFolder("folder-$it", parent).id }
        val last = server.addVideo("last.mkv", parent)
        val repo = PikoDriveRepository(server.provider())
        val session = GallerySession(repo, scope)
        session.open(listOf(PikoDriveRepository.ROOT_BREADCRUMB))
        awaitUntil("目录预算后停止") { !session.loading }
        assertTrue(session.files.isEmpty())
        assertTrue(session.hasMore)
        assertFalse(session.isComplete)
        val listed = server.count("GET /drive/v1/files")
        delay(100)
        assertEquals(listed, server.count("GET /drive/v1/files"))
        session.requestMore()
        awaitUntil("继续查到深层视频") { !session.loading }
        assertEquals(last.id, session.files.single().id)
        assertTrue(session.isComplete)
        assertEquals("folder-19", session.folderName(parent))
        assertEquals(21, session.pathTo(parent)?.size)
        session.dispose()
    }

    @Test fun changingRootDuringARequestOnlyPublishesTheNewRoot() = smoke { scope ->
        val server = FakePikPakServer()
        val old = server.addFolder("old")
        val fresh = server.addFolder("fresh")
        val freshVideo = server.addVideo("fresh.mkv", fresh.id)
        server.addVideo("old.mkv", old.id)
        server.apiDelayMs = 100
        val session = GallerySession(PikoDriveRepository(server.provider()), scope)
        session.open(listOf(PikoDriveRepository.ROOT_BREADCRUMB, PikoPathBreadcrumb(old.id, old.name)))
        delay(20)
        session.open(listOf(PikoDriveRepository.ROOT_BREADCRUMB, PikoPathBreadcrumb(fresh.id, fresh.name)))
        awaitUntil("仅显示新目录") { !session.loading && session.files.isNotEmpty() }
        assertEquals(listOf(freshVideo.id), session.files.map { it.id })
        assertEquals(fresh.id, session.root?.id)
        session.dispose()
    }

    @Test fun logoutClosesTheGalleryAndLateResultsCannotReopenIt() = smoke { scope ->
        val server = FakePikPakServer()
        server.addVideo("one.mkv")
        server.apiDelayMs = 100
        val provider = object : PikoClientProvider {
            override val currentClient = MutableStateFlow<PikPakClient?>(server.client())
        }
        val session = GallerySession(PikoDriveRepository(provider), scope)
        session.open(listOf(PikoDriveRepository.ROOT_BREADCRUMB))
        delay(20)
        provider.currentClient.value = null
        awaitUntil("退出账号清理画廊") { session.root == null }
        delay(150)
        assertNull(session.root)
        assertTrue(session.files.isEmpty())
        assertFalse(session.loading)
        session.dispose()
    }

    @Test fun releasingTheOwnerStopsBeforeTheNextFolderRequest() = smoke { scope ->
        val server = FakePikPakServer()
        var parent = ""
        repeat(20) { parent = server.addFolder("folder-$it", parent).id }
        server.apiDelayMs = 100
        val owner = SupervisorJob(scope.coroutineContext[Job])
        val ownerScope = CoroutineScope(scope.coroutineContext + owner)
        val session = GallerySession(PikoDriveRepository(server.provider()), ownerScope)
        session.open(listOf(PikoDriveRepository.ROOT_BREADCRUMB))
        awaitUntil("owner释放前目录请求已发出") { server.count("GET /drive/v1/files") > 0 }
        owner.cancelAndJoin()
        val listed = server.count("GET /drive/v1/files")
        delay(150)
        assertEquals(listed, server.count("GET /drive/v1/files"))
        assertEquals(1, listed, "共享目录请求可以完成，但已释放的画廊不能继续下一层")
        session.dispose()
    }

    @Test fun renamedAndTrashedVideosRefreshThroughTheRepositoryChangeStream() = smoke { scope ->
        val server = FakePikPakServer()
        val video = server.addVideo("before.mkv")
        val repo = PikoDriveRepository(server.provider())
        val session = GallerySession(repo, scope)
        session.open(listOf(PikoDriveRepository.ROOT_BREADCRUMB))
        awaitUntil("初始视频") { !session.loading && session.files.size == 1 }
        repo.rename(video.id, "after.mkv").getOrThrow()
        awaitUntil("画廊反映改名") { !session.loading && session.files.singleOrNull()?.name == "after.mkv" }
        repo.trash(listOf(video.id)).getOrThrow()
        awaitUntil("画廊移除回收站条目") { !session.loading && session.files.isEmpty() && session.isComplete }
        session.dispose()
    }

    @Test fun starringAndRenamingAfterLoadingMultiplePagesPreserveAllDisplayedPositions() = smoke { scope ->
        val server = FakePikPakServer()
        repeat(123) { server.addVideo("video-$it.mkv") }
        val repo = PikoDriveRepository(server.provider())
        val session = GallerySession(repo, scope)
        session.open(listOf(PikoDriveRepository.ROOT_BREADCRUMB))
        awaitUntil("图库首批") { !session.loading }
        while (session.hasMore) {
            session.requestMore()
            awaitUntil("追加后续页") { !session.loading }
        }
        val order = session.files.map { it.id }
        assertEquals(123, order.size)
        val target = session.files[110]
        repo.setStarred(listOf(target.id), true).getOrThrow()
        awaitUntil("加星只更新元数据") { !session.loading && session.files.firstOrNull { it.id == target.id }?.isStarred == true }
        assertEquals(order, session.files.map { it.id })
        repo.rename(target.id, "renamed.mkv").getOrThrow()
        awaitUntil("改名只更新元数据") { !session.loading && session.files.firstOrNull { it.id == target.id }?.name == "renamed.mkv" }
        assertEquals(order, session.files.map { it.id })
        assertTrue(session.isComplete)
        session.dispose()
    }

    @Test fun movingASubtreeOutRemovesDescendantsAndMovingItBackCanDiscoverThemAgain() = smoke { scope ->
        val server = FakePikPakServer()
        val root = server.addFolder("gallery")
        val child = server.addFolder("child", root.id)
        val grandchild = server.addFolder("grandchild", child.id)
        val outside = server.addFolder("outside")
        val one = server.addVideo("one.mkv", child.id)
        val two = server.addVideo("two.mkv", grandchild.id)
        val repo = PikoDriveRepository(server.provider())
        val session = GallerySession(repo, scope)
        session.open(listOf(PikoDriveRepository.ROOT_BREADCRUMB, PikoPathBreadcrumb(root.id, root.name)))
        awaitUntil("发现完整子树") { !session.loading && session.files.size == 2 }
        repo.move(listOf(child.id), outside.id).getOrThrow()
        awaitUntil("移出范围的子树不再显示") { !session.loading && session.files.isEmpty() && session.isComplete }
        repo.move(listOf(child.id), root.id).getOrThrow()
        awaitUntil("移回的子树重新进入待探索队列") { !session.loading && session.hasMore }
        session.requestMore()
        awaitUntil("重新发现移回子树") { !session.loading && session.files.size == 2 }
        assertEquals(setOf(one.id, two.id), session.files.map { it.id }.toSet())
        assertTrue(session.isComplete)
        session.dispose()
    }

    @Test fun replacingTheClientForTheSameAccountRefreshesWithoutLosingTheGallery() = smoke { scope ->
        val server = FakePikPakServer()
        val video = server.addVideo("before.mkv")
        val provider = object : PikoClientProvider {
            override val currentClient = MutableStateFlow<PikPakClient?>(server.client())
        }
        val session = GallerySession(PikoDriveRepository(provider), scope)
        session.open(listOf(PikoDriveRepository.ROOT_BREADCRUMB))
        awaitUntil("初始账号视频") { !session.loading && session.files.size == 1 }
        video.name = "after.mkv"
        provider.currentClient.value = server.client()
        awaitUntil("同账号新client重列元数据") { !session.loading && session.files.singleOrNull()?.name == "after.mkv" }
        assertEquals(video.id, session.files.single().id)
        assertTrue(session.isComplete)
        session.dispose()
    }

    @Test fun refreshingDuringTheFirstListingResumesTheOriginalDiscoveryDemand() = smoke { scope ->
        val server = FakePikPakServer()
        val child = server.addFolder("child")
        val video = server.addVideo("one.mkv", child.id)
        server.apiDelayMs = 100
        val provider = object : PikoClientProvider {
            override val currentClient = MutableStateFlow<PikPakClient?>(server.client())
        }
        val session = GallerySession(PikoDriveRepository(provider), scope)
        session.open(listOf(PikoDriveRepository.ROOT_BREADCRUMB))
        awaitUntil("首载请求在途") { server.count("GET /drive/v1/files") > 0 }
        provider.currentClient.value = server.client()
        awaitUntil("刷新后恢复首载子树发现") { !session.loading && session.files.singleOrNull()?.id == video.id }
        assertTrue(session.isComplete)
        session.dispose()
    }

    @Test fun settingsListReadsOnlyOnePageOfImmediateFolders() = smoke { _ ->
        val server = FakePikPakServer()
        server.addFolder(".piko")
        val wanted = (1..104).map { server.addFolder("Folder $it").id }.toSet()
        server.addFolder("nested", wanted.first())
        repeat(120) { server.addFile("photo-$it.jpg") }
        val repository = PikoDriveRepository(server.provider())
        val account = requireNotNull(repository.currentAccount)
        val (first, token) = repository.listFolderPage(account, "", "").getOrThrow()
        assertEquals(99, first.size)
        assertTrue(token.isNotEmpty())
        assertEquals(1, server.count("GET /drive/v1/files"))
        val (second, next) = repository.listFolderPage(account, "", token).getOrThrow()
        assertEquals("", next)
        assertEquals(wanted, (first + second).map { it.id }.toSet())
        assertEquals(2, server.count("GET /drive/v1/files"))
    }

    @Test fun timeOrderIncludesDeepMediaAndSkipsExcludedBranches() = smoke { scope ->
        val server = FakePikPakServer()
        val excluded = server.addFolder("excluded")
        val included = server.addFolder("included")
        val nested = server.addFolder("nested", included.id)
        val older = server.addFile("older.jpg", hash = "A", params = mapOf("piko_original_created_at" to "100"))
        val newer = server.addFile("newer.jpg", nested.id, hash = "B", params = mapOf("piko_original_created_at" to "200"))
        server.addFile("hidden.jpg", excluded.id, hash = "C", params = mapOf("piko_original_created_at" to "300"))
        val session = GallerySession(PikoDriveRepository(server.provider()), scope)
        val range = dev.piko.shared.data.DriveFolderScope(setOf(excluded.id), cloudOnly = true)
        session.updateBrowseOptions(range, dev.piko.shared.data.GalleryOrder.NEWEST)
        session.open(listOf(PikoDriveRepository.ROOT_BREADCRUMB))
        awaitUntil("日期顺序加载完成") { !session.loading && session.showingTimeOrder }
        assertEquals(listOf(newer.id, older.id), session.files.map { it.id })
        assertEquals(3, server.count("GET /drive/v1/files"))
        session.dispose()
    }

    @Test fun timelineReopensFromSqliteAndReusesFoldersAcrossScopes() = smoke { scope ->
        val dir = createTempDirectory("gallery-timeline").toFile()
        val factory = DesktopPikoTreeDatabaseFactory(dir)
        val server = FakePikPakServer()
        val included = server.addFolder("included")
        val nested = server.addFolder("nested", included.id)
        val excluded = server.addFolder("excluded")
        val hidden = server.addVideo("hidden.mkv", excluded.id)
        val photos = (1..105).map { index ->
            server.addFile("photo-$index.jpg", nested.id, hash = "photo-$index",
                params = mapOf("piko_original_created_at" to (index * 86_400_000L).toString()))
        }
        val path = listOf(PikoDriveRepository.ROOT_BREADCRUMB)
        val range = DriveFolderScope(excludedIds = setOf(excluded.id))
        suspend fun useRepository(client: PikPakClient = server.client(), block: suspend (GallerySession) -> Unit) {
            val provider = object : PikoClientProvider {
                override val currentClient = MutableStateFlow<PikPakClient?>(client)
            }
            val repo = PikoDriveRepository(provider, treeDatabaseFactory = factory)
            val index = repo.driveTreeIndex
            val session = GallerySession(repo, scope)
            try {
                block(session)
            } finally {
                session.dispose()
                provider.currentClient.value = null
                awaitUntil("前一账号数据库关闭") { index.isClosed }
            }
        }
        suspend fun readRemaining(session: GallerySession) {
            while (session.hasMore) {
                session.requestMore()
                awaitUntil("本地时间索引继续翻页") { !session.loading }
                assertTrue(session.failedFolders.isEmpty(), session.failedFolders.values.toString())
            }
        }

        try {
            useRepository { session ->
                session.updateBrowseOptions(range, GalleryOrder.NEWEST)
                session.open(path)
                awaitUntil("未滚动也自动建好整个范围") { !session.loading && session.showingTimeOrder }
                assertEquals(48, session.files.size)
                assertEquals(3, server.count("GET /drive/v1/files"))
            }
            useRepository { session ->
                session.updateBrowseOptions(range, GalleryOrder.NEWEST)
                session.open(path)
                assertFalse(session.timeOrderPending, "读取已保存的首屏时不应进入时间索引准备状态")
                awaitUntil("重开即读 SQLite 首批") { !session.loading && session.showingTimeOrder }
                readRemaining(session)
                assertEquals(photos.asReversed().map { it.id }, session.files.map { it.id })
                assertEquals(105, session.mediaDays.values.toSet().size)
                assertEquals(3, server.count("GET /drive/v1/files"))

                session.updateBrowseOptions(DriveFolderScope(), GalleryOrder.OLDEST)
                awaitUntil("全部文件夹建立排序") { !session.loading && session.showingTimeOrder }
                readRemaining(session)
                assertEquals(photos.map { it.id }, session.files.map { it.id }.filter { it != hidden.id })
                assertTrue(session.files.any { it.id == hidden.id })
                assertEquals(4, server.count("GET /drive/v1/files"), "只补扫先前排除的分支")

                session.updateBrowseOptions(range, GalleryOrder.OLDEST)
                awaitUntil("切回原范围") { !session.loading && session.showingTimeOrder }
                readRemaining(session)
                assertEquals(photos.map { it.id }, session.files.map { it.id })
                assertEquals(4, server.count("GET /drive/v1/files"))
            }
            val otherServer = FakePikPakServer()
            val otherPhoto = otherServer.addFile("other-account.jpg", hash = "other")
            useRepository(otherServer.client(account = "gallery-other@piko.dev")) { session ->
                session.updateBrowseOptions(range, GalleryOrder.NEWEST)
                session.open(path)
                awaitUntil("另一账号独立建立索引") { !session.loading && session.showingTimeOrder }
                assertEquals(listOf(otherPhoto.name), session.files.map { it.name })
                assertEquals(1, otherServer.count("GET /drive/v1/files"))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun trashUpdatesTheTimelineAndPromotesACopyWithoutResettingTheView() = smoke { scope ->
        val dir = createTempDirectory("gallery-trash").toFile()
        val server = FakePikPakServer()
        val child = server.addFolder("child")
        val original = server.addFile("original.jpg", hash = "same", params = mapOf("piko_original_created_at" to "9504000000"))
        val copy = server.addFile("copy.jpg", child.id, hash = "same", params = mapOf("piko_original_created_at" to "9504000000"))
        val others = (1..105).map { index ->
            server.addFile("photo-$index.jpg", child.id, hash = "photo-$index",
                params = mapOf("piko_original_created_at" to (index * 86_400_000L).toString()))
        }
        val provider = object : PikoClientProvider {
            override val currentClient = MutableStateFlow<PikPakClient?>(server.client())
        }
        val repo = PikoDriveRepository(provider, treeDatabaseFactory = DesktopPikoTreeDatabaseFactory(dir))
        val index = repo.driveTreeIndex
        val session = GallerySession(repo, scope)
        val writes = FileWriteSession(repo, scope)
        try {
            session.updateBrowseOptions(DriveFolderScope(), GalleryOrder.NEWEST)
            session.open(listOf(PikoDriveRepository.ROOT_BREADCRUMB))
            awaitUntil("持久时间线首批") { !session.loading && session.showingTimeOrder }
            assertEquals(original.id, session.files.first().id)
            session.requestMore()
            awaitUntil("已加载两页") { !session.loading && session.files.size == 96 }
            session.markScrolled()
            val layout = session.layoutRevision
            val before = session.files.map { it.id }
            val requests = server.count("GET /drive/v1/files")
            val removal = requireNotNull(writes.submit(FileWriteCommand.Trash(listOf(original.id))))
            writes.awaitResult(removal)
            awaitUntil("回收站确认后提升剩余副本") { !session.loading && session.files.firstOrNull()?.id == copy.id }
            assertEquals(layout, session.layoutRevision)
            assertEquals(before.drop(1), session.files.map { it.id }.drop(1))
            assertEquals(requests, server.count("GET /drive/v1/files"))
            session.requestMore()
            awaitUntil("删除后仍能读到最后一页") { !session.loading && session.isComplete }
            assertEquals(listOf(copy.id) + others.asReversed().map { it.id }, session.files.map { it.id })
        } finally {
            session.dispose()
            provider.currentClient.value = null
            awaitUntil("测试数据库关闭") { index.isClosed }
            dir.deleteRecursively()
        }
    }

    @Test fun selectedVideosRemainFixedWithoutTraversingFolders() = smoke { scope ->
        val server = FakePikPakServer()
        val chosen = server.addVideo("chosen.mkv")
        server.addVideo("outside.mkv")
        val nested = server.addFolder("nested")
        server.addVideo("nested.mkv", nested.id)
        val repo = PikoDriveRepository(server.provider())
        val listed = repo.listBrowsable("", dev.piko.shared.data.PikoFileSortOrder.TIME_DESC).getOrThrow()
        val before = server.count("GET /drive/v1/files")
        val session = GallerySession(repo, scope)
        session.open(listOf(PikoDriveRepository.ROOT_BREADCRUMB), listed.filter { it.id == chosen.id || it.id == nested.id })
        awaitUntil("所选视频画廊加载完成") { !session.loading && session.isComplete }
        assertFalse(session.canSync)
        session.requestCloudRefresh()
        assertEquals(listOf(chosen.id), session.files.map { it.id })
        assertEquals(1, session.selectedVideoCount)
        assertEquals("已选 1 个视频", session.scopeLabel)
        assertEquals(before, server.count("GET /drive/v1/files"))
        session.dispose()
    }
}
