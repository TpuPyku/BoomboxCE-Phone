package boombox.phone

import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

// VK Video's answers (vkvideo.ru's own API, trimmed): a section's page, a search's, a video's files; the guest's token.
class VkTest {
    private fun item(id: Int, owner: Int, title: String, dur: Int, more: String = "") =
        """{"id":$id,"owner_id":$owner,"title":"$title","duration":$dur,"type":"video",
            "image":[{"width":130,"url":"https://sun1.userapi.com/s.jpg?a=1"},{"width":1672,"is_base":true,"url":"https://sun9.userapi.com/x.jpg?quality=96&as=32x18,360x202&from=bu&u=q"}]$more}"""
    private val page = """{"response":{"groups":[{"id":46,"name":"КАМАЗ-мастер"}],"profiles":[{"id":7,"first_name":"Иван","last_name":"Петров"}],
        "videos":[${item(1, -46, "Дакар", 858)},${item(2, 7, "Гараж", 60, ""","access_key":"ab12"""")},${item(3, -46, "Эфир", 0, ""","live":1""")}],
        "catalog_videos":[{"video":${item(4, -46, "Степь", 100)}},{"video":${item(1, -46, "Дакар", 858)}}]}}"""

    @Test fun cardsWithTheirChannels() {
        val c = vkCards(page)
        assertEquals(listOf("vk-46_4", "vk-46_1", "vk7_2_ab12"), c.map { it.id })   // (the found first; no live one, none twice)
        assertEquals(listOf("КАМАЗ-мастер", "КАМАЗ-мастер", "Иван Петров"), c.map { it.sub })
        assertEquals(858, c[1].count)
        assertEquals("video", c[1].kind)
        assertEquals("https://sun9.userapi.com/x.jpg?quality=96&as=32x18,360x202&from=bu&u=q", c[1].thumb)
        assertEquals(emptyList(), vkCards("not json"))
    }

    @Test fun theSmallestCoverWideEnough() {
        fun im(w: Int, h: Int) = """{"width":$w,"height":$h,"url":"https://i.okcdn.ru/$w-$h"}"""
        fun thumb(vararg s: String) = vkCards("""{"response":{"videos":[{"id":1,"owner_id":2,"duration":5,"title":"t","image":[${s.joinToString(",")}]}]}}""")[0].thumb
        assertEquals("https://i.okcdn.ru/320-180", thumb(im(130, 73), im(1280, 720), im(320, 240), im(320, 180)))
        assertEquals("https://i.okcdn.ru/160-90", thumb(im(130, 73), im(160, 90)))
    }

    @Test fun idsBothWays() {
        assertEquals("-46_1", vkRef("vk-46_1"))
        assertEquals("7_2_ab12", vkRef("vk7_2_ab12"))
        for (no in listOf("dQw4w9WgXcQ", "vk", "vk-1", "vkabc_1", "vk1_2_a/b", "")) assertNull(vkRef(no), no)
        assertTrue(validId("vk-46_1"))
    }

    @Test fun theFileNotTallerThanAsked() {
        val files = """"files":{"mp4_1080":"https://a.okcdn.ru/10","mp4_480":"https://a.okcdn.ru/4","mp4_240":"https://a.okcdn.ru/2","hls":"https://a.okcdn.ru/h","failover_host":"b"}"""
        val v = vkFile("""{"response":{"items":[${item(1, -46, "Дакар", 858, ",$files")}]}}""", 480)
        assertEquals("https://a.okcdn.ru/4" to 858, v)
        assertEquals("https://a.okcdn.ru/2", vkFile("""{"response":{"items":[${item(1, -46, "Дакар", 858, ",$files")}]}}""", 400).first)
        assertFailsWith<YtError> { vkFile("""{"response":{"items":[]}}""", 480) }
        assertFailsWith<YtError> { vkFile("""{"response":{"items":[${item(1, -46, "Дакар", 858)}]}}""", 480) }
    }

