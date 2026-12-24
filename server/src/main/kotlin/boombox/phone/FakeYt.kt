// FakeYt.kt - a made-up YouTube from a folder (the PC's demo and the tests): its .m4a files are the tracks (AAC in
// MP4, as YouTube's itag 140), a video-only .mp4 there is every video's picture. Nobody's account, nothing sent out.
package boombox.phone

import java.io.File

class FakeYt(dir: File, private val login: Boolean = true) : Yt {
    private val files = dir.listFiles { f -> f.name.endsWith(".m4a") }.orEmpty().sortedBy { it.name }
    private val picture = dir.listFiles { f -> f.name.endsWith(".mp4") }.orEmpty().minByOrNull { it.name }
    val tracks = files.mapIndexed { i, f -> Track("demo$i", "Демо ${i + 1}", "BoomboxCE", 3, null, "UCdemo", "MPREdemo") }
    val rated = ArrayList<Pair<String, Int>>()
    val followed = ArrayList<Pair<String, Boolean>>()

    private fun media(f: File) = Media(f.toURI().toString(), f.length())

    override fun account() = if (login) "Демо" else null
    override fun playlists() = listOf(PlaylistRef("PLdemo", "Демо-плейлист", tracks.size))
    override fun liked() = tracks
    override fun playlist(id: String) = if (id == "PLdemo") tracks else throw YtError("плейлист не открылся", 404)

    override fun radio(videoId: String): Page {
        val at = tracks.indexOfFirst { it.id == videoId }.coerceAtLeast(0)
        return Page(tracks.drop(at) + tracks.take(at), More { Page(tracks, null) })
    }

    override fun mix() = radio(tracks.first().id)
    override fun home() = listOf(
        HomeRow("Все хиты", playlists()),
        HomeRow("Новинки", listOf(PlaylistRef("MPREdemo", "Демо-альбом", kind = "album", sub = "BoomboxCE"))),
        HomeRow("Настроения", listOf("В дороге", "Вечеринка", "Релакс").mapIndexed { i, t -> PlaylistRef("mood$i", t, kind = "mood") }),
    )
    override fun mood(id: String) = if (id.startsWith("mood")) playlists() else throw YtError("нет такого настроения", 404)
    override fun tube(): List<HomeRow> {
        if (!login) throw YtError("войдите в аккаунт YouTube на телефоне", 401)
        val v = List(6) { PlaylistRef("demo$it", "Демо-видео ${it + 1}: как мы ездили на море и обратно", 185 + it * 71, kind = "video", sub = "Канал") }
        return listOf(HomeRow("Рекомендации", v), HomeRow("Подписки", v.drop(2)), HomeRow("Плейлисты", listOf(PlaylistRef("PLdemo", "В дорогу", 6, kind = "videos"))))
    }

    override fun tubeList(id: String) = playlist(id)
    override fun clip(t: Track) = if (t.id == tracks.first().id) t.id else ""
    override fun search(q: String) = Found(tracks, tracks.take(1), playlists())

    override fun audio(videoId: String): Media {
        val i = tracks.indexOfFirst { it.id == videoId }
        if (i < 0) throw YtError("трек недоступен")
        return media(files[i])
    }

    override fun video(videoId: String, maxHeight: Int): VideoMedia {
        val p = picture ?: throw YtError("нет видео H.264 для ГУ")
        return VideoMedia(media(p), audio(tracks.first().id), 0, 0)
    }

    override fun rate(videoId: String, rating: Int) {
        rated.add(videoId to rating)
    }

    override fun artist(id: String) = if (id == "UCdemo") Shelf("BoomboxCE", tracks) else throw YtError("исполнитель не найден", 404)
    override fun album(id: String) = if (id == "MPREdemo") Shelf("Демо-альбом", tracks, "OLAKdemo") else throw YtError("альбом не найден", 404)

    override fun follow(id: String, on: Boolean) {
        followed.add(id to on)
    }
}
