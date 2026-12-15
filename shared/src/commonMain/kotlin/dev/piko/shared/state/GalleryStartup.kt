package dev.piko.shared.state

import dev.piko.shared.log.PikoLog
import kotlin.random.Random
import kotlin.time.TimeSource

/** One trace per opening. Only aggregate counts and fixed labels, never file or account data. */
internal class GalleryStartup {
    private val id = Random.nextInt().toUInt().toString(16)
    private val start = TimeSource.Monotonic.markNow()
    private var laidOut = false
    private var decoded = false
    private var failed = false
    private var scanned = 0
    private var lastProgress = 0L

    fun event(detail: String) {
        PikoLog.i("GalleryStartup", "open=$id elapsedMs=${start.elapsedNow().inWholeMilliseconds} $detail")
    }

    fun scan(count: Int, rows: Int, pending: Boolean, failures: Int) {
        val first = scanned == 0
        scanned += count
        val now = start.elapsedNow().inWholeMilliseconds
        if (first || !pending || failures > 0 || now - lastProgress >= 2000) {
            lastProgress = now
            event("discovery folders=$scanned rows=$rows pending=$pending failures=$failures")
        }
    }

    fun viewport(count: Int, pending: Boolean) {
        if (laidOut || count == 0) return
        laidOut = true
        event("viewport visible=$count sorting=$pending")
    }

    fun thumbnail(source: String?) {
        if (decoded) return
        if (source == null) {
            if (!failed) event("thumbnail failed")
            failed = true
        } else {
            decoded = true
            event("thumbnail decoded source=$source")
        }
    }
}
