// Station.kt - the endless stream's queue: what plays now, what comes next (liked shuffled and again, a playlist
// round and round, a radio continued by YouTube), «дальше» / «назад» from the head unit. One station a phone: a new
// /play of another source takes it over (the old stream ends); the same source again goes on where it is.
package boombox.phone

import kotlin.random.Random

class Queue(val key: String, val name: String, first: Page, private val refill: Refill) {
    /** What comes after the last track: the same again (shuffled anew or not), YouTube's continuation. */
    enum class Refill { SHUFFLE, LOOP, MORE }

    private val tracks = ArrayList(first.tracks)
    private val base = ArrayList(first.tracks)
    private var more = first.more
    private var pos = 0

    /** Bumped by every jump («дальше», «назад»): the stream drops the track it was sending. */
    @Volatile var seq = 0
        private set

    @Synchronized fun current(): Track? = tracks.getOrNull(pos)

    /** To the next track, refilled when at the end (YouTube asked: not under the lock's callers' feet - see Station). */
    fun next(fromSeq: Int = seq): Boolean {
        val need = synchronized(this) {
            if (fromSeq != seq) return true   // (already moved on by someone else)
            pos + 1 >= tracks.size
        }
        val add = if (need) refillTracks() else emptyList()
        synchronized(this) {
            if (fromSeq != seq) return true
            tracks.addAll(add)
            if (pos + 1 >= tracks.size) return false
            pos++
            seq++
            return true
        }
    }

    @Synchronized fun prev(): Boolean {
        if (pos == 0) return false
        pos--
        seq++
        return true
    }

    private fun refillTracks(): List<Track> = when (refill) {
        Refill.SHUFFLE -> base.shuffled(Random)
        Refill.LOOP -> base
        Refill.MORE -> {
            val p = more?.next()
            more = p?.more
            p?.tracks.orEmpty()
        }
    }
}

class Station(private val yt: Yt) {
    private var queue: Queue? = null
    private var gen = 0

    /** The source's queue for a new stream (the same source: the one there, going on), and the stream's generation. */
    fun open(kind: String, id: String): Pair<Queue, Int> {
        val key = "$kind/$id"
        synchronized(this) {
            val q = queue
            if (q != null && q.key == key) return q to ++gen
        }
        val q = build(kind, id)   // (YouTube asked outside the lock)
        synchronized(this) {
            queue = q
            return q to ++gen
        }
    }

    @Synchronized fun live(g: Int) = g == gen

    @Synchronized fun now(): Queue? = queue

    @Synchronized fun stop() {
        queue = null
        gen++
    }

    private fun build(kind: String, id: String): Queue = when (kind) {
        "liked" -> {
            val t = yt.liked()
            if (t.isEmpty()) throw YtError("в «Мне нравится» пусто", 404)
            Queue("liked/me", "Мне нравится", Page(t.shuffled(Random), null), Queue.Refill.SHUFFLE)
        }
        "playlist" -> {
            val t = yt.playlist(id)
            if (t.isEmpty()) throw YtError("плейлист пуст", 404)
            Queue("playlist/$id", "", Page(t, null), Queue.Refill.LOOP)
        }
        "album" -> {   // (YouTube's album playlists, OLAK5uy..., don't open as playlists: its page's songs)
            val a = yt.album(id)
            if (a.tracks.isEmpty()) throw YtError("альбом пуст", 404)
            Queue("album/$id", a.name, Page(a.tracks, null), Queue.Refill.LOOP)
        }
        "radio" -> {
            val p = if (id == "me") yt.mix() else yt.radio(id)
            if (p.tracks.isEmpty()) throw YtError("радио не нашлось", 404)
            Queue("radio/$id", if (id == "me") "Моя волна" else "Радио", endless(p), Queue.Refill.MORE)
        }
        else -> throw YtError("нет такого источника: $kind", 404)
    }

    // A radio whose continuation ends goes on as the radio of its last track
    private fun endless(p: Page): Page = Page(p.tracks, More {
        val next = p.more?.next()
        when {
            next != null && next.tracks.isNotEmpty() -> endless(next)
            p.tracks.isNotEmpty() -> endless(yt.radio(p.tracks.last().id)).let { Page(it.tracks.drop(1), it.more) }
            else -> null
        }
    })
}

fun validId(id: String) = id.isNotEmpty() && id.length <= 80 && id.all { it.isLetterOrDigit() && it.code < 128 || it == '_' || it == '-' }
