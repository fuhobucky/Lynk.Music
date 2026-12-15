package vn.lynk.music

import com.maxrave.kotlinytmusicscraper.Track
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request as HttpRequest
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class AccountTest {
    private val cookie = "HSID=h; SAPISID=abc; SID=s"
    private val song = Track("a1234567890", "Mưa", "Hà")
    private fun row(id: String) = """{"musicResponsiveListItemRenderer":{"flexColumns":[
        {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Mưa"}]}}},
        {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Hà"}]}}}],
        "playlistItemData":{"videoId":"$id"}}}"""
    private val playlist = """{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Nhạc"}]},
        "navigationEndpoint":{"browseEndpoint":{"browseId":"VLPL1"}}}}"""

    private class Call(val path: String, val body: String)

    private fun fake(handler: (Call) -> Pair<Int, String>) =
        YouTubeData(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("https", request.url.scheme)
            assertEquals("music.youtube.com", request.url.host)
            assertEquals(cookie, request.header("Cookie"))
            assertEquals("SAPISIDHASH 1700000000_2f3ec011e870f3fbd0238c090c2062c208cead32", request.header("Authorization"))
            assertFalse(request.url.toString().contains("abc"))
            val body = Buffer().also { request.body!!.writeTo(it) }.readUtf8()
            val (status, json) = handler(Call(request.url.encodedPath.removePrefix("/youtubei/v1/"), body))
            Response.Builder().request(request).protocol(Protocol.HTTP_2).message("fake")
                .code(status).body(json.toResponseBody()).build()
        }.build()) { 1_700_000_000L }

    @Test fun signsWithSapisidHashLikeYouTubeMusicWeb() {
        assertEquals("SAPISIDHASH 1700000000_2f3ec011e870f3fbd0238c090c2062c208cead32", sapisidHash(cookie, 1_700_000_000L))
        assertTrue(hasYouTubeLogin("__Secure-3PAPISID=x"))
        assertFalse(hasYouTubeLogin("PREF=f6=8; VISITOR_INFO1_LIVE=v"))
    }

    @Test fun loadsLikesAcrossContinuationsAndLibraryPlaylists() = runBlocking {
        val api = fake { call ->
            200 to when {
                call.body.contains("\"continuation\":\"next\"") -> """{"c":[${row("a1234567890")},${row("b1234567890")}]}"""
                call.body.contains("VLLM") -> """{"c":[${row("a1234567890")}],"x":{"continuationCommand":{"token":"next"}}}"""
                call.body.contains("FEmusic_liked_playlists") ->
                    """{"c":[$playlist],"x":{"continuationCommand":{"token":"playlists-next"}}}"""
                call.body.contains("playlists-next") -> """{"c":[${playlist.replace("VLPL1", "VLPL2")}]}"""
                call.body.contains("VLPL1") ->
                    """{"c":[${row("a1234567890")}],"x":{"continuationCommand":{"token":"items-next"}}}"""
                call.body.contains("items-next") -> """{"c":[${row("a1234567890")}]}"""
                else -> error(call.body)
            }
        }
        assertEquals(listOf(song, song.copy(id = "b1234567890")), api.likes(cookie))
        val playlists = api.playlists(cookie)
        assertEquals(listOf("VLPL1", "VLPL2"), playlists.map { it.id })
        val list = playlists.first()
        assertEquals(Track("VLPL1", "Nhạc", collection = true), list)
        assertEquals(listOf(song, song), api.items(cookie, list.id))
    }

    @Test fun likesChangeOnlyAfterSuccessAndClearOnSignOut() = runBlocking {
        val ratings = mutableListOf<String>()
        val api = fake { call ->
            if (call.path.startsWith("like/")) {
                assertTrue(call.body.contains(song.id))
                ratings.add(call.path)
                (if (ratings.size == 2) 500 else 200) to "{}"
            } else 200 to "{}"
        }
        val account = AccountLibrary(this, api)
        account.connect(cookie)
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
        assertEquals(listOf("like/like", "like/removelike", "like/removelike"), ratings)
        assertEquals(cookie, account.disconnect())
        account.toggle(song)
        assertEquals(3, ratings.size)
    }

    @Test fun loadsPersonalizedHomeHistoryAndRadioWithContinuation() = runBlocking {
        val mix = """{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"Mix"}]},
            "navigationEndpoint":{"watchPlaylistEndpoint":{"playlistId":"RDAMVMa1234567890"}}}}"""
        val api = fake { call ->
            200 to when {
                call.body.contains("FEmusic_home") -> """{"rows":[$mix,${row(song.id)}],
                    "continuationCommand":{"token":"home-next"}}"""
                call.body.contains("home-next") -> """{"rows":[${row("b1234567890")}]}"""
                call.body.contains("FEmusic_history") -> """{"rows":[${row(song.id)}]}"""
                call.path == "next" -> {
                    assertTrue(call.body.contains("\"playlistId\":\"RDAMVM${song.id}\""))
                    assertTrue(call.body.contains("\"videoId\":\"${song.id}\""))
                    """{"rows":[{"playlistPanelVideoRenderer":{"videoId":"b1234567890",
                        "title":{"runs":[{"text":"Bài tiếp"}]}}}]}"""
                }
                else -> error("Unexpected account request")
            }
        }
        val home = api.home(cookie, null)
        assertEquals(listOf("RDAMVM${song.id}", song.id), home.tracks.map { it.id })
        assertTrue(home.tracks.first().collection)
        assertEquals("b1234567890", api.home(cookie, home.next).tracks.single().id)
        assertEquals(song, api.history(cookie, null).tracks.single())
        assertEquals("Bài tiếp", api.radio(cookie, "RDAMVM${song.id}", song.id, null).tracks.single().title)
    }

    @Test fun playlistEditsSendUpstreamActionsAndRemoveOnlyTheSelectedOccurrence() = runBlocking {
        val calls = mutableListOf<Call>()
        val api = fake { call ->
            calls.add(call)
            200 to when (call.path) {
                "playlist/create" -> """{"playlistId":"PL1"}"""
                "browse" -> """{"rows":[${row(song.id).replace("\"videoId\"", "\"playlistSetVideoId\":\"row-2\",\"videoId\"")}]}"""
                else -> if (call.body.contains("ACTION_SET_PLAYLIST_NAME")) """{"header":{}}"""
                    else """{"status":"STATUS_SUCCEEDED"}"""
            }
        }
        val list = Track("VLPL1", "Nhạc", collection = true)
        api.create(cookie, "Nhạc", song)
        api.add(cookie, list, song)
        api.rename(cookie, list, "Nhạc mới")
        api.remove(cookie, list, api.items(cookie, list.id).single())
        assertTrue(calls[0].body.contains("\"videoIds\":[\"${song.id}\"]"))
        assertTrue(calls[1].body.contains("ACTION_ADD_VIDEO"))
        assertTrue(calls[1].body.contains("\"playlistId\":\"PL1\""))
        assertTrue(calls[2].body.contains("ACTION_SET_PLAYLIST_NAME"))
        assertTrue(calls[4].body.contains("ACTION_REMOVE_VIDEO"))
        assertTrue(calls[4].body.contains("\"setVideoId\":\"row-2\""))
    }

    @Test fun disconnectClearsAccountFeedAndDisablesAccountBrowsing() = runBlocking {
        val account = AccountLibrary(this, fake { 200 to """{"rows":[${row(song.id)}]}""" })
        val request = Request(feed = AccountFeed.History)
        account.loadFeed(request)
        assertNull(account.feed)
        account.connect(cookie)
        account.loadFeed(request)
        await { account.feed?.busy == false }
        assertEquals(listOf(song), account.feed?.songs)
        account.disconnect()
        assertNull(account.feed)
    }

    @Test fun signedOutSessionReturnsToAnonymousMode() = runBlocking {
        for (answer in listOf(401 to "", 200 to """{"responseContext":{"serviceTrackingParams":[
            {"service":"GFEEDBACK","params":[{"key":"logged_in","value":"0"}]}]}}""")) {
            var cleared = false
            val account = AccountLibrary(this, fake { answer }) { cleared = it == cookie }
            account.connect(cookie)
            await { !account.loading }
            assertTrue(cleared)
            assertFalse(account.connected)
            assertTrue(account.likes.isEmpty())
        }
    }

    @Test fun cannotSendSessionToRedirect() = runBlocking<Unit> {
        try {
            fake { 302 to "" }.playlists(cookie)
            fail("Redirect must not be accepted")
        } catch (_: IOException) {}
    }

    private class Store(var saved: String? = null) : CookieStore {
        override fun read() = saved
        override fun write(cookie: String) { saved = cookie }
        override fun clear() { saved = null }
    }

    @Test fun webLoginStoresSessionAndSignOutClearsIt() = runBlocking {
        val store = Store()
        var webCleared = 0
        val account = AccountLibrary(this, fake { 200 to "{}" })
        val access = GoogleAccess(account, store) { webCleared++ }
        assertFalse(account.connected)
        assertFalse(access.onSignedIn(cookie))
        access.toggle()
        assertTrue(access.signingIn)
        assertFalse(access.onSignedIn("PREF=x"))
        assertTrue(access.signingIn)
        assertTrue(access.onSignedIn(cookie))
        assertFalse(access.signingIn)
        assertEquals(cookie, store.saved)
        await { !account.loading }
        assertTrue(account.connected)
        access.toggle()
        assertFalse(account.connected)
        assertNull(store.saved)
        assertEquals(1, webCleared)
    }

    @Test fun savedSessionReconnectsAndExpiredOneIsForgotten() = runBlocking<Unit> {
        val store = Store(cookie)
        val account = AccountLibrary(this, fake { 401 to "" })
        GoogleAccess(account, store) {}
        await { !account.connected }
        assertNull(store.saved)
        GoogleAccess(AccountLibrary(this, fake { 200 to "{}" }), Store("PREF=x")) {}.also { assertFalse(it.signingIn) }
    }

    @Test fun historyConsentIsResetOnSignOutAndBeforeSavingAnotherAccount() = runBlocking<Unit> {
        val store = Store(cookie)
        val account = AccountLibrary(this, fake { 200 to "{}" })
        var historyEnabled = true
        val access = GoogleAccess(account, store, resetHistoryConsent = { historyEnabled = false }) {}
        assertTrue(historyEnabled)
        access.toggle()
        assertFalse(historyEnabled)
        assertNull(store.saved)
        historyEnabled = true
        access.toggle()
        assertTrue(access.onSignedIn("SAPISID=other-fixture"))
        assertFalse(historyEnabled)
        assertTrue(account.connected)
        account.disconnect()
    }

    @Test fun playbackExpiryDisconnectsTheVisibleAccount() = runBlocking {
        val store = Store(cookie)
        val account = AccountLibrary(this, fake { 200 to "{}" })
        var webCleared = false
        val access = GoogleAccess(account, store) { webCleared = true }
        assertTrue(account.connected)
        store.clear()
        access.onStoredSessionExpired()
        assertFalse(account.connected)
        assertTrue(webCleared)
        assertTrue(account.message.orEmpty().contains("đã hết hạn"))
    }

    private suspend fun await(done: () -> Boolean) = withTimeout(5000) {
        while (!done()) delay(10)
    }
}
