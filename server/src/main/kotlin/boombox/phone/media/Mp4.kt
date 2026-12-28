// Mp4.kt - just enough of ISO BMFF (MP4) for BoomboxCE Phone: YouTube's DASH files (fragmented: moov, then
// moof + mdat pairs) and plain ones (moov with the sample tables). Read here: the tracks (timescale, the sample entry
// box as it is, the AAC config) and every sample's place, size, duration, composition offset, key flag.
package boombox.phone.media

import java.io.RandomAccessFile

/** Big-endian reads over a byte array (a box held in memory). */
internal class Be(val b: ByteArray) {
    fun u8(p: Int) = b[p].toInt() and 0xFF
    fun u16(p: Int) = (u8(p) shl 8) or u8(p + 1)
    fun u32(p: Int): Long = (u16(p).toLong() shl 16) or u16(p + 2).toLong()
    fun i32(p: Int): Int = u32(p).toInt()
    fun u64(p: Int): Long = (u32(p) shl 32) or u32(p + 4)
    fun type(p: Int) = String(b, p, 4, Charsets.ISO_8859_1)
}

/** A box inside a parent held in memory: its type and where its body lies (after its header). */
internal class Child(val type: String, val start: Int, val body: Int, val end: Int)

internal fun children(be: Be, from: Int, to: Int): List<Child> {
    val out = ArrayList<Child>()
    var p = from
    while (p + 8 <= to) {
        var size = be.u32(p)
        var head = 8
        if (size == 1L && p + 16 <= to) {
            size = be.u64(p + 8)
            head = 16
        } else if (size == 0L) {
            size = (to - p).toLong()
        }
        if (size < head || p + size > to) break   // (a broken one: the rest is not trusted)
        out.add(Child(be.type(p + 4), p, p + head, (p + size).toInt()))
        p += size.toInt()
    }
    return out
}

internal fun Be.find(from: Int, to: Int, vararg path: String): Child? {
    var range = from to to
    var hit: Child? = null
    for (t in path) {
        hit = children(this, range.first, range.second).firstOrNull { it.type == t } ?: return null
        range = hit.body to hit.end
    }
    return hit
}

class Sample(val offset: Long, val size: Int, val duration: Int, val cto: Int, val sync: Boolean)

class Track(
    val id: Int,
    val kind: Char,          // 'v' video, 'a' audio, '?' other
    val timescale: Int,
    val stsd: ByteArray,     // the whole stsd box (its sample entry: avc1 + avcC, mp4a + esds)
    val width: Int,
    val height: Int,
    val asc: ByteArray?,     // AAC's AudioSpecificConfig (audio only)
) {
    val samples = ArrayList<Sample>()
    internal var defDur = 0
    internal var defSize = 0
    internal var defFlags = 0
}

/** The tracks of a moov box's bytes (the box itself, header included), samples of a plain file filled in. */
fun parseMoov(moov: ByteArray): List<Track> {
    val be = Be(moov)
    val top = children(be, 0, moov.size).firstOrNull { it.type == "moov" } ?: return emptyList()
    val tracks = ArrayList<Track>()
    val trex = HashMap<Int, IntArray>()
    be.find(top.body, top.end, "mvex")?.let { mvex ->
        for (c in children(be, mvex.body, mvex.end).filter { it.type == "trex" })
            trex[be.i32(c.body + 4)] = intArrayOf(be.i32(c.body + 12), be.i32(c.body + 16), be.i32(c.body + 20))
    }
    for (trak in children(be, top.body, top.end).filter { it.type == "trak" }) {
        val t = trackOf(be, trak) ?: continue
        trex[t.id]?.let { t.defDur = it[0]; t.defSize = it[1]; t.defFlags = it[2] }
        tracks.add(t)
    }
    return tracks
}

private fun trackOf(be: Be, trak: Child): Track? {
    val tkhd = be.find(trak.body, trak.end, "tkhd") ?: return null
    val id = be.i32(tkhd.body + if (be.u8(tkhd.body) == 1) 20 else 12)
    val mdhd = be.find(trak.body, trak.end, "mdia", "mdhd") ?: return null
    val timescale = be.i32(mdhd.body + if (be.u8(mdhd.body) == 1) 20 else 12)
    val hdlr = be.find(trak.body, trak.end, "mdia", "hdlr") ?: return null
    val kind = when (be.type(hdlr.body + 8)) { "vide" -> 'v'; "soun" -> 'a'; else -> '?' }
    val stbl = be.find(trak.body, trak.end, "mdia", "minf", "stbl") ?: return null
    val stsd = be.find(stbl.body, stbl.end, "stsd") ?: return null
    val entry = children(be, stsd.body + 8, stsd.end).firstOrNull() ?: return null
    val w = if (kind == 'v') be.u16(entry.body + 24) else 0
    val h = if (kind == 'v') be.u16(entry.body + 26) else 0
    val asc = if (kind == 'a') ascOf(be, entry) else null
    val t = Track(id, kind, timescale, be.b.copyOfRange(stsd.start, stsd.end), w, h, asc)
    plainSamples(be, stbl, t)
    return t
}

