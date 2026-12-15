package com.maxrave.kotlinytmusicscraper

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.maxrave.kotlinytmusicscraper.models.YouTubeClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

data class Track(
    val id: String,
    val title: String,
    val artist: String = "",
    val image: String = "",
    val duration: Int = 0,
    val collection: Boolean = false,
    val setVideoId: String? = null,
    val radioSeed: String? = null,
)

private val http by lazy { OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build() }

internal suspend fun fetch(request: Request): String = withContext(Dispatchers.IO) {
    http.newCall(request).execute().use {
        if (!it.isSuccessful) throw IOException("HTTP " + it.code)
        it.body.string()
    }
}

private fun JsonObject.obj(key: String) = get(key)?.takeIf { it.isJsonObject }?.asJsonObject
private fun JsonObject.text(key: String) = get(key)?.takeIf { it.isJsonPrimitive }?.asString
private fun JsonObject.list(key: String) = get(key)?.takeIf { it.isJsonArray }?.asJsonArray
    ?.mapNotNull { if (it.isJsonObject) it.asJsonObject else null }.orEmpty()
private fun JsonObject.runs() = list("runs").joinToString("") { it.text("text").orEmpty() }

private fun JsonObject.toTrack(allowMix: Boolean): Track? {
    if (text("musicItemRendererDisplayPolicy") == "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT" ||
        text("isPlayable") == "false") return null
    fun column(index: Int) = list("flexColumns").getOrNull(index)
        ?.obj("musicResponsiveListItemFlexColumnRenderer")?.obj("text")
    val heading = column(0) ?: obj("title") ?: return null
    val title = heading.runs().ifBlank { return null }
    val subtitle = (column(1) ?: obj("subtitle"))?.runs().orEmpty()
    val endpoint = obj("navigationEndpoint") ?: heading.list("runs").firstOrNull()?.obj("navigationEndpoint")
    val browse = endpoint?.obj("browseEndpoint")?.text("browseId")
        ?.takeIf { it.startsWith("VL") || it.startsWith("MPRE") }
    val watch = endpoint?.obj("watchEndpoint") ?: endpoint?.obj("watchPlaylistEndpoint")
    val video = obj("playlistItemData")?.text("videoId") ?: watch?.text("videoId")
    val mix = watch?.text("playlistId")?.takeIf { allowMix && it.startsWith("RD") && browse == null }
    val id = browse ?: mix ?: video?.takeIf { videoPattern.matches(it) } ?: return null
    val art = (obj("thumbnail") ?: obj("thumbnailRenderer"))?.obj("musicThumbnailRenderer")
        ?.obj("thumbnail")?.list("thumbnails")?.lastOrNull()?.text("url")
        ?.takeIf { it.startsWith("https://") }.orEmpty()
    val time = list("fixedColumns").firstOrNull()?.obj("musicResponsiveListItemFixedColumnRenderer")
        ?.obj("text")?.runs() ?: subtitle.substringAfterLast(" • ")
    val duration = if (time.contains(':')) time.split(':').fold(0) { total, part ->
        total * 60 + (part.toIntOrNull() ?: 0)
    } else 0
    return Track(id, title, subtitle.substringBefore(" • "), art, duration, browse != null || mix != null,
        obj("playlistItemData")?.text("playlistSetVideoId") ?: obj("playlistItemData")?.text("setVideoId"),
        video?.takeIf { mix != null && videoPattern.matches(it) })
}

private fun JsonObject.radioTrack(): Track? {
    val id = (text("videoId") ?: obj("navigationEndpoint")?.obj("watchEndpoint")?.text("videoId"))
        ?.takeIf(videoPattern::matches) ?: return null
    val title = obj("title")?.runs()?.takeIf(String::isNotBlank) ?: return null
    val art = obj("thumbnail")?.list("thumbnails")?.lastOrNull()?.text("url")
        ?.takeIf { it.startsWith("https://") }.orEmpty()
    return Track(id, title, obj("shortBylineText")?.runs().orEmpty(), art)
}

val videoPattern = Regex("[a-zA-Z0-9_-]{11}")

data class CatalogPage(val tracks: List<Track>, val next: String?, val visitorData: String? = null)

