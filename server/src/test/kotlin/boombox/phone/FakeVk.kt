package boombox.phone

import java.io.File

/** One video, vk-1_2: the test files' picture. */
class FakeVk(private val dir: File) : Vk {
    private val card = PlaylistRef("vk-1_2", "Дакар", 3, VK_COVER + "vk-1_2", "video", "КАМАЗ-мастер")

    override fun rows() = listOf(HomeRow("Популярное", listOf(card)))
    override fun search(q: String) = listOf(card)
    override fun cover(id: String) = if (id == card.id) "https://sun1.userapi.com/a.jpg?as=1x1" else null
    override fun video(id: String, maxHeight: Int): VkVideo {
        if (id != card.id) throw YtError("VK: видео не найдено или закрыто", 404)
        val f = File(dir, "video_frag.mp4")
        return VkVideo(Media(f.toURI().toString(), f.length()), 3)
    }
}
