package boombox.phone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YtPartsTest {
    @Test fun imageUrls() {
        assertEquals("https://lh3.googleusercontent.com/x=w120-h120-l90-rj", imageUrl("https://lh3.googleusercontent.com/x=w60-h60-l90-rj", 120))
        assertEquals("https://yt3.ggpht.com/a/b=w800-h800-l90-rj", imageUrl("https://yt3.ggpht.com/a/b", 5000))
        assertEquals("https://i.ytimg.com/vi/abc/mqdefault.jpg?x=1", imageUrl("https://i.ytimg.com/vi_webp/abc/mqdefault.webp?x=1", 88))
        assertNull(imageUrl("http://i.ytimg.com/vi/a/b.jpg", 88), "not https")
        assertNull(imageUrl("https://ytimg.com.evil.example/a.jpg", 88), "not YouTube's host")
        assertNull(imageUrl("https://u@i.ytimg.com/a.jpg", 88), "no user info")
        assertNull(imageUrl("https://i.ytimg.com:8443/a.jpg", 88), "no port")
        assertNull(imageUrl("not a url %%", 88))
        assertEquals("image/jpeg", imageType(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0)))
        assertNull(imageType(byteArrayOf(0x52, 0x49, 0x46, 0x46, 0, 0, 0, 0, 0x57)), "WebP: not read by the unit")
    }

    private fun fmt(itag: Int, mime: String, h: Int, url: String = "https://r.googlevideo.com/videoplayback?itag=$itag&sig=x",
                    len: String? = "1000", br: Int = 100) =
        """{"itag":$itag,"mimeType":"$mime","height":$h,"width":${h * 16 / 9},"url":"$url",""" +
            (if (len != null) "\"contentLength\":\"$len\"," else "") + "\"bitrate\":$br}"

    private fun player(vararg f: String) = """{"streamingData":{"adaptiveFormats":[${f.joinToString(",")}]}}"""

    @Test fun picksH264AndAac() {
        val av1 = fmt(397, "video/mp4; codecs=\\\"av01.0.04M.08\\\"", 480)
        val vp9 = fmt(244, "video/webm; codecs=\\\"vp9\\\"", 480)
        val avc480 = fmt(135, "video/mp4; codecs=\\\"avc1.4D401E\\\"", 480)
        val avc720 = fmt(136, "video/mp4; codecs=\\\"avc1.4D401F\\\"", 720)
        val avc360 = fmt(134, "video/mp4; codecs=\\\"avc1.4D401E\\\"", 360)
        val aac = fmt(140, "audio/mp4; codecs=\\\"mp4a.40.2\\\"", 0, len = "500")
        val he = fmt(139, "audio/mp4; codecs=\\\"mp4a.40.5\\\"", 0, br = 999)
        val opus = fmt(251, "audio/webm; codecs=\\\"opus\\\"", 0)
        val p = assertNotNull(pickVideo(player(av1, vp9, avc480, avc720, avc360, aac, he, opus), 480))
        assertTrue("itag=135" in p.videoUrl && "itag=140" in p.audioUrl, p.videoUrl + " " + p.audioUrl)
        assertEquals(480, p.height)
        assertEquals(500, p.audioLen)
        assertTrue("itag=134" in assertNotNull(pickVideo(player(avc480, avc360, aac), 400)).videoUrl)
    }

    @Test fun noneWithoutDirectUrlsOrH264() {
        val aac = fmt(140, "audio/mp4", 0)
        assertNull(pickVideo(player(fmt(397, "video/mp4; codecs=\\\"av01\\\"", 480), aac), 480))
        assertNull(pickVideo(player(fmt(135, "video/mp4; codecs=\\\"avc1\\\"", 480, url = "https://x/v?n=abc&itag=135"), aac), 480))
        assertNull(pickVideo(player(fmt(135, "video/mp4; codecs=\\\"avc1\\\"", 480, len = null), aac), 480))
        assertNull(pickVideo(player(fmt(135, "video/mp4; codecs=\\\"avc1\\\"", 480)), 480))   // (no sound)
        assertNull(pickVideo("{}", 480))
        assertNull(pickVideo("not json", 480))
    }

    @Test fun countsOfSubtitles() {
        assertEquals(25, countOf("Плейлист • 25 треков"))
        assertEquals(1234, countOf("Playlist • Someone • 1,234 songs"))
        assertEquals(-1, countOf("Плейлист"))
        assertEquals(-1, countOf(null))
    }

    @Test fun accountNames() {
        assertEquals("Иван \"И\"", accountName("""{"x":1,"accountName":{"runs":[{"text":"Иван \"И\""}]}}"""))
        assertNull(accountName("""{"email":{"runs":[{"text":"a@b"}]}}"""))
    }

    @Test fun queueJumpsAndRefills() {
        val t = (0 until 3).map { Track("t$it", "T$it", "A", 1) }
        val q = Queue("x", "X", Page(t, null), Queue.Refill.LOOP)
        assertEquals("t0", q.current()?.id)
        assertFalse(q.prev())
        val s = q.seq
        assertTrue(q.next())
        assertTrue(q.seq != s)
        assertTrue(q.next(q.seq))
        assertTrue(q.next())   // (the end: again from the start)
        assertEquals("t0", q.current()?.id)
        assertTrue(q.prev())
        assertEquals("t2", q.current()?.id)
        val stale = q.seq - 1
        assertTrue(q.next(stale))   // (someone moved already: not moved again)
        assertEquals("t2", q.current()?.id)
    }

    @Test fun radioEndsGoOnAsTheLastTracksRadio() {
        var asked = ""
        val yt = object : Yt by FakeYt(java.io.File(".")) {
            override fun radio(videoId: String): Page {
                asked = videoId
                return Page(listOf(Track(videoId, "", "", 1), Track(videoId + "x", "", "", 1)), null)
            }
        }
        val (q, _) = Station(yt).open("radio", "a")
        assertEquals("a", q.current()?.id)
        assertTrue(q.next())
        assertEquals("ax", q.current()?.id)
        assertTrue(q.next())   // (the radio's end: the radio of "ax", its first track - "ax" - left out)
        assertEquals("ax", asked)
        assertEquals("axx", q.current()?.id)
    }

    @Test fun aSourceGoesOnFromItsLastTrack() {
        val t = (0 until 4).map { Track("t$it", "T\t$it", "A", 7, null, "UC", "MP") }
        val yt = object : Yt by FakeYt(java.io.File(".")) {
            override fun playlist(id: String) = t
            override fun liked() = t
            override fun mix() = Page(t.drop(2), null)
            override fun radio(videoId: String) = Page(t, null)
        }
        val f = java.io.File.createTempFile("places", ".txt")
        val old = Track("gone", "G", "A", 1)
        Places(f).let { p ->
            p["playlist/a"] = t[2]
            p["playlist/b"] = old
            p["liked/me"] = t[3]
            p["radio/me"] = t[0]
            p["radio/t1"] = t[3]
        }
        val s = Station(yt, Places(f))   // (the app started again)
        fun first(kind: String, id: String) = s.open(kind, id).first
        val q = first("playlist", "a")
        assertEquals("t2", q.current()?.id)
        assertTrue(q.prev())   // (the ones before it are there)
        assertEquals("t1", q.current()?.id)
        assertEquals("t0", first("playlist", "b").current()?.id)   // (no longer in the list: from its start)
        val l = first("liked", "me")
        assertEquals("t3", l.current()?.id)
        val seen = HashSet<String>()
        repeat(4) { seen.add(l.current()!!.id); l.next() }
        assertEquals(4, seen.size)   // (none twice, none lost)
        val w = first("radio", "me")
        assertEquals("t0", w.current()?.id)
        assertEquals("T 0", w.current()?.title)
        assertTrue(w.next())
        assertEquals("t2", w.current()?.id)
        assertEquals("t0", first("radio", "t1").current()?.id)   // (a track's radio: YouTube's own first)
        s.started(q, t[1])
        assertEquals("t1", Places(f)["playlist/a"]?.id)
        f.delete()
    }

    @Test fun likedWithoutLoginIsAnError() {
        val s = Station(FakeYt(java.io.File("."), login = false))
        val e = runCatching { s.open("liked", "me") }.exceptionOrNull()
        assertTrue(e is YtError)
    }

    @Test fun reasonsAndNonces() {
        assertEquals("бот?", playReason("""{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"бот?"}}"""))
        assertNull(playReason("""{"playabilityStatus":{"status":"OK","reason":"x"}}"""))
        assertNull(playReason("nope"))
        val n = nonce()
        assertEquals(16, n.length)
        assertTrue(validId(n))
        assertTrue(nonce() != n)
    }

    private fun refs(vararg id: String) = id.map { PlaylistRef(it, it) }

    @Test fun homeRowsInTheirOrder() {
        val own = listOf(HomeRow("Быстрый выбор", emptyList()), HomeRow("A", refs("1", "2", "3")), HomeRow("B", refs("1")),
            HomeRow("C", refs("1", "2", "3")), HomeRow("D", refs("1", "2", "3")), HomeRow("E", refs("1", "2", "3")))
        val moods = listOf(HomeRow("Настроения", refs("m")), HomeRow("Жанры", refs(*Array(40) { "g$it" })))
        val rows = homeRows(own, listOf(HomeRow("Новинки", refs("1", "2", "3"))), listOf(HomeRow("Хит-парады", refs("1"))), moods)
        assertEquals(listOf("A", "C", "D", "Новинки", "Хит-парады", "Настроения", "Жанры"), rows.map { it.title })
        assertEquals(24, rows.last().cards.size)
        assertEquals(emptyList(), homeRows(emptyList(), emptyList(), emptyList(), emptyList()))
    }

    @Test fun aMoodsListsTakenEvenly() {
        val got = evenly(listOf(refs("a1", "a2", "a3"), refs("b1"), refs("a1", "c2", "c3")), 4)
        assertEquals(listOf("a1", "a2", "b1", "c2"), got.map { it.id })
        assertEquals(3, evenly(listOf(refs("x", "y", "z")), 40).size)
        assertEquals(emptyList(), evenly(emptyList(), 40))
    }
}
