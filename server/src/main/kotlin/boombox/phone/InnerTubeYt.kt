// InnerTubeYt.kt - Yt over InnerTubeX (github.com/MetrolistGroup/innertubex, GPL-3: Metrolist's YouTube client):
// YouTube Music's own API with the user's cookies (the phone's login, never leaving the phone). Each call blocks its
// thread (the server's threads are plain ones).
package boombox.phone

import com.metrolist.innertubex.InnerTube
import com.metrolist.innertubex.cipher.PlayerConfigRepository
import com.metrolist.innertubex.cipher.RemotePlayerConfigStore
import com.metrolist.innertubex.cipher.YouTubeCipherService
import com.metrolist.innertubex.extraction.AudioQuality
import com.metrolist.innertubex.extraction.ContentHints
import com.metrolist.innertubex.extraction.InnerTubeExtractor
import com.metrolist.innertubex.extraction.YtConfigParserImpl
import com.metrolist.innertubex.models.YouTubeClient
import com.metrolist.innertubex.pages.AlbumItem
import com.metrolist.innertubex.pages.BrowseLink
import com.metrolist.innertubex.pages.PageContinuation
import com.metrolist.innertubex.pages.PlaylistItem
import com.metrolist.innertubex.pages.SearchFilter
import com.metrolist.innertubex.pages.SongItem
import com.metrolist.innertubex.pages.YTItem
import com.metrolist.innertubex.pages.albumPage
import com.metrolist.innertubex.pages.artistPage
import com.metrolist.innertubex.pages.browsePage
import com.metrolist.innertubex.pages.charts
import com.metrolist.innertubex.pages.home
import com.metrolist.innertubex.pages.moodsAndGenres
import com.metrolist.innertubex.pages.moreItems
import com.metrolist.innertubex.pages.moreQueue
import com.metrolist.innertubex.pages.playlistPage
import com.metrolist.innertubex.pages.searchPage
import com.metrolist.innertubex.pages.watchQueue
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.statement.bodyAsText
import io.ktor.serialization.kotlinx.json.json
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json

private const val MAX_LIST = 500
private const val OWN_ROWS = 3
private const val ROW_CARDS = 24    // (YtHome in BoomboxCE keeps as many)
private const val MOOD_LISTS = 40   // (its page)
private const val TUBE_MS = 12000L
private const val NAME_MS = 5000L     // (/api/status waits for it: the unit finds the phone by that answer)
private const val LIST_MS = 40000L    // (up to MAX_LIST tracks, page after page)

/** The library's own requests (browse, like, accountMenu) are objects: without the JSON plugin ktor cannot send them
 *  (the unit 2026-12-24: «Fail to prepare request body ... BrowseBody» on the YouTube page). */
fun youTubeHttp() = HttpClient(OkHttp) {
    install(ContentNegotiation) {
        json(Json {
            ignoreUnknownKeys = true
            explicitNulls = false
            encodeDefaults = true
        })
    }
}

class InnerTubeYt(cookie: String?) : Yt {
    private val http = youTubeHttp()
    private val tube = InnerTube(http).also { t -> if (!cookie.isNullOrBlank()) t.cookie = cookie }
    private val logged = !cookie.isNullOrBlank()
    private val extractor: InnerTubeExtractor
    @Volatile private var name: String? = null

    init {
        val store = RemotePlayerConfigStore(httpClient = http, repository = PlayerConfigRepository.disabled())
        val cipher = YouTubeCipherService(http, store)
        extractor = InnerTubeExtractor(YtConfigParserImpl(http, tube, store, cipherService = cipher), cipher, tube)
    }

    fun close() = http.close()

    override fun account(): String? {
        if (!logged) return null
        name?.let { return it }
        val n = runCatching {
            ask(NAME_MS) { accountName(tube.accountMenu(YouTubeClient.WEB_REMIX).bodyAsText()) }
        }.getOrNull()
        name = n ?: "аккаунт Google"
        return name
    }

