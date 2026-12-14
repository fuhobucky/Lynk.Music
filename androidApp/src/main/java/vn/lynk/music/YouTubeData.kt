package vn.lynk.music

import com.google.gson.JsonArray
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
            if (it.code == 401 || (it.code == 403 && !endpoint.startsWith("playlist/") &&
                    endpoint != "browse/edit_playlist")) throw AuthorizationExpired()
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
            val result = browsePage(cookie, id, next, playlist)
            rows += result.tracks
            next = result.next?.takeIf { seen.add(it) && seen.size < 40 }
        } while (next != null)
        return rows
    }

    private suspend fun browsePage(cookie: String, id: String, next: String?, playlist: Boolean = false,
                                   includeMixes: Boolean = false) =
        page(call(cookie, "browse", JsonObject().apply {
            if (next == null) addProperty("browseId", id) else addProperty("continuation", next)
        }), playlist, includeMixes)

    suspend fun home(cookie: String, next: String?) = browsePage(cookie, "FEmusic_home", next, includeMixes = true)

    suspend fun history(cookie: String, next: String?) = browsePage(cookie, "FEmusic_history", next)

    // SimpMusic GPL-3.0: Ytmusic.nextCustom / YouTube radio and playlist operations.
    suspend fun radio(cookie: String, playlist: String, video: String?, next: String?) =
        page(call(cookie, "next", JsonObject().apply {
            if (next != null) addProperty("continuation", next) else {
                require(playlist.startsWith("RD"))
                addProperty("playlistId", playlist)
                if (video != null) {
                    require(videoPattern.matches(video))
                    addProperty("videoId", video)
                }
            }
        }))

    suspend fun likes(cookie: String) = browse(cookie, "VLLM", true).filterNot { it.collection }.distinctBy { it.id }

    suspend fun playlists(cookie: String) =
        browse(cookie, "FEmusic_liked_playlists", false).filter { it.collection && it.id != "VLLM" }

    suspend fun items(cookie: String, playlist: String) =
        browse(cookie, if (playlist.startsWith("VL")) playlist else "VL$playlist", true).filterNot { it.collection }

    suspend fun create(cookie: String, name: String, song: Track?) {
        val json = call(cookie, "playlist/create", JsonObject().apply {
            addProperty("title", name)
            if (song != null) {
                require(videoPattern.matches(song.id))
                add("videoIds", JsonArray().apply { add(song.id) })
            }
        })
        if (JsonParser.parseString(json).asJsonObject["playlistId"] == null) throw IOException("No playlist ID")
    }

    private suspend fun edit(cookie: String, playlist: Track, action: String, fields: JsonObject.() -> Unit) {
        val json = call(cookie, "browse/edit_playlist", JsonObject().apply {
            addProperty("playlistId", playlist.id.removePrefix("VL"))
            add("actions", JsonArray().apply {
                add(JsonObject().apply { addProperty("action", action); fields() })
            })
        })
        val status = JsonParser.parseString(json).asJsonObject["status"]?.asString
        if (status != null && status != "STATUS_SUCCEEDED") throw IOException("Playlist edit rejected")
    }

    suspend fun add(cookie: String, playlist: Track, song: Track) {
        require(videoPattern.matches(song.id))
        edit(cookie, playlist, "ACTION_ADD_VIDEO") { addProperty("addedVideoId", song.id) }
    }

    suspend fun remove(cookie: String, playlist: Track, song: Track) {
        require(videoPattern.matches(song.id))
        edit(cookie, playlist, "ACTION_REMOVE_VIDEO") {
            addProperty("removedVideoId", song.id)
            addProperty("setVideoId", requireNotNull(song.setVideoId))
        }
    }

    suspend fun rename(cookie: String, playlist: Track, name: String) =
        edit(cookie, playlist, "ACTION_SET_PLAYLIST_NAME") { addProperty("playlistName", name) }

    suspend fun rate(cookie: String, video: String, liked: Boolean) {
        require(videoPattern.matches(video))
        call(cookie, if (liked) "like/like" else "like/removelike",
            JsonObject().apply { add("target", JsonObject().apply { addProperty("videoId", video) }) })
    }
}
