package dev.piko.shared.data

import dev.piko.shared.state.clipContentKey
import dev.piko.shared.state.hasGalleryCover
import dev.piko.shared.state.isDiscoverableGalleryMedia
import dev.piko.shared.state.isDiscoverableVideo
import io.github.nihildigit.pikpak.FileStat
import kotlinx.coroutines.sync.Mutex
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import kotlin.time.Instant

/** One account database. Candidate folders can be reused by several independently ordered views. */
internal class GalleryTimelineStore(private val db: PikoTreeDatabase) {
    data class View(val root: String, val range: DriveFolderScope, val includeImages: Boolean) {
        val key = Json.encodeToString(listOf(root, range.cloudOnly.toString(), includeImages.toString()) + range.excludedIds.sorted())
    }

    data class Folder(val children: List<String>, val version: Long, val dirty: Boolean)
    data class Cursor(val missing: Long, val time: Long, val id: String)
    data class Row(val file: FileStat, val cursor: Cursor, val day: String)
    data class Page(val rows: List<Row>, val more: Boolean, val revision: Long, val zone: String)
    private data class Candidate(
        val id: String, val key: String, val archived: Long, val video: Long,
        val missing: Long, val time: Long, val payload: String,
    )

    val build = Mutex()

    init {
        db.transaction {
            db.execute("CREATE TABLE IF NOT EXISTS gallery_folders (id TEXT PRIMARY KEY, children TEXT NOT NULL, version INTEGER NOT NULL, dirty INTEGER NOT NULL)")
            db.execute("CREATE TABLE IF NOT EXISTS gallery_candidates (folder TEXT NOT NULL, id TEXT NOT NULL, content_key TEXT NOT NULL, archived INTEGER NOT NULL, video INTEGER NOT NULL, missing INTEGER NOT NULL, time INTEGER NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(folder,id)) WITHOUT ROWID")
            db.execute("CREATE INDEX IF NOT EXISTS gallery_candidate_content ON gallery_candidates(content_key,archived,id,folder)")
            db.execute("CREATE TABLE IF NOT EXISTS gallery_candidate_changes (folder TEXT NOT NULL, content_key TEXT NOT NULL, version INTEGER NOT NULL, PRIMARY KEY(folder,content_key)) WITHOUT ROWID")
            db.execute("CREATE INDEX IF NOT EXISTS gallery_candidate_change_version ON gallery_candidate_changes(folder,version)")
            db.execute("CREATE TABLE IF NOT EXISTS gallery_views (view_key TEXT PRIMARY KEY, zone TEXT NOT NULL, revision INTEGER NOT NULL)")
            db.execute("CREATE TABLE IF NOT EXISTS gallery_view_folders (view_key TEXT NOT NULL, folder TEXT NOT NULL, version INTEGER NOT NULL, PRIMARY KEY(view_key,folder)) WITHOUT ROWID")
            db.execute("CREATE INDEX IF NOT EXISTS gallery_view_folder_version ON gallery_view_folders(folder,version)")
            db.execute("CREATE TABLE IF NOT EXISTS gallery_rows (view_key TEXT NOT NULL, content_key TEXT NOT NULL, folder TEXT NOT NULL, id TEXT NOT NULL, missing INTEGER NOT NULL, time INTEGER NOT NULL, day TEXT NOT NULL, payload TEXT NOT NULL, PRIMARY KEY(view_key,content_key)) WITHOUT ROWID")
            db.execute("CREATE INDEX IF NOT EXISTS gallery_oldest ON gallery_rows(view_key,missing,time,id)")
            db.execute("CREATE INDEX IF NOT EXISTS gallery_newest ON gallery_rows(view_key,missing,time DESC,id)")
            db.execute("CREATE INDEX IF NOT EXISTS gallery_rows_folder ON gallery_rows(view_key,folder)")
        }
    }

    fun invalidate(folders: Set<String>?) {
        if (folders == null) db.execute("UPDATE gallery_folders SET dirty=1 WHERE dirty=0")
        else for (chunk in folders.chunked(400)) {
            val placeholders = chunk.joinToString(",") { "?" }
            db.execute("UPDATE gallery_folders SET dirty=1 WHERE dirty=0 AND id IN ($placeholders)", chunk)
        }
    }

    fun folder(id: String): Folder? = db.query(
        "SELECT children,version,dirty FROM gallery_folders WHERE id=?", listOf(id),
    ).use { cursor ->
        if (!cursor.next()) null else Folder(Json.decodeFromString(cursor.string(0)!!), cursor.long(1)!!, cursor.long(2) == 1L)
    }

