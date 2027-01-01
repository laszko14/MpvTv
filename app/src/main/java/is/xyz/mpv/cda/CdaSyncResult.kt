package `is`.xyz.mpv.cda

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The new list
 * @param full whether all folders were read
 * @param locked folders that need another password. Without videos, unless they are known from before.
 * @param all [folders] and [locked] in the order of the site
 */
internal class CdaSyncResult(val folders: List<CdaFolder>, val added: Int, val removed: Int, val full: Boolean,
    val locked: List<CdaFolder> = emptyList(), val all: List<CdaFolder> = folders) {
    companion object {
        private const val MAX_VIDEOS = 50_000
        private const val MAX_TITLE = 1000

        /**
         * Applies what cda_sync.js has found. It comes from a web page, so nothing is taken for granted.
         * @param old folders from before
         * @return null if it makes no sense, the old list should be kept then
         */
        fun create(json: JSONObject, old: List<CdaFolder>): CdaSyncResult? = try {
            merge(json, old)
        } catch (_: JSONException) {
            null
        }

        private fun merge(json: JSONObject, old: List<CdaFolder>): CdaSyncResult? {
            val byKey = old.filter { it.key.isNotEmpty() }.associateBy { it.key }
            // the first time the old list may be from a file
            val byName = old.filter { it.key.isEmpty() }.associateBy { it.name }
            val array = json.getJSONArray("folders")
            val names = mutableSetOf<String>()
            val new = List(array.length()) { i ->
                val folder = array.getJSONObject(i)
                val key = folder.getString("key")
                val title = folder.getString("name").take(MAX_TITLE)
                // two folders can have the same name
                val name = generateSequence(1) { it + 1 }.map { if (it == 1) title else "$title ($it)" }
                    .first { names.add(it) }
                val known = byKey[key]
                if (folder.optBoolean("same") && known != null)
                    return@List known.copy(name = name)
                val videos = folder.optJSONArray("videos")?.let(::parseVideos).orEmpty()
                val before = (known ?: byName[title])?.videos.orEmpty()
                if (folder.optBoolean("failed") || folder.optBoolean("same"))
                    // it's read again the next time
                    CdaFolder(name, (videos + before).distinctBy { it.url }, key, -1)
                else
                    CdaFolder(name, videos, key, folder.optInt("count", -1))
            }
            val now = new.flatMapTo(mutableSetOf()) { folder -> folder.videos.map { it.url } }
            // an empty account looks just like one of somebody else
            if (now.isEmpty() || now.size > MAX_VIDEOS)
                return null
            val before = old.flatMapTo(mutableSetOf()) { folder -> folder.videos.map { it.url } }
            return CdaSyncResult(new, (now - before).size, (before - now).size, json.optBoolean("full"))
        }

        /**
         * Like [create] for the folders of somebody else.
         * @param old folders from before that belong to it
         * @param others names that can't be used
         */
        fun create(json: JSONObject, share: CdaShare, password: String, old: List<CdaFolder>,
            others: Set<String>): CdaSyncResult? = try {
            merge(json, share, password, old, others)
        } catch (_: JSONException) {
            null
        }

        private fun merge(json: JSONObject, share: CdaShare, password: String, old: List<CdaFolder>,
            others: Set<String>): CdaSyncResult {
            val byKey = old.associateBy { it.key }
            val array = json.getJSONArray("folders")
            val names = others.toMutableSet()
            val locked = mutableListOf<CdaFolder>()
            val all = (0 until array.length()).map { i ->
                val folder = array.getJSONObject(i)
                val id = folder.getString("key")
                val known = byKey[share.prefix + id]
                val isLocked = folder.optBoolean("locked")
                // it was read with a password that was changed, or on another device
                if (isLocked && known != null)
                    return@map known.copy(count = -1).also {
                        names += it.name
                        locked += it
                    }
                val original = folder.getString("name").take(MAX_TITLE)
                val title = when {
                    id == CdaShare.MAIN -> share.user
                    // the password there is wrong, but it can help the user
                    isLocked -> original
                    else -> removeDescription(removePassword(removePassword(original, folder.optString("password")), password))
                }
                val full = CdaShare.createName(title, share.user)
                val name = generateSequence(1) { it + 1 }.map { if (it == 1) full else "$full ($it)" }
                    .first { names.add(it) }
                if (isLocked)
                    return@map CdaFolder(name, emptyList(), share.prefix + id, folder.optInt("count", -1)).also { locked += it }
                if (folder.optBoolean("same") && known != null)
                    return@map known.copy(name = name)
                val videos = folder.optJSONArray("videos")?.let(::parseVideos)?.map { it.copy(title = removeAd(it.title)) }.orEmpty()
                if (folder.optBoolean("failed") || folder.optBoolean("same"))
                    CdaFolder(name, (videos + known?.videos.orEmpty()).distinctBy { it.url }, share.prefix + id, -1)
                else
                    CdaFolder(name, videos, share.prefix + id, folder.optInt("count", -1))
            }
            val new = all.filter { folder -> folder.videos.isNotEmpty() || locked.none { it.key == folder.key } }
            val now = new.flatMapTo(mutableSetOf()) { folder -> folder.videos.map { it.url } }
            val before = old.flatMapTo(mutableSetOf()) { folder -> folder.videos.map { it.url } }
            if (now.size > MAX_VIDEOS)
                throw JSONException("too many videos")
            return CdaSyncResult(new, (now - before).size, (before - now).size, json.optBoolean("full"), locked, all)
        }

        /** Many write it in the name of the folder, where it would be taken for a part of the title. */
        private fun removePassword(name: String, password: String): String {
            if (password.isEmpty())
                return name
            val text = Regex.escape(password)
            return name.replace(Regex("[\\s,;:|(\\[–-]*\\bhas[łl]o(?:\\s+to\\b)?[\\s:=–-]*$text[)\\]]*|\\s*[(\\[]\\s*$text\\s*[)\\]]",
                RegexOption.IGNORE_CASE), "").trim().ifEmpty { name }
                // alone it could also be a year
                .let { if (password.length < 4 || YEAR.matches(password)) it else it.removeSuffix(" $password") }
        }

        private val YEAR = Regex("(?:19|20)\\d\\d")
        private val AD = Regex("[\\s,|–-]*\\bca[łl]y\\s+film\\b", RegexOption.IGNORE_CASE)
        private const val KIND = "serial|miniserial|telenowela|online"
        private const val DETAIL = "hiszpa[nń]ski|turecki|meksyka[nń]ski|brazylijski|polski|meksyk|hiszpania|turcja|" +
                "napisy|lektor|dubbing|pl|cda|wszystkie odcinki"
        private val DESCRIPTION = Regex("(?:[\\s,.|()–-]+(?:$DETAIL))*[\\s,.|()–-]+(?:$KIND)(?:[\\s,.|()–-]+(?:$KIND|$DETAIL))*[\\s.)]*",
            RegexOption.IGNORE_CASE)

        /** Others don't keep to the way in which the user names videos, see [CdaTitle]. */
        fun removeAd(title: String) = title.replace(AD, "").trim().ifEmpty { title }

        /** Removes what is often written after the name of a series, which nobody would find it by. */
        private fun removeDescription(name: String): String {
            val match = DESCRIPTION.findAll(name).find { it.range.last == name.lastIndex } ?: return name
            return name.substring(0, match.range.first).trim().ifEmpty { name }
        }

        private fun parseVideos(array: JSONArray) = (0 until array.length()).mapNotNull {
            val video = array.getJSONArray(it)
            val url = CdaUrl.parse(CdaUrl(video.getString(0)).toString()) ?: return@mapNotNull null
            CdaVideo(url, video.getString(1).take(MAX_TITLE), video.optLong(2).coerceIn(0, 1_000_000) * 1000)
        }
    }
}
