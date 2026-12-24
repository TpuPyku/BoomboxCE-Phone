// Adts.kt - YouTube's AAC (itag 140, an MP4 file) as ADTS frames, read as it comes: no transcoding, only each AAC
// frame given its 7-byte ADTS header. ADTS frames join into one endless stream (track after track) that BASS's
// bass_aac plays on the head unit, as it plays an AAC radio.
package boombox.phone.media

import java.io.EOFException
import java.io.InputStream

/** The ADTS header's fixed fields from an AudioSpecificConfig: profile (object type - 1), rate index, channels. */
class AdtsConfig(val profile: Int, val rateIndex: Int, val channels: Int) {
    fun header(payload: Int): ByteArray {
        val len = payload + 7
        return byteArrayOf(
            0xFF.toByte(), 0xF1.toByte(),
            ((profile shl 6) or (rateIndex shl 2) or (channels shr 2)).toByte(),
            (((channels and 3) shl 6) or (len shr 11)).toByte(),
            ((len shr 3) and 0xFF).toByte(),
            (((len and 7) shl 5) or 0x1F).toByte(),
            0xFC.toByte(),
        )
    }

    companion object {
        private val RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)

        /** null: not AAC ADTS can carry (an object type above 4 after HE-AAC's own, an odd rate). */
        fun of(asc: ByteArray): AdtsConfig? {
            val bits = Bits(asc)
            var aot = bits.aot()
            var rate = bits.rate()
            val ch = bits.read(4)
            if (aot == 5 || aot == 29) {   // HE-AAC: its core's rate and type (the decoder finds the SBR itself)
                bits.rate()
                aot = bits.aot()
            }
            if (aot !in 1..4 || rate !in 0..12 || ch !in 1..7) return null
            return AdtsConfig(aot - 1, rate, ch)
        }

        private class Bits(val b: ByteArray) {
            var pos = 0
            fun read(n: Int): Int {
                var v = 0
                repeat(n) {
                    val byte = if (pos / 8 < b.size) b[pos / 8].toInt() else 0
                    v = (v shl 1) or ((byte shr (7 - pos % 8)) and 1)
                    pos++
                }
                return v
            }
            fun aot(): Int = read(5).let { if (it == 31) 32 + read(6) else it }
            fun rate(): Int = read(4).let { if (it == 15) RATES.indexOf(read(24)).let { i -> if (i < 0) 99 else i } else it }
        }
    }
}

/**
 * Reads an MP4 file (plain with the moov first, or fragmented) from a stream once, front to back, and hands out
 * its AAC track's frames with their ADTS headers. Large mdat boxes are not held: samples are cut as they pass.
 */
class AdtsReader(private val input: InputStream) {
    private var pos = 0L
    private var cfg: AdtsConfig? = null
    private var track: Track? = null
    private val pending = ArrayDeque<Sample>()   // the samples known, by their place in the file
    private var mdatEnd = -1L
    var durationMs = 0L
        private set

    /** The next frame with its header, null at the file's end. Throws when the file is not AAC in MP4. */
    fun next(): ByteArray? {
        while (true) {
            if (mdatEnd >= 0) {
                val s = pending.firstOrNull()
                if (s != null && s.offset >= pos && s.offset + s.size <= mdatEnd) {
                    skip(s.offset - pos)
                    pending.removeFirst()
                    val c = cfg ?: throw Mp4Error("no AAC config")
                    val out = ByteArray(7 + s.size)
                    c.header(s.size).copyInto(out)
                    readFully(out, 7, s.size)
                    return out
                }
                while (pending.isNotEmpty() && pending.first().offset < pos) pending.removeFirst()   // (passed: odd)
                skip(mdatEnd - pos)
                mdatEnd = -1
            }
            if (!box()) return null
        }
    }

    private fun box(): Boolean {
        val head = ByteArray(16)
        if (!readOrEnd(head, 8)) return false
        val at = pos - 8
        var size = Be(head).u32(0)
        val type = Be(head).type(4)
        var hl = 8
        if (size == 1L) {
            readFully(head, 8, 8)
            size = Be(head).u64(8)
            hl = 16
        }
        when {
            type == "mdat" -> mdatEnd = if (size == 0L) Long.MAX_VALUE else at + size
            size < hl -> throw Mp4Error("broken box $type")
            type == "moov" || type == "moof" -> {
                if (size > 16L shl 20) throw Mp4Error("$type too big")
                val box = ByteArray(size.toInt())
                head.copyInto(box, 0, 0, hl)
                readFully(box, hl, box.size - hl)
                if (type == "moov") moov(box) else {
                    val t = track ?: throw Mp4Error("moof before moov")
                    pending.addAll(moofSamples(box, at, t).sortedBy { it.offset })
                }
            }
            else -> skip(at + size - pos)
        }
        return true
    }

    private fun moov(box: ByteArray) {
        val t = parseMoov(box).firstOrNull { it.kind == 'a' } ?: throw Mp4Error("no audio track")
        cfg = AdtsConfig.of(t.asc ?: throw Mp4Error("no AAC config")) ?: throw Mp4Error("not AAC")
        track = t
        pending.addAll(t.samples.sortedBy { it.offset })
        if (t.timescale > 0) durationMs = t.samples.sumOf { it.duration.toLong() } * 1000 / t.timescale
    }

    private fun readOrEnd(b: ByteArray, n: Int): Boolean {
        var got = 0
        while (got < n) {
            val k = input.read(b, got, n - got)
            if (k < 0) {
                if (got == 0) return false
                throw EOFException()
            }
            got += k
        }
        pos += n
        return true
    }

    private fun readFully(b: ByteArray, off: Int, n: Int) {
        var got = 0
        while (got < n) {
            val k = input.read(b, off + got, n - got)
            if (k < 0) throw EOFException()
            got += k
        }
        pos += n
    }

    private fun skip(n: Long) {
        var left = n
        val buf = ByteArray(8192)
        while (left > 0) {
            val k = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
            if (k < 0) {
                if (mdatEnd == Long.MAX_VALUE) { pos += n - left; return }   // (an mdat to the file's end)
                throw EOFException()
            }
            left -= k
        }
        pos += n
    }
}

class Mp4Error(msg: String) : Exception(msg)
