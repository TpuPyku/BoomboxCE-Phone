package boombox.phone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TubeTest {
    private fun lockup(id: String, type: String, title: String, badge: String, who: String = "Канал") =
        """{"richItemRenderer":{"content":{"lockupViewModel":{"contentImage":{"x":{"image":{"sources":[{"url":"https://i.ytimg.com/a.jpg"}]},
        "overlays":[{"thumbnailBottomOverlayViewModel":{"badges":[{"thumbnailBadgeViewModel":{"text":"$badge"}}]}}]}},
        "metadata":{"lockupMetadataViewModel":{"title":{"content":"$title"},"metadata":{"contentMetadataViewModel":{"metadataRows":[
        {"metadataParts":[{"text":{"content":"$who"}}]},{"metadataParts":[{"text":{"content":"1 млн"}}]}]}}}},
        "contentId":"$id","contentType":"LOCKUP_CONTENT_TYPE_$type"}}}}"""

    private fun page(vararg items: String, login: String = "1") =
        """{"responseContext":{"serviceTrackingParams":[{"params":[{"key":"logged_in","value":"$login"}]}]},"contents":[${items.joinToString(",")}]}"""

    @Test fun theNewCards() {
        val c = tubeCards(page(lockup("aaaaaaaaaaa", "VIDEO", "Ролик", "1:02:03"), lockup("live", "VIDEO", "Эфир", "В ЭФИРЕ"),
            lockup("PL1", "PLAYLIST", "Мой список", "134 видео"), lockup("bad id!", "VIDEO", "x", "1:00")))
        assertEquals(listOf(PlaylistRef("aaaaaaaaaaa", "Ролик", 3723, "https://i.ytimg.com/vi/aaaaaaaaaaa/mqdefault.jpg", "video", "Канал")), c.videos)
        assertEquals(listOf(PlaylistRef("PL1", "Мой список", 134, "https://i.ytimg.com/a.jpg", "videos", "")), c.lists)
        assertTrue(c.shorts.isEmpty())
    }

    @Test fun theOldCards() {
        fun video(kind: String, id: String, length: String) = """{"$kind":{"videoId":"$id","title":{"runs":[{"text":"Два "},{"text":"слова"}]},
            $length,"shortBylineText":{"runs":[{"text":"Автор"}]}}}"""
        val c = tubeCards(page(video("videoRenderer", "v1", "\"lengthText\":{\"simpleText\":\"5:34\"}"),
            video("playlistVideoRenderer", "v2", "\"thumbnailOverlays\":[{\"thumbnailOverlayTimeStatusRenderer\":{\"text\":{\"simpleText\":\"0:59\"}}}]"),
            video("videoRenderer", "v1", "\"lengthText\":{\"simpleText\":\"5:34\"}"),   // (the same again: once)
            video("videoRenderer", "v3", "\"x\":1"),                                    // (live: no length)
            """{"adSlotRenderer":{"a":${video("videoRenderer", "ad", "\"lengthText\":{\"simpleText\":\"0:15\"}")}}}""",
            """{"gridPlaylistRenderer":{"playlistId":"PL2","title":{"simpleText":"Список"},"videoCountText":{"runs":[{"text":"7"},{"text":" видео"}]}}}"""))
        assertEquals(listOf("v1" to 334, "v2" to 59), c.videos.map { it.id to it.count })
        assertEquals("Два слова" to "Автор", c.videos[0].title to c.videos[0].sub)
        assertEquals(listOf("PL2" to 7), c.lists.map { it.id to it.count })
    }

    @Test fun shorts() {
        val c = tubeCards(page("""{"shortsLockupViewModel":{"onTap":{"innertubeCommand":{"reelWatchEndpoint":{"videoId":"s1"}}},
            "overlayMetadata":{"primaryText":{"content":"Коротко"},"secondaryText":{"content":"6 тыс."}}}}""",
            """{"reelItemRenderer":{"videoId":"s2","headline":{"simpleText":"Ещё"}}}"""))
        assertEquals(listOf("s1" to "Коротко", "s2" to "Ещё"), c.shorts.map { it.id to it.title })
        assertTrue(c.videos.isEmpty())
    }

    @Test fun loggedInOrNot() {
        assertTrue(tubeLogged(page()))
        assertFalse(tubeLogged(page(login = "0")))
        assertFalse(tubeLogged("{}"))
        assertFalse(tubeLogged("not json"))
        assertTrue(tubeCards("not json").videos.isEmpty())
    }

    @Test fun lengths() {
        assertEquals(59, seconds("0:59"))
        assertEquals(3723, seconds("1:02:03"))
        assertEquals(0, seconds("LIVE"))
        assertEquals(0, seconds("12"))
    }

    @Test fun rowsOfTheSite() {
        fun v(vararg id: String) = id.map { PlaylistRef(it, it, 10, kind = "video") }
        val none = TubeCards(emptyList(), emptyList(), emptyList())
        val rows = tubeRows(none.copy(videos = v("a", "b"), shorts = v("s1")), none.copy(videos = v("c"), shorts = v("s1", "s2")),
            null, none.copy(lists = v("PL")), none.copy(videos = v(*Array(40) { "w$it" })))
        assertEquals(listOf("Рекомендации", "Подписки", "Shorts", "Плейлисты", "Смотреть позже"), rows.map { it.title })
        assertEquals(listOf("s1", "s2"), rows[2].cards.map { it.id })
        assertEquals(24, rows[4].cards.size)
    }

    private fun t(id: String, title: String, artist: String, artistId: String = "") = Track(id, title, artist, 200, null, artistId)

    @Test fun aSongsClip() {
        val song = t("song", "Hello", "Adele", "UC1")
        assertEquals("v1", clipOf(song, listOf(t("v0", "Hello", "Somebody", "UC9"), t("v1", "Hello (Official Music Video)", "Adele", "UC1"))))
        assertEquals("v2", clipOf(song, listOf(t("v2", "Adele - Hello [Official Video]", "adele"))), "by the name too")
        assertEquals("", clipOf(song, listOf(t("v3", "Hello (Live at the NRJ Awards)", "Adele", "UC1"))), "another performance")
        assertEquals("", clipOf(song, listOf(t("v4", "Someone Like You", "Adele", "UC1"))), "another song")
        assertEquals("v5", clipOf(t("x", "Hello (Live)", "Adele", "UC1"), listOf(t("v5", "Hello (Live)", "Adele", "UC1"))))
        assertEquals("v6", clipOf(t("x", "Ёлка", "А, Б"), listOf(t("v6", "Б - Елка (клип)", "Б"))), "one of its artists")
        assertEquals("", clipOf(t("x", "Hello Again", "Adele", "UC1"), listOf(t("v7", "Hello", "Adele", "UC1"))))
        assertEquals("", clipOf(t("x", "!!!", "Adele", "UC1"), listOf(t("v8", "???", "Adele", "UC1"))), "nothing to compare")
        assertEquals("", clipOf(song, emptyList()))
    }
}