    override fun playlists(): List<PlaylistRef> {
        if (!logged) return emptyList()
        return ask {
            tube.browsePage("FEmusic_liked_playlists", setLogin = true).sections.flatMap { s -> s.items }
                .filterIsInstance<PlaylistItem>()
                .filter { p -> p.playlistId != "LM" && p.playlistId != "SE" && validId(p.playlistId) }
                .map { p -> PlaylistRef(p.playlistId, p.title, countOf(p.subtitle), p.thumbnail) }
        }
    }

    override fun liked(): List<Track> {
        if (!logged) throw YtError("войдите в аккаунт YouTube на телефоне", 401)
        return playlist("LM")
    }

    override fun playlist(id: String): List<Track> = ask(LIST_MS) {
        val page = tube.playlistPage(id, setLogin = logged) ?: throw YtError("плейлист не открылся", 404)
        val out = ArrayList(songs(page.items.items))
        var cont: PageContinuation? = page.items.continuation
        while (cont != null && out.size < MAX_LIST) {
            val more = tube.moreItems(cont, setLogin = logged)
            out.addAll(songs(more.items))
            cont = more.continuation
        }
        out
    }

    override fun radio(videoId: String): Page = ask {
        val list = "RDAMVM$videoId"
        val q = tube.watchQueue(videoId = videoId, playlistId = list)
        Page(songs(q.items.items), q.items.continuation?.let { c -> moreOf(c, list) })
    }

    private fun moreOf(c: PageContinuation, list: String): More = More {
        ask {
            val p = tube.moreQueue(c, list)
            Page(songs(p.items), p.continuation?.let { n -> moreOf(n, list) })
        }
    }

    override fun mix(): Page {
        val seed = if (logged) runCatching { liked().take(50).randomOrNull() }.getOrNull() else null
        val first = seed ?: ask { songs(tube.home().sections.flatMap { s -> s.items }).firstOrNull() }
            ?: throw YtError("нечего играть", 404)
        return radio(first.id)
    }

    // Four pages of YouTube Music at once; one that failed only leaves its rows out (all of them: the error)
    override fun home(): List<HomeRow> = ask {
        val pages = listOf(
            async { runCatching { tube.browsePage("FEmusic_home", setLogin = logged) } },
            async { runCatching { tube.browsePage("FEmusic_new_releases") } },
            async { runCatching { tube.charts() } },
            async { runCatching { tube.moodsAndGenres() } },
        ).awaitAll()
        if (pages.all { it.isFailure }) throw pages[0].exceptionOrNull()!!
        val (own, new, charts, moods) = pages.map { it.getOrNull()?.sections.orEmpty().map { s -> HomeRow(s.title ?: "", cards(s.items)) } }
        homeRows(own, new, charts, moods)
    }

    override fun mood(id: String): List<PlaylistRef> = ask {
        val page = tube.browsePage("FEmusic_moods_and_genres_category", id) ?: throw YtError("не открылось", 404)
        evenly(page.sections.map { s -> cards(s.items) }, MOOD_LISTS)
    }

    private fun cards(items: List<YTItem>): List<PlaylistRef> = items.mapNotNull { i ->
        when (i) {
            is PlaylistItem -> PlaylistRef(i.playlistId, i.title, countOf(i.subtitle?.takeIf { s -> '•' in s }), i.thumbnail)
            is AlbumItem -> PlaylistRef(i.id, i.title, -1, i.thumbnail, "album", i.artists.joinToString(", ") { a -> a.name })
            is BrowseLink -> i.params?.takeIf { i.id == "FEmusic_moods_and_genres_category" }?.let { p -> PlaylistRef(p, i.title, kind = "mood") }
            else -> null
        }
    }.filter { validId(it.id) }

