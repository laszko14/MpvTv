package `is`.xyz.mpv.cda

import android.content.Context
import androidx.core.content.edit
import `is`.xyz.mpv.SecretStore
import org.json.JSONException
import org.json.JSONObject

/**
 * Folders of somebody else, which the user has added with a link.
 * @param user always empty on Vider, where the link doesn't tell
 * @param folder its number with everything inside, or [MAIN] for all that this person has.
 * On Vider that is just another folder.
 */
data class CdaShare(val user: String, val folder: String, val site: VideoSite = VideoSite.CDA) {
    val isAll get() = site == VideoSite.CDA && folder == MAIN
    /** What [CdaFolder.key] of its folders starts with */
    val prefix get() = "$FOREIGN$user/$folder/"
    /** Of its page on CDA */
    val path get() = "/$user/" + if (isAll) "folder-glowny" else "folder/$folder"
    /** The link */
    val address get() = if (site == VideoSite.CDA) "https://www.cda.pl$path" else ViderClient.getAddress(folder)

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
        private val VIDER_LINK = Regex("(?:https?://)?(?:www\\.)?vider\\.(?:info|pl)/dir/\\+d([0-9a-z]{1,20})(?:[/?#].*)?")
        private val VIDER_KEY = Regex("$FOREIGN/([0-9a-z]{1,20})/.+")
        /** Other pages that look like the one of a person */
        private val PAGES = setOf("video", "login", "premium", "info", "rejestracja", "przypomnij-haslo", "ranking", "folder")

        /** @param text as pasted by the user, a link to a person means everything. null if it's something else. */
        fun parse(text: String, site: VideoSite = VideoSite.CDA): CdaShare? {
            if (site == VideoSite.VIDER)
                return VIDER_LINK.matchEntire(text.trim())?.let { CdaShare("", it.groupValues[1], site) }
            val (user, folder) = (LINK.matchEntire(text.trim()) ?: return null).destructured
            // a folder whose number can't be read
            if (user.lowercase() in PAGES || (folder.isEmpty() && "/folder/" in text))
                return null
            return CdaShare(user, folder.ifEmpty { MAIN })
        }

        /** @return null for folders of the user and [VIDEOS] */
        fun of(folder: CdaFolder) = KEY.matchEntire(folder.key)?.let { CdaShare(it.groupValues[1], it.groupValues[2]) }
            ?: VIDER_KEY.matchEntire(folder.key)?.let { CdaShare("", it.groupValues[1], VideoSite.VIDER) }

        fun createName(title: String, user: String) = "$title$SEPARATOR$user"

        /** Opposite of [createName] */
        fun getTitle(name: String) = name.substringBeforeLast(SEPARATOR)

        /** The person in a name from [createName], empty if there is none */
        fun getUser(name: String) = name.substringAfterLast(SEPARATOR, "")

        /** Those of which the user wants everything. The others don't change by themselves. */
        fun listComplete(context: Context, site: VideoSite = VideoSite.CDA): List<CdaShare> = site.list.loadAll(context)
            .filter { it.count != CdaFolder.CHOSEN }.mapNotNull(::of).distinct()
    }
}

/** Passwords for folders of others. Like all passwords they stay on the device. */
object CdaShareStore {
    private const val FOLDERS = "/folders"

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
        save(context, all)
    }

    private fun save(context: Context, all: JSONObject) {
        prefs(context).edit {
            if (all.length() == 0) remove("passwords") else putString("passwords", secrets.encrypt(all.toString()))
        }
    }

    /** Passwords of single folders inside of the share, by [CdaFolder.key] */
    fun getFolderPasswords(context: Context, share: CdaShare): Map<String, String> {
        val json = load(context).optJSONObject(getId(share) + FOLDERS) ?: return emptyMap()
        return json.keys().asSequence().associateWith { json.optString(it) }
    }

    /** @param passwords all that there are */
    fun setFolderPasswords(context: Context, share: CdaShare, passwords: Map<String, String>) {
        val all = load(context)
        val id = getId(share) + FOLDERS
        if (passwords.isEmpty()) all.remove(id) else all.put(id, JSONObject(passwords))
        save(context, all)
    }
}
