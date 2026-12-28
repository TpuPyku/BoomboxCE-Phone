// Partial.kt - a YouTube file while it still comes (the user 2026-12-23: a video starts when its first minute or two is
// here). PartialFile downloads it to the disk and is read meanwhile: a place not here yet is waited for, and the download
// goes on from there (the head unit sought ahead), the gaps later. HeadBytes reads the few places the tables need
// (the fragments' heads) with small requests, several at a time. YouTube lets go of an address in the middle (403, a cut line): both
// ask for a new one (Source).
package boombox.phone

import boombox.phone.media.Bytes
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.SocketTimeoutException
import java.util.TreeMap
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

private const val TRIES = 8        // (in a row without a byte: 14 s of a tunnel or a lost network)
private const val CHUNK = 256L shl 10
private const val WINDOW = 8192    // a fragment's head: 5 s of a 30 fps picture take 2-3 KB
private const val AT_ONCE = 8

/** A file's address and how to get another when YouTube lets it go. */
class Source(first: Media, private val pauseMs: Long = 500, private val renew: (refused: Boolean) -> Media) {
    @Volatile private var cur = first
    val length = first.length

    fun now() = cur

    /** After `bad` failed: another address (one a few readers failed on is asked for once). */
    @Synchronized fun instead(bad: Media, refused: Boolean): Media {
        if (cur !== bad) return cur
        val m = renew(refused)
        if (m.length != length) throw YtError("YouTube дал другой файл")
        cur = m
        return m
    }

    /** act on an address, again on a new one after a failure; TRIES failures without `moved` between them end it. */
    fun <T> tried(stop: () -> Boolean = { false }, moved: () -> Boolean = { false }, act: (Media) -> T): T {
        var failed = 0
        while (true) {
            val m = now()
            try {
                return act(m)
            } catch (e: IOException) {
                if (moved()) failed = 0
                if (stop() || ++failed >= TRIES) throw e
                Thread.sleep(pauseMs * minOf(failed, 5))
                if (e is SocketTimeoutException) continue   // (a connection hung: the address is good)
                try { instead(m, e is Refused) } catch (e2: IOException) { /* (no network now: the next try) */ }
            }
        }
    }
}

/** `conns` connections at once, CHUNK each time: on the way to Russia every connection is slowed down by itself (measured
 *  2026-12-23: 1 - 27 KB/s, 8 - 206 KB/s). lead: no further than so many bytes past the reader, and no gaps behind (a
 *  film of hours: what is not watched is not paid for). */
class PartialFile(private val src: Source, private val file: File, conns: Int = 1, private val lead: Long = Long.MAX_VALUE) : Bytes, Closeable {
    private class Claim(var at: Long, val end: Long)   // what a connection fetches now

    override val length = src.length
    private val disk = RandomAccessFile(file, "rw")
    private val have = TreeMap<Long, Long>()   // from -> to (not included), never touching each other
    private val claims = ArrayList<Claim>()
    private var want = -1L                     // the place a reader waits for
    private var reader = 0L                    // where it is read
    private var front = 0L                     // the download goes on from here, then the gaps before it
    private var came = 0L                      // bytes so far
    private var error: Exception? = null
    private var closed = false

    init {
        if (length <= 0) throw YtError("нет длины видео")
        disk.setLength(0)
        repeat(conns) { Thread({ load() }, "video-load").apply { isDaemon = true }.start() }
    }

    /** The end of what is here without a gap from p on (p itself: nothing). */
    @Synchronized fun endFrom(p: Long): Long = have.floorEntry(p)?.value?.takeIf { it > p } ?: p

    @Synchronized fun failure(): Exception? = error

    override fun read(at: Long, b: ByteArray, off: Int, n: Int) {
        synchronized(this) {
            reader = at
            while (true) {
                if (closed) throw IOException("closed")
                val e = endFrom(at)
                if (e >= at + n) break
                error?.let { throw IOException(it.message, it) }
                want = e
                (this as Object).wait(1000)
            }
            disk.seek(at)
            disk.readFully(b, off, n)
        }
    }

    private fun claimed(p: Long) = claims.firstOrNull { p >= it.at && p < it.end }

    /** The first CHUNK from p on neither here nor being fetched, null - none. */
    private fun claimFrom(p: Long): Claim? {
        var at = p
        while (at < length) {
            val e = endFrom(at)
            val c = claimed(e)
            if (e == at && c == null) break
            at = c?.end ?: e
        }
        if (at >= length) return null
        val end = minOf(at + CHUNK, length, have.higherKey(at) ?: length, claims.filter { it.at > at }.minOfOrNull { it.at } ?: length)
        return Claim(at, end).also { claims.add(it) }
    }

