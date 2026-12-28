// Places.kt - where each source stopped: its last track by the source's key ("playlist/PL...", "liked/me", "radio/me"),
// kept in a file over the app's restarts - the next play of the source goes on from it (the user 2026-12-28: «запоминать
// последний трек, и при следующем включении продолжать с него»). A line a source, the last played at the end.
package boombox.phone

import java.io.File

class Places(private val file: File?) {
    private val last = LinkedHashMap<String, Track>()

    init {
        runCatching { file?.takeIf { it.exists() }?.readLines() }.getOrNull().orEmpty().forEach { l ->
            val f = l.split('\t')
            if (f.size == 8) last[f[0]] = Track(f[1], f[2], f[3], f[4].toIntOrNull() ?: 0, f[5].ifEmpty { null }, f[6], f[7])
        }
    }

    @Synchronized operator fun get(key: String): Track? = last[key]

    @Synchronized operator fun set(key: String, t: Track) {
        if (last.entries.lastOrNull()?.let { it.key == key && it.value == t } == true) return   // (written already)
        last.remove(key)
        last[key] = t
        while (last.size > KEPT) last.remove(last.keys.first())
        runCatching {   // (no room: only not remembered)
            file?.writeText(last.entries.joinToString("\n") { (k, v) ->
                listOf(k, v.id, v.title, v.artist, v.durationS, v.thumb.orEmpty(), v.artistId, v.albumId)
                    .joinToString("\t") { it.toString().replace(Regex("[\t\r\n]"), " ") }
            })
        }
    }

    private companion object { const val KEPT = 50 }
}
