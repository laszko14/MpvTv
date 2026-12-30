package `is`.xyz.mpv.smb

import android.content.Context
import `is`.xyz.mpv.SecretStore

/**
 * Saves the [SmbAccount] of each [SmbComputer]. The passwords are encrypted with a key that never leaves the device.
 */
object SmbAccountStore {
    fun load(context: Context, computer: SmbComputer): SmbAccount? {
        val prefs = prefs(context, computer)
        val password = prefs.getString("password", null)?.let { secrets(computer).decrypt(it) } ?: return null
        return SmbAccount(
            prefs.getString("host", "")!!,
            prefs.getString("user", "")!!,
            password,
            parseShares(prefs.getString("shares", "")!!),
        )
    }

    /** Values for the settings dialog, which are available even if the password isn't. */
    fun loadField(context: Context, computer: SmbComputer, key: String) =
        prefs(context, computer).getString(key, "")!!

    fun save(context: Context, computer: SmbComputer, account: SmbAccount) {
        with (prefs(context, computer).edit()) {
            putString("host", account.host)
            putString("user", account.user)
            putString("password", secrets(computer).encrypt(account.password))
            putString("shares", account.shares.joinToString(", "))
            apply()
        }
        SmbClient.configure(computer, account)
    }

    /** Make the saved account known to [SmbClient]. */
    fun apply(context: Context, computer: SmbComputer) =
        load(context, computer).also { SmbClient.configure(computer, it) }

    /** Same for all computers, for when it isn't known yet which one is needed. */
    fun applyAll(context: Context) = SmbComputer.entries.forEach { apply(context, it) }

    fun parseShares(text: String) = text.split(',')
        .map { it.trim().trim('\\', '/') }
        .filter { it.isNotEmpty() }
        .distinct()

    private fun prefs(context: Context, computer: SmbComputer) =
        context.getSharedPreferences(computer.key, Context.MODE_PRIVATE)

    private fun secrets(computer: SmbComputer) = SecretStore(computer.key)
}
