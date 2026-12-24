// Vk.kt - VK Video for the head unit (the user 2026-12-23: «ВК видео делай, попробуем»), as its site shows it to a guest:
// the site's own API with the token it gives to anybody not logged in (vkvideo.ru's web client, its number and word are
// in the page's script). The sections' pages, the search, a video's ready MP4 (H.264 + AAC, the moov first: nothing to
// join). Undocumented: a change of the site can break it. Ids: "vk<owner>_<id>[_<key>]", so /api/video knows them.
package boombox.phone

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream

/** A ready file and its length in seconds. */
class VkVideo(val media: Media, val seconds: Int)

interface Vk {
    fun rows(): List<HomeRow>
    fun search(q: String): List<PlaylistRef>
    fun video(id: String, maxHeight: Int): VkVideo
    /** The picture's address of a card shown (its "https://vk.cover/<id>"), null - not known. */
    fun cover(id: String): String?
}

const val VK_COVER = "https://vk.cover/"   // (VK's own addresses are longer than the unit keeps)

private const val CLIENT = "52461373"
private const val CLIENT_WORD = "o557NLIkAErNhakXrQ7A"
private const val API = "https://api.vkvideo.ru/method/"
private const val AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0 Safari/537.36"
private const val VK_CARDS = 24
private const val COVERS = 1000

// The sections shown, by the site's addresses, in this order
private val SECTIONS = listOf("" to "Популярное", "automotive" to "Авто", "music" to "Музыка", "interview" to "Интервью и шоу",
    "tourisme" to "Путешествия", "technology" to "Технологии", "cooking" to "Еда", "culture" to "Культура")
private val REF = Regex("""vk(-?\d+_\d+(?:_[A-Za-z0-9]+)?)""")
private val PICTURES = listOf(".userapi.com", ".vkuserphoto.ru", ".okcdn.ru")
private const val COVER_W = 320   // (the unit's card)

/** VK's own "<owner>_<id>[_<key>]" of our id, null - another site's. */
fun vkRef(id: String): String? = REF.matchEntire(id)?.groupValues?.get(1)

/** The picture at a width near px (where the address can be asked for one: "as=" its sizes); null - not VK's. */
fun vkCover(url: String, px: Int): String? {
    val u = runCatching { URI(url) }.getOrNull()
    val host = u?.host?.lowercase() ?: return null
    if (u.scheme != "https" || u.userInfo != null || u.port != -1 || PICTURES.none { host.endsWith(it) }) return null
    if ("as=" !in url || "cs=" in url) return url
    return "$url&cs=${if (px <= 240) 240 else 360}x0"
}

