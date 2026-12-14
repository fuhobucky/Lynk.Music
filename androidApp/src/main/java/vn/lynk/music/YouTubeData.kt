package vn.lynk.music

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.maxrave.kotlinytmusicscraper.Track
import com.maxrave.kotlinytmusicscraper.models.YouTubeClient
import com.maxrave.kotlinytmusicscraper.page
import com.maxrave.kotlinytmusicscraper.videoPattern
import kotlinx.coroutines.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request as HttpRequest
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

class AuthorizationExpired : IOException()

private const val ORIGIN = "https://music.youtube.com"

private fun cookieValue(cookie: String, name: String) = cookie.split(';').map(String::trim)
    .firstOrNull { it.startsWith("$name=") }?.substringAfter('=')?.takeIf(String::isNotBlank)

private fun sapisid(cookie: String) = cookieValue(cookie, "SAPISID") ?: cookieValue(cookie, "__Secure-3PAPISID")

internal fun hasYouTubeLogin(cookie: String) = sapisid(cookie) != null

internal fun sapisidHash(cookie: String, seconds: Long): String {
    val id = sapisid(cookie) ?: throw AuthorizationExpired()
    val digest = MessageDigest.getInstance("SHA-1").digest("$seconds $id $ORIGIN".toByteArray())
    return "SAPISIDHASH ${seconds}_" + digest.joinToString("") { "%02x".format(it) }
}

private fun loggedOut(json: String) = runCatching {
    JsonParser.parseString(json).asJsonObject.getAsJsonObject("responseContext")
        ?.getAsJsonArray("serviceTrackingParams")?.flatMap { it.asJsonObject.getAsJsonArray("params") ?: emptyList() }
        ?.any { it.asJsonObject["key"]?.asString == "logged_in" && it.asJsonObject["value"]?.asString == "0" } == true
}.getOrDefault(false)

/** YouTube Music account calls signed with the web session, as upstream SimpMusic does. */
class YouTubeData(
    client: OkHttpClient = OkHttpClient(),
    private val clock: () -> Long = { System.currentTimeMillis() / 1000 },
) {
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .callTimeout(20, TimeUnit.SECONDS).build()

    private suspend fun call(cookie: String, endpoint: String, body: JsonObject): String = withContext(Dispatchers.IO) {
        body.add("context", JsonObject().apply {
            add("client", JsonObject().apply {
                addProperty("clientName", "WEB_REMIX")
                addProperty("clientVersion", YouTubeClient.WEB_REMIX_VERSION)
                addProperty("gl", "VN")
                addProperty("hl", "vi")
            })
        })
        val request = HttpRequest.Builder().url("$ORIGIN/youtubei/v1/$endpoint?prettyPrint=false")
            .header("Cookie", cookie).header("Authorization", sapisidHash(cookie, clock()))
            .header("X-Goog-AuthUser", "0").header("Origin", ORIGIN).header("X-Origin", ORIGIN)
            .header("Referer", "$ORIGIN/").header("User-Agent", YouTubeClient.USER_AGENT_WEB)
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(request).execute().use {
            if (it.code == 401 || it.code == 403) throw AuthorizationExpired()
            if (!it.isSuccessful) throw IOException("YouTube Music HTTP ${it.code}")
            it.body.string().also { json -> if (loggedOut(json)) throw AuthorizationExpired() }
        }
    }

    private suspend fun browse(cookie: String, id: String, playlist: Boolean): List<Track> {
        val rows = mutableListOf<Track>()
        val seen = mutableSetOf<String>()
        var next: String? = null
        do {
            currentCoroutineContext().ensureActive()
            val body = JsonObject().apply {
                if (next == null) addProperty("browseId", id) else addProperty("continuation", next)
            }
            val result = page(call(cookie, "browse", body), playlist)
            rows += result.tracks
            next = result.next?.takeIf { seen.add(it) && seen.size < 40 }
        } while (next != null)
        return rows
    }

    suspend fun likes(cookie: String) = browse(cookie, "VLLM", true).filterNot { it.collection }.distinctBy { it.id }

    suspend fun playlists(cookie: String) =
        browse(cookie, "FEmusic_liked_playlists", false).filter { it.collection && it.id != "VLLM" }

    suspend fun items(cookie: String, playlist: String) =
        browse(cookie, if (playlist.startsWith("VL")) playlist else "VL$playlist", true).filterNot { it.collection }

    suspend fun rate(cookie: String, video: String, liked: Boolean) {
        require(videoPattern.matches(video))
        call(cookie, if (liked) "like/like" else "like/removelike",
            JsonObject().apply { add("target", JsonObject().apply { addProperty("videoId", video) }) })
    }
}
