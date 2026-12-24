package boombox.phone.media

import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// The fixtures: tools/make_phone_fixtures.py (ffmpeg); the counts below are ffprobe's (-count_packets).
class MediaTest {
    private fun res(name: String) = File(javaClass.getResource("/$name")!!.toURI())

    private fun frames(name: String): List<ByteArray> {
        val r = AdtsReader(ByteArrayInputStream(res(name).readBytes()))
        val out = ArrayList<ByteArray>()
        while (true) out.add(r.next() ?: break)
        return out
    }

    private fun checkAdts(f: ByteArray) {
        assertEquals(0xFF, f[0].toInt() and 0xFF)
        assertEquals(0xF1, f[1].toInt() and 0xFF)
        val len = ((f[3].toInt() and 3) shl 11) or ((f[4].toInt() and 0xFF) shl 3) or ((f[5].toInt() and 0xFF) shr 5)
        assertEquals(f.size, len)
        assertEquals(1, (f[2].toInt() shr 6) and 3)    // AAC LC
        assertEquals(4, (f[2].toInt() shr 2) and 15)   // 44100
    }

    @Test fun fragmentedAacGivesEveryFrame() {
        val f = frames("audio_frag.m4a")
        assertEquals(131, f.size)
        f.forEach(::checkAdts)
    }

    @Test fun plainAacGivesEveryFrame() {
        val f = frames("audio_plain.m4a")
        assertEquals(88, f.size)
        f.forEach(::checkAdts)
    }

    @Test fun framesAreTheFilesSamples() {
        val f = frames("audio_frag.m4a")
        RandomAccessFile(res("audio_frag.m4a"), "r").use { raf ->
            val t = readTracks(raf).single()
            val s = t.samples[5]
            val raw = ByteArray(s.size)
            raf.seek(s.offset)
            raf.readFully(raw)
            assertContentEquals(raw, f[5].copyOfRange(7, f[5].size))
        }
    }

    @Test fun videoIsNotAudio() {
        assertFailsWith<Mp4Error> { frames("video_frag.mp4") }
    }

    @Test fun garbageEndsQuietlyOrFails() {
        val r = AdtsReader(ByteArrayInputStream(ByteArray(0)))
        assertNull(r.next())
    }

    @Test fun configOfAscs() {
        val lc = assertNotNull(AdtsConfig.of(byteArrayOf(0x12, 0x10)))   // LC, 44100, stereo
        assertEquals(listOf(1, 4, 2), listOf(lc.profile, lc.rateIndex, lc.channels))
        val he = assertNotNull(AdtsConfig.of(byteArrayOf(0x2B, 0x92.toByte(), 0x08, 0x00)))   // HE: 5, 22050 > 44100, LC
        assertEquals(listOf(1, 7, 2), listOf(he.profile, he.rateIndex, he.channels))
        assertNull(AdtsConfig.of(byteArrayOf(0xF8.toByte(), 0, 0, 0)))   // an escaped object type: not ADTS's
    }

    @Test fun videoTrackOfFragments() {
        RandomAccessFile(res("video_frag.mp4"), "r").use { raf ->
            val t = readTracks(raf).single()
            assertEquals('v', t.kind)
            assertEquals(listOf(160, 120), listOf(t.width, t.height))
            assertEquals(30, t.samples.size)
            assertEquals(3, t.samples.count { it.sync })
            assertTrue(t.samples.any { it.cto != 0 })   // (B-frames)
        }
    }

    @Test fun muxKeepsEverySampleAndPutsMoovFirst() {
        val out = File.createTempFile("mux", ".mp4")
        try {
            muxFiles(listOf(res("video_frag.mp4"), res("audio_frag.m4a")), out)
            val head = out.readBytes().copyOfRange(0, 64)
            assertEquals("ftyp", String(head, 4, 4))
            val ftyp = Be(head).i32(0)
            assertEquals("moov", String(head, ftyp + 4, 4))
            RandomAccessFile(out, "r").use { o ->
                val got = readTracks(o)
                assertEquals(listOf('v', 'a'), got.map { it.kind })
                listOf("video_frag.mp4", "audio_frag.m4a").forEachIndexed { i, name ->
                    RandomAccessFile(res(name), "r").use { src ->
                        val want = readTracks(src).single()
                        val have = got[i]
                        assertEquals(want.samples.size, have.samples.size)
                        assertEquals(want.timescale, have.timescale)
                        assertContentEquals(want.stsd, have.stsd)
                        for (k in want.samples.indices step 7) {
                            val a = want.samples[k]
                            val b = have.samples[k]
                            assertEquals(listOf(a.size, a.duration, a.cto), listOf(b.size, b.duration, b.cto))
                            assertEquals(a.sync, b.sync)
                            assertContentEquals(bytes(src, a), bytes(o, b))
                        }
                    }
                }
            }
        } finally {
            out.delete()
        }
    }

    @Test fun joinedReadsAnywhereTheSame() {
        val out = File.createTempFile("mux", ".mp4")
        val files = listOf("video_frag.mp4", "audio_frag.m4a").map { RandomAccessFile(res(it), "r") }
        try {
            muxFiles(listOf(res("video_frag.mp4"), res("audio_frag.m4a")), out)
            val whole = out.readBytes()
            val j = join(files.map(::FileBytes))
            assertEquals(whole.size.toLong(), j.length)
            for (at in whole.indices step 997) {
                val b = ByteArray(minOf(1500, whole.size - at))
                j.read(at.toLong(), b, 0, b.size)
                assertContentEquals(whole.copyOfRange(at, at + b.size), b)
            }
            assertEquals(j.seconds, j.playable(files.map { it.length() }))
            assertEquals(0.0, j.playable(listOf(0L, files[1].length())))   // (no picture yet)
            val half = j.playable(files.map { it.length() / 2 })
            assertTrue(half > 0 && half < j.seconds, "$half of ${j.seconds}")
        } finally {
            files.forEach { it.close() }
            out.delete()
        }
    }

    @Test fun sidxTellsWhereTheFragmentsAre() {
        fun ints(vararg v: Int) = java.nio.ByteBuffer.allocate(4 * v.size).apply { v.forEach { putInt(it) } }.array()
        // version 0: the id, the timescale, the first time, an offset of 10; 2 references of 1000 and 500 bytes
        val v0 = ints(0, 1, 1000, 0, 10, 2, 1000, 5000, 0, 500, 5000, 0)
        assertEquals(listOf(2010L, 3010L), sidxPlaces(Be(v0), 0, 2000))
        val v1 = ints(0x01000000, 1, 1000, 0, 0, 0, 10, 1, 1000, 5000, 0)
        assertEquals(listOf(2010L), sidxPlaces(Be(v1), 0, 2000))
    }

    private fun bytes(f: RandomAccessFile, s: Sample): ByteArray {
        val b = ByteArray(s.size)
        f.seek(s.offset)
        f.readFully(b)
        return b
    }
}
