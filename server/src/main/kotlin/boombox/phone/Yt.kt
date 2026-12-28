// Yt.kt - what BoomboxCE Phone asks of YouTube Music, in its own words (the server, the queues and the tests see only
// this; InnerTubeYt does it with InnerTubeX, FakeYt in the tests and the PC's demo).
package boombox.phone

import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

data class Track(
    val id: String, val title: String, val artist: String, val durationS: Int, val thumb: String? = null,
    /** Its first artist's page (YouTube's browse id, UC...) and its album's (MPRE...), "" - none. */
    val artistId: String = "", val albumId: String = "",
    /** It is a video itself (YouTube Music plays clips among songs), not a song with a still cover. */
    val video: Boolean = false,
)

/** An artist's or an album's page: its name, its tracks; an album's playlist (to play it whole), "" none. */
data class Shelf(val name: String, val tracks: List<Track>, val playlist: String = "")

data class PlaylistRef(
    val id: String, val title: String, val count: Int = -1, val thumb: String? = null,
    /** What the card opens: "playlist" and "album" play (/play/<kind>/<id>), "mood" - a list of playlists (Yt.mood);
     *  the YouTube site's: "video" plays (count: its length, s; sub: its channel), "videos" - a playlist's (Yt.tubeList). */
    val kind: String = "playlist", val sub: String = "",
)

/** A row of Главная: YouTube Music's own playlists, new albums, charts, moods, genres. */
data class HomeRow(val title: String, val cards: List<PlaylistRef>)

data class Found(val tracks: List<Track>, val videos: List<Track>, val playlists: List<PlaylistRef>)

/** A queue's next tracks from YouTube (a radio's continuation), null - none. */
fun interface More {
    fun next(): Page?
}

data class Page(val tracks: List<Track>, val more: More?)

/** A media file on YouTube's servers: read in bounded pieces (`range=`), as YouTube's own players do; byHeader: another
 *  site's, asked with the usual Range header. */
data class Media(val url: String, val length: Long, val headers: Map<String, String> = emptyMap(), val byHeader: Boolean = false)

data class VideoMedia(val video: Media, val audio: Media, val width: Int, val height: Int)

interface Yt {
    /** The account's name, null - not logged in. */
    fun account(): String?
    fun playlists(): List<PlaylistRef>
    fun liked(): List<Track>
    fun playlist(id: String): List<Track>
    /** The track and its radio after it (YouTube's «радио по треку»: RDAMVM<id>). */
    fun radio(videoId: String): Page
    /** «Моя волна»: a radio from what the user likes (not logged in: from YouTube Music's home). */
    fun mix(): Page
    fun search(q: String): Found
    /** YouTube Music's rows (the user 2026-12-23: the same kinds of playlists as Yandex has); empty ones left out. */
    fun home(): List<HomeRow>
    /** A mood's or a genre's playlists (a "mood" card's id). */
    fun mood(id: String): List<PlaylistRef>
    /** The YouTube site's rows: recommended, subscriptions, history, shorts, playlists, watch later (login needed). */
    fun tube(): List<HomeRow>
    /** A playlist's videos (a "videos" card's id). */
    fun tubeList(id: String): List<Track>
    /** The video's id to watch for the song (its clip; a video: itself), "" - none. */
    fun clip(t: Track): String
    fun audio(videoId: String): Media
    fun video(videoId: String, maxHeight: Int): VideoMedia
    /** A file of theirs was refused (403): the next address is asked for as another guest. */
    fun refused() {}
    /** rating: 1 like, -1 dislike, 0 neither. */
    fun rate(videoId: String, rating: Int)
    fun artist(id: String): Shelf
    fun album(id: String): Shelf
    /** The artist followed (YouTube: the channel subscribed) or not. */
    fun follow(id: String, on: Boolean)
}

class YtError(msg: String, val status: Int = 502) : Exception(msg)

const val YT_MS = 20000L
const val YT_SILENT = "YouTube не открывается с телефона: проверьте его интернет или попробуйте другую сеть"

/** A question to YouTube with an end to its waiting: a network that swallows YouTube's packets used to hold the
 *  server's threads for minutes (the user's phone 2026-12-23). */
fun <T> ask(ms: Long = YT_MS, block: suspend CoroutineScope.() -> T): T = try {
    runBlocking { withTimeout(ms, block) }
} catch (e: TimeoutCancellationException) {
    throw YtError(YT_SILENT, 504)
} catch (e: IOException) {
    throw YtError(YT_SILENT, 504)
}
