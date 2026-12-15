package dev.piko.shared.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone
import kotlin.time.TimeSource

/** Account-bound reader. Covered folders survive aborted builds and are also reusable by other views. */
internal class GalleryTimelineReader(
    private val store: GalleryTimelineStore,
    private val record: suspend (String) -> Unit,
) {
    fun needsUpdate(view: GalleryTimelineStore.View, zone: TimeZone): Boolean = store.needsUpdate(view, zone)

    fun page(
        view: GalleryTimelineStore.View,
        order: GalleryOrder,
        limit: Int,
        after: GalleryTimelineStore.Cursor? = null,
        through: GalleryTimelineStore.Cursor? = null,
        unchanged: Long? = null,
    ): GalleryTimelineStore.Page? = store.page(view, order, limit, after, through, unchanged)

    suspend fun prepare(
        view: GalleryTimelineStore.View,
        zone: TimeZone,
        report: ((String) -> Unit)? = null,
    ): Map<String, Throwable> {
        val start = TimeSource.Monotonic.markNow()
        return store.build.withLock {
            val waitMs = start.elapsedNow().inWholeMilliseconds
            val update = store.needsUpdate(view, zone)
            report?.invoke("prepare lockMs=$waitMs update=$update")
            if (!update) return@withLock emptyMap()
            var lastProgress = 0L
            repeat(3) {
                val covered = linkedMapOf<String, Long>()
                var refreshed = 0
                val pending = ArrayDeque(listOf(view.root))
                val visited = hashSetOf(view.root)
                val failures = linkedMapOf<String, Throwable>()
                while (pending.isNotEmpty()) {
                    currentCoroutineContext().ensureActive()
                    val folders = List(minOf(pending.size, 6)) { pending.removeFirst() }
                    val snapshots = coroutineScope {
                        folders.map { id ->
                            async {
                                var reads = 0
                                val result = ensureFolder(id) { reads++ }
                                Triple(id, result, reads)
                            }
                        }.awaitAll()
                    }
                    for ((id, result, reads) in snapshots) {
                        refreshed += reads
                        val folder = result.getOrElse {
                            failures[id] = it
                            continue
                        }
                        covered[id] = folder.version
                        folder.children.filter { view.range.allowsChild(it) && visited.add(it) }.forEach(pending::addLast)
                    }
                    val elapsed = start.elapsedNow().inWholeMilliseconds
                    if (report != null && (pending.isEmpty() || elapsed - lastProgress >= 2000)) {
                        lastProgress = elapsed
                        report("index folders=${covered.size} listingReads=$refreshed failures=${failures.size}")
                    }
                }
                if (failures.isNotEmpty()) return@withLock failures
                val publishing = TimeSource.Monotonic.markNow()
                val committed = store.publish(view, covered, zone)
                report?.invoke("publish committed=$committed publishMs=${publishing.elapsedNow().inWholeMilliseconds}")
                if (committed) return@withLock emptyMap()
            }
            mapOf(view.root to IllegalStateException("Gallery folders changed during indexing"))
        }
    }

    private suspend fun ensureFolder(id: String, onRead: () -> Unit): Result<GalleryTimelineStore.Folder> {
        repeat(3) {
            store.folder(id)?.takeUnless { it.dirty }?.let { return Result.success(it) }
            try {
                onRead()
                record(id)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                return Result.failure(error)
            }
        }
        return store.folder(id)?.takeUnless { it.dirty }?.let { Result.success(it) }
            ?: Result.failure(IllegalStateException("Gallery folder changed during indexing"))
    }
}
