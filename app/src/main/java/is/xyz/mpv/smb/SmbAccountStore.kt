package `is`.xyz.mpv.smb

import android.content.Context
import `is`.xyz.mpv.SecretStore

/**
 * Saves the [SmbAccount]. The password is encrypted with a key that never leaves the device.
 */
object SmbAccountStore {
    fun load(context: Context): SmbAccount? {
        val prefs = prefs(context)
        val password = prefs.getString("password", null)?.let { secrets.decrypt(it) } ?: return null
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
            putString("password", secrets.encrypt(account.password))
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

    private val secrets = SecretStore("smb")
}