// mp4a: 28 bytes of the audio sample entry, then its boxes (esds: descriptors 03 > 04 > 05 = the config)
private fun ascOf(be: Be, entry: Child): ByteArray? {
    val esds = children(be, entry.body + 28, entry.end).firstOrNull { it.type == "esds" } ?: return null
    var p = esds.body + 4
    while (p < esds.end) {
        val tag = be.u8(p++)
        var len = 0
        for (i in 0 until 4) {
            val c = be.u8(p++)
            len = (len shl 7) or (c and 0x7F)
            if (c and 0x80 == 0) break
        }
        when (tag) {
            0x03 -> {   // ES_ID, flags, then what the flags say
                val flags = be.u8(p + 2)
                p += 3
                if (flags and 0x80 != 0) p += 2
                if (flags and 0x40 != 0) p += 1 + be.u8(p)
                if (flags and 0x20 != 0) p += 2
            }
            0x04 -> p += 13
            0x05 -> return if (p + len <= esds.end) be.b.copyOfRange(p, p + len) else null
            else -> p += len
        }
    }
    return null
}

// A plain file's tables: stsz sizes, stco/co64 chunks with stsc's samples a chunk, stts durations, ctts, stss
private fun plainSamples(be: Be, stbl: Child, t: Track) {
    fun box(name: String) = be.find(stbl.body, stbl.end, name)
    val stsz = box("stsz") ?: return
    val n = be.i32(stsz.body + 8)
    if (n <= 0) return   // (a fragmented file's: empty)
    val fixed = be.i32(stsz.body + 4)
    val sizes = IntArray(n) { if (fixed != 0) fixed else be.i32(stsz.body + 12 + 4 * it) }
    val co = box("stco")
    val co64 = box("co64")
    val chunks = when {
        co != null -> LongArray(be.i32(co.body + 4)) { be.u32(co.body + 8 + 4 * it) }
        co64 != null -> LongArray(be.i32(co64.body + 4)) { be.u64(co64.body + 8 + 8 * it) }
        else -> return
    }
    val stsc = box("stsc") ?: return
    val runs = be.i32(stsc.body + 4)
    val durs = runsOf(be, box("stts"), n)
    val ctos = runsOf(be, box("ctts"), n)
    val stss = box("stss")
    val sync = BooleanArray(n) { stss == null }
    if (stss != null) for (i in 0 until be.i32(stss.body + 4)) {
        val k = be.i32(stss.body + 8 + 4 * i) - 1
        if (k in 0 until n) sync[k] = true
    }
    var s = 0
    for (c in chunks.indices) {
        var per = 0
        for (r in 0 until runs) if (be.i32(stsc.body + 8 + 12 * r) - 1 <= c) per = be.i32(stsc.body + 12 + 12 * r)
        var off = chunks[c]
        for (k in 0 until per) {
            if (s >= n) return
            t.samples.add(Sample(off, sizes[s], durs[s], ctos[s], sync[s]))
            off += sizes[s]
            s++
        }
    }
}

private fun runsOf(be: Be, box: Child?, n: Int): IntArray {
    val out = IntArray(n)
    if (box == null) return out
    var s = 0
    for (r in 0 until be.i32(box.body + 4)) {
        val count = be.i32(box.body + 8 + 8 * r)
        val v = be.i32(box.body + 12 + 8 * r)
        for (k in 0 until count) if (s < n) out[s++] = v
    }
    return out
}

