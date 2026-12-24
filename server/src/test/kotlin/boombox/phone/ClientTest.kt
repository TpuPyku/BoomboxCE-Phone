package boombox.phone

import com.sun.net.httpserver.HttpServer
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertEquals

class ClientTest {
    /** The library hands its requests over as objects (the site's pages, the likes): the client must write them as JSON. */
    @Test fun objectsAreSentAsJson() {
        var body = ""
        val s = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        s.createContext("/") { x ->
            body = String(x.requestBody.readBytes())
            x.sendResponseHeaders(200, 2)
            x.responseBody.use { it.write("ok".toByteArray()) }
        }
        s.start()
        try {
            youTubeHttp().use { c ->
                val got = runBlocking {
                    c.post("http://127.0.0.1:${s.address.port}/") {
                        contentType(ContentType.Application.Json)
                        setBody(buildJsonObject { put("browseId", "FEhistory") })
                    }.bodyAsText()
                }
                assertEquals("ok", got)
            }
            assertEquals("""{"browseId":"FEhistory"}""", body)
        } finally {
            s.stop(0)
        }
    }
}
