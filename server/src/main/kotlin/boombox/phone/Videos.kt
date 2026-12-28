// Videos.kt - a YouTube video made ready for the head unit: its H.264 picture (at most the height asked) and its AAC,
// joined into one MP4 with the moov first (Mux.kt) that is served while both still come (Partial.kt; the user
// 2026-12-23: «запускать сразу как скачается кусок в 1-2 минуты»). Asked again: its state. Two videos at most are kept on
// the phone (the newest); a new one ends the unfinished ones' downloads. VK's (Vk.kt) are one ready MP4 each: served as they
// come, LEAD_S ahead of the watching at the most (films of hours there).
package boombox.phone

import boombox.phone.media.Bytes
import boombox.phone.media.Joined
import boombox.phone.media.mediaStart
import boombox.phone.media.mediaTrack
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException

private const val START_S = 60.0       // so much ahead is enough when the rest comes faster than it plays
private const val START_SLOW_S = 120.0
private const val START_FAST_S = 15.0   // (a ready file that comes twice as fast as it plays, or faster)
private const val LEAD_S = 120

class VideoState(val state: String, val progress: Int, val error: String?, val file: Bytes?)

/** How many seconds ahead a video starts with: here so many of all after `elapsed` seconds of downloading. */
fun startNeeds(here: Double, all: Double, elapsed: Double): Double = minOf(all, if (here >= elapsed) START_S else START_SLOW_S)

/** How many seconds from the start of a ready file `end` bytes of it give: its tables (up to `media`: 3 - 14 MB for a
 *  film of hours, the user 2026-12-28: it was started inside them and failed) play nothing. */
fun readySeconds(end: Long, media: Long, length: Long, seconds: Double) =
    if (end <= media) 0.0 else seconds * (end - media) / (length - media)

/** ... a ready file's. */
fun readyNeeds(here: Double, all: Double, elapsed: Double): Double = minOf(all, if (here >= 2 * elapsed) START_FAST_S else START_S)

class Videos(private val yt: Yt, private val dir: File, private val vk: Vk) {
    private inner class Job(val key: String) {
        @Volatile private var t0 = 0L   // the downloads' start
        private val parts = ArrayList<PartialFile>()
        private var dropped = false
        @Volatile var error: String? = null
        @Volatile var out: Bytes? = null
        private var seconds = 0.0
        private var here: () -> Double = { 0.0 }                 // how many seconds from the start can be played
        private var needs = ::startNeeds
        @Volatile var ready = false

        @Synchronized private fun part(m: Source, ext: String, conns: Int, lead: Long = Long.MAX_VALUE): PartialFile {
            if (dropped) throw YtError("отменено")
            return PartialFile(m, File(dir, "$key.$ext"), conns, lead).also { parts.add(it) }
        }

        @Synchronized fun files() = parts.toList()

        @Synchronized fun drop() {
            dropped = true
            parts.forEach { it.close() }
        }

        fun complete() = out != null && files().all { it.endFrom(0) >= it.length }

        // The tables first (many small requests: 2-4 s alone, 35 s beside the downloads), then both files at once,
        // several connections each (Partial.kt)
        fun make(id: String, maxHeight: Int) {
            try {
                if (vkRef(id) != null) return ready(id, maxHeight)
                val m = yt.video(id, maxHeight)
                val video = Source(m.video) { no -> if (no) yt.refused(); yt.video(id, maxHeight).video }
                val audio = Source(m.audio) { no -> if (no) yt.refused(); yt.video(id, maxHeight).audio }
                val sound = CompletableFuture.supplyAsync { mediaTrack(HeadBytes(audio), 1) }
                val tracks = listOf(mediaTrack(HeadBytes(video)), sound.join())
                t0 = System.nanoTime()
                val j = Joined(tracks, listOf(part(video, "v", 6), part(audio, "a", 2)))
                seconds = j.seconds
                here = { j.playable(files().map { it.endFrom(0) }) }
                out = j
            } catch (e: Exception) {
                fail(if (e is CompletionException) e.cause ?: e else e)
            }
        }

        private fun ready(id: String, maxHeight: Int) {
            val v = vk.video(id, maxHeight)
            val f = Source(v.media) { vk.video(id, maxHeight).media }
            seconds = v.seconds.toDouble()
            needs = ::readyNeeds
            val media = mediaStart(HeadBytes(f))
            t0 = System.nanoTime()
            val p = part(f, "v", 6, media + maxOf(4L shl 20, (f.length / seconds * LEAD_S).toLong()))
            here = { readySeconds(p.endFrom(0), media, p.length, seconds) }
            out = p
        }

        fun fail(e: Throwable) {
            error = (e as? YtError)?.message ?: (e.cause as? YtError)?.message ?: "не получилось: ${e.message ?: e.javaClass.simpleName}"
            drop()
        }

        fun state(): VideoState {
            files().firstNotNullOfOrNull { it.failure() }?.let { if (error == null) fail(it) }
            error?.let { return VideoState("error", 0, it, null) }
            val j = out ?: return VideoState("prep", 0, null, null)
            if (ready) return VideoState("ready", 100, null, j)
            val here = here()
            val need = needs(here, seconds, (System.nanoTime() - t0) / 1e9)
            ready = here >= need
            return if (ready) VideoState("ready", 100, null, j)
            else VideoState("prep", (here * 100 / need).toInt().coerceIn(0, 99), null, null)
        }
    }

    private val jobs = LinkedHashMap<String, Job>()

    init {
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }   // (the last run's leftovers)
    }

    /** The video's state; the first ask starts it. */
    fun state(id: String, maxHeight: Int): VideoState {
        val key = "$id-$maxHeight"
        val j = synchronized(jobs) {
            jobs[key] ?: Job(key).also {
                trim()
                jobs[key] = it
                Thread({ it.make(id, maxHeight) }, "video").apply { isDaemon = true }.start()
            }
        }
        val s = j.state()
        if (s.error == null) return s
        synchronized(jobs) { if (jobs[key] === j) jobs.remove(key) }   // (told once: the next ask tries again)
        return if (j.ready) state(id, maxHeight) else s   // (it played, its download died since: from the start at once)
    }

    /** A video that can be played (by its served name "<id>-<height>"), null - not yet / not known. */
    fun file(key: String): Bytes? = synchronized(jobs) { jobs[key] }?.let { if (it.ready && it.error == null) it.out else null }

    private fun trim() {   // (before a new one: the unfinished go, and all but the newest)
        val gone = jobs.values.filter { !it.complete() }.toMutableList()
        gone += (jobs.values - gone.toSet()).dropLast(1)
        gone.forEach { jobs.remove(it.key); it.drop() }
    }
}
