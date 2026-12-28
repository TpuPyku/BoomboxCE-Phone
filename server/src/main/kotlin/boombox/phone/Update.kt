// Update.kt - the app's own update (the user 2026-12-28): the last release of the app's public repo and its APK. The
// version is read from where GitHub's /releases/latest leads (no API: its limit of requests is one for a mobile
// operator's whole address). Android itself takes the APK over the old one only when signed with the same key.
package boombox.phone

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

const val RELEASES = "https://github.com/TpuPyku/BoomboxCE-Phone/releases"
private const val NET_MS = 15000
private const val APK_MAX = 100L shl 20

private fun numbers(v: String) = v.split('.').map { it.toIntOrNull() ?: 0 }

/** a is a later version than b ("0.6.10" than "0.6.9"). */
fun newerVersion(a: String, b: String): Boolean {
    val x = numbers(a)
    val y = numbers(b)
    for (i in 0 until maxOf(x.size, y.size)) {
        val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
        if (d != 0) return d > 0
    }
    return false
}

/** The version of a release's address (".../releases/tag/v0.6.5"); null - no release there. */
fun releaseVersion(location: String?): String? =
    location?.let { Regex("/releases/tag/v(\\d+(?:\\.\\d+){1,3})$").find(it)?.groupValues?.get(1) }

class Update(private val base: String = RELEASES) {
    private fun open(path: String, follow: Boolean) = (URI("$base/$path").toURL().openConnection() as HttpURLConnection).apply {
        connectTimeout = NET_MS
        readTimeout = NET_MS
        instanceFollowRedirects = follow
    }

    /** The last release's version; null - none. IOException - not reached. */
    fun latest(): String? {
        val c = open("latest", false)
        try {
            val code = c.responseCode
            if (code !in 300..399) throw IOException("HTTP $code")
            return releaseVersion(c.getHeaderField("Location"))
        } finally {
            c.disconnect()
        }
    }

    /** The version's APK into to (whole or not at all); tell - per cent, each once. */
    fun download(ver: String, to: File, tell: (Int) -> Unit = {}) {
        val part = File(to.path + ".part")
        val c = open("download/v$ver/$APP-$ver.apk", true)
        try {
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode}")
            val size = c.contentLengthLong
            if (size !in 1..APK_MAX) throw IOException("size $size")
            var got = 0L
            var said = -1
            c.inputStream.use { i ->
                part.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = i.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        got += n
                        val p = (got * 100 / size).toInt()
                        if (p != said) tell(p)
                        said = p
                    }
                }
            }
            if (got != size) throw IOException("$got of $size")
            if (!part.renameTo(to)) throw IOException("rename")
        } finally {
            part.delete()
            c.disconnect()
        }
    }
}
