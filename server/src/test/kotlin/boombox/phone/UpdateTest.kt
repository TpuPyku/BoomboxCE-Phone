package boombox.phone

import com.sun.net.httpserver.HttpServer as Web
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpdateTest {
    private lateinit var web: Web
    private lateinit var dir: File
    private var location: String? = null
    private var code = 302
    private val apk = ByteArray(200_000) { (it * 7).toByte() }

    @BeforeTest fun up() {
        dir = createTempDirectory().toFile()
        web = Web.create(InetSocketAddress("127.0.0.1", 0), 0)
        web.createContext("/r/latest") { x ->
            location?.let { x.responseHeaders.add("Location", it) }
            x.sendResponseHeaders(code, -1)
            x.close()
        }
        web.createContext("/r/download/v0.6.5/BoomboxCE-Phone-0.6.5.apk") { x ->   // (GitHub: on to its files' host)
            x.responseHeaders.add("Location", "/files/a")
            x.sendResponseHeaders(302, -1)
            x.close()
        }
        web.createContext("/files/a") { x ->
            x.sendResponseHeaders(200, apk.size.toLong())
            x.responseBody.use { it.write(apk) }
        }
        web.start()
    }

    @AfterTest fun down() {
        web.stop(0)
        dir.deleteRecursively()
    }

    private fun update() = Update("http://127.0.0.1:${web.address.port}/r")

    @Test fun versions() {
        assertTrue(newerVersion("0.6.10", "0.6.9"))
        assertTrue(newerVersion("0.7", "0.6.9"))
        assertTrue(newerVersion("0.6.5.1", "0.6.5"))
        assertFalse(newerVersion("0.6.5", "0.6.5"))
        assertFalse(newerVersion("0.6.4", "0.6.5"))
        assertFalse(newerVersion("0.6", "0.6.0"))
    }

    @Test fun theLastRelease() {
        location = "$RELEASES/tag/v0.6.5"
        assertEquals("0.6.5", update().latest())
        location = RELEASES   // (GitHub without any release)
        assertNull(update().latest())
        assertNull(releaseVersion("$RELEASES/tag/v0.6.5/../../x"))
        assertNull(releaseVersion(null))
        code = 503
        assertFailsWith<IOException> { update().latest() }
    }

    @Test fun theApkWholeOrNotAtAll() {
        val to = File(dir, "u.apk")
        val said = ArrayList<Int>()
        update().download("0.6.5", to, said::add)
        assertContentEquals(apk, to.readBytes())
        assertEquals(100, said.last())
        assertEquals(said.distinct(), said)
        to.delete()
        assertFailsWith<IOException> { update().download("0.6.6", to) }
        assertEquals(0, dir.list()!!.size)
    }
}