    @Test fun coversSizedOnlyFromVk() {
        assertEquals("https://sun9.userapi.com/x.jpg?as=1x1&cs=240x0", vkCover("https://sun9.userapi.com/x.jpg?as=1x1", 200))
        assertEquals("https://sun9.vkuserphoto.ru/x.jpg?as=1x1&cs=360x0", vkCover("https://sun9.vkuserphoto.ru/x.jpg?as=1x1", 300))
        assertEquals("https://i.okcdn.ru/v?fn=vid_u", vkCover("https://i.okcdn.ru/v?fn=vid_u", 200))   // (its own size)
        for (no in listOf("http://sun9.userapi.com/x.jpg?a=1", "https://evil.example/x.jpg?a=1", "https://userapi.com.evil.example/a?b=1")) assertNull(vkCover(no, 200), no)
    }

    private class Net(val answer: (String, Map<String, String>) -> String) {
        val asked = ArrayList<Pair<String, Map<String, String>>>()
        fun post(url: String, form: Map<String, String>): String = synchronized(asked) { asked.add(url to form); answer(url, form) }
    }

    private fun token(t: String) = """{"type":"okay","data":{"access_token":"$t","expires":99999999999}}"""

    @Test fun oneTokenForManyAsksAndANewOneWhenRefused() {
        var n = 0
        val net = Net { url, form ->
            when {
                "get_anonym_token" in url -> token("t${++n}")
                form["access_token"] == "t1" && n == 1 && form["q"] == "old" -> """{"error":{"error_code":5,"error_msg":"expired"}}"""
                else -> page
            }
        }
        val vk = VkWeb(net::post)
        assertEquals(3, vk.search("камаз").size)
        assertEquals(3, vk.search("old").size)
        assertEquals(2, n)
        assertEquals("t2", net.asked.last().second["access_token"])
        assertTrue("https://sun9.userapi.com/" in vk.cover("vk-46_1")!!)
        assertNull(vk.cover("vk-46_99"))
    }

    @Test fun itsOwnWordsOnAnError() {
        val vk = VkWeb(Net { url, _ -> if ("get_anonym_token" in url) token("t") else """{"error":{"error_code":15,"error_msg":"Access denied"}}""" }::post)
        assertTrue("Access denied" in assertFailsWith<YtError> { vk.search("x") }.message!!)
    }

    @Test fun theSectionsAsRows() {
        val cat = """{"response":{"catalog":{"sections":[{"id":"A","title":"Все","url":"https://vkvideo.ru"},{"id":"P","title":"Политика","url":"https://vkvideo.ru/politic"},
            {"id":"C","title":"Авто","url":"https://vkvideo.ru/automotive"},{"id":"M","title":"Музыка","url":"https://vkvideo.ru/music"}]}}}"""
        val vk = VkWeb(Net { url, form ->
            when {
                "get_anonym_token" in url -> token("t")
                "getVideo?" in url -> cat
                form["section_id"] == "M" -> throw IOException("cut")
                else -> page
            }
        }::post)
        val rows = vk.rows()
        assertEquals(listOf("Популярное", "Авто"), rows.map { it.title })   // (a section that did not come is left out)
        assertEquals("https://vk.cover/vk-46_1", rows[0].cards[1].thumb)
    }

    @Test fun theVersionToldIsTheApps() =
        assertTrue("versionName = \"$VER\"" in File("../app/build.gradle.kts").readText())

    @Test fun aLeadIsNotPassed() {   // a far film: only what is about to be watched comes
        val f = File.createTempFile("lead", ".bin").also { it.writeBytes(ByteArray(3 shl 20) { i -> (i * 7).toByte() }) }
        val out = File.createTempFile("lead", ".part")
        PartialFile(Source(Media(f.toURI().toString(), f.length())) { error("no") }, out, 2, 512L shl 10).use { p ->
            Thread.sleep(700)
            assertTrue(p.endFrom(0) in (256L shl 10)..(1L shl 20), "${p.endFrom(0)}")
            val b = ByteArray(100)
            p.read(2L shl 20, b, 0, 100)
            assertEquals((((2 shl 20) + 5) * 7).toByte(), b[5])
            Thread.sleep(300)
            assertTrue(p.endFrom(1L shl 20) < 2L shl 20, "the gap before is not fetched")
        }
        f.delete()
    }
}
