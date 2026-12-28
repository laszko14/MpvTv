package `is`.xyz.mpv.smb

import android.content.Context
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
 * Saves the [SmbAccount]. The password is encrypted with a key that never leaves the device.
 */
object SmbAccountStore {
    fun load(context: Context): SmbAccount? {
        val prefs = prefs(context)
        val password = prefs.getString("password", null)?.let { decrypt(it) } ?: return null
        return SmbAccount(
            prefs.getString("host", "")!!,
            prefs.getString("user", "")!!,
            password,
            parseShares(prefs.getString("shares", "")!!),
        )
    }

    /** Values for the settings dialog, which are available even if the password isn't. */
    fun loadField(context: Context, key: String) = prefs(context).getString(key, "")!!

    fun save(context: Context, account: SmbAccount) {
        with (prefs(context).edit()) {
            putString("host", account.host)
            putString("user", account.user)
            putString("password", encrypt(account.password))
            putString("shares", account.shares.joinToString(", "))
            apply()
        }
        SmbClient.configure(account)
    }

    /** Make the saved account known to [SmbClient]. */
    fun apply(context: Context) = load(context).also { SmbClient.configure(it) }

    fun parseShares(text: String) = text.split(',')
        .map { it.trim().trim('\\', '/') }
        .filter { it.isNotEmpty() }
        .distinct()

    private fun prefs(context: Context) = context.getSharedPreferences("smb", Context.MODE_PRIVATE)

    private fun getKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val spec = KeyGenParameterSpec.Builder(KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return with (KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)) {
            init(spec)
            generateKey()
        }
    }

    private fun encrypt(text: String): String {
        val cipher = Cipher.getInstance(CIPHER)
        cipher.init(Cipher.ENCRYPT_MODE, getKey())
        val data = cipher.doFinal(text.toByteArray())
        return Base64.encodeToString(cipher.iv + data, Base64.NO_WRAP)
    }

    private fun decrypt(text: String): String? {
        try {
            val data = Base64.decode(text, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(CIPHER)
            cipher.init(Cipher.DECRYPT_MODE, getKey(), GCMParameterSpec(128, data, 0, IV_SIZE))
            return String(cipher.doFinal(data, IV_SIZE, data.size - IV_SIZE))
        } catch (e: Exception) {
            // e.g. settings were restored from a backup of another device
            Log.w(TAG, "Failed to decrypt SMB password", e)
            return null
        }
    }

    private const val TAG = "mpv"
    private const val KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "smb"
    private const val CIPHER = "AES/GCM/NoPadding"
    private const val IV_SIZE = 12
}
