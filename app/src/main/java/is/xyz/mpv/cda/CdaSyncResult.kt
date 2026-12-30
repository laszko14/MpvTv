package `is`.xyz.mpv.cda

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * The new list
 * @param full whether all folders were read
 */
internal class CdaSyncResult(val folders: List<CdaFolder>, val added: Int, val removed: Int, val full: Boolean) {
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

        private fun parseVideos(array: JSONArray) = (0 until array.length()).mapNotNull {
            val video = array.getJSONArray(it)
            val url = CdaUrl.parse(CdaUrl(video.getString(0)).toString()) ?: return@mapNotNull null
            CdaVideo(url, video.getString(1).take(MAX_TITLE), video.optLong(2).coerceIn(0, 1_000_000) * 1000)
        }
    }
}
