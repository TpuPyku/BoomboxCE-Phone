// Api.kt - the answers' JSON: VestaYTMusic's (the user's home server; BoomboxCE reads both alike) and the phone's own.
//
//   GET /api/status                  {app: "BoomboxCE-Phone", ver, login, account, likes, search, video}
//   GET /api/playlists               {playlists: [{id, title, count, thumb}]}
//   GET /api/home                    {rows: [{title, playlists: [{id, title, count, thumb, kind, sub}]}]}  kind: playlist,
//                                    album (both played), mood (its playlists: /api/mood)
//   GET /api/mood/<id>               {playlists: [...]}: a mood's or a genre's
//   GET /api/tube                    /api/home's shape: the YouTube site's rows; kind: video (count: its seconds, sub: the
//                                    channel), videos (a playlist: /api/tube/list)
//   GET /api/tube/list/<id>          {name, playlist, tracks: [...]}: a playlist's videos
//   GET /api/vk                      /api/home's shape: VK Video's sections (a guest's), kind: video, ids "vk..."
//   GET /api/search?q=               {tracks: [...], videos: [...], playlists: [...]}  (a track: {id, title, artist, dur})
//   GET /play/<kind>/<id>[.ext]      one endless ADTS AAC stream: liked/me, playlist/<id>, radio/<videoId>, radio/me,
//                                    album/<browseId>
//   GET /now                         {playing, source, track: {videoId, title, artist, duration, thumb, clip}}  (clip:
//                                    the song's video for /api/video, "" none or not found yet)
//   GET /next, /prev, /stop          the stream's jumps (then /now's answer)
//   GET /like, /dislike, /unlike     the playing track's mark in the account (then /now's answer)
//   GET /img?s=<px>&u=<URL>         a cover from YouTube's picture hosts (JPEG or PNG), sized near px
//   GET /api/video/<id>?h=480        {state: prep | ready | error, progress, error, url}
//   GET /api/artist/<id>, /api/album/<id>   {name, playlist, tracks: [...]} (a track also: artistId, albumId)
//   GET /follow/<artistId>?on=1|0    the artist followed (the channel subscribed) or not
//   GET /rate/<videoId>?r=1|0|-1     any track's like / neither / dislike in the account
//   GET /video/<id>-<h>.mp4          the ready video, Range served
//   an error: 4xx / 5xx with {error: "text for the user"}
package boombox.phone

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

const val APP = "BoomboxCE-Phone"
const val VER = "0.6.4"   // (the app's: app/build.gradle.kts; the unit asks to update an older one)

fun errorJson(text: String) = buildJsonObject { put("error", text) }.toString()

fun statusJson(account: String?) = buildJsonObject {
    put("app", APP)
    put("ver", VER)
    put("login", account != null)
    put("account", account ?: "")
    put("likes", account != null)
    put("search", true)
    put("video", true)
}.toString()

private fun trackObj(t: Track) = buildJsonObject {
    put("id", t.id)
    put("title", t.title)
    put("artist", t.artist)
    put("dur", t.durationS)
    put("artistId", t.artistId)
    put("albumId", t.albumId)
    put("thumb", t.thumb ?: "")
}

private fun listObj(p: PlaylistRef) = buildJsonObject {
    put("id", p.id)
    put("title", p.title)
    put("count", p.count)
    put("thumb", p.thumb ?: "")
    put("kind", p.kind)
    put("sub", p.sub)
}

fun homeJson(rows: List<HomeRow>) = JsonObject(mapOf("rows" to JsonArray(rows.map { r ->
    JsonObject(mapOf("title" to JsonPrimitive(r.title), "playlists" to JsonArray(r.cards.map(::listObj))))
}))).toString()

fun playlistsJson(ls: List<PlaylistRef>) = JsonObject(mapOf("playlists" to JsonArray(ls.map(::listObj)))).toString()

fun foundJson(f: Found) = JsonObject(mapOf(
    "tracks" to JsonArray(f.tracks.map(::trackObj)),
    "videos" to JsonArray(f.videos.map(::trackObj)),
    "playlists" to JsonArray(f.playlists.map(::listObj)),
)).toString()

fun nowJson(q: Queue?, clip: (Track) -> String = { "" }) = buildJsonObject {
    val t = q?.current()
    put("playing", t != null)
    put("source", q?.name ?: "")
    if (t != null) put("track", buildJsonObject {
        put("videoId", t.id)
        put("title", t.title)
        put("artist", t.artist)
        put("duration", t.durationS)
        put("thumb", t.thumb ?: "")
        put("artistId", t.artistId)
        put("albumId", t.albumId)
        put("clip", clip(t))
    })
}.toString()

fun shelfJson(s: Shelf) = JsonObject(mapOf(
    "name" to JsonPrimitive(s.name),
    "playlist" to JsonPrimitive(s.playlist),
    "tracks" to JsonArray(s.tracks.map(::trackObj)),
)).toString()

const val OK_JSON = "{\"ok\":true}"

fun videoJson(s: VideoState, url: String?) = buildJsonObject {
    put("state", s.state)
    put("progress", s.progress)
    put("error", s.error ?: "")
    put("url", url ?: "")
}.toString()

