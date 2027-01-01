package `is`.xyz.mpv.cda

import android.content.Context
import androidx.core.content.edit
import `is`.xyz.mpv.SecretStore
import org.json.JSONException
import org.json.JSONObject

/**
 * Folders of somebody else on cda.pl, which the user has added with a link.
 * @param folder its number with everything inside, or [MAIN] for all that this person has
 */
data class CdaShare(val user: String, val folder: String) {
    val isAll get() = folder == MAIN
    /** What [CdaFolder.key] of its folders starts with */
    val prefix get() = "$FOREIGN$user/$folder/"
    val path get() = "/$user/" + if (isAll) "folder-glowny" else "folder/$folder"

    companion object {
        const val MAIN = "main"
        /** What the keys of all folders from others start with. Those of the user are numbers or [MAIN]. */
        const val FOREIGN = "@"
        /** [CdaFolder.key] of the folder with single videos that the user has added with a link */
        const val VIDEOS = "$FOREIGN" + "videos"
        /** Between the name of a folder and that of the person, who can't have it in the name */
        private const val SEPARATOR = " · "

        private const val USER = "([A-Za-z0-9_.-]{2,40})"
        private val LINK = Regex("(?:https?://)?(?:www\\.|m\\.)?cda\\.pl/$USER(?:/folder(?:/(\\d{1,15})|-glowny))?(?:[/?#].*)?",
            RegexOption.IGNORE_CASE)
        private val KEY = Regex("$FOREIGN$USER/($MAIN|\\d{1,15})/.+")
        /** Other pages that look like the one of a person */
        private val PAGES = setOf("video", "login", "premium", "info", "rejestracja", "przypomnij-haslo", "ranking", "folder")

        /** @param text as pasted by the user, a link to a person means everything. null if it's something else. */
        fun parse(text: String): CdaShare? {
            val (user, folder) = (LINK.matchEntire(text.trim()) ?: return null).destructured
            // a folder whose number can't be read
            if (user.lowercase() in PAGES || (folder.isEmpty() && "/folder/" in text))
                return null
            return CdaShare(user, folder.ifEmpty { MAIN })
        }

        /** @return null for folders of the user and [VIDEOS] */
        fun of(folder: CdaFolder) = KEY.matchEntire(folder.key)?.let { CdaShare(it.groupValues[1], it.groupValues[2]) }

        fun createName(title: String, user: String) = "$title$SEPARATOR$user"

        /** Opposite of [createName] */
        fun getTitle(name: String) = name.substringBeforeLast(SEPARATOR)

        /** Those of which the user wants everything. The others don't change by themselves. */
        fun listComplete(context: Context): List<CdaShare> = CdaList.loadAll(context)
            .filter { it.count != CdaFolder.CHOSEN }.mapNotNull(::of).distinct()

        /** Everything that was added, also on other devices */
        fun list(context: Context): List<CdaShare> = CdaList.loadAll(context).mapNotNull(::of).distinct()
    }
}

/** Passwords for folders of others. Like all passwords they stay on the device. */
object CdaShareStore {
    private val secrets = SecretStore("cda_shared")

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("cda_shared", Context.MODE_PRIVATE)

    private fun load(context: Context): JSONObject = try {
        JSONObject(prefs(context).getString("passwords", null)?.let { secrets.decrypt(it) } ?: "{}")
    } catch (_: JSONException) {
        JSONObject()
    }

    private fun getId(share: CdaShare) = "${share.user}/${share.folder}"

    /** @return empty if there is none */
    fun getPassword(context: Context, share: CdaShare): String = load(context).optString(getId(share))

    /** @param password empty to forget it */
    fun setPassword(context: Context, share: CdaShare, password: String) {
        val all = load(context)
        if (password.isEmpty()) all.remove(getId(share)) else all.put(getId(share), password)
        prefs(context).edit {
            if (all.length() == 0) remove("passwords") else putString("passwords", secrets.encrypt(all.toString()))
        }
    }
}
