package `is`.xyz.mpv.cda

import android.content.Context
import android.webkit.CookieManager
import androidx.core.content.edit
import `is`.xyz.mpv.SecretStore

class CdaAccount(val user: String, val password: String)

/** Saves the [CdaAccount] which the list is updated with. */
object CdaAccountStore {
    /** Changes that keep the number of videos in a folder are only noticed by reading everything. */
    private const val READ_ALL_AFTER = 7 * 24 * 3600_000L

    private val USER = Regex("[A-Za-z0-9_.-]{2,40}")

    /** @return whether this can be the name of a user, which is also a part of addresses */
    fun isValidUser(text: String) = USER.matches(text)

    /** @return null if there is none */
    fun load(context: Context): CdaAccount? {
        val user = loadUser(context)
        val password = prefs(context).getString("password", null)?.let { secrets.decrypt(it) } ?: return null
        return if (isValidUser(user)) CdaAccount(user, password) else null
    }

    fun loadUser(context: Context) = prefs(context).getString("user", "")!!

    /** Much faster than [load] */
    fun exists(context: Context) = prefs(context).contains("password")

    fun save(context: Context, account: CdaAccount) = prefs(context).edit {
        putString("user", account.user)
        putString("password", secrets.encrypt(account.password))
        remove("read_all")
    }

    /** The list stays. */
    fun remove(context: Context) {
        prefs(context).edit {
            remove("user")
            remove("password")
            remove("read_all")
        }
        endSession(context)
    }

    // Session, which isn't part of the backup

    /** Makes sure that nobody else is logged in. */
    fun prepareSession(context: Context, account: CdaAccount) {
        if (sessionPrefs(context).getString("user", null) != account.user) {
            endSession(context)
            sessionPrefs(context).edit { putString("user", account.user) }
        }
    }

    fun endSession(context: Context) {
        try {
            CookieManager.getInstance().removeAllCookies(null)
        } catch (_: RuntimeException) {
            // the device has no WebView, so there aren't any
        }
        sessionPrefs(context).edit { clear() }
    }

    // Updates

    /** To be called after all folders were read. */
    fun onAllRead(context: Context) =
        prefs(context).edit { putLong("read_all", System.currentTimeMillis()) }

    /** Whether it's enough to look into the folders that have changed */
    fun canCheck(context: Context): Boolean {
        val age = System.currentTimeMillis() - prefs(context).getLong("read_all", 0)
        // the clock of a TV can be wrong for a while after it's turned on
        return CdaList.getSource(context) == VideoList.ACCOUNT && hasCounts(context) && age in 0..READ_ALL_AFTER
    }

    private fun hasCounts(context: Context): Boolean {
        val folders = CdaList.load(context).filterNot { it.isForeign }
        return folders.count { it.count > 0 } > folders.size * 0.8
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("cda", Context.MODE_PRIVATE)

    private fun sessionPrefs(context: Context) =
        context.applicationContext.getSharedPreferences("cda_session", Context.MODE_PRIVATE)

    private val secrets = SecretStore("cda")
}
