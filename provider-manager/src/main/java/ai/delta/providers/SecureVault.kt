package ai.delta.providers

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * API-key vault backed by the Android Keystore (hardware-backed where
 * available).
 *
 * - One AES-256-GCM key ("delta_vault_key") lives inside the Keystore and
 *   never leaves it; plaintext keys are encrypted before touching storage.
 * - Ciphertext format: base64(iv ‖ ciphertext‖tag), stored in
 *   SharedPreferences (the values themselves are meaningless without the
 *   Keystore key, which is bound to this app on this device).
 * - Keys are only ever decrypted in memory to authenticate against the
 *   provider's own API — never logged, never synced, never exported.
 */
class SecureVault private constructor(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun putSecret(name: String, plaintext: String) {
        prefs.edit().putString(name, encrypt(plaintext)).apply()
    }

    fun getSecret(name: String): String? {
        val payload = prefs.getString(name, null) ?: return null
        return runCatching { decrypt(payload) }.getOrNull()
    }

    fun deleteSecret(name: String) {
        prefs.edit().remove(name).apply()
    }

    fun hasSecret(name: String): Boolean = prefs.contains(name)

    fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        }
        val iv = cipher.iv
        val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val out = ByteArray(iv.size + ct.size)
        System.arraycopy(iv, 0, out, 0, iv.size)
        System.arraycopy(ct, 0, out, iv.size, ct.size)
        return Base64.encodeToString(out, Base64.NO_WRAP)
    }

    fun decrypt(payloadB64: String): String {
        val raw = Base64.decode(payloadB64, Base64.NO_WRAP)
        require(raw.size > IV_LENGTH) { "payload too short" }
        val iv = raw.copyOfRange(0, IV_LENGTH)
        val ct = raw.copyOfRange(IV_LENGTH, raw.size)
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(TAG_BITS, iv))
        }
        return String(cipher.doFinal(ct), Charsets.UTF_8)
    }

    private fun getOrCreateKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        return KeyGenerator.getInstance("AndroidKeyStore").apply { init(spec) }.generateKey()
    }

    companion object {
        private const val PREFS = "delta_vault"
        private const val KEY_ALIAS = "delta_vault_key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val IV_LENGTH = 12
        private const val TAG_BITS = 128

        @Volatile
        private var instance: SecureVault? = null

        fun getInstance(context: Context): SecureVault =
            instance ?: synchronized(this) {
                instance ?: SecureVault(context).also { instance = it }
            }
    }
}