// Formats.kt - which of a video's formats the head unit can play: H.264 (avc1, its hardware decoder; not VP9, not
// AV1) at most as tall as asked, and AAC (itag 140, else another audio/mp4). Only direct URLs: no cipher to solve
// and no "n" to transform (YouTube's visionOS client gives such URLs).
package boombox.phone

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

class Picked(val videoUrl: String, val videoLen: Long, val audioUrl: String, val audioLen: Long, val width: Int, val height: Int)

private class Fmt(val itag: Int, val mime: String, val url: String, val len: Long, val width: Int, val height: Int, val bitrate: Int)

fun pickVideo(playerJson: String, maxHeight: Int): Picked? {
    val root = runCatching { Json.parseToJsonElement(playerJson) as JsonObject }.getOrNull() ?: return null
    val sd = root["streamingData"] as? JsonObject ?: return null
    val fmts = (sd["adaptiveFormats"] as? JsonArray).orEmpty().mapNotNull { fmtOf(it as? JsonObject) }
    val video = fmts.filter { it.mime.startsWith("video/mp4") && "avc1" in it.mime && it.height in 1..maxHeight }
        .maxWithOrNull(compareBy<Fmt> { it.height }.thenBy { -it.bitrate }) ?: return null
    val audio = fmts.filter { it.mime.startsWith("audio/mp4") }
        .maxWithOrNull(compareBy<Fmt> { if (it.itag == 140) 1 else 0 }.thenBy { it.bitrate }) ?: return null
    return Picked(video.url, video.len, audio.url, audio.len, video.width, video.height)
}

private fun fmtOf(o: JsonObject?): Fmt? {
    o ?: return null
    fun s(k: String) = o[k]?.jsonPrimitive?.contentOrNull
    fun i(k: String) = o[k]?.jsonPrimitive?.intOrNull ?: 0
    val url = s("url") ?: return null   // (a signatureCipher: not ours to solve)
    if (Regex("""[?&]n=""").containsMatchIn(url)) return null
    val len = s("contentLength")?.toLongOrNull() ?: return null   // (bounded pieces need the length)
    return Fmt(i("itag"), s("mimeType").orEmpty(), url, len, i("width"), i("height"), i("bitrate"))
}

/** Why YouTube will not play it (playabilityStatus.reason), null - it will or says nothing. */
fun playReason(playerJson: String): String? = runCatching {
    val st = (Json.parseToJsonElement(playerJson) as JsonObject)["playabilityStatus"] as? JsonObject
    st?.get("reason")?.jsonPrimitive?.contentOrNull?.takeIf { st["status"]?.jsonPrimitive?.contentOrNull != "OK" }
}.getOrNull()

/** A client playback nonce: 16 of YouTube's base64url letters. */
fun nonce(): String {
    val abc = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
    val r = java.security.SecureRandom()
    return String(CharArray(16) { abc[r.nextInt(64)] })
}
