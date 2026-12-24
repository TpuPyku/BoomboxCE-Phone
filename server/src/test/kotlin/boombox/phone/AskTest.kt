// AskTest.kt - a YouTube that does not answer: the questions end, and those who wait for one page end together
package boombox.phone

import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.system.measureTimeMillis
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.delay

class AskTest {
    @Test fun anAnswerAndErrors() {
        assertEquals(7, ask { 7 })
        assertEquals(404, assertFailsWith<YtError> { ask { throw YtError("нет", 404) } }.status)
        assertEquals(YT_SILENT, assertFailsWith<YtError> { ask { throw IOException("reset") } }.message)
    }

    @Test fun silenceEnds() {
        val ms = measureTimeMillis { assertEquals(504, assertFailsWith<YtError> { ask(200) { delay(20000) } }.status) }
        assertTrue(ms in 150..3000, "$ms ms")
    }

    @Test fun oneFailureForAllWhoWait() {
        val asked = AtomicInteger()
        val silent = object : Yt by FakeYt(Files.createTempDirectory("ask").toFile()) {
            override fun home(): List<HomeRow> { asked.incrementAndGet(); return ask(300) { delay(20000); emptyList() } }
        }
        val http = HttpServer(0, handle = Server(silent, Files.createTempDirectory("v").toFile())::handle)
        val port = http.start()
        val codes = java.util.Collections.synchronizedList(ArrayList<Int>())
        List(6) {
            thread {
                val c = java.net.URI("http://127.0.0.1:$port/api/home").toURL().openConnection() as java.net.HttpURLConnection
                codes.add(c.responseCode)
            }
        }.forEach { it.join() }
        http.stop()
        assertEquals(List(6) { 504 }, codes.toList())
        assertEquals(1, asked.get())
    }
}
