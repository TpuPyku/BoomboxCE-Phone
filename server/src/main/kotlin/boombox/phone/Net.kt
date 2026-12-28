// Net.kt - YouTube's media files read in bounded pieces (`&range=a-b`, 1 MiB each), as its own players read them:
// whole-file requests get slowed down or cut. A file: URL (the PC's demo, the tests) is read from the disk.
package boombox.phone

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI

const val PIECE = 1L shl 20
private const val SMALL = 64L shl 10

/** YouTube refuses the file (403): the address is over, or the guest it was given to is a bad one (InnerTubeYt.refused). */
class Refused : IOException("ответ сервера 403")

/** The file from `start` on, to `end` (not included; -1: to its end). */
class RangedInput(private val media: Media, private val start: Long = 0, end: Long = -1) : InputStream() {
    private val stop = if (end < 0) media.length else end
    private var at = start
    private var cur: InputStream? = null
    private var conn: HttpURLConnection? = null

    override fun read(): Int {
        val b = ByteArray(1)
        return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        while (true) {
            if (stop in 0..at) return -1
            val s = cur ?: open() ?: return -1
            val n = s.read(b, off, if (stop < 0) len else minOf(len.toLong(), stop - at).toInt())
            if (n > 0) {
                at += n
                return n
            }
            closePiece()
            if (media.length < 0) return -1   // (no length known: one whole request, its end is the file's)
        }
    }

    private fun open(): InputStream? {
        if (media.url.startsWith("file:")) {
            val s = File(URI(media.url)).inputStream()
            s.skip(at)
            cur = s
            return s
        }
        val piece = if (media.length < 0) null else "$at-${minOf(at + PIECE, stop) - 1}"
        val u = if (piece == null || media.byHeader) media.url else media.url + (if ('?' in media.url) "&" else "?") + "range=$piece"
        val c = URI(u).toURL().openConnection() as HttpURLConnection
        c.connectTimeout = 5000    // (some connections to YouTube just hang on the way: another one is quicker than waiting)
        c.readTimeout = if (stop - start in 0..SMALL) 3000 else 6000
        media.headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
        if (piece != null && media.byHeader) c.setRequestProperty("Range", "bytes=$piece")
        if (c.responseCode !in (if (media.byHeader) 206..206 else 200..299)) {
            val code = c.responseCode
            c.disconnect()
            throw if (code == 403) Refused() else IOException("ответ сервера $code")
        }
        conn = c
        cur = c.inputStream
        return cur
    }

    private fun closePiece() {
        runCatching { cur?.close() }
        if (at != stop || stop - start > SMALL) conn?.disconnect()   // (a small one read whole: the connection serves the next)
        cur = null
        conn = null
    }

    override fun close() = closePiece()
}
