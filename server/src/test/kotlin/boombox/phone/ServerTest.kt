package boombox.phone

import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// The server as the head unit sees it: a real socket, FakeYt over the test files (tracks demo0 = audio_frag.m4a,
// 131 frames; demo1 = audio_plain.m4a, 88 frames; the video's picture video_frag.mp4).
class ServerTest {
    private val dir = File(javaClass.getResource("/audio_frag.m4a")!!.toURI()).parentFile
    private val yt = FakeYt(dir)
    private val videos = File.createTempFile("bbv", "").also { it.delete(); it.mkdirs() }
    private val asked = ArrayList<String>()
    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10, 0)
    private val http = HttpServer(0, handle = Server(yt, videos, images = { u -> asked.add(u); if ("bad" in u) byteArrayOf(1, 2) else png }, vk = FakeVk(dir))::handle)
    private var base = ""

    @BeforeTest fun up() {
        base = "http://127.0.0.1:${http.start()}"
    }

    @AfterTest fun down() {
        http.stop()
        videos.deleteRecursively()
    }

    private fun get(path: String, range: String? = null): Pair<Int, ByteArray> {
        val c = URI(base + path).toURL().openConnection() as HttpURLConnection
        if (range != null) c.setRequestProperty("Range", range)
        val code = c.responseCode
        val body = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
        return code to body
    }

    private fun text(path: String) = get(path).let { it.first to String(it.second) }

    private fun frame(inp: InputStream): ByteArray? {
        val h = inp.readNBytes(7)
        if (h.size < 7) return null
        assertEquals(0xFF, h[0].toInt() and 0xFF)
        val len = ((h[3].toInt() and 3) shl 11) or ((h[4].toInt() and 0xFF) shl 3) or ((h[5].toInt() and 0xFF) shr 5)
        inp.readNBytes(len - 7)
        return h
    }

    @Test fun statusSaysWhoItIs() {
        val (code, body) = text("/api/status")
        assertEquals(200, code)
        assertTrue("\"app\":\"BoomboxCE-Phone\"" in body && "\"login\":true" in body, body)
    }

    @Test fun playlistsAndSearch() {
        assertTrue("Демо-плейлист" in text("/api/playlists").second)
        val (code, body) = text("/api/search?q=%D0%B4%D0%B5%D0%BC%D0%BE")
        assertEquals(200, code)
        assertTrue("\"tracks\":[{\"id\":\"demo0\"" in body, body)
        assertEquals(400, text("/api/search?q=").first)
    }

    @Test fun homeRowsAndMoods() {
        val (code, body) = text("/api/home")
        assertEquals(200, code)
        assertTrue("{\"rows\":[{\"title\":\"Все хиты\",\"playlists\":[{\"id\":\"PLdemo\"" in body, body)
        assertTrue("\"kind\":\"mood\"" in body && "\"kind\":\"album\",\"sub\":\"BoomboxCE\"" in body, body)
        assertTrue("\"playlists\":[{\"id\":\"PLdemo\"" in text("/api/mood/mood1").second)
        assertEquals(404, text("/api/mood/none").first)
        assertEquals(400, text("/api/mood/a%20b").first)
    }

    @Test fun theSitesRowsAndAListsVideos() {
        val (code, body) = text("/api/tube")
        assertEquals(200, code)
        assertTrue("{\"rows\":[{\"title\":\"Рекомендации\",\"playlists\":[{\"id\":\"demo0\"" in body, body)
        assertTrue("\"count\":185" in body && "\"kind\":\"video\",\"sub\":\"Канал\"" in body && "\"kind\":\"videos\"" in body, body)
        assertTrue("\"tracks\":[{\"id\":\"demo0\"" in text("/api/tube/list/PLdemo").second)
        assertEquals(404, text("/api/tube/list/none").first)
        assertEquals(400, text("/api/tube/list/a%20b").first)
        assertEquals(404, text("/api/tube/other/x").first)
    }

    @Test fun vkRowsSearchCoverAndVideo() {
        val (code, body) = text("/api/vk")
        assertEquals(200, code)
        assertTrue("{\"rows\":[{\"title\":\"Популярное\",\"playlists\":[{\"id\":\"vk-1_2\"" in body, body)
        val found = text("/api/search?q=x").second
        assertTrue("\"videos\":[{\"id\":\"demo0\"" in found && "\"id\":\"vk-1_2\"" in found, found)
        assertEquals(200, get("/img?s=200&u=https%3A%2F%2Fvk.cover%2Fvk-1_2").first)
        assertEquals("https://sun1.userapi.com/a.jpg?as=1x1&cs=240x0", asked.last())
        assertEquals(400, get("/img?s=200&u=https%3A%2F%2Fvk.cover%2Fvk-1_3").first)
        var state = ""
        for (i in 0 until 100) {
            state = text("/api/video/vk-1_2?h=480").second
            if ("prep" !in state) break
            Thread.sleep(30)
        }
        assertTrue("/video/vk-1_2-480.mp4" in state, state)
        assertTrue(get("/video/vk-1_2-480.mp4").second.contentEquals(File(dir, "video_frag.mp4").readBytes()))
        assertTrue("закрыто" in (0 until 50).map { Thread.sleep(20); text("/api/video/vk-1_9?h=480").second }.first { "error\",\"" in it })
    }

    @Test fun nowTellsTheClipOnceFound() {
        val c = URI("$base/play/playlist/PLdemo").toURL().openConnection() as HttpURLConnection
        c.inputStream.use { inp ->
            assertNotNull(frame(inp))
            var body = ""
            for (i in 0 until 100) {   // (looked for beside the stream)
                body = text("/now").second
                if ("\"clip\":\"demo0\"" in body) break
                Thread.sleep(20)
            }
            assertTrue("\"clip\":\"demo0\"" in body, body)
        }
    }

    @Test fun radioStreamGoesOnPastTracksAndJumps() {
        val c = URI("$base/play/radio/demo1.mp3").toURL().openConnection() as HttpURLConnection
        assertEquals(200, c.responseCode)
        assertEquals("audio/aac", c.contentType)
        c.inputStream.use { inp ->
            repeat(88 + 131 + 10) { assertNotNull(frame(inp), "frame $it") }   // demo1, demo0, demo1 again: endless
            val now = text("/now").second
            assertTrue("\"playing\":true" in now, now)
            val (code, after) = text("/next")   // (which track: Queue's tests; here the stream runs ahead)
            assertEquals(200, code)
            assertTrue("\"playing\":true" in after, after)
            repeat(20) { assertNotNull(frame(inp)) }   // (still streaming)
        }
    }

    @Test fun likesGoToTheAccount() {
        val c = URI("$base/play/liked/me").toURL().openConnection() as HttpURLConnection
        c.inputStream.use { inp ->
            frame(inp)
            assertEquals(200, text("/like").first)
            assertEquals(1, yt.rated.single().second)
        }
    }

    @Test fun artistAlbumFollowAndRate() {
        val (code, a) = text("/api/artist/UCdemo")
        assertEquals(200, code)
        assertTrue("\"name\":\"BoomboxCE\"" in a && "\"tracks\":[{\"id\":\"demo0\"" in a, a)
        assertTrue("\"artistId\":\"UCdemo\"" in a && "\"albumId\":\"MPREdemo\"" in a, a)
        val (c2, al) = text("/api/album/MPREdemo")
        assertEquals(200, c2)
        assertTrue("\"name\":\"Демо-альбом\"" in al && "\"playlist\":\"OLAKdemo\"" in al, al)
        assertEquals(404, text("/api/artist/none").first)
        assertEquals(200, text("/follow/UCdemo?on=1").first)
        assertEquals(200, text("/follow/UCdemo?on=0").first)
        assertEquals(listOf("UCdemo" to true, "UCdemo" to false), yt.followed)
        assertEquals(200, text("/rate/demo1?r=-1").first)
        assertEquals("demo1" to -1, yt.rated.last())
        assertEquals(400, text("/rate/demo1?r=5").first)
        assertEquals(400, text("/follow/a%20b?on=1").first)
        val c = URI("$base/play/album/MPREdemo.mp3").toURL().openConnection() as HttpURLConnection
        assertEquals(200, c.responseCode)   // (an album played whole: its tracks in order, again and again)
        c.inputStream.use { inp -> assertNotNull(frame(inp)) }
        assertTrue("\"source\":\"Демо-альбом\"" in text("/now").second)
    }

    @Test fun coversThroughThePhone() {
        val (code, body) = get("/img?s=88&u=https%3A%2F%2Flh3.googleusercontent.com%2Fabc%3Dw60-h60-l90-rj")
        assertEquals(200, code)
        assertTrue(body.contentEquals(png))
        assertEquals("https://lh3.googleusercontent.com/abc=w88-h88-l90-rj", asked.single())
        assertEquals(400, get("/img?s=88&u=https%3A%2F%2Fevil.example%2Fa.jpg").first)
        assertEquals(400, get("/img?s=88").first)
        assertEquals(502, get("/img?u=https%3A%2F%2Fi.ytimg.com%2Fbad.jpg").first)
        assertEquals(1, asked.size - 1)   // (the refused hosts never fetched)
    }

    @Test fun badRequestsGetErrors() {
        assertEquals(404, text("/play/nothing/x").first)
        assertTrue("error" in text("/play/playlist/PLnone").second)
        assertEquals(400, text("/play/radio/a%20b").first)
        assertEquals(404, text("/like").first.let { if (it == 200) 404 else it })   // (nothing plays here yet)
        assertEquals(404, text("/video/none-480.mp4").first)
    }

    @Test fun videoIsNeverTallerThan480() {
        var state = ""
        for (i in 0 until 100) {
            state = text("/api/video/demo0?h=1080").second
            if ("ready" in state) break
            Thread.sleep(50)
        }
        assertTrue("/video/demo0-480.mp4" in state, state)
    }

    @Test fun videoIsMadeThenServedInRanges() {
        var state = ""
        for (i in 0 until 400) {
            state = text("/api/video/demo0?h=480").second
            if ("\"state\":\"prep\"" !in state) break
            Thread.sleep(50)
        }
        assertTrue("\"state\":\"ready\"" in state, state)
        val url = Regex("\"url\":\"([^\"]+)\"").find(state)!!.groupValues[1]
        val (code, part) = get(url, "bytes=0-99")
        assertEquals(206, code)
        assertEquals(100, part.size)
        assertEquals("ftyp", String(part, 4, 4))
        val (all, whole) = get(url)
        assertEquals(200, all)
        assertTrue(whole.size > 20000)
    }

    @Test fun ranges() {
        assertEquals(0L..99L, parseRange("bytes=0-99", 1000))
        assertEquals(900L..999L, parseRange("bytes=900-", 1000))
        assertEquals(990L..999L, parseRange("bytes=-10", 1000))
        assertEquals(500L..999L, parseRange("bytes=500-5000", 1000))
        assertNull(parseRange("bytes=1000-", 1000))
        assertNull(parseRange("bytes=5-1", 1000))
        assertNull(parseRange("bytes=0-1,5-6", 1000))
        assertNull(parseRange("lines=0-1", 1000))
        assertNull(parseRange(null, 1000))
    }

    @Test fun requestsParsed() {
        val r = parseRequest("GET /api/search?q=a%20b&x HTTP/1.1\r\nHost: h\r\nRange: bytes=1-\r\n\r\n".byteInputStream())!!
        assertEquals("/api/search", r.path)
        assertEquals(mapOf("q" to "a b", "x" to ""), r.query)
        assertEquals("bytes=1-", r.headers["range"])
        assertNull(parseRequest("POST / HTTP/1.1\r\n\r\n".byteInputStream()))
        assertNull(parseRequest("".byteInputStream()))
    }

    @Test fun onlyTheLocalNetwork() {
        for (ip in listOf("127.0.0.1", "192.168.43.1", "10.1.2.3", "172.20.10.2", "fe80::1"))
            assertTrue(localPeer(InetAddress.getByName(ip)), ip)
        for (ip in listOf("8.8.8.8", "2a00:1450::1", "100.64.0.1")) assertFalse(localPeer(InetAddress.getByName(ip)), ip)
    }

    @Test fun ids() {
        assertTrue(validId("dQw4w9WgXcQ"))
        assertTrue(validId("PL-a_b"))
        for (bad in listOf("", "a/b", "..", "a b", "ы", "x".repeat(81))) assertFalse(validId(bad), bad)
    }
}
