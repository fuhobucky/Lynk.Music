package vn.lynk.music

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.util.Collections

class HistoryTrackingTest {
    private val cookie = "SAPISID=fixture"
    private val video = "a1234567890"
    private val playlist = "PLfixture"
    private val fixture = """{"playbackTracking":{
        "videostatsPlaybackUrl":{"baseUrl":"https://s.youtube.com/api/stats/playback?docid=$video"},
        "videostatsWatchtimeUrl":{"baseUrl":"https://s.youtube.com/api/stats/watchtime?len=40"},
        "atrUrl":{"baseUrl":"https://s.youtube.com/api/stats/atr?docid=$video"}}}"""

    @Test fun rejectsUnexpectedTrackingDestinations() {
        assertNull(parseHistoryTracking("{}"))
        assertNull(parseHistoryTracking(fixture.replace("https://s.youtube.com", "http://s.youtube.com")))
        assertNull(parseHistoryTracking(fixture.replace("s.youtube.com", "s.youtube.com.example.org")))
        assertNull(parseHistoryTracking(fixture.replace("s.youtube.com", "s.youtube.com:8443")))
        assertNull(parseHistoryTracking(fixture.replace("/api/stats/playback", "/youtubei/v1/player")))
        assertEquals("music.youtube.com", parseHistoryTracking(fixture)?.watchtime?.host)
        assertNull(parseHistoryTracking(fixture.replace("/api/stats/atr", "/unexpected"))?.atr)
    }

    private fun api(requests: MutableList<Request>, playerResponse: Int = 200, playerBody: String = fixture) =
        YouTubeData(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            requests += request
            val isPlayer = request.url.encodedPath == "/youtubei/v1/player"
            Response.Builder().request(request).protocol(Protocol.HTTP_2)
                .code(if (isPlayer) playerResponse else 204).message("fixture")
                .header("Location", "https://example.org")
                .body((if (isPlayer) playerBody else "").toResponseBody()).build()
        }.build()) { 1_700_000_000L }

    @Test fun sendsPlayerPlaybackWatchtimeAndAtrWithSameNonceAndPlaylist() = runBlocking {
        val requests = Collections.synchronizedList(mutableListOf<Request>())
        coroutineScope {
            val reporter = PlaybackHistory(this, api(requests), cookie) { true }
            for (i in 0L..6L) reporter.playing(video, playlist, i * 1_000)
            reporter.gap(6_000)
            for (i in 20L..40L) reporter.playing(video, playlist, i * 1_000)
            reporter.finish(40_000)
        }
        val paths = listOf("/youtubei/v1/player", "/api/stats/playback", "/api/stats/watchtime",
            "/api/stats/atr", "/api/stats/watchtime", "/api/stats/watchtime", "/api/stats/watchtime")
        assertEquals(paths, requests.map { it.url.encodedPath })
        val playerBody = Buffer().also { requests.first().body!!.writeTo(it) }.readUtf8()
        val nonce = requests[1].url.queryParameter("cpn")!!
        assertTrue(nonce.matches(Regex("[a-zA-Z0-9_-]{16}")))
        assertTrue(playerBody.contains("\"cpn\":\"$nonce\""))
        assertTrue(playerBody.contains("\"playlistId\":\"$playlist\""))
        assertTrue(playerBody.contains("\"videoId\":\"$video\""))
        for (request in requests) {
            assertEquals("music.youtube.com", request.url.host)
            assertEquals(cookie, request.header("Cookie"))
            assertEquals(sapisidHash(cookie, 1_700_000_000), request.header("Authorization"))
        }
        for (request in requests.drop(1)) {
            assertEquals(nonce, request.url.queryParameter("cpn"))
            assertEquals(playlist, request.url.queryParameter("list"))
            assertEquals("https://music.youtube.com/playlist?list=$playlist", request.url.queryParameter("referrer"))
            assertEquals("1700000000000", request.header("X-Goog-Event-Time"))
        }
        assertEquals("POST", requests[3].method)
        assertEquals("GET", requests[2].method)
        assertEquals("2", requests[2].url.queryParameter("ver"))
        assertEquals("WEB_REMIX", requests[2].url.queryParameter("c"))
        val ranges = requests.filter { it.url.encodedPath.endsWith("/watchtime") }.map {
            it.url.queryParameter("st") to it.url.queryParameter("et")
        }
        assertEquals(listOf("0.0" to "5.0", "5.0" to "6.0", "20.0" to "40.0", "40.0" to "40.0"), ranges)
    }

    @Test fun signedOutAndRedirectedRequestsNeverReportPlayback() = runBlocking {
        val requests = Collections.synchronizedList(mutableListOf<Request>())
        coroutineScope {
            val reporter = PlaybackHistory(this, api(requests), cookie) { false }
            reporter.playing(video, null, 0)
            reporter.finish()
        }
        assertTrue(requests.isEmpty())
        coroutineScope {
            val reporter = PlaybackHistory(this, api(requests, 302), cookie) { true }
            reporter.playing(video, null, 0)
            reporter.finish()
        }
        assertEquals(listOf("/youtubei/v1/player"), requests.map { it.url.encodedPath })
    }

    @Test fun rejectedPlayerSessionNotifiesExpiryAndDoesNotSendStatistics() = runBlocking {
        val loggedOut = """{"responseContext":{"serviceTrackingParams":[
            {"params":[{"key":"logged_in","value":"0"}]}]}}"""
        for ((code, body) in listOf(401 to "", 403 to "", 200 to loggedOut)) {
            val requests = Collections.synchronizedList(mutableListOf<Request>())
            var expired = false
            coroutineScope {
                val reporter = PlaybackHistory(this, api(requests, code, body), cookie, onExpired = { expired = true }) { true }
                reporter.playing(video, null, 0)
                reporter.finish()
            }
            assertTrue(expired)
            assertEquals(listOf("/youtubei/v1/player"), requests.map { it.url.encodedPath })
        }
    }
}
