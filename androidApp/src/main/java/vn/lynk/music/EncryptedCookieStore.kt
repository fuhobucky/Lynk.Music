package vn.lynk.music

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.IOException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

internal interface CookieStore {
    fun read(): String?
    fun write(cookie: String)
    fun clear()
}

/** Keeps the YouTube Music session in app-private storage, encrypted with an Android Keystore key. */
internal class EncryptedCookieStore(context: Context) : CookieStore {
    private val preferences = context.getSharedPreferences("youtube_session", Context.MODE_PRIVATE)
    private val alias = "lynk-music-youtube-session"
    private val aad = "youtube-music-cookie".toByteArray()
    private val changes = MutableStateFlow(0L)
    val revision = changes.asStateFlow()
    @Volatile var expiredRevision: Long? = null
        private set

    init {
        context.deleteSharedPreferences("google_oauth")
    }

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun key(create: Boolean): SecretKey = (keyStore().getKey(alias, null) as? SecretKey)
        ?: if (create) KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
            generateKey()
        } else throw IOException("No session storage key")

    override fun read(): String? {
        if (expiredRevision == revision.value) return null
        val saved = preferences.getString("cookie", null) ?: return null
        return runCatching {
            val pair = saved.split(':', limit = 2).map(Base64.getDecoder()::decode)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, pair[0]))
            cipher.updateAAD(aad)
            cipher.doFinal(pair[1]).decodeToString()
        }.getOrNull()
    }

    override fun write(cookie: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        cipher.updateAAD(aad)
        val encoder = Base64.getEncoder()
        val saved = encoder.encodeToString(cipher.iv) + ":" + encoder.encodeToString(cipher.doFinal(cookie.toByteArray()))
        if (!preferences.edit().putString("cookie", saved).commit()) throw IOException("Cannot save YouTube session")
        expiredRevision = null
        changes.update { it + 1 }
    }

    override fun clear() = clear(expired = false)

    fun expire(expectedRevision: Long) {
        if (revision.value == expectedRevision) clear(expired = true)
    }

    private fun clear(expired: Boolean) {
        try {
            if (!preferences.edit().clear().commit()) keyStore().deleteEntry(alias)
        } finally {
            expiredRevision = if (expired) changes.value + 1 else null
            changes.update { it + 1 }
        }
    }
}
