// Tube.kt - the YouTube site's own pages (the user 2026-12-23: «там как на главной сайта показываем предложки, подписки,
// история, шортсы, плейлисты, смотреть позже») read from its answers' JSON, and a song's clip picked among YouTube
// Music's videos. The site has several kinds of the same card, old and new, and mixes them: all of them are looked for
// anywhere in the answer, in its order. Pure: InnerTubeYt asks.
package boombox.phone

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A page's cards: videos (kind "video", count: seconds, sub: the channel), shorts (the same), playlists ("videos"). */
data class TubeCards(val videos: List<PlaylistRef>, val shorts: List<PlaylistRef>, val lists: List<PlaylistRef>)

private const val TUBE_CARDS = 24   // (YtHome in BoomboxCE keeps as many)
private val OLD_VIDEOS = setOf("videoRenderer", "gridVideoRenderer", "playlistVideoRenderer", "compactVideoRenderer")
private val LENGTH = Regex("""\d+(:\d\d)+""")

fun tubeCards(json: String): TubeCards {
    val videos = ArrayList<PlaylistRef>()
    val shorts = ArrayList<PlaylistRef>()
    val lists = ArrayList<PlaylistRef>()
    walk(parse(json)) { key, o ->
        when (key) {
            "lockupViewModel" -> lockup(o)?.let { if (it.kind == "video") videos.add(it) else lists.add(it) }
            in OLD_VIDEOS -> oldVideo(o)?.let(videos::add)
            "gridPlaylistRenderer" -> list(o.str("playlistId"), o["title"].text(), o["videoCountText"].text(), null)?.let(lists::add)
            "shortsLockupViewModel" -> short(find(o, "reelWatchEndpoint")?.str("videoId"), find(o, "primaryText").text())?.let(shorts::add)
            "reelItemRenderer" -> short(o.str("videoId"), o["headline"].text())?.let(shorts::add)
            "adSlotRenderer" -> {}
            else -> return@walk false
        }
        true
    }
    fun once(l: List<PlaylistRef>) = l.filter { validId(it.id) && it.title.isNotEmpty() }.distinctBy { it.id }
    return TubeCards(once(videos), once(shorts), once(lists))
}

/** The answer is the account's (YouTube took the login), not a stranger's page. */
fun tubeLogged(json: String): Boolean {
    var yes = false
    walk(parse(json)) { _, o ->
        if (o.str("key") == "logged_in" && o.str("value") == "1") yes = true
        yes
    }
    return yes
}

/** The section's rows in the user's order; a page that did not come (null) or is empty is left out. */
fun tubeRows(home: TubeCards?, subs: TubeCards?, history: TubeCards?, lists: TubeCards?, later: TubeCards?): List<HomeRow> = listOf(
    HomeRow("Рекомендации", home?.videos.orEmpty()),
    HomeRow("Подписки", subs?.videos.orEmpty()),
    HomeRow("История", history?.videos.orEmpty()),
    HomeRow("Shorts", (home?.shorts.orEmpty() + subs?.shorts.orEmpty()).distinctBy { it.id }),
    HomeRow("Плейлисты", lists?.lists.orEmpty()),
    HomeRow("Смотреть позже", later?.videos.orEmpty()),
).filter { it.cards.isNotEmpty() }.map { HomeRow(it.title, it.cards.take(TUBE_CARDS)) }

/** "1:02:03" - 3723; not a length ("LIVE") - 0. */
fun seconds(s: String): Int = if (LENGTH.matches(s)) s.split(':').fold(0) { a, p -> a * 60 + p.toInt() } else 0

private fun video(id: String?, title: String, length: Int, who: String): PlaylistRef? =
    if (id == null || length <= 0) null   // (no length: a live stream or one to come - the unit plays files)
    else PlaylistRef(id, title, length, "https://i.ytimg.com/vi/$id/mqdefault.jpg", "video", who)

private fun short(id: String?, title: String): PlaylistRef? =
    id?.let { PlaylistRef(it, title, -1, "https://i.ytimg.com/vi/$it/mqdefault.jpg", "video", "Shorts") }

private fun list(id: String?, title: String, count: String, thumb: String?): PlaylistRef? =
    id?.let { PlaylistRef(it, title, countOf(count), thumb, "videos") }

