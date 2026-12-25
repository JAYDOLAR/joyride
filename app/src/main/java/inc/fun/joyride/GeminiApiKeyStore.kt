package inc.`fun`.joyride

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties.*
import android.util.Base64
import android.util.Log
import java.security.Key
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

internal class GeminiApiKeyStore(context: Context) {
    private val store = context.getSharedPreferences("gemini_account", Context.MODE_PRIVATE)

    val configured get() = store.contains(KEY)

    private fun encryptionKey(): Key {
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return keys.getKey(ALIAS, null) ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, PURPOSE_ENCRYPT or PURPOSE_DECRYPT)
                .setBlockModes(BLOCK_MODE_GCM)
                .setEncryptionPaddings(ENCRYPTION_PADDING_NONE)
                .build())
            generateKey()
        }
    }

    fun save(value: String) {
        val apiKey = value.trim()
        require(isValid(apiKey)) { "Enter a valid Gemini API key." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey())
        val encrypted = cipher.iv + cipher.doFinal(apiKey.toByteArray(Charsets.UTF_8))
        check(store.edit().putString(KEY, Base64.encodeToString(encrypted, Base64.NO_WRAP)).commit()) {
            "Could not securely save the Gemini API key."
        }
    }

    fun read(): String {
        val encoded = checkNotNull(store.getString(KEY, null)) { "Gemini API key is not configured." }
        val encrypted = Base64.decode(encoded, Base64.NO_WRAP)
        require(encrypted.size > IV_BYTES) { "Stored Gemini API key is invalid." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey(), GCMParameterSpec(TAG_BITS, encrypted.copyOf(IV_BYTES)))
        return cipher.doFinal(encrypted, IV_BYTES, encrypted.size - IV_BYTES).toString(Charsets.UTF_8)
    }

    fun clear() {
        check(store.edit().remove(KEY).commit()) { "Could not remove the Gemini API key." }
        runCatching { KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS) }
            .onFailure { Log.w("Joyride", "Could not remove Gemini key encryption key", it) }
    }

    companion object {
        private const val KEY = "encrypted_api_key"
        private const val ALIAS = "joyride.gemini"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128

        internal fun isValid(value: String) =
            value.length in 20..512 && value.all { it.code in 0x21..0x7e }
    }
}
