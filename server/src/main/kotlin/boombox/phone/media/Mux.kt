// Mux.kt - YouTube's video (H.264, a DASH file without sound) and its AAC (another DASH file) into one plain MP4
// with the moov first ("fast start"): the head unit's GStreamer (qtdemux, the hardware H.264 decoder) plays it from
// the phone over HTTP as a file. No transcoding: the samples are copied, only the tables are written anew.
package boombox.phone.media

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile

private const val CHUNK_SECONDS = 0.5   // (samples of one track kept together: about this long)

private class Part(val src: Int, val track: Track, val first: Int, val count: Int, val start: Double)

/** A piece of the joined file: n bytes from out on are the source's from at on, played from second `start` on. */
private class Run(val out: Long, val src: Int, val at: Long, var n: Long, val start: Double)

/**
 * The joined file, never written down: its tables made here, the samples read from the sources when asked. So it can
 * be served while the sources still come (Partial.kt's bytes wait for what is not there yet).
 */
class Joined(private val tracks: List<Track>, private val sources: List<Bytes>) : Bytes {
    private val head: ByteArray
    private val runs = ArrayList<Run>()
    override val length: Long
    val seconds = tracks.maxOf { t -> t.samples.sumOf { it.duration.toLong() }.toDouble() / t.timescale }

    init {
        val parts = partsOf(tracks)
        val ftyp = box("ftyp") { writeBytes("isom"); writeInt(512); writeBytes("isomiso2avc1mp41") }
        val headSize = ftyp.size + moov(tracks, parts, LongArray(parts.size)).size + 8   // (the offsets don't change it)
        var at = headSize.toLong()
        val offsets = LongArray(parts.size)
        parts.forEachIndexed { k, p ->
            offsets[k] = at
            for (i in p.first until p.first + p.count) {
                val s = p.track.samples[i]
                val r = runs.lastOrNull()
                if (r != null && i > p.first && r.at + r.n == s.offset) r.n += s.size
                else runs.add(Run(at, p.src, s.offset, s.size.toLong(), p.start))
                at += s.size
            }
        }
        if (at > 0xFFFFFFFFL) throw Mp4Error("over 4 GB")   // (stco's 32 bits; YouTube's videos at 480p never come near)
        length = at
        val b = ByteArrayOutputStream(headSize)
        DataOutputStream(b).apply {
            write(ftyp)
            write(moov(tracks, parts, offsets))
            writeInt((at - headSize + 8).toInt())
            writeBytes("mdat")
        }
        head = b.toByteArray()
    }

    override fun read(at: Long, b: ByteArray, off: Int, n: Int) {
        var p = at
        var o = off
        var left = n
        if (p < head.size && left > 0) {
            val k = minOf(left, head.size - p.toInt())
            System.arraycopy(head, p.toInt(), b, o, k)
            p += k; o += k; left -= k
        }
        var i = if (left > 0) runs.binarySearch { r -> r.out.compareTo(p) }.let { if (it >= 0) it else -it - 2 } else 0
        while (left > 0) {
            val r = runs[i++]
            val skip = p - r.out
            val k = minOf(left.toLong(), r.n - skip).toInt()
            if (k <= 0) continue   // (an empty sample's run)
            sources[r.src].read(r.at + skip, b, o, k)
            p += k; o += k; left -= k
        }
    }

    /** How many seconds from the start can play when each source has its bytes up to ends[source]. */
    fun playable(ends: List<Long>): Double = runs.firstOrNull { it.at + it.n > ends[it.src] }?.start ?: seconds
}

// The tracks' samples in chunks of CHUNK_SECONDS, all tracks' chunks by their time
private fun partsOf(tracks: List<Track>): List<Part> {
    val parts = ArrayList<Part>()
    tracks.forEachIndexed { i, t ->
        var s = 0
        var time = 0L
        while (s < t.samples.size) {
            val first = s
            val start = time.toDouble() / t.timescale
            while (s < t.samples.size && (s == first || (time.toDouble() / t.timescale) - start < CHUNK_SECONDS)) {
                time += t.samples[s].duration
                s++
            }
            parts.add(Part(i, t, first, s - first, start))
        }
    }
    parts.sortWith(compareBy<Part> { it.start }.thenBy { it.src })
    return parts
}

/** Joins the given files' tracks (one each: the first video, the first audio there). */
fun join(sources: List<Bytes>): Joined = Joined(sources.mapIndexed { i, f -> mediaTrack(f, i) }, sources)

/** The file's one track that plays, all its samples. */
fun mediaTrack(f: Bytes, i: Int = 0): Track =
    readTracks(f).firstOrNull { (it.kind == 'v' || it.kind == 'a') && it.samples.isNotEmpty() } ?: throw Mp4Error("no track in input $i")