    // The site's pages at once, each with its own time to come; YouTube's word is taken on whether the login counts
    // there (the cookies are music.youtube.com's, the same account's)
    override fun tube(): List<HomeRow> = ask {
        if (!logged) throw YtError("войдите в аккаунт YouTube на телефоне", 401)
        val ids = listOf("FEwhat_to_watch", "FEsubscriptions", "FEhistory", "FEplaylist_aggregation", "VLWL")
        val got = ids.map { id -> async { runCatching { withTimeout(TUBE_MS) { site(id) } } } }.awaitAll()
        if (got.all { it.isFailure }) throw got[0].exceptionOrNull()!!
        if (got.none { r -> r.getOrNull()?.let(::tubeLogged) == true })
            throw YtError("YouTube не принял вход: войдите на телефоне ещё раз", 401)
        val (home, subs, history, lists, later) = got.map { it.getOrNull()?.let(::tubeCards) }
        tubeRows(home, subs, history, lists, later)
    }

    private suspend fun site(id: String) = tube.browse(YouTubeClient.WEB, id, setLogin = logged).bodyAsText()

    override fun tubeList(id: String): List<Track> = ask {
        tubeCards(site("VL$id")).videos.map { v -> Track(v.id, v.title, v.sub, v.count, v.thumb, video = true) }
    }

    override fun clip(t: Track): String {
        if (t.video) return t.id
        val found = ask { tube.searchPage("${t.artist} ${t.title}", SearchFilter.VIDEOS) }.items
        return clipOf(t, songs(found.filter { v -> v is SongItem && v.musicVideoType == "MUSIC_VIDEO_TYPE_OMV" }))
    }

    override fun search(q: String): Found = ask {
        val songs = songs(tube.searchPage(q, SearchFilter.SONGS).items).take(20)
        val videos = songs(tube.searchPage(q, SearchFilter.VIDEOS).items).take(20)
        val lists = tube.searchPage(q, SearchFilter.FEATURED_PLAYLISTS).items.filterIsInstance<PlaylistItem>()
            .filter { p -> validId(p.playlistId) }.take(10).map { p -> PlaylistRef(p.playlistId, p.title, countOf(p.subtitle), p.thumbnail) }
        Found(songs, videos, lists)
    }

    override fun audio(videoId: String): Media = ask {
        val s = extractor.extract(
            videoId,
            ContentHints().withStreamCapabilities(allowHls = false, allowSabr = false),
            audioQuality = AudioQuality.MP4,
        ) ?: throw YtError("трек недоступен")
        if (s.mimeType?.startsWith("audio/mp4") != true) throw YtError("у трека нет AAC")
        Media(s.audioUrl, s.contentLengthBytes ?: -1, s.headers)
    }

    // The video's formats from YouTube's visionOS client (direct URLs, H.264 among them; InnerTubeX's extractor picks
    // AV1 or VP9 when let pick, which the head unit cannot decode): with the visitor data and a playback nonce, as
    // YouTube's players ask (without them: "confirm you are not a bot", or 403 after the first pieces).
    override fun video(videoId: String, maxHeight: Int): VideoMedia = ask {
        val c = YouTubeClient.VISIONOS
        val vd = visitor ?: tube.fetchFreshVisitorData().also { visitor = it }
        val json = tube.player(c, videoId, requestVisitorData = vd).bodyAsText()
        val pick = pickVideo(json, maxHeight) ?: throw YtError(playReason(json)?.let { "YouTube: $it" } ?: "нет видео H.264 для ГУ")
        val h = mapOf("User-Agent" to c.userAgent)
        val cpn = "&cpn=" + nonce()
        VideoMedia(Media(pick.videoUrl + cpn, pick.videoLen, h), Media(pick.audioUrl + cpn, pick.audioLen, h), pick.width, pick.height)
    }

    @Volatile private var visitor: String? = null

    // About every fifth guest YouTube hands out (measured 2026-12-28: 4 of 18) gets only the first part of a file, then
    // 403 for every address; kept till the app's restart, it broke nearly every video. Another one, for the songs too.
    override fun refused() {
        runCatching { ask { tube.fetchFreshVisitorData() } }.getOrNull()?.let { visitor = it }
    }

