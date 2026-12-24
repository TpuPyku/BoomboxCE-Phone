// Images.kt - the covers for the head unit (GET /img?s=<px>&u=<URL>): YouTube's pictures fetched here, so the unit
// asks the phone over plain HTTP instead of doing Google's TLS itself. Only YouTube's picture hosts, a JPEG of about
// the size asked for (googleusercontent / ggpht sized by their URL's "=w..-h.." suffix, i.ytimg's WebP as its JPEG).
package boombox.phone

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

const val IMAGE_MAX = 512 * 1024

private val HOSTS = listOf(".googleusercontent.com", ".ggpht.com", ".ytimg.com")

/** The picture's URL to fetch for px (16..800): null - not one of YouTube's picture hosts, or not https. */
fun imageUrl(u: String, px: Int): String? {
    val uri = runCatching { URI(u) }.getOrNull() ?: return null
    val host = uri.host?.lowercase() ?: return null
    if (uri.scheme != "https" || HOSTS.none { host.endsWith(it) } || uri.userInfo != null || uri.port != -1) return null
    val s = px.coerceIn(16, 800)
    if (host.endsWith(".ytimg.com"))
        return u.replace("/vi_webp/", "/vi/").replace(Regex("\\.webp(?=$|\\?)"), ".jpg")
    val slash = u.lastIndexOf('/')
    val eq = u.lastIndexOf('=')
    val bare = if (eq > slash) u.substring(0, eq) else u
    return "$bare=w$s-h$s-l90-rj"
}

/** "image/jpeg" or "image/png" by its first bytes; null - neither (the unit reads only these). */
fun imageType(b: ByteArray): String? = when {
    b.size > 3 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() -> "image/jpeg"
    b.size > 8 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte() && b[2] == 'N'.code.toByte() -> "image/png"
    else -> null
}

/** The picture's bytes (at most IMAGE_MAX). */
fun fetchImage(url: String): ByteArray {
    val c = URI(url).toURL().openConnection() as HttpURLConnection
    c.connectTimeout = 10000
    c.readTimeout = 15000
    try {
        if (c.responseCode != 200) throw IOException("ответ ${c.responseCode}")
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        c.inputStream.use { inp ->
            while (true) {
                val n = inp.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
                if (out.size() > IMAGE_MAX) throw IOException("picture too big")
            }
        }
        return out.toByteArray()
    } finally {
        c.disconnect()
    }
}
