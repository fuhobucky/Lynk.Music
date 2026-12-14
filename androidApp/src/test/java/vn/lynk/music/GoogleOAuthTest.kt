package vn.lynk.music

import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class GoogleOAuthTest {
    private class Store(var saved: String? = null) : OAuthStore {
        private var pending: PendingOAuthAttempt? = null
        override fun read() = saved
        override fun write(token: String) { saved = token }
        override fun readAttempt() = pending
        override fun writeAttempt(pending: PendingOAuthAttempt) { this.pending = pending }
        override fun clearAttempt() { pending = null }
        override fun clear() { saved = null; clearAttempt() }
    }

    private var clock = 0L
    private val clientId = "lynk-test.apps.googleusercontent.com"
    private val redirect = "com.googleusercontent.apps.lynk-test:/oauth2redirect"

    private fun oauth(store: Store, answer: (Map<String, String>) -> Pair<Int, String>): GoogleOAuth {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            assertEquals("https://oauth2.googleapis.com/token", request.url.toString())
            val body = request.body as FormBody
            val form = (0 until body.size).associate { body.name(it) to body.value(it) }
            assertEquals(clientId, form["client_id"])
            assertFalse(form.containsKey("client_secret"))
            val (code, json) = answer(form)
            Response.Builder().request(request).protocol(Protocol.HTTP_2).message("fake")
                .code(code).body(json.toResponseBody()).build()
        }.build()
        return GoogleOAuth(clientId, store, { clock }, client, { clock })
    }

    @Test fun pkceUsesRfc7636ChallengeAndDoesNotSendVerifierToBrowser() {
        val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
        val expected = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
        assertEquals(expected, pkceChallenge(verifier))
        val url = oauth(Store()) { error("No exchange") }.authorizationUrl(OAuthAttempt("state", verifier))
        assertEquals("accounts.google.com", url.host)
        assertEquals(redirect, url.queryParameter("redirect_uri"))
        assertEquals("offline", url.queryParameter("access_type"))
        assertEquals("S256", url.queryParameter("code_challenge_method"))
        assertEquals(expected, url.queryParameter("code_challenge"))
        assertEquals("state", url.queryParameter("state"))
        assertFalse(url.toString().contains(verifier))
    }

    @Test fun exchangesCodeThenRefreshesAfterExpiryOrRejectionAndClearsStorageOnLogout() = runBlocking {
        val store = Store()
        var calls = 0
        val auth = oauth(store) { form ->
            calls++
            if (calls == 1) {
                assertEquals("authorization_code", form["grant_type"])
                assertEquals("fake-code", form["code"])
                assertEquals("fake-verifier", form["code_verifier"])
                assertEquals(redirect, form["redirect_uri"])
                200 to """{"access_token":"access-1","refresh_token":"stored-only","expires_in":60,"scope":"$YOUTUBE_SCOPE"}"""
            } else {
                assertEquals("refresh_token", form["grant_type"])
                assertEquals("stored-only", form["refresh_token"])
                200 to """{"access_token":"access-$calls","expires_in":60}"""
            }
        }
        auth.exchange(OAuthAttempt("state", "fake-verifier"), "fake-code")
        assertEquals("stored-only", store.saved)
        assertEquals("access-1", auth.accessToken())
        clock = 31_000
        assertEquals("access-2", auth.accessToken())
        assertEquals("access-3", auth.accessToken("access-2"))
        assertEquals("access-3", auth.accessToken("access-2"))
        assertEquals(3, calls)
        auth.clear()
        assertFalse(auth.hasSession())
        assertNull(store.saved)
        try {
            auth.accessToken()
            fail("Signed-out sessions cannot issue API tokens")
        } catch (_: AuthorizationExpired) {}
        assertEquals(3, calls)
    }

    @Test fun restoredSessionRefreshesWithoutAccessTokenAndReportsRevocation() = runBlocking {
        val auth = oauth(Store("previous-refresh")) {
            assertEquals("previous-refresh", it["refresh_token"])
            400 to """{"error":"invalid_grant"}"""
        }
        assertTrue(auth.hasSession())
        try {
            auth.accessToken()
            fail("Revoked refresh token must fail")
        } catch (_: AuthorizationExpired) {}
    }

    @Test fun callbackMatchesThePersistedAttemptAfterRecreationAndConsumesItOnce() {
        val store = Store()
        val first = oauth(store) { error("No exchange") }.newAttempt()
        val restored = oauth(store) { error("No exchange") }
        assertNull(restored.acceptRedirect("different-state"))
        assertEquals(first.verifier, restored.acceptRedirect(first.state)?.verifier)
        assertNull(restored.acceptRedirect(first.state))
    }

    @Test fun expiredOrClearedAttemptsCannotBeResumed() {
        val store = Store()
        val auth = oauth(store) { error("No exchange") }
        val expired = auth.newAttempt()
        clock += 600_000
        assertNull(auth.acceptRedirect(expired.state))
        assertNull(store.readAttempt())
        val cleared = auth.newAttempt()
        auth.clear()
        assertNull(auth.acceptRedirect(cleared.state))
    }
}
