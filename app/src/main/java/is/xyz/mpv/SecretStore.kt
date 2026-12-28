package `is`.xyz.mpv

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts passwords for saving them, with a key that never leaves the device.
 */
class SecretStore(private val keyAlias: String) {
    private fun getKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(keyAlias, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return with (KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)) {
            init(spec)
            generateKey()
        }
    }

    fun encrypt(text: String): String {
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, getKey())
        val data = cipher.doFinal(text.toByteArray())
        return Base64.encodeToString(cipher.iv + data, Base64.NO_WRAP)
    }

    fun decrypt(text: String): String? {
        try {
            val data = Base64.decode(text, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.DECRYPT_MODE, getKey(), GCMParameterSpec(128, data, 0, IV_SIZE))
            return String(cipher.doFinal(data, IV_SIZE, data.size - IV_SIZE))
        } catch (e: Exception) {
            // e.g. settings were restored from a backup of another device
            Log.w(TAG, "Failed to decrypt password ($keyAlias)", e)
            return null
        }
    }

    companion object {
        private const val TAG = "mpv"
        private const val KEYSTORE = "AndroidKeyStore"
        private const val CIPHER = "AES/GCM/NoPadding"
        private const val IV_SIZE = 12
    }
}