private fun lockup(o: JsonObject): PlaylistRef? {
    val id = o.str("contentId")
    val meta = find(o, "lockupMetadataViewModel")
    val title = meta?.get("title").text()
    val badges = ArrayList<String>()
    walk(o["contentImage"]) { key, b -> (key == "thumbnailBadgeViewModel").also { if (it) badges.add(b["text"].text()) } }
    if (o.str("contentType") == "LOCKUP_CONTENT_TYPE_VIDEO")
        return video(id, title, badges.maxOfOrNull(::seconds) ?: 0, firstPart(meta))
    var thumb: String? = null
    walk(o["contentImage"]) { _, s -> (thumb != null || s.str("url") != null).also { if (thumb == null) thumb = s.str("url") } }
    return list(id, title, badges.firstOrNull { countOf(it) >= 0 }.orEmpty(), thumb)
}

private fun firstPart(meta: JsonObject?): String {   // the channel: the first word of the card's small print
    val rows = find(meta, "contentMetadataViewModel")?.get("metadataRows") as? JsonArray
    val parts = (rows?.firstOrNull() as? JsonObject)?.get("metadataParts") as? JsonArray
    return (parts?.firstOrNull() as? JsonObject)?.get("text").text()
}

private fun oldVideo(o: JsonObject): PlaylistRef? {
    val length = o["lengthText"].text().ifEmpty { find(o, "thumbnailOverlayTimeStatusRenderer")?.get("text").text() }
    val who = o["shortBylineText"].text().ifEmpty { o["ownerText"].text() }
    return video(o.str("videoId"), o["title"].text(), seconds(length), who)
}

private fun parse(json: String): JsonElement? = runCatching { Json.parseToJsonElement(json) }.getOrNull()

private fun JsonObject.str(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

/** YouTube's texts: "x", {content: x}, {simpleText: x}, {runs: [{text: x}...]}. */
private fun JsonElement?.text(): String = when (this) {
    is JsonPrimitive -> contentOrNull.orEmpty()
    is JsonObject -> str("content") ?: str("simpleText")
        ?: (this["runs"] as? JsonArray)?.joinToString("") { (it as? JsonObject)?.str("text").orEmpty() }.orEmpty()
    else -> ""
}

/** Every object under e with its key ("" in a list), in order; take: true - not looked into further. */
private fun walk(e: JsonElement?, key: String = "", take: (String, JsonObject) -> Boolean) {
    when (e) {
        is JsonObject -> if (!take(key, e)) e.forEach { (k, v) -> walk(v, k, take) }
        is JsonArray -> e.forEach { walk(it, key, take) }
        else -> {}
    }
}

private fun find(e: JsonElement?, key: String): JsonObject? {   // the first object of that key
    var got: JsonObject? = null
    walk(e) { k, o ->
        if (got == null && k == key) got = o
        got != null
    }
    return got
}

// ---- a song's clip
private val BRACKETS = Regex("""[(\[][^)\]]*[)\]]""")
private val OTHER = Regex("""live|remix|acoustic|cover|karaoke|instrumental|slowed|sped|reverb|концерт|ремикс|караоке|акустик|кавер""")

private fun plain(s: String) = s.lowercase().replace('ё', 'е').replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()

private fun marks(title: String) = OTHER.findAll(title.lowercase()).map { it.value }.toSet()

/** The song's own clip among the official videos found for it (YouTube Music tells no tie between them): the same
 *  artist, the same name apart from what is in brackets, the same performance (no live one, no remix); "" - none. */
fun clipOf(song: Track, videos: List<Track>): String {
    val name = plain(song.title.replace(BRACKETS, " "))
    val artists = song.artist.split(", ").map(::plain).filter { it.isNotEmpty() }
    if (name.isEmpty()) return ""
    return videos.firstOrNull { v ->
        val by = v.artist.split(", ").map(::plain)
        val same = song.artistId.isNotEmpty() && v.artistId == song.artistId || artists.any { it in by }
        val bare = plain(v.title.replace(BRACKETS, " "))
        same && (bare == name || (artists + by).any { bare == "$it $name" }) && marks(v.title) == marks(song.title)
    }?.id ?: ""
}
