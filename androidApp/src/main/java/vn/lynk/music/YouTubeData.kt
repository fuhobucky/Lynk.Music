package vn.lynk.music

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.maxrave.kotlinytmusicscraper.Track
import com.maxrave.kotlinytmusicscraper.videoPattern
import kotlinx.coroutines.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request as HttpRequest
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class AuthorizationExpired : IOException()

class YouTubeData(client: OkHttpClient = OkHttpClient()) {
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .callTimeout(20, TimeUnit.SECONDS).build()

    private suspend fun call(token: String, path: String, params: Map<String, String>): JsonObject =
        withContext(Dispatchers.IO) {
            val url = "https://youtube.googleapis.com/youtube/v3/$path".toHttpUrl().newBuilder()
            params.forEach { (key, value) -> url.addQueryParameter(key, value) }
            val request = HttpRequest.Builder().url(url.build()).header("Authorization", "Bearer $token")
            if (path == "videos/rate") request.post(ByteArray(0).toRequestBody())
            http.newCall(request.build()).execute().use {
                if (it.code == 401) throw AuthorizationExpired()
                if (!it.isSuccessful) throw IOException("YouTube HTTP ${it.code}")
                if (path == "videos/rate") JsonObject() else JsonParser.parseString(it.body.string()).asJsonObject
            }
        }

    suspend fun likes(token: String): List<Track> {
        val channel = call(token, "channels", mapOf("part" to "contentDetails", "mine" to "true"))
            .getAsJsonArray("items").firstOrNull()?.asJsonObject
        val id = channel?.getAsJsonObject("contentDetails")?.getAsJsonObject("relatedPlaylists")
            ?.get("likes")?.asString ?: throw IOException("No likes playlist")
        return items(token, id).distinctBy { it.id }
    }

    suspend fun playlists(token: String) = items(token, null)

    suspend fun items(token: String, playlist: String?): List<Track> = withContext(Dispatchers.Default) {
        val params = mutableMapOf("part" to "snippet", "maxResults" to "50")
        if (playlist == null) params["mine"] = "true" else params["playlistId"] = playlist
        val rows = mutableListOf<Track>()
        val seen = mutableSetOf<String>()
        while (true) {
            ensureActive()
            val page = call(token, if (playlist == null) "playlists" else "playlistItems", params)
            for (entry in page.getAsJsonArray("items")) {
                val json = entry.asJsonObject
                val snippet = json.getAsJsonObject("snippet") ?: continue
                val title = snippet["title"]?.asString ?: continue
                val image = snippet.getAsJsonObject("thumbnails")?.getAsJsonObject("high")
                    ?.get("url")?.asString?.takeIf { it.startsWith("https://") }.orEmpty()
                if (playlist == null) {
                    rows += Track(json["id"].asString, title, image = image, collection = true)
                } else {
                    if (!snippet.has("videoOwnerChannelId") && !snippet.has("videoOwnerChannelTitle") &&
                        (title == "Deleted video" || title == "Private video")) continue
                    val id = snippet.getAsJsonObject("resourceId")?.get("videoId")?.asString ?: continue
                    if (videoPattern.matches(id)) {
                        rows += Track(id, title, snippet["videoOwnerChannelTitle"]?.asString.orEmpty(), image)
                    }
                }
            }
            val next = page["nextPageToken"]?.asString ?: break
            if (next.isBlank() || !seen.add(next)) break
            params["pageToken"] = next
        }
        rows
    }

    suspend fun rate(token: String, video: String, liked: Boolean) {
        require(videoPattern.matches(video))
        call(token, "videos/rate", mapOf("id" to video, "rating" to if (liked) "like" else "none"))
    }
}
