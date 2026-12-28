package boombox.phone

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

class NetTest {
    private val data = ByteArray(5 * (1 shl 20) / 2) { (it * 31 + it / 1000).toByte() }   // 10 pieces

    // YouTube's way: an address (/0, /1...) gives `each` pieces, then 403
    private fun <T> served(each: Int, act: (String) -> T): T {
        val left = HashMap<String, Int>()
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/") { x ->
            val n = left.getOrDefault(x.requestURI.path, each)
            left[x.requestURI.path] = n - 1
            val (a, b) = x.requestURI.query.substringAfter("range=").split('-').map { it.toInt() }
            if (n <= 0) x.sendResponseHeaders(403, -1)
            else {
                x.sendResponseHeaders(200, (b - a + 1).toLong())
                x.responseBody.write(data, a, b - a + 1)
            }
            x.close()
        }
        s.start()
        try { return act("http://127.0.0.1:${s.address.port}") } finally { s.stop(0) }
    }

    private fun media(url: String) = Media(url, data.size.toLong(), emptyMap())

    private fun tmp() = File.createTempFile("bbnet", ".v")

    private fun all(f: PartialFile) = ByteArray(data.size).also { f.read(0, it, 0, it.size) }

    @Test fun refusedInTheMiddleGoesOnWithANewAddress() = served(4) { u ->
        var asked = 0
        PartialFile(Source(media("$u/0"), 1) { asked++; media("$u/$asked") }, tmp()).use { f ->
            assertContentEquals(data, all(f))
            assertEquals(2, asked)
            assertEquals(data.size.toLong(), f.endFrom(0))
        }
    }

    // A 403: the next address as another guest; anything else that failed: the same one
    @Test fun onlyARefusalChangesTheGuest() {
        for ((status, want) in listOf(403 to true, 500 to false)) {
            val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
            s.createContext("/") { x -> x.sendResponseHeaders(status, -1); x.close() }
            s.start()
            try {
                val told = ArrayList<Boolean>()
                val h = HeadBytes(Source(media("http://127.0.0.1:${s.address.port}/0"), 1) { told.add(it); media("http://127.0.0.1:${s.address.port}/1") })
                assertFailsWith<IOException> { h.read(0, ByteArray(16), 0, 16) }
                assertEquals(setOf(want), told.toSet(), "$status")
            } finally { s.stop(0) }
        }
    }

    @Test fun severalConnectionsGiveTheSame() = served(3) { u ->
        val asked = java.util.concurrent.atomic.AtomicInteger()
        PartialFile(Source(media("$u/0"), 1) { media("$u/${asked.incrementAndGet()}") }, tmp(), 4).use { f ->
            assertContentEquals(data, all(f))
            assertEquals(data.size.toLong(), f.endFrom(0))
        }
    }

    @Test fun neverGivenGivesUp() = served(0) { u ->
        var asked = 0
        PartialFile(Source(media("$u/0"), 1) { asked++; media("$u/$asked") }, tmp()).use { f ->
            assertFailsWith<IOException> { all(f) }
            assertEquals(7, asked)
            assertNotNull(f.failure())
        }
        Unit
    }

    @Test fun anotherFileIsNotJoined() = served(1) { u ->
        PartialFile(Source(media("$u/0"), 1) { Media("$u/1", 7, emptyMap()) }, tmp()).use { f ->
            assertFailsWith<IOException> { all(f) }
        }
        Unit
    }

    // A far place asked while the beginning still comes: fetched next, the gap after it
    @Test fun aReaderAheadIsServedFirst() {
        val open = CountDownLatch(1)
        val asked = Collections.synchronizedList(ArrayList<Int>())
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.executor = Executors.newCachedThreadPool()
        s.createContext("/") { x ->
            val (a, b) = x.requestURI.query.substringAfter("range=").split('-').map { it.toInt() }
            asked.add(a)
            x.sendResponseHeaders(200, (b - a + 1).toLong())
            x.responseBody.write(data, a, 100)
            x.responseBody.flush()
            if (a == 0) open.await(5, TimeUnit.SECONDS)
            runCatching { x.responseBody.write(data, a + 100, b - a - 99) }
            x.close()
        }
        s.start()
        try {
            PartialFile(Source(media("http://127.0.0.1:${s.address.port}/0"), 1) { error("no") }, tmp()).use { f ->
                val b = ByteArray(1000)
                f.read(0, b, 0, 50)
                Thread { Thread.sleep(200); open.countDown() }.start()   // (the reader below waits by then)
                f.read(data.size - 1000L, b, 0, 1000)
                assertContentEquals(data.copyOfRange(data.size - 1000, data.size), b)
                assertEquals(data.size - 1000, asked[1])
                assertContentEquals(data, all(f))
            }
        } finally { s.stop(0) }
    }

    @Test fun headsAreFetchedOnceAhead() = served(100) { u ->
        val h = HeadBytes(Source(media("$u/0"), 1) { error("no") })
        h.ahead(listOf(5000, 1_500_000, data.size - 10L, data.size + 5L))
        val b = ByteArray(10)
        for (at in listOf(5000L, 5100L, 1_500_000L, 1_500_020L, data.size - 10L, 700_000L)) {
            h.read(at, b, 0, 10)
            assertContentEquals(data.copyOfRange(at.toInt(), at.toInt() + 10), b)
        }
    }

    @Test fun howMuchAheadIsEnough() {
        assertEquals(15.0, readyNeeds(here = 40.0, all = 300.0, elapsed = 20.0))    // a ready file twice as fast
        assertEquals(60.0, readyNeeds(here = 30.0, all = 300.0, elapsed = 20.0))
        assertEquals(0.0, readySeconds(3_500_000, 3_580_000, 300_000_000, 4216.0))   // (a film's tables only)
        assertEquals(50.0, readySeconds(150, 100, 200, 100.0))
        assertEquals(100.0, readySeconds(200, 0, 200, 100.0))
        assertEquals(60.0, startNeeds(here = 40.0, all = 300.0, elapsed = 20.0))    // faster than it plays
        assertEquals(120.0, startNeeds(here = 40.0, all = 300.0, elapsed = 80.0))   // slower: two minutes
        assertEquals(30.0, startNeeds(here = 1.0, all = 30.0, elapsed = 80.0))
    }
}