    private fun near(): Claim? = claimFrom(reader)?.let { c ->   // (not past the lead)
        if (c.at < reader + lead) c else null.also { claims.remove(c) }
    }

    /** A reader waits for a place nobody fetches: that place's claim, the download going on from there. */
    private fun wanted(): Claim? {
        if (want < 0) return null
        val p = endFrom(want)
        if (p != want || p >= length || claimed(p) != null) return null
        front = p
        want = -1
        return claimFrom(p)
    }

    /** The next piece to fetch, waited for while the others fetch the last ones; null - all here, or closed. */
    @Synchronized private fun next(): Claim? {
        while (!closed && error == null && endFrom(0) < length) {
            (wanted() ?: if (lead == Long.MAX_VALUE) claimFrom(front) ?: claimFrom(0) else near())?.let { return it }
            (this as Object).wait(1000)
        }
        return null
    }

    @Synchronized private fun release(c: Claim) {
        claims.remove(c)
        (this as Object).notifyAll()
    }

    /** n bytes that came for c; the piece to go on with: c, or the one a reader waits for. */
    @Synchronized private fun take(c: Claim, b: ByteArray, n: Int): Claim? {
        if (closed) return null
        disk.seek(c.at)
        disk.write(b, 0, n)
        var from = c.at
        var to = c.at + n
        c.at = to
        came += n
        have.floorEntry(from)?.let { if (it.value >= from) { from = it.key; to = maxOf(to, it.value) } }
        while (true) {
            val e = have.ceilingEntry(from) ?: break
            if (e.key > to) break
            to = maxOf(to, e.value)
            have.remove(e.key)
        }
        have[from] = to
        (this as Object).notifyAll()
        return wanted() ?: c
    }

    @Synchronized private fun over() = closed || error != null
    @Synchronized private fun bytes() = came

    private fun load() {
        val buf = ByteArray(16 * 1024)
        var c = next()
        var seen = 0L
        try {
            while (c != null) {
                src.tried(::over, { bytes().let { b -> (b != seen).also { seen = b } } }) { m ->
                    val now = c!!
                    if (now.at < now.end) RangedInput(m, now.at, now.end).use { inp ->
                        while (now.at < now.end) {
                            val n = inp.read(buf)
                            if (n < 0) throw IOException("cut at ${now.at}")
                            val go = take(now, buf, n)
                            if (go !== now) {   // (elsewhere: this piece's rest is for whoever comes to it)
                                release(now)
                                c = go
                                break
                            }
                        }
                    }
                }
                val now = c ?: return
                if (now.at >= now.end) {
                    release(now)
                    c = next()
                }
            }
        } catch (e: Exception) {
            synchronized(this) {
                if (error == null) error = e
                (this as Object).notifyAll()
            }
        }
    }

    @Synchronized override fun close() {
        closed = true
        (this as Object).notifyAll()
        runCatching { disk.close() }
        file.delete()
    }
}

/** The file from its first byte to the last; closed with it. */
class PartialInput(private val f: PartialFile) : InputStream() {
    private var at = 0L

    override fun read(): Int {
        val b = ByteArray(1)
        return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (at >= f.length) return -1
        val n = minOf(len.toLong(), f.length - at, 4096L).toInt()
        f.read(at, b, off, n)
        at += n
        return n
    }

    override fun close() = f.close()
}

/** The tables' places of a far file: windows of WINDOW bytes, the ones told of `ahead` fetched AT_ONCE at a time. */
class HeadBytes(private val src: Source) : Bytes {
    override val length = src.length
    private val windows = ConcurrentHashMap<Long, ByteArray>()   // by their places
    private var last = 0L to ByteArray(0)

    override fun ahead(places: List<Long>) {
        val pool = Executors.newFixedThreadPool(AT_ONCE)
        try {
            places.filter { it in 0 until length }.map { p ->
                CompletableFuture.runAsync({ windows[p] = fetch(p, WINDOW) }, pool)
            }.forEach { it.join() }
        } catch (e: CompletionException) {
            throw e.cause as? Exception ?: e
        } finally {
            pool.shutdownNow()
        }
    }

    override fun read(at: Long, b: ByteArray, off: Int, n: Int) {
        windows[at]?.let { last = at to it }
        if (at < last.first || at + n > last.first + last.second.size) last = at to fetch(at, maxOf(n, WINDOW))
        System.arraycopy(last.second, (at - last.first).toInt(), b, off, n)
    }

    private fun fetch(at: Long, want: Int): ByteArray {
        val b = ByteArray(minOf(want.toLong(), length - at).toInt())
        src.tried { m ->
            RangedInput(m, at, at + b.size).use { inp ->
                var n = 0
                while (n < b.size) {
                    val k = inp.read(b, n, b.size - n)
                    if (k < 0) throw IOException("cut")
                    n += k
                }
            }
        }
        return b
    }
}