    fun needsUpdate(view: View, zone: TimeZone): Boolean = db.readTransaction {
        val currentZone = db.scalarString("SELECT zone FROM gallery_views WHERE view_key=?", listOf(view.key))
        currentZone != zone.id || db.scalarString(
            "SELECT 1 FROM gallery_view_folders v LEFT JOIN gallery_folders f ON f.id=v.folder WHERE v.view_key=? AND (f.version IS NOT v.version OR f.dirty=1) LIMIT 1",
            listOf(view.key),
        ) != null
    }

    fun replaceFolder(id: String, listing: List<FileStat>, originalTimes: Map<String, Long>) {
        val children = listing.filter { it.isFolder && !it.trashed && isDriveFolderId(it.id) }.map { it.id }.distinct().sorted()
        val candidates = listing.asSequence().filter {
            !it.isFolder && it.isDiscoverableGalleryMedia() && it.hasGalleryCover()
        }.distinctBy { it.id }.map { file ->
            val time = file.params["piko_original_created_at"]?.toLongOrNull()
                ?: originalTimes[file.id] ?: treeEpochMillis(file.createdTime)
            val stableFile = file.copy(
                thumbnailLink = if ('?' in file.thumbnailLink && file.hash.isNotBlank()) "" else file.thumbnailLink.substringBefore('?'),
                iconLink = file.iconLink.substringBefore('?'),
                medias = emptyList(),
                links = emptyMap(),
            )
            Candidate(
                file.id, file.clipContentKey(), if (file.isVaulted) 1L else 0L,
                if (file.isDiscoverableVideo()) 1L else 0L, if (time == null) 1L else 0L, time ?: 0L,
                Json.encodeToString(FileStat.serializer(), stableFile),
            )
        }.associateBy(Candidate::id)
        db.transaction {
            val prior = folder(id)
            val before = read(
                "SELECT id,content_key,archived,video,missing,time,payload FROM gallery_candidates WHERE folder=?", listOf(id),
            ) { c ->
                Candidate(c.string(0)!!, c.string(1)!!, c.long(2)!!, c.long(3)!!, c.long(4)!!, c.long(5)!!, c.string(6)!!)
            }.associateBy(Candidate::id)
            val changed = (before.keys + candidates.keys).filter { before[it] != candidates[it] }
            if (prior != null && prior.children == children && changed.isEmpty()) {
                db.execute("UPDATE gallery_folders SET dirty=0 WHERE id=? AND dirty=1", listOf(id))
                return@transaction
            }
            val version = (prior?.version ?: 0L) + 1L
            val keys = mutableSetOf<String>()
            for (item in changed) {
                before[item]?.let { keys += it.key }
                val next = candidates[item]
                if (next == null) db.execute("DELETE FROM gallery_candidates WHERE folder=? AND id=?", listOf(id, item))
                else {
                    keys += next.key
                    db.execute("INSERT OR REPLACE INTO gallery_candidates VALUES (?,?,?,?,?,?,?,?)",
                        listOf(id, next.id, next.key, next.archived, next.video, next.missing, next.time, next.payload))
                }
            }
            if (prior != null) for (key in keys) {
                db.execute("INSERT OR REPLACE INTO gallery_candidate_changes VALUES (?,?,?)", listOf(id, key, version))
            }
            db.execute(
                "INSERT OR REPLACE INTO gallery_folders VALUES (?,?,?,0)",
                listOf(id, Json.encodeToString(children), version),
            )
        }
    }

