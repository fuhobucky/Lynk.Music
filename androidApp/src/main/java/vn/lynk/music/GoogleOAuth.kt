package vn.lynk.music

import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

internal const val YOUTUBE_SCOPE = "https://www.googleapis.com/auth/youtube"
internal const val GOOGLE_CALLBACK_PATH = "/oauth2redirect"
private const val ATTEMPT_WINDOW_MS = 10 * 60_000L

internal fun pkceChallenge(verifier: String): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(
        MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
    )

internal class OAuthAttempt(val state: String, val verifier: String)
internal class PendingOAuthAttempt(val attempt: OAuthAttempt, val startedAt: Long)

internal interface OAuthStore {
    fun read(): String?
    fun write(token: String)
    fun readAttempt(): PendingOAuthAttempt?
    fun writeAttempt(pending: PendingOAuthAttempt)
    fun clearAttempt()
    fun clear()
}

internal class GoogleOAuth(
    private val clientId: String,
    private val store: OAuthStore,
    private val now: () -> Long,
    client: OkHttpClient = OkHttpClient(),
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    val scheme = clientId.split('.').asReversed().joinToString(".")
    private val redirect = "$scheme:$GOOGLE_CALLBACK_PATH"
    private val http = client.newBuilder().followRedirects(false).followSslRedirects(false)
        .callTimeout(20, TimeUnit.SECONDS).build()
    private val mutex = Mutex()
    private val random = SecureRandom()
    private var access: String? = null
    private var expiresAt = 0L

    fun hasSession(): Boolean = store.read() != null

    fun newAttempt(): OAuthAttempt {
        fun nonce() = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        return OAuthAttempt(nonce(), nonce()).also { store.writeAttempt(PendingOAuthAttempt(it, wallClock())) }
    }

    fun acceptRedirect(state: String?): OAuthAttempt? {
        val pending = store.readAttempt() ?: return null
        if (wallClock() - pending.startedAt !in 0 until ATTEMPT_WINDOW_MS) {
            store.clearAttempt()
            return null
        }
        if (state != pending.attempt.state) return null
        store.clearAttempt()
        return pending.attempt
    }

    fun cancelAttempt() = store.clearAttempt()

    fun authorizationUrl(attempt: OAuthAttempt): HttpUrl =
        "https://accounts.google.com/o/oauth2/v2/auth".toHttpUrl().newBuilder()
            .addQueryParameter("client_id", clientId)
            .addQueryParameter("redirect_uri", redirect)
            .addQueryParameter("response_type", "code")
            .addQueryParameter("scope", "$YOUTUBE_SCOPE.readonly $YOUTUBE_SCOPE")
            .addQueryParameter("state", attempt.state)
            .addQueryParameter("code_challenge", pkceChallenge(attempt.verifier))
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("access_type", "offline")
            .addQueryParameter("prompt", "consent select_account")
            .build()

    suspend fun exchange(attempt: OAuthAttempt, code: String) = mutex.withLock {
        val tokens = tokens(
            "grant_type" to "authorization_code", "code" to code, "code_verifier" to attempt.verifier,
            "redirect_uri" to redirect,
        )
        if (tokens.scopes != null && YOUTUBE_SCOPE !in tokens.scopes.split(' ')) {
            throw IOException("YouTube permission not granted")
        }
        val refresh = tokens.refresh ?: throw IOException("Google did not return offline access")
        coroutineContext.ensureActive()
        store.write(refresh)
        cache(tokens)
    }

    suspend fun accessToken(rejected: String? = null): String = mutex.withLock {
        access?.takeIf { it != rejected && now() < expiresAt }?.let { return@withLock it }
        val refresh = store.read() ?: throw AuthorizationExpired()
        val tokens = tokens("grant_type" to "refresh_token", "refresh_token" to refresh)
        coroutineContext.ensureActive()
        tokens.refresh?.let(store::write)
        cache(tokens)
        tokens.access
    }

    fun clear() {
        access = null
        expiresAt = 0
        store.clear()
    }

    private fun cache(tokens: Tokens) {
        access = tokens.access
        expiresAt = now() + (tokens.seconds.coerceIn(0, 86_400) - 30).coerceAtLeast(0) * 1000L
    }

    private class Tokens(val access: String, val refresh: String?, val seconds: Long, val scopes: String?)

    private suspend fun tokens(vararg params: Pair<String, String>): Tokens = withContext(Dispatchers.IO) {
        val form = FormBody.Builder().add("client_id", clientId)
        params.forEach { (key, value) -> form.add(key, value) }
        val request = Request.Builder().url("https://oauth2.googleapis.com/token").post(form.build()).build()
        http.newCall(request).execute().use { response ->
            val json = runCatching { JsonParser.parseString(response.body.string()).asJsonObject }.getOrNull()
            fun field(key: String) = json?.get(key)?.takeIf { it.isJsonPrimitive }?.asString
            if (!response.isSuccessful) {
                if (field("error") == "invalid_grant") throw AuthorizationExpired()
                throw IOException("Google OAuth HTTP ${response.code}")
            }
            val token = field("access_token")?.takeIf(String::isNotBlank) ?: throw IOException("Missing access token")
            Tokens(token, field("refresh_token")?.takeIf(String::isNotBlank),
                field("expires_in")?.toLongOrNull() ?: 0, field("scope"))
        }
    }
}
