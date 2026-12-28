// ServerMain.kt - the server on a PC (the checks with BoomboxCEPC.exe; the phone runs it in its app):
//   serve [--port 8765] [--cookie-file F] [--demo DIR] [--videos DIR] [--places F]   (--demo: FakeYt, the folder's files)
//   adts IN.m4a OUT.aac                                                  (Adts.kt on a file)
//   mux VIDEO.mp4 AUDIO.m4a OUT.mp4                                      (Mux.kt on files)
// The cookie file holds one Cookie header's value (a YouTube Music login); it is read, never printed.
package boombox.phone

import boombox.phone.media.AdtsReader
import boombox.phone.media.muxFiles
import java.io.File

fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        "adts" -> {
            val r = AdtsReader(File(args[1]).inputStream().buffered())
            File(args[2]).outputStream().use { o -> while (true) o.write(r.next() ?: break) }
        }
        "mux" -> muxFiles(listOf(File(args[1]), File(args[2])), File(args[3]))
        "serve" -> serve(args.drop(1))
        else -> println("serve [--port N] [--cookie-file F] [--demo DIR] [--videos DIR] | adts IN OUT | mux V A OUT")
    }
}

private fun serve(a: List<String>) {
    fun opt(name: String) = a.indexOf(name).takeIf { it >= 0 && it + 1 < a.size }?.let { a[it + 1] }
    val port = opt("--port")?.toInt() ?: 8765
    val demo = opt("--demo")
    val yt: Yt = if (demo != null) FakeYt(File(demo)) else InnerTubeYt(opt("--cookie-file")?.let { File(it).readText().trim() })
    val server = Server(yt, File(opt("--videos") ?: "phone-videos"), log = { System.err.println(it) },
        places = opt("--places")?.let(::File))
    HttpServer(port, handle = server::handle).start()
    println("$APP $VER on port $port (${if (demo != null) "demo" else "YouTube"}, login: ${yt.account() != null})")
    Thread.currentThread().join()
}