    /** Apply only keys present in changed folders or previously represented by one of those folders. */
    fun publish(view: View, covered: Map<String, Long>, zone: TimeZone): Boolean = db.transaction {
        if (covered.any { (id, version) -> folder(id)?.let { it.dirty || it.version != version } != false }) {
            return@transaction false
        }
        val before = read("SELECT folder,version FROM gallery_view_folders WHERE view_key=?", listOf(view.key)) {
            it.string(0)!! to it.long(1)!!
        }.toMap()
        val changed = (before.keys + covered.keys).filter { before[it] != covered[it] }
        val priorZone = db.scalarString("SELECT zone FROM gallery_views WHERE view_key=?", listOf(view.key))
        if (changed.isEmpty() && priorZone == zone.id) return@transaction true
        val keys = HashSet<String>()
        for (id in changed) {
            val version = covered[id]
            if (version == null) {
                keys += read("SELECT content_key FROM gallery_rows WHERE view_key=? AND folder=?", listOf(view.key, id)) { it.string(0)!! }
                db.execute("DELETE FROM gallery_view_folders WHERE view_key=? AND folder=?", listOf(view.key, id))
            } else {
                val oldVersion = before[id]
                keys += if (oldVersion == null) {
                    read("SELECT content_key FROM gallery_candidates WHERE folder=?", listOf(id)) { it.string(0)!! }
                } else {
                    read("SELECT content_key FROM gallery_candidate_changes WHERE folder=? AND version>?", listOf(id, oldVersion)) { it.string(0)!! }
                }
                db.execute("INSERT OR REPLACE INTO gallery_view_folders VALUES (?,?,?)", listOf(view.key, id, version))
            }
            db.execute(
                """DELETE FROM gallery_candidate_changes WHERE folder=? AND version<=
                   COALESCE((SELECT MIN(version) FROM gallery_view_folders WHERE folder=?),?)""", listOf(id, id, Long.MAX_VALUE),
            )
        }
        for (key in keys) {
            val row = db.query(
                """SELECT c.folder,c.id,c.missing,c.time,c.payload FROM gallery_candidates c
                   CROSS JOIN gallery_view_folders v ON v.view_key=? AND v.folder=c.folder
                   WHERE c.content_key=? AND (c.video=1 OR ?=1)
                   ORDER BY c.archived,c.id,c.folder LIMIT 1""",
                listOf(view.key, key, if (view.includeImages) 1 else 0),
            ).use { c ->
                if (!c.next()) null else listOf(view.key, key, c.string(0), c.string(1), c.long(2), c.long(3),
                    day(c.long(2)!!, c.long(3)!!, zone), c.string(4))
            }
            if (row == null) db.execute("DELETE FROM gallery_rows WHERE view_key=? AND content_key=?", listOf(view.key, key))
            else db.execute("INSERT OR REPLACE INTO gallery_rows VALUES (?,?,?,?,?,?,?,?)", row)
        }
        if (priorZone != null && priorZone != zone.id) {
            val groups = read("SELECT DISTINCT time FROM gallery_rows WHERE view_key=? AND missing=0", listOf(view.key)) { it.long(0)!! }
            for (time in groups) db.execute(
                "UPDATE gallery_rows SET day=? WHERE view_key=? AND missing=0 AND time=?", listOf(day(0, time, zone), view.key, time),
            )
        }
        db.execute(
            "INSERT INTO gallery_views VALUES (?,?,1) ON CONFLICT(view_key) DO UPDATE SET zone=excluded.zone,revision=revision+1",
            listOf(view.key, zone.id),
        )
        true
    }

    /** Keyset pagination is stable at equal timestamps. The missing-time group stays last in both directions. */
    fun page(view: View, order: GalleryOrder, limit: Int, after: Cursor? = null, through: Cursor? = null, unchanged: Long? = null): Page? =
        db.readTransaction {
            val (zone, revision) = db.query("SELECT zone,revision FROM gallery_views WHERE view_key=?", listOf(view.key)).use {
                if (!it.next()) return@readTransaction null
                it.string(0)!! to it.long(1)!!
            }
            if (revision == unchanged) return@readTransaction null
            val desc = order == GalleryOrder.NEWEST
            val direction = if (desc) "DESC" else "ASC"
            val pageSize = if (through == null) limit else {
                val until = if (desc) ">" else "<"
                val rank = db.scalarString(
                    """SELECT COUNT(*) FROM gallery_rows WHERE view_key=? AND
                       (missing<? OR (missing=? AND (time $until ? OR (time=? AND id<=?))))""",
                    listOf(view.key, through.missing, through.missing, through.time, through.time, through.id),
                )?.toIntOrNull() ?: 0
                maxOf(rank, limit)
            }
            val rows = ArrayList<Row>()
            fun addRows(where: String, args: List<Any?> = emptyList()) {
                val remaining = pageSize + 1 - rows.size
                if (remaining <= 0) return
                rows += read(
                    """SELECT payload,missing,time,id,day FROM gallery_rows WHERE view_key=? $where
                       ORDER BY missing,time $direction,id LIMIT ?""", listOf(view.key) + args + remaining,
                ) { c ->
                    Row(Json.decodeFromString(FileStat.serializer(), c.string(0)!!),
                        Cursor(c.long(1)!!, c.long(2)!!, c.string(3)!!), c.string(4)!!)
                }
            }
            if (after == null) addRows("")
            else {
                // Separate index ranges let SQLite seek into the tie, the remaining times, and the missing-date tail.
                val later = if (desc) "<" else ">"
                addRows("AND missing=? AND time=? AND id>?", listOf(after.missing, after.time, after.id))
                addRows("AND missing=? AND time $later ?", listOf(after.missing, after.time))
                if (after.missing == 0L) addRows("AND missing=1")
            }
            Page(rows.take(pageSize), rows.size > pageSize, revision, zone)
        }

    private fun <T> read(sql: String, args: List<Any?>, value: (PikoTreeCursor) -> T): List<T> =
        db.query(sql, args).use { cursor -> buildList { while (cursor.next()) add(value(cursor)) } }

    private fun day(missing: Long, time: Long, zone: TimeZone): String =
        if (missing != 0L) "" else Instant.fromEpochMilliseconds(time).toLocalDateTime(zone).date.toString()

    companion object {
        val tables = listOf("gallery_folders", "gallery_candidates", "gallery_candidate_changes", "gallery_views", "gallery_view_folders", "gallery_rows")
    }
}
