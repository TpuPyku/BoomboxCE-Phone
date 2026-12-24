# BoomboxCE Phone: third-party code

BoomboxCE Phone is GNU GPL-3 (`LICENSE`). No source files were copied into it; it links
these libraries (fetched by Gradle, not kept in the repo):

| Library | Where | Licence |
|---|---|---|
| InnerTubeX 0.14.0 (Metrolist's YouTube Music client) | github.com/MetrolistGroup/innertubex | GNU GPL-3 |
| QuackJS (JavaScript for InnerTubeX's player cipher) | github.com/MetrolistGroup/quackjs | see its repository |
| Ktor client 3 | github.com/ktorio/ktor | Apache-2.0 |
| OkHttp, Okio | github.com/square/okhttp, github.com/square/okio | Apache-2.0 |
| Kotlin stdlib, kotlinx.coroutines, kotlinx.serialization, kotlinx.datetime, kotlinx-io | github.com/JetBrains, github.com/Kotlin | Apache-2.0 |
| kaml, snakeyaml-engine-kmp | github.com/charleskorn/kaml, github.com/krzema12/snakeyaml-engine-kmp | Apache-2.0 |
| urlencoder | github.com/ethauvin/urlencoder | BSD-3-Clause |

The way the Google login works (Google's own page in a WebView, the cookies kept for InnerTube) follows Metrolist
(github.com/MetrolistGroup/Metrolist, GNU GPL-3). The head unit's icons are Lucide (lucide.dev, ISC), see
`licenses/lucide.txt`.