private fun parse(json: String) = runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull()
private fun JsonElement?.at(key: String) = (this as? JsonObject)?.get(key)
private fun JsonElement?.list() = (this as? JsonArray).orEmpty()
private fun JsonElement?.str(key: String) = (at(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonElement?.int(key: String) = (at(key) as? JsonPrimitive)?.intOrNull ?: 0

/** The smallest not narrower than the unit's card, a wide one before a square one (a big one is a megabyte). */
private fun picture(all: List<JsonElement>) =
    (all.filter { it.int("width") >= COVER_W }.minWithOrNull(compareBy({ it.int("width") }, { it.int("height") })) ?: all.maxByOrNull { it.int("width") }).str("url")

/** A page's or a search's videos: the found first, then the others there; live ones left out. */
fun vkCards(json: String): List<PlaylistRef> {
    val r = parse(json).at("response")
    val names = r.at("groups").list().associate { "-" + it.str("id") to it.str("name") } +
        r.at("profiles").list().associate { it.str("id") to (it.str("first_name") + " " + it.str("last_name")).trim() }
    return (r.at("catalog_videos").list().map { it.at("video") } + r.at("videos").list()).mapNotNull { v ->
        val key = v.str("access_key").let { if (it.isEmpty()) "" else "_$it" }
        val id = "vk${v.str("owner_id")}_${v.str("id")}$key"
        if (vkRef(id) == null || v.int("duration") <= 0 || v.int("live") != 0) null
        else PlaylistRef(id, v.str("title"), v.int("duration"), picture(v.at("image").list()),
            "video", names[v.str("owner_id")] ?: "VK Видео")
    }.distinctBy { it.id }
}

/** The tallest MP4 not over maxHeight and the video's seconds. */
fun vkFile(json: String, maxHeight: Int): Pair<String, Int> {
    val v = parse(json).at("response").at("items").list().firstOrNull() ?: throw YtError("VK: видео не найдено или закрыто", 404)
    val files = (v.at("files") as? JsonObject).orEmpty().keys.filter { it.startsWith("mp4_") }.mapNotNull { k -> k.substring(4).toIntOrNull() }
    val h = files.filter { it <= maxHeight }.maxOrNull() ?: throw YtError("VK не даёт этот ролик без входа")
    return v.at("files").str("mp4_$h") to v.int("duration")
}

class VkWeb(private val post: (String, Map<String, String>) -> String = ::vkPost) : Vk {
    private var token = ""
    private var until = 0L
    private val covers = LinkedHashMap<String, String>()

    @Synchronized private fun token(bad: String = ""): String {
        if (token.isEmpty() || token == bad || System.currentTimeMillis() / 1000 > until - 60) {
            val d = parse(post("https://login.vk.ru/?act=get_anonym_token", mapOf("client_id" to CLIENT, "client_secret" to CLIENT_WORD,
                "scopes" to "video_anonymous", "isApiOauthAnonymEnabled" to "false", "version" to "1", "app_id" to CLIENT))).at("data")
            token = d.str("access_token").ifEmpty { throw YtError("VK не пустил гостя") }
            until = (d.at("expires") as? JsonPrimitive)?.longOrNull ?: 0
        }
        return token
    }

    private fun api(method: String, args: Map<String, String>, again: String = ""): String {
        val t = token(again)
        val body = post("$API$method?v=5.293&client_id=$CLIENT", args + mapOf("access_token" to t, "lang" to "ru"))
        val e = parse(body).at("error") ?: return body
        if (e.int("error_code") == 5 && again.isEmpty()) return api(method, args, t)   // (the token's time is over)
        throw YtError("VK: ${e.str("error_msg")}")
    }

    private fun shown(cards: List<PlaylistRef>) = synchronized(covers) {
        cards.map { c ->
            covers[c.id] = c.thumb.orEmpty()
            if (covers.size > COVERS) covers.remove(covers.keys.first())
            c.copy(thumb = VK_COVER + c.id)
        }
    }

    override fun cover(id: String) = synchronized(covers) { covers[id] }?.ifEmpty { null }

    override fun rows(): List<HomeRow> {
        val all = parse(api("catalog.getVideo", mapOf("need_blocks" to "0"))).at("response").at("catalog").at("sections").list()
            .associate { it.str("url").substringAfter("vkvideo.ru", "?").trim('/') to it.str("id") }
        val pool = Executors.newFixedThreadPool(4)
        try {
            return SECTIONS.filter { it.first in all }.map { (at, name) ->
                CompletableFuture.supplyAsync({
                    HomeRow(name, runCatching { vkCards(api("catalog.getSection", mapOf("section_id" to all.getValue(at)))) }.getOrDefault(emptyList()))
                }, pool)
            }.map { it.join() }.filter { it.cards.isNotEmpty() }.map { HomeRow(it.title, shown(it.cards.take(VK_CARDS))) }
                .ifEmpty { throw YtError("VK Видео ничего не показал") }
        } finally {
            pool.shutdownNow()
        }
    }

    override fun search(q: String) = shown(vkCards(api("catalog.getVideoSearchWeb2", mapOf("q" to q,
        "screen_ref" to "search_video_service", "input_method" to "keyboard_search_button"))).take(VK_CARDS))

    override fun video(id: String, maxHeight: Int): VkVideo {
        val (url, s) = vkFile(api("video.get", mapOf("videos" to (vkRef(id) ?: throw YtError("не тот id", 400)))), maxHeight)
        val head = mapOf("User-Agent" to AGENT)   // (the address is for the browser that asked)
        return VkVideo(Media(url, fileLength(url, head), head, byHeader = true), s)
    }
}

private fun open(url: String, headers: Map<String, String>) = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
    connectTimeout = 6000
    readTimeout = 15000
    headers.forEach { (k, v) -> setRequestProperty(k, v) }
}

private fun fileLength(url: String, headers: Map<String, String>): Long {
    val c = open(url, headers + ("Range" to "bytes=0-0"))
    try {
        if (c.responseCode != 206) throw IOException("VK: ответ ${c.responseCode}")
        return c.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: throw IOException("VK: нет длины видео")
    } finally {
        c.disconnect()
    }
}

private fun vkPost(url: String, form: Map<String, String>): String {
    val c = open(url, mapOf("User-Agent" to AGENT, "Origin" to "https://vkvideo.ru", "Referer" to "https://vkvideo.ru/", "Accept-Encoding" to "gzip",
        "Content-Type" to "application/x-www-form-urlencoded"))
    try {
        c.doOutput = true
        c.outputStream.use { o -> o.write(form.entries.joinToString("&") { it.key + "=" + URLEncoder.encode(it.value, "UTF-8") }.toByteArray()) }
        if (c.responseCode != 200) throw IOException("VK: ответ ${c.responseCode}")
        val s = if (c.contentEncoding == "gzip") GZIPInputStream(c.inputStream) else c.inputStream
        return s.use { String(it.readBytes()) }
    } finally {
        c.disconnect()
    }
}
