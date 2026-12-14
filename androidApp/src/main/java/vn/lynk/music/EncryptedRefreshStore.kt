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

internal class EncryptedRefreshStore(context: Context, clientId: String) : RefreshTokenStore {
    private val preferences = context.getSharedPreferences("google_oauth", Context.MODE_PRIVATE)
    private val aad = clientId.toByteArray()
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

    override fun read(): String? {
        val saved = preferences.getString("refresh", null) ?: return null
        return runCatching {
            val pair = saved.split(':', limit = 2).map(Base64.getDecoder()::decode)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, pair[0]))
            cipher.updateAAD(aad)
            cipher.doFinal(pair[1]).decodeToString()
        }.getOrNull()
    }

    override fun write(token: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        cipher.updateAAD(aad)
        val encoder = Base64.getEncoder()
        val saved = encoder.encodeToString(cipher.iv) + ":" + encoder.encodeToString(cipher.doFinal(token.toByteArray()))
        if (!preferences.edit().putString("refresh", saved).commit()) throw IOException("Cannot save OAuth session")
    }

    override fun clear() {
        if (!preferences.edit().remove("refresh").commit()) keyStore().deleteEntry(alias)
    }
}