/** Writes `out` from the files' tracks. */
fun muxFiles(inputs: List<File>, out: File) {
    val files = inputs.map { RandomAccessFile(it, "r") }
    try {
        val j = join(files.map(::FileBytes))
        out.outputStream().use { o ->
            val buf = ByteArray(64 * 1024)
            var at = 0L
            while (at < j.length) {
                val n = minOf(buf.size.toLong(), j.length - at).toInt()
                j.read(at, buf, 0, n)
                o.write(buf, 0, n)
                at += n
            }
        }
    } finally {
        files.forEach { it.close() }
    }
}

private fun box(type: String, body: DataOutputStream.() -> Unit): ByteArray {
    val b = ByteArrayOutputStream()
    DataOutputStream(b).body()
    val inner = b.toByteArray()
    val o = ByteArrayOutputStream()
    DataOutputStream(o).apply { writeInt(inner.size + 8); writeBytes(type); write(inner) }
    return o.toByteArray()
}

private fun full(type: String, version: Int, flags: Int, body: DataOutputStream.() -> Unit) =
    box(type) { writeInt((version shl 24) or flags); body() }

private val MATRIX = intArrayOf(0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x40000000)

private fun moov(tracks: List<Track>, parts: List<Part>, offsets: LongArray): ByteArray {
    val durMs = tracks.maxOf { t -> t.samples.sumOf { it.duration.toLong() } * 1000 / t.timescale }
    return box("moov") {
        write(full("mvhd", 0, 0) {
            writeInt(0); writeInt(0); writeInt(1000); writeInt(durMs.toInt())
            writeInt(0x10000); writeShort(0x100); writeShort(0); writeInt(0); writeInt(0)
            MATRIX.forEach { writeInt(it) }
            repeat(6) { writeInt(0) }
            writeInt(tracks.size + 1)
        })
        tracks.forEachIndexed { i, t -> write(trak(i, t, durMs, parts, offsets)) }
    }
}

private fun trak(i: Int, t: Track, durMs: Long, parts: List<Part>, offsets: LongArray): ByteArray {
    val mine = parts.indices.filter { parts[it].src == i }
    val total = t.samples.sumOf { it.duration.toLong() }
    val video = t.kind == 'v'
    return box("trak") {
        write(full("tkhd", 0, 3) {
            writeInt(0); writeInt(0); writeInt(i + 1); writeInt(0); writeInt((total * 1000 / t.timescale).toInt())
            writeInt(0); writeInt(0); writeShort(0); writeShort(0); writeShort(if (video) 0 else 0x100); writeShort(0)
            MATRIX.forEach { writeInt(it) }
            writeInt(t.width shl 16); writeInt(t.height shl 16)
        })
        write(box("mdia") {
            write(full("mdhd", 0, 0) { writeInt(0); writeInt(0); writeInt(t.timescale); writeInt(total.toInt()); writeShort(0x55C4); writeShort(0) })
            write(full("hdlr", 0, 0) {
                writeInt(0); writeBytes(if (video) "vide" else "soun"); repeat(3) { writeInt(0) }
                writeBytes(if (video) "VideoHandler" else "SoundHandler"); writeByte(0)
            })
            write(box("minf") {
                write(if (video) full("vmhd", 0, 1) { writeLong(0) } else full("smhd", 0, 0) { writeInt(0) })
                write(box("dinf") { write(full("dref", 0, 0) { writeInt(1); write(full("url ", 0, 1) {}) }) })
                write(stbl(t, mine.map { parts[it] }, mine.map { offsets[it] }))
            })
        })
    }
}

private fun stbl(t: Track, parts: List<Part>, offsets: List<Long>): ByteArray = box("stbl") {
    val s = t.samples
    write(t.stsd)
    write(full("stts", 0, 0) { runs(s.map { it.duration }) })
    if (s.any { it.cto != 0 }) write(full("ctts", if (s.any { it.cto < 0 }) 1 else 0, 0) { runs(s.map { it.cto }) })
    if (t.kind == 'v' && !s.all { it.sync }) write(full("stss", 0, 0) {
        val keys = s.indices.filter { s[it].sync }
        writeInt(keys.size)
        keys.forEach { writeInt(it + 1) }
    })
    write(full("stsc", 0, 0) {
        val rows = ArrayList<IntArray>()
        parts.forEachIndexed { k, p -> if (rows.isEmpty() || rows.last()[1] != p.count) rows.add(intArrayOf(k + 1, p.count)) }
        writeInt(rows.size)
        rows.forEach { writeInt(it[0]); writeInt(it[1]); writeInt(1) }
    })
    write(full("stsz", 0, 0) { writeInt(0); writeInt(s.size); s.forEach { writeInt(it.size) } })
    write(full("stco", 0, 0) { writeInt(offsets.size); offsets.forEach { writeInt(it.toInt()) } })
}

private fun DataOutputStream.runs(v: List<Int>) {
    val rows = ArrayList<IntArray>()
    for (x in v) if (rows.isNotEmpty() && rows.last()[1] == x) rows.last()[0]++ else rows.add(intArrayOf(1, x))
    writeInt(rows.size)
    rows.forEach { writeInt(it[0]); writeInt(it[1]) }
}
