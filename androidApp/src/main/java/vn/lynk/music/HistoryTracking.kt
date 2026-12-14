package vn.lynk.music

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlin.random.Random

// Playback telemetry protocol adapted from SimpMusic (GPL-3.0), YouTube.kt and Ytmusic.kt.
internal enum class HistoryEvent(val endpoint: String) {
    Playback("playback"), Atr("atr"), Watchtime("watchtime"),
}

internal class HistoryTracking(val playback: HttpUrl, val atr: HttpUrl?, val watchtime: HttpUrl)

internal fun parseHistoryTracking(json: String): HistoryTracking? {
    val tracking = JsonParser.parseString(json).asJsonObject.getAsJsonObject("playbackTracking") ?: return null
    fun url(key: String, event: HistoryEvent): HttpUrl? {
        val url = tracking.getAsJsonObject(key)?.get("baseUrl")?.asString?.toHttpUrlOrNull() ?: return null
        if (!url.isHttps || url.port != 443 || url.username.isNotEmpty() || url.password.isNotEmpty() ||
            url.encodedPath != "/api/stats/${event.endpoint}" ||
            url.host !in setOf("s.youtube.com", "music.youtube.com")) return null
        return url.newBuilder().host("music.youtube.com").fragment(null).build()
    }
    val playback = url("videostatsPlaybackUrl", HistoryEvent.Playback) ?: return null
    val watchtime = url("videostatsWatchtimeUrl", HistoryEvent.Watchtime) ?: return null
    return HistoryTracking(playback, url("atrUrl", HistoryEvent.Atr), watchtime)
}

private val cpnAlphabet = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_"

internal fun newHistoryCpn(): String = buildString(16) {
    repeat(16) { append(cpnAlphabet[Random.nextInt(cpnAlphabet.length)]) }
}

internal fun historyPlayerBody(video: String, cpn: String, playlist: String?): JsonObject = JsonObject().apply {
    addProperty("videoId", video)
    addProperty("cpn", cpn)
    if (playlist != null) addProperty("playlistId", playlist)
    add("playbackContext", JsonObject().apply {
        add("contentPlaybackContext", JsonObject().apply { addProperty("signatureTimestamp", 20073) })
    })
}

internal fun historyStatsUrl(
    base: HttpUrl, event: HistoryEvent, cpn: String, playlist: String?, startMs: Long?, endMs: Long?,
): HttpUrl = base.newBuilder().apply {
    setQueryParameter("cpn", cpn)
    if (event != HistoryEvent.Atr) {
        setQueryParameter("ver", "2")
        setQueryParameter("c", "WEB_REMIX")
    }
    if (playlist != null) {
        setQueryParameter("list", playlist)
        setQueryParameter("referrer", "https://music.youtube.com/playlist?list=$playlist")
    }
    if (startMs != null && endMs != null) {
        setQueryParameter("st", (startMs / 1000.0).toString())
        setQueryParameter("et", (endMs / 1000.0).toString())
    }
}.build()