    override fun rate(videoId: String, rating: Int) {
        ask {
            when (rating) {
                1 -> tube.likeVideo(YouTubeClient.WEB_REMIX, videoId)
                -1 -> tube.dislikeVideo(YouTubeClient.WEB_REMIX, videoId)
                else -> tube.unlikeVideo(YouTubeClient.WEB_REMIX, videoId)
            }
        }
    }

    override fun artist(id: String): Shelf = ask {
        val page = tube.artistPage(id) ?: throw YtError("исполнитель не найден", 404)
        Shelf(page.artist.title, songs(page.sections.flatMap { s -> s.items }).take(50))
    }

    override fun album(id: String): Shelf = ask {
        val page = tube.albumPage(id) ?: throw YtError("альбом не найден", 404)
        val by = page.album.artists?.joinToString(", ") { a -> a.name }.orEmpty()   // (the songs' "artists" there: plays)
        val byId = page.album.artists?.firstOrNull()?.id?.takeIf { validId(it) } ?: ""
        Shelf(page.album.title, songs(page.songs).map { t ->
            if (by.isEmpty()) t else t.copy(artist = by, artistId = byId, albumId = t.albumId.ifEmpty { id })
        },
            page.album.playlistId?.takeIf { validId(it) } ?: "")
    }

    override fun follow(id: String, on: Boolean) {
        ask {
            if (on) tube.subscribeChannel(YouTubeClient.WEB_REMIX, id) else tube.unsubscribeChannel(YouTubeClient.WEB_REMIX, id)
        }
    }

    private fun songs(items: List<YTItem>) = items.filterIsInstance<SongItem>().filter { s -> validId(s.id) }.map { s ->
        Track(
            s.id, s.title, s.artists.joinToString(", ") { a -> a.name }, s.durationSeconds ?: 0, s.thumbnail,
            s.artists.firstOrNull()?.id?.takeIf { validId(it) } ?: "", s.album?.id?.takeIf { validId(it) } ?: "",
            s.musicVideoType.let { v -> v != null && v != "MUSIC_VIDEO_TYPE_ATV" },
        )
    }
}

/** Главная's rows: YouTube's own (3 with playlists), the new albums, the charts, then the moods and the genres. */
fun homeRows(own: List<HomeRow>, new: List<HomeRow>, charts: List<HomeRow>, moods: List<HomeRow>): List<HomeRow> {
    fun full(r: List<HomeRow>, least: Int) = r.filter { it.cards.size >= least && it.title.isNotEmpty() }.map { HomeRow(it.title, it.cards.take(ROW_CARDS)) }
    return full(own, 3).take(OWN_ROWS) + full(new, 3).take(1) + full(charts, 1).take(1) + full(moods, 1).take(2)
}

/** The lists' heads, as many of each as makes about `max` of them all (each once), in the lists' order. */
fun evenly(lists: List<List<PlaylistRef>>, max: Int): List<PlaylistRef> {
    var each = 1
    fun pick(n: Int) = lists.flatMap { it.take(n) }.distinctBy { it.id }
    while (each < max && pick(each).size < max) each++
    return pick(each).take(max)
}

/** A list's subtitle's count ("Плейлист • 25 треков", "Playlist • 1,234 songs"): its last number, -1 none. */
fun countOf(sub: String?): Int =
    Regex("""(\d[\d\s,. ]*)""").findAll(sub ?: "").lastOrNull()?.value?.filter { it.isDigit() }?.toIntOrNull() ?: -1

/** The account's name from account_menu's answer (its first accountName run), null - none. */
fun accountName(json: String): String? =
    Regex(""""accountName"\s*:\s*\{\s*"runs"\s*:\s*\[\s*\{\s*"text"\s*:\s*"((?:[^"\\]|\\.)*)"""").find(json)?.groupValues?.get(1)
        ?.let { kotlinx.serialization.json.Json.decodeFromString<String>("\"$it\"") }
