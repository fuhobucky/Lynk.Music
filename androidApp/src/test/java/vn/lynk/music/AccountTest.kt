package vn.lynk.music

import com.maxrave.kotlinytmusicscraper.Track
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request as HttpRequest
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class AccountTest {
    private val song = Track("a1234567890", "Mưa", "Hà")
    private val item = """{"snippet":{"title":"Mưa","videoOwnerChannelTitle":"Hà","resourceId":{"videoId":"a1234567890"}}}"""
    private val channel = """{"items":[{"contentDetails":{"relatedPlaylists":{"likes":"LL123"}}}]}"""

    private fun fake(handler: (HttpRequest) -> Pair<Int, String>) =
        YouTubeData(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("https", request.url.scheme)
            assertEquals("youtube.googleapis.com", request.url.host)
            assertEquals("Bearer test-only", request.header("Authorization"))
            assertNull(request.header("Cookie"))
            assertFalse(request.url.toString().contains("test-only"))
            val (status, json) = handler(request)
            Response.Builder().request(request).protocol(Protocol.HTTP_2).message("fake")
                .code(status).body(json.toResponseBody()).build()
        }.build())

    @Test fun loadsAccountLikesAndOwnedPlaylistsAcrossPages() = runBlocking {
        val api = fake { req ->
            val url = req.url
            200 to when (url.pathSegments.last()) {
                "channels" -> channel
                "playlists" -> {
                    assertEquals("true", url.queryParameter("mine"))
                    """{"items":[{"id":"PL1","snippet":{"title":"Nhạc"}}]}"""
                }
                else -> {
                    assertEquals("LL123", url.queryParameter("playlistId"))
                    if (url.queryParameter("pageToken") == null)
                        """{"items":[{"snippet":{}},$item],"nextPageToken":"next"}"""
                    else """{"items":[$item,${item.replace("a123", "b123")}]}"""
                }
            }
        }
        assertEquals(listOf(song, song.copy(id = "b1234567890")), api.likes("test-only"))
        assertEquals(Track("PL1", "Nhạc", collection = true), api.playlists("test-only").single())
    }

    @Test fun placeholderNamesDoNotHideOwnedPlaylists() = runBlocking {
        val api = fake { req ->
            val title = "Private video"
            if (req.url.pathSegments.last() == "playlists")
                200 to """{"items":[{"id":"PL1","snippet":{"title":"$title"}}]}"""
            else 200 to """{"items":[{"snippet":{"title":"$title","resourceId":{"videoId":"b1234567890"}}},$item]}"""
        }
        val playlist = api.playlists("test-only").single()
        assertEquals("Private video", playlist.title)
        assertEquals(listOf(song), api.items("test-only", playlist.id))
    }

    @Test fun likesChangeOnlyAfterSuccessAndClearOnSignOut() = runBlocking {
        val ratings = mutableListOf<String>()
        val api = fake { req ->
            when (req.url.pathSegments.last()) {
                "channels" -> 200 to channel
                "rate" -> {
                    assertEquals("POST", req.method)
                    assertEquals(0L, req.body!!.contentLength())
                    assertEquals(song.id, req.url.queryParameter("id"))
                    ratings.add(req.url.queryParameter("rating")!!)
                    (if (ratings.size == 2) 403 else 204) to ""
                }
                else -> 200 to """{"items":[]}"""
            }
        }
        val account = AccountLibrary(this, api)
        account.connect("test-only")
        await { !account.loading }
        account.toggle(song)
        await { account.pending.isEmpty() }
        assertEquals(listOf(song), account.likes)
        account.toggle(song)
        await { account.pending.isEmpty() }
        assertEquals(listOf(song), account.likes)
        account.toggle(song)
        await { account.pending.isEmpty() }
        assertTrue(account.likes.isEmpty())
        assertEquals(listOf("like", "none", "none"), ratings)
        assertEquals("test-only", account.disconnect())
        assertNull(account.disconnect())
        account.toggle(song)
        assertFalse(account.connected)
        assertEquals(3, ratings.size)
    }

    @Test fun signOutClearsAccountListsAndLikes() = runBlocking {
        val account = AccountLibrary(this, fake { req ->
            200 to when (req.url.pathSegments.last()) {
                "channels" -> channel
                "playlists" -> """{"items":[{"id":"PL1","snippet":{"title":"Nhạc"}}]}"""
                else -> """{"items":[$item,$item]}"""
            }
        })
        account.connect("test-only")
        await { !account.loading }
        assertEquals(listOf(song), account.likes)
        account.browse()
        await { account.lists?.busy == false }
        account.browse(account.lists!!.songs.single())
        await { account.lists?.busy == false }
        assertEquals(listOf(song, song), account.lists?.songs)
        account.disconnect()
        assertNull(account.lists)
        assertTrue(account.likes.isEmpty())
    }

    @Test fun unauthorizedResponseReturnsToAnonymousMode() = runBlocking {
        var cleared = false
        val account = AccountLibrary(this, fake { 401 to "" }) { cleared = it == "test-only" }
        account.connect("test-only")
        await { !account.loading }
        assertTrue(cleared)
        assertFalse(account.connected)
        assertNull(account.disconnect())
        assertTrue(account.likes.isEmpty())
    }

    @Test fun unauthorizedResponseRefreshesOnceThenFallsBackToAnonymousIfStillUnauthorized() = runBlocking {
        var refreshes = 0
        var calls = 0
        var cleared = false
        val account = AccountLibrary(this, fake { calls++; 401 to "" })
        account.connectSession({ rejected ->
            if (rejected != null) {
                assertEquals("test-only", rejected)
                refreshes++
            }
            "test-only"
        }, { cleared = true })
        await { !account.loading }
        assertEquals(1, refreshes)
        assertEquals(2, calls)
        assertTrue(cleared)
        assertFalse(account.connected)
        account.toggle(song)
        assertEquals(2, calls)
    }

    @Test fun cannotSendAccountTokenToRedirect() = runBlocking {
        val api = fake { 302 to "" }
        try {
            api.playlists("test-only")
            fail("Redirect must not be accepted")
        } catch (_: IOException) {}
    }

    private suspend fun await(done: () -> Boolean) = withTimeout(5000) {
        while (!done()) delay(10)
    }
}