/** A moof box's samples of one track (moofStart: the box's place in the file; the data offsets count from it). */
fun moofSamples(moof: ByteArray, moofStart: Long, t: Track): List<Sample> {
    val be = Be(moof)
    val top = children(be, 0, moof.size).firstOrNull { it.type == "moof" } ?: return emptyList()
    val out = ArrayList<Sample>()
    for (traf in children(be, top.body, top.end).filter { it.type == "traf" }) {
        val tfhd = be.find(traf.body, traf.end, "tfhd") ?: continue
        if (be.i32(tfhd.body + 4) != t.id) continue
        val f = be.i32(tfhd.body) and 0xFFFFFF
        var p = tfhd.body + 8
        var base = moofStart
        if (f and 0x01 != 0) { base = be.u64(p); p += 8 }
        if (f and 0x02 != 0) p += 4
        var dDur = t.defDur
        var dSize = t.defSize
        var dFlags = t.defFlags
        if (f and 0x08 != 0) { dDur = be.i32(p); p += 4 }
        if (f and 0x10 != 0) { dSize = be.i32(p); p += 4 }
        if (f and 0x20 != 0) dFlags = be.i32(p)
        var next = base   // (several truns without their own offset: one after another)
        for (trun in children(be, traf.body, traf.end).filter { it.type == "trun" }) {
            val v = be.u8(trun.body)
            val tf = be.i32(trun.body) and 0xFFFFFF
            val count = be.i32(trun.body + 4)
            var q = trun.body + 8
            var off = next
            if (tf and 0x001 != 0) { off = base + be.i32(q); q += 4 }
            var first = -1
            if (tf and 0x004 != 0) { first = be.i32(q); q += 4 }
            for (i in 0 until count) {
                var dur = dDur
                var size = dSize
                var flags = if (i == 0 && first != -1) first else dFlags
                var cto = 0
                if (tf and 0x100 != 0) { dur = be.i32(q); q += 4 }
                if (tf and 0x200 != 0) { size = be.i32(q); q += 4 }
                if (tf and 0x400 != 0) { flags = be.i32(q); q += 4 }
                if (tf and 0x800 != 0) { cto = if (v == 0) be.u32(q).toInt() else be.i32(q); q += 4 }
                out.add(Sample(off, size, dur, cto, flags and 0x00010000 == 0))   // (sample_is_non_sync_sample)
                off += size
            }
            next = off
        }
    }
    return out
}

/** Bytes read by their place: a file, YouTube's (Partial.kt), the joined video (Mux.kt). */
interface Bytes {
    val length: Long
    /** All `n` of them; IOException when they cannot be had. */
    fun read(at: Long, b: ByteArray, off: Int, n: Int)
    /** These places are read soon: a far source fetches them at once, not one by one. */
    fun ahead(places: List<Long>) {}
}

class FileBytes(private val f: RandomAccessFile) : Bytes {
    override val length: Long get() = f.length()
    @Synchronized override fun read(at: Long, b: ByteArray, off: Int, n: Int) {
        f.seek(at)
        f.readFully(b, off, n)
    }
}

/** Where a sidx box (its body in be, at its end in the file) says the fragments start. */
internal fun sidxPlaces(be: Be, body: Int, boxEnd: Long): List<Long> {
    val v1 = be.u8(body) == 1
    var p = body + 12
    var at = boxEnd + if (v1) be.u64(p + 8) else be.u32(p + 4)
    p += if (v1) 16 else 8
    val out = ArrayList<Long>()
    val n = be.u16(p + 2)
    for (i in 0 until n) {
        out.add(at)
        at += be.u32(p + 4 + 12 * i) and 0x7FFFFFFF
    }
    return out
}

/** A whole file's tracks with all their samples (plain or fragmented): only its boxes' heads, moov and moofs read. */
fun readTracks(f: Bytes): List<Track> {
    var tracks: List<Track> = emptyList()
    var p = 0L
    val len = f.length
    val head = ByteArray(16)
    while (p + 8 <= len) {
        f.read(p, head, 0, 8)
        var size = Be(head).u32(0)
        val type = Be(head).type(4)
        if (size == 1L && p + 16 <= len) {
            f.read(p + 8, head, 8, 8)
            size = Be(head).u64(8)
        } else if (size == 0L) size = len - p
        if (size < 8 || p + size > len) break
        if (type == "moov" || type == "moof" || type == "sidx") {
            if (size > MAX_BOX) throw Mp4Error("a $type of $size bytes")
            val box = ByteArray(size.toInt())
            f.read(p, box, 0, box.size)
            when (type) {
                "moov" -> tracks = parseMoov(box)
                "sidx" -> f.ahead(sidxPlaces(Be(box), 8, p + size))
                else -> for (t in tracks) t.samples.addAll(moofSamples(box, p, t))
            }
        }
        p += size
    }
    return tracks
}

/** Where a plain file's pictures and sound start (its first mdat): what comes before has to be there first; 0 - not seen. */
fun mediaStart(f: Bytes): Long {
    val head = ByteArray(16)
    var p = 0L
    while (p + 16 <= f.length) {
        f.read(p, head, 0, 16)
        val be = Be(head)
        if (be.type(4) == "mdat") return p
        val size = be.u32(0).let { if (it == 1L) be.u64(8) else it }
        if (size < 8) break
        p += size
    }
    return 0
}

private const val MAX_BOX = 32L shl 20

fun readTracks(f: RandomAccessFile): List<Track> = readTracks(FileBytes(f))
