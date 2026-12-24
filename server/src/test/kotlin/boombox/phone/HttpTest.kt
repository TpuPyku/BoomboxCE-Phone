// HttpTest.kt - the server that must go on answering: a request that dies, more connections than it takes.
package boombox.phone

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class HttpTest {
    private val hold = CountDownLatch(1)
    private val inside = CountDownLatch(2)
    private val heard = AtomicInteger()
    private val http = HttpServer(0, most = 2, onRequest = { heard.incrementAndGet() }) { req, resp ->
        when (req.path) {
            "/die" -> throw OutOfMemoryError("made up")
            "/hold" -> { inside.countDown(); hold.await(20, TimeUnit.SECONDS) }
        }
        resp.json(200, "{}")
    }
    private val base = "http://127.0.0.1:${http.start()}"

    @AfterTest fun down() {
        hold.countDown()
        http.stop()
    }

    private fun code(path: String): Int {
        val c = URI(base + path).toURL().openConnection() as HttpURLConnection
        c.connectTimeout = 3000
        c.readTimeout = 5000
        return c.responseCode
    }

    @Test fun `a request that dies does not end the server`() {
        repeat(5) { assertFailsWith<IOException> { code("/die") } }
        assertEquals(200, code("/x"))
        assertTrue(heard.get() >= 6)   // (Java's client asks a dead GET again)
    }

    @Test fun `more connections than it takes are let go, later ones answered`() {
        val held = List(2) { thread { runCatching { code("/hold") } } }
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        assertFailsWith<IOException> { code("/x") }
        hold.countDown()
        held.forEach { it.join(5000) }
        Thread.sleep(100)
        assertEquals(200, code("/x"))
    }
}
