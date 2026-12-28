// Server.kt - the phone's answers to BoomboxCE (Api.kt has the list): the routes, the endless stream's pump.
package boombox.phone

import boombox.phone.media.AdtsReader
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class Server(
    private val yt: Yt,
    private val dir: File,
    private val log: (String) -> Unit = {},
    /** How many streams go now (the phone keeps its Wi-Fi and processor awake only while there are). */
    private val onStreams: (Int) -> Unit = {},
    /** A cover's bytes from YouTube's picture hosts (the tests: made up). */
    private val images: (String) -> ByteArray = ::fetchImage,
    private val vk: Vk = VkWeb(),
    /** Where each source stopped (Places.kt), null - not kept over a restart. */
    places: File? = null,
) {
    private val station = Station(yt, Places(places))
    private val videos = Videos(yt, dir, vk)
    private val streams = AtomicInteger()
    private val files = AtomicInteger()
    private val home = Kept(HOUR_NS, yt::home)
    private val tube = Kept(HOUR_NS / 20, yt::tube)   // (3 minutes: the history, the subscriptions change)
    private val vkRows = Kept(HOUR_NS / 2, vk::rows)
    private val clips = LinkedHashMap<String, String>()

    fun handle(req: Request, resp: Response) {
        val p = req.path.trimEnd('/').split('/').filter { it.isNotEmpty() }
        try {
            when {
                p == listOf("api", "status") -> resp.json(200, statusJson(yt.account()))
                p == listOf("api", "playlists") -> resp.json(200, playlistsJson(yt.playlists()))
                p == listOf("api", "home") -> resp.json(200, homeJson(home.get()))
                p == listOf("api", "tube") -> resp.json(200, homeJson(tube.get()))
                p == listOf("api", "vk") -> resp.json(200, homeJson(vkRows.get()))
                p.size == 4 && p[0] == "api" && p[1] == "tube" && p[2] == "list" ->
                    resp.json(200, shelfJson(Shelf("", yt.tubeList(checked(p[3])))))
                p.size == 3 && p[0] == "api" && p[1] == "mood" -> resp.json(200, playlistsJson(yt.mood(checked(p[2]))))
                p == listOf("api", "search") -> search(req, resp)
                p == listOf("img") -> image(req, resp)
                p.size == 3 && p[0] == "api" && p[1] == "video" -> video(p[2], req, resp)
                p.size == 2 && p[0] == "video" -> videoFile(p[1], req, resp)
                p.size == 3 && p[0] == "play" -> play(p[1], p[2].substringBefore('.'), resp)
                p.size == 1 && p[0] in JUMPS -> jump(p[0], resp)
                p.size == 3 && p[0] == "api" && p[1] == "artist" -> resp.json(200, shelfJson(yt.artist(checked(p[2]))))
                p.size == 3 && p[0] == "api" && p[1] == "album" -> resp.json(200, shelfJson(yt.album(checked(p[2]))))
                p.size == 2 && p[0] == "follow" -> mine(resp) { yt.follow(checked(p[1]), req.query["on"] == "1") }
                p.size == 2 && p[0] == "rate" -> rate(p[1], req, resp)
                else -> resp.json(404, errorJson("нет такого адреса"))
            }
        } catch (e: YtError) {
            if (!resp.sent) resp.json(e.status, errorJson(e.message ?: "ошибка"))
        } catch (e: Exception) {
            log("${req.path}: ${e.javaClass.simpleName}: ${e.message}")
            if (!resp.sent) resp.json(502, errorJson("YouTube: ${e.message ?: e.javaClass.simpleName}"))
        }
    }

    // A page's rows kept for a while (the head unit asks at every start; a login makes another Server)
    // A failure is kept too, shortly: those who waited for the same page do not wait for it one after another
    private class Kept(private val ns: Long, private val ask: () -> List<HomeRow>) {
        private var rows: List<HomeRow>? = null
        private var at = 0L
        private var bad: Exception? = null
        private var badAt = 0L

        @Synchronized fun get(): List<HomeRow> {
            val old = rows
            if (old != null && System.nanoTime() - at < ns) return old
            bad?.let { if (System.nanoTime() - badAt < BAD_NS) throw it }
            try {
                return ask().also { rows = it; at = System.nanoTime(); bad = null }
            } catch (e: Exception) {
                bad = e
                badAt = System.nanoTime()
                throw e
            }
        }
    }

    // The track's clip: "" at first, looked for on its own thread (YouTube Music's search), told by a later /now
    private fun clip(t: Track): String {
        synchronized(clips) {
            clips[t.id]?.let { return it }
            clips[t.id] = ""
            if (clips.size > MAX_CLIPS) clips.remove(clips.keys.first())
        }
        thread(isDaemon = true, name = "clip") {
            val id = runCatching { yt.clip(t) }.onFailure { log("clip ${t.id}: ${it.message}") }.getOrDefault("")
            synchronized(clips) { clips[t.id] = id }
        }
        return ""
    }

    private fun search(req: Request, resp: Response) {
        val q = req.query["q"]?.trim().orEmpty()
        if (q.isEmpty() || q.length > 200) throw YtError("пустой запрос", 400)
        // both sites at once; one that fails or is slow (VK) does not keep the other's from the unit
        val vks = CompletableFuture.supplyAsync({ vk.search(q) }, { r -> thread(isDaemon = true, name = "vk") { r.run() } })
        val yts = runCatching { yt.search(q) }
        val more = runCatching { vks.get(VK_WAIT_S, TimeUnit.SECONDS) }.onFailure { log("vk: ${it.cause?.message ?: it.message}") }.getOrDefault(emptyList())
        val f = if (more.isEmpty()) yts.getOrThrow() else yts.getOrDefault(Found(emptyList(), emptyList(), emptyList()))
        resp.json(200, foundJson(if (more.isEmpty()) f else f.copy(videos = f.videos.take(HALF) +
            more.take(HALF).map { Track(it.id, it.title, it.sub, it.count, it.thumb) })))
    }

    private fun image(req: Request, resp: Response) {
        val px = req.query["s"]?.toIntOrNull() ?: 120
        val u = req.query["u"].orEmpty()
        val url = (if (u.startsWith(VK_COVER)) vk.cover(u.substring(VK_COVER.length))?.let { vkCover(it, px) } else imageUrl(u, px)) ?: throw YtError("не картинка YouTube или VK", 400)
        val b = images(url)
        val type = imageType(b) ?: throw YtError("картинка не JPEG и не PNG", 502)
        resp.head(200, type, b.size.toLong(), mapOf("Cache-Control" to "max-age=86400")).write(b)
    }

    private fun video(id: String, req: Request, resp: Response) {
        if (!validId(id)) throw YtError("не тот id", 400)
        val h = req.query["h"]?.toIntOrNull()?.coerceIn(144, 480) ?: 480   // (480 at most: the unit's screen, the user 2026-12-23)
        val s = videos.state(id, h)
        resp.json(200, videoJson(s, if (s.file != null) "/video/$id-$h.mp4" else null))
    }

    private fun videoFile(name: String, req: Request, resp: Response) {
        val key = name.removeSuffix(".mp4")
        val f = (if (validId(key)) videos.file(key) else null) ?: throw YtError("видео не готово", 404)
        resp.file(f, "video/mp4", req.headers["range"])
    }

    private fun jump(what: String, resp: Response) {
        val q = station.now()
        val t = q?.current()
        when (what) {
            "next" -> q?.next()
            "prev" -> q?.prev()
            "stop" -> station.stop()
            "like", "dislike", "unlike" -> {
                if (t == null) throw YtError("ничего не играет", 404)
                if (yt.account() == null) throw YtError("войдите в аккаунт YouTube на телефоне", 401)
                yt.rate(t.id, when (what) { "like" -> 1; "dislike" -> -1; else -> 0 })
                if (what == "dislike") q.next()
            }
        }
        resp.json(200, nowJson(station.now(), ::clip))
    }

    private fun checked(id: String): String = if (validId(id)) id else throw YtError("не тот id", 400)

    private fun mine(resp: Response, act: () -> Unit) {   // the account's: only logged in
        if (yt.account() == null) throw YtError("войдите в аккаунт YouTube на телефоне", 401)
        act()
        resp.json(200, OK_JSON)
    }

    private fun rate(id: String, req: Request, resp: Response) {
        val r = req.query["r"]?.toIntOrNull()?.takeIf { it in -1..1 } ?: throw YtError("r: 1, 0 или -1", 400)
        checked(id)
        mine(resp) { yt.rate(id, r) }
    }

    private fun play(kind: String, id: String, resp: Response) {
        if (!validId(id)) throw YtError("не тот id", 400)
        val (q, gen) = station.open(kind, id)
        streams.incrementAndGet().let(onStreams)
        try {
            pump(q, gen, resp)
        } finally {
            streams.decrementAndGet().let(onStreams)
        }
    }

    // Track after track as ADTS frames, until the head unit lets go, another stream takes the station, or five
    // tracks in a row fail. The answer's head goes out with the first track's first frame (no track: an error).
    private fun pump(q: Queue, gen: Int, resp: Response) {
        var out: OutputStream? = null
        var failed = 0
        var why = "нечего играть"
        while (station.live(gen) && failed < 5) {
            val seq = q.seq
            val t = q.current() ?: break
            clip(t)
            var first = true
            try {
                track(t.id).use { input ->
                    val reader = AdtsReader(input)
                    while (station.live(gen) && q.seq == seq) {
                        val f = reader.next() ?: break
                        val o = out ?: resp.head(200, "audio/aac", null, mapOf("Cache-Control" to "no-cache")).also { out = it }
                        if (first) station.started(q, t)   // (it plays: remembered)
                        first = false
                        try {
                            o.write(f)
                            o.flush()
                        } catch (e: java.io.IOException) {
                            throw PeerGone(e)
                        }
                    }
                }
                failed = 0
            } catch (e: PeerGone) {
                return   // (the head unit let go: the stream's normal end)
            } catch (e: Exception) {
                why = e.message ?: e.javaClass.simpleName
                log("track ${t.id}: $why")   // (YouTube's side: on to the next)
                failed++
            }
            if (station.live(gen) && q.seq == seq && !q.next(seq)) break
        }
        if (out == null) throw YtError("не играет: $why")
    }

    // The track comes to the disk ahead of the playing, over several connections (Partial.kt: one hangs or crawls)
    private fun track(id: String): InputStream {
        val m = yt.audio(id)
        if (m.length <= 0) return RangedInput(m)   // (no length told: one plain request)
        return PartialInput(PartialFile(Source(m) { no -> if (no) yt.refused(); yt.audio(id) }, File(dir, "track${files.incrementAndGet()}.a"), 3))
    }

    private class PeerGone(e: Exception) : Exception(e)

    companion object {
        private const val HOUR_NS = 3600_000_000_000L
        private const val BAD_NS = 10_000_000_000L
        private const val MAX_CLIPS = 200
        private const val VK_WAIT_S = 6L
        private const val HALF = 10   // (the unit keeps 20 found videos)
        private val JUMPS = setOf("now", "next", "prev", "stop", "like", "dislike", "unlike")
    }
}
