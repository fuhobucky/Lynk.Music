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

internal class EncryptedOAuthStore(context: Context, private val clientId: String) : OAuthStore {
    private val preferences = context.getSharedPreferences("google_oauth", Context.MODE_PRIVATE)
    private val alias = "lynk-music-google-oauth"

    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun key(create: Boolean): SecretKey = (keyStore().getKey(alias, null) as? SecretKey)
        ?: if (create) KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build())
            generateKey()
        } else throw IOException("No OAuth storage key")

    private fun aad(name: String) = (if (name == "refresh") clientId else "$clientId/$name").toByteArray()

    override fun read(): String? = readEncrypted("refresh")
    override fun write(token: String) = writeEncrypted("refresh", token)

    override fun readAttempt(): PendingOAuthAttempt? {
        val parts = readEncrypted("pending")?.split(':') ?: return null
        if (parts.size != 3) return null
        return PendingOAuthAttempt(OAuthAttempt(parts[0], parts[1]), parts[2].toLongOrNull() ?: return null)
    }

    override fun writeAttempt(pending: PendingOAuthAttempt) =
        writeEncrypted("pending", "${pending.attempt.state}:${pending.attempt.verifier}:${pending.startedAt}")

    override fun clearAttempt() {
        if (!preferences.edit().remove("pending").commit()) throw IOException("Cannot clear OAuth attempt")
    }

    private fun readEncrypted(name: String): String? {
        val saved = preferences.getString(name, null) ?: return null
        return runCatching {
            val pair = saved.split(':', limit = 2).map(Base64.getDecoder()::decode)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, pair[0]))
            cipher.updateAAD(aad(name))
            cipher.doFinal(pair[1]).decodeToString()
        }.getOrNull()
    }

    private fun writeEncrypted(name: String, value: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        cipher.updateAAD(aad(name))
        val encoder = Base64.getEncoder()
        val saved = encoder.encodeToString(cipher.iv) + ":" + encoder.encodeToString(cipher.doFinal(value.toByteArray()))
        if (!preferences.edit().putString(name, saved).commit()) throw IOException("Cannot save OAuth session")
    }

    override fun clear() {
        if (!preferences.edit().clear().commit()) keyStore().deleteEntry(alias)
    }
}
