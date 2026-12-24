// Http.kt - the smallest HTTP/1.1 server the head unit needs: GET only, one request a connection (Connection: close),
// a thread a connection (a stream holds its own), at most `most` of them; whatever happens to one, the next is taken.
// Only the local network is answered (the phone's hotspot, a home
// Wi-Fi): the user's YouTube account is not for the internet.
package boombox.phone

import boombox.phone.media.Bytes
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

class Request(val path: String, val query: Map<String, String>, val headers: Map<String, String>)

class Response(private val out: OutputStream) {
    var sent = false
        private set

    fun head(code: Int, type: String, length: Long?, extra: Map<String, String> = emptyMap()): OutputStream {
        val sb = StringBuilder("HTTP/1.1 $code ${reason(code)}\r\nContent-Type: $type\r\nConnection: close\r\n")
        if (length != null) sb.append("Content-Length: $length\r\n")
        extra.forEach { (k, v) -> sb.append("$k: $v\r\n") }
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        sent = true
        return out
    }

    fun json(code: Int, body: String) {
        val b = body.toByteArray()
        head(code, "application/json; charset=utf-8", b.size.toLong()).write(b)
    }

    /** A file, a part of it when asked (Range: the head unit's GStreamer seeks with it); sent as its bytes come. */
    fun file(f: Bytes, type: String, range: String?) {
        val len = f.length
        val r = parseRange(range, len)
        if (range != null && r == null) {
            head(416, type, 0, mapOf("Content-Range" to "bytes */$len"))
            return
        }
        val from = r?.first ?: 0
        val end = if (r == null) len else r.last + 1
        val extra = mutableMapOf("Accept-Ranges" to "bytes")
        if (r != null) extra["Content-Range"] = "bytes ${r.first}-${r.last}/$len"
        val o = head(if (r == null) 200 else 206, type, end - from, extra)
        val buf = ByteArray(16 * 1024)
        var at = from
        while (at < end) {
            val n = minOf(buf.size.toLong(), end - at).toInt()
            f.read(at, buf, 0, n)
            o.write(buf, 0, n)
            o.flush()   // (the next bytes may be long in coming)
            at += n
        }
    }

    private fun reason(code: Int) = when (code) {
        200 -> "OK"; 206 -> "Partial Content"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"
        404 -> "Not Found"; 416 -> "Range Not Satisfiable"; else -> if (code >= 500) "Error" else "Status"
    }
}

/** "bytes=a-b", "bytes=a-", "bytes=-n" of a file this long; null - none asked or not one we can give. */
fun parseRange(h: String?, len: Long): LongRange? {
    if (h == null || !h.startsWith("bytes=") || ',' in h || len <= 0) return null
    val (a, b) = h.substring(6).trim().split('-', limit = 2).let { if (it.size < 2) return null else it[0] to it[1] }
    val r = when {
        a.isEmpty() -> b.toLongOrNull()?.takeIf { it > 0 }?.let { maxOf(0, len - it) until len }
        b.isEmpty() -> a.toLongOrNull()?.let { it until len }
        else -> a.toLongOrNull()?.let { x -> b.toLongOrNull()?.let { y -> x..minOf(y, len - 1) } }
    }
    return r?.takeIf { it.first in 0 until len && it.last >= it.first }
}

/** The request line and headers (null - not a GET we read). */
fun parseRequest(inp: InputStream): Request? {
    val lines = ArrayList<String>()
    val sb = StringBuilder()
    var total = 0
    while (true) {
        val c = inp.read()
        if (c < 0 || ++total > 16384) return null
        if (c == '\n'.code) {
            val line = sb.toString().trimEnd('\r')
            sb.setLength(0)
            if (line.isEmpty()) break
            lines.add(line)
        } else sb.append(c.toChar())
    }
    val first = lines.firstOrNull()?.split(' ') ?: return null
    if (first.size < 2 || first[0] != "GET") return null
    val target = first[1]
    val path = target.substringBefore('?')
    val query = if ('?' in target) target.substringAfter('?').split('&').filter { it.isNotEmpty() }.associate {
        val k = it.substringBefore('=')
        val v = if ('=' in it) it.substringAfter('=') else ""
        dec(k) to dec(v)
    } else emptyMap()
    val headers = lines.drop(1).filter { ':' in it }.associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
    return Request(dec(path), query, headers)
}

private fun dec(s: String) = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

/** Who may ask: this device, the local networks (hotspot, home Wi-Fi); not the internet. */
fun localPeer(a: InetAddress) = a.isLoopbackAddress || a.isSiteLocalAddress || a.isLinkLocalAddress

private val HOTSPOT = listOf("ap", "swlan", "softap", "wlan", "wifi", "rndis", "eth", "bt-pan", "usb")
private val NOT_FOR_HU = listOf("rmnet", "r_rmnet", "ccmni", "v4-", "clat", "tun", "ppp", "ipsec", "dummy", "radio",
    "seth", "epdg", "ifb")

/** The phone's local addresses ((interface, IPv4) pairs) the head unit can reach: the hotspot's and Wi-Fi's first,
 *  the mobile network's and VPN's left out (all of them when nothing else is there). */
fun headUnitAddresses(ifs: List<Pair<String, String>>): List<String> {
    fun rank(name: String): Int {
        val n = name.lowercase()
        val k = HOTSPOT.indexOfFirst { n.startsWith(it) }
        return if (k >= 0) k else HOTSPOT.size
    }
    val kept = ifs.filter { (name, _) -> NOT_FOR_HU.none { name.lowercase().startsWith(it) } }
    return (kept.ifEmpty { ifs }).sortedBy { rank(it.first) }.map { it.second }.distinct()
}

class HttpServer(
    private val port: Int,
    most: Int = 48,
    /** Every request read (the phone stays awake while the head unit asks). */
    private val onRequest: () -> Unit = {},
    private val handle: (Request, Response) -> Unit,
) {
    private var sock: ServerSocket? = null
    private val pool = ThreadPoolExecutor(0, most, 30, TimeUnit.SECONDS, SynchronousQueue()) { r ->
        Thread(r, "http").apply { isDaemon = true }
    }

    /** Listens (port 0: any free one); the port it got. */
    fun start(): Int {
        val s = ServerSocket(port)
        sock = s
        Thread({
            while (!s.isClosed) {
                val c = try {
                    s.accept()
                } catch (e: IOException) {   // (closed: the end; else no more descriptors for a moment)
                    if (!s.isClosed) Thread.sleep(200)
                    continue
                }
                try {
                    pool.execute { serve(c) }
                } catch (e: Throwable) {   // (too many at once, or no memory for a thread: this one is let go)
                    runCatching { c.close() }
                }
            }
        }, "http-accept").apply { isDaemon = true }.start()
        return s.localPort
    }

    fun stop() {
        runCatching { sock?.close() }
        sock = null
        pool.shutdown()
    }

    private fun serve(c: Socket) {
        c.use {
            c.soTimeout = 30000
            val out = c.getOutputStream().buffered(64 * 1024)
            val resp = Response(out)
            try {
                if (!localPeer(c.inetAddress)) {
                    resp.json(403, errorJson("только для своей сети"))
                    return
                }
                val req = parseRequest(BufferedInputStream(c.getInputStream()))
                if (req == null) {
                    resp.json(400, errorJson("bad request"))
                    return
                }
                onRequest()
                handle(req, resp)
            } catch (e: Throwable) {
                // (the head unit went: a stream's normal end; or this request died: only its connection is closed)
            } finally {
                runCatching { out.flush() }
            }
        }
    }
}
