package dev.piko.shared.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.TimeZone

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

    suspend fun prepare(view: GalleryTimelineStore.View, zone: TimeZone): Map<String, Throwable> =
        store.build.withLock {
            if (!store.needsUpdate(view, zone)) return@withLock emptyMap()
            repeat(3) {
                val covered = linkedMapOf<String, Long>()
                val pending = ArrayDeque(listOf(view.root))
                val visited = hashSetOf(view.root)
                val failures = linkedMapOf<String, Throwable>()
                while (pending.isNotEmpty()) {
                    currentCoroutineContext().ensureActive()
                    val folders = List(minOf(pending.size, 6)) { pending.removeFirst() }
                    val snapshots = coroutineScope {
                        folders.map { id -> async { id to ensureFolder(id) } }.awaitAll()
                    }
                    for ((id, result) in snapshots) {
                        val folder = result.getOrElse {
                            failures[id] = it
                            continue
                        }
                        covered[id] = folder.version
                        folder.children.filter { view.range.allowsChild(it) && visited.add(it) }.forEach(pending::addLast)
                    }
                }
                if (failures.isNotEmpty()) return@withLock failures
                if (store.publish(view, covered, zone)) return@withLock emptyMap()
            }
            mapOf(view.root to IllegalStateException("Gallery folders changed during indexing"))
        }

    private suspend fun ensureFolder(id: String): Result<GalleryTimelineStore.Folder> {
        repeat(3) {
            store.folder(id)?.takeUnless { it.dirty }?.let { return Result.success(it) }
            try {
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