internal fun page(json: String, playlist: Boolean = false, includeMixes: Boolean = false): CatalogPage {
    val tracks = mutableListOf<Track>()
    var next: String? = null
    fun visit(node: JsonElement) {
        when {
            node.isJsonArray -> node.asJsonArray.forEach(::visit)
            node.isJsonObject -> node.asJsonObject.entrySet().forEach { (key, value) ->
                when (key) {
                    "musicResponsiveListItemRenderer", "musicTwoRowItemRenderer" ->
                        value.asJsonObject.toTrack(allowMix = includeMixes && key == "musicTwoRowItemRenderer")?.let(tracks::add)
                    "playlistPanelVideoRenderer" -> value.asJsonObject.radioTrack()?.let(tracks::add)
                    "continuationCommand" -> if (next == null) next = value.asJsonObject.text("token")
                    "nextContinuationData" -> if (next == null) next = value.asJsonObject.text("continuation")
                    "menu", "header", "responseContext", "overlay", "frameworkUpdates" -> Unit
                    else -> visit(value)
                }
            }
        }
    }
    val response = JsonParser.parseString(json)
    visit(response)
    val visitorData = response.takeIf { it.isJsonObject }?.asJsonObject?.obj("responseContext")?.text("visitorData")
    return CatalogPage(if (playlist) tracks else tracks.distinctBy { it.id }, next?.takeIf(String::isNotBlank),
        visitorData?.takeIf(String::isNotBlank))
}

fun parseCatalog(json: String) = page(json).tracks

object YouTube {
    private const val ORIGIN = "https://music.youtube.com"
    private const val FILTER_SONG = "EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D"
    private const val FILTER_PLAYLIST = "EgeKAQQoAEABagoQAxAEEAoQCRAF"

    suspend fun catalog(query: String = "", playlists: Boolean = false, browseId: String? = null,
                        continuation: String? = null, visitorData: String? = null): CatalogPage = withContext(Dispatchers.IO) {
        page(fetch(catalogRequest(query, playlists, browseId, continuation, visitorData)), playlist = browseId != null)
    }

    internal fun catalogRequest(query: String, playlists: Boolean, browseId: String?,
                                continuation: String?, visitorData: String?): Request {
        val search = query.isNotBlank() && browseId == null
        val endpoint = if (search) "search" else "browse"
        val client = JsonObject().apply {
            addProperty("clientName", "WEB_REMIX")
            addProperty("clientVersion", YouTubeClient.WEB_REMIX_VERSION)
            addProperty("gl", "VN")
            addProperty("hl", "vi")
            if (continuation != null && visitorData != null) addProperty("visitorData", visitorData)
        }
        val body = JsonObject().apply {
            add("context", JsonObject().apply { add("client", client) })
            if (continuation != null) {
                addProperty("continuation", continuation)
            } else if (search) {
                addProperty("query", query)
                addProperty("params", if (playlists) FILTER_PLAYLIST else FILTER_SONG)
            } else addProperty("browseId", browseId ?: "FEmusic_home")
        }
        return Request.Builder().url("$ORIGIN/youtubei/v1/$endpoint?prettyPrint=false")
            .header("Origin", ORIGIN).header("Referer", "$ORIGIN/")
            .header("User-Agent", YouTubeClient.USER_AGENT_WEB)
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
    }

    suspend fun getSkipSegments(videoId: String): List<Segment> {
        require(videoPattern.matches(videoId))
        val url = "https://sponsor.ajay.app/api/skipSegments?videoID=$videoId" +
            "&category=sponsor&category=selfpromo&category=interaction&category=intro" +
            "&category=outro&category=preview&category=music_offtopic&category=filler&service=YouTube"
        return parseSegments(fetch(Request.Builder().url(url).build()))
    }
}

data class Segment(val start: Long, val end: Long)

fun parseSegments(json: String) = JsonParser.parseString(json).asJsonArray.mapNotNull {
    val item = it.asJsonObject
    if (item.text("actionType") != "skip") return@mapNotNull null
    val times = item.getAsJsonArray("segment")
    Segment((times[0].asDouble * 1000).toLong(), (times[1].asDouble * 1000).toLong())
        .takeIf { segment -> segment.start >= 0 && segment.start < segment.end }
}

fun List<Segment>.skipTo(ms: Long) = filter { ms in it.start until it.end }.maxOfOrNull { it.end }
