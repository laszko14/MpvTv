package `is`.xyz.mpv.cda

import org.json.JSONArray
import org.json.JSONObject

/**
 * All folders of a person on vider.info. Who is logged in gets these at once, and the files of each folder
 * as JSON, while the pages of the site are empty until its scripts have asked for the same.
 * @param user the name in addresses
 * @param data what the site calls "tree": folders by the number of the one they're in, the main one is in itself
 */
internal class ViderTree(val user: String, data: JSONObject) {
    private class Node(val number: String, val parent: String, val name: String, val folders: Int, val files: Int)

    private val nodes = LinkedHashMap<String, Node>()

    init {
        for (parent in data.keys()) {
            for (item in items(data.opt(parent))) {
                val number = item.optString("id")
                // what was thrown away can still be there
                if (number.isNotEmpty() && item.optString("trash", "0") != "1")
                    nodes[number] = Node(number, parent, ViderClient.unescape(item.optString("name")).trim(),
                        count(item, "dir_count"), count(item, "file_count"))
            }
        }
    }

    val isEmpty get() = nodes.isEmpty()

    /** @param id as in addresses */
    operator fun contains(id: String) = ViderClient.decodeId(id) in nodes

    /** How many files are in the folder itself, -1 if unknown */
    fun countFiles(id: String) = nodes[ViderClient.decodeId(id)]?.files ?: -1

    /** @return what the page of the folder shows to everybody else */
    fun createPage(id: String, videos: List<CdaVideo>): ViderPage {
        val number = ViderClient.decodeId(id)
        val path = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        var node = nodes[number]
        while (node != null && node.parent != node.number && seen.add(node.number)) {
            path.add(0, node.name)
            node = nodes[node.parent]
        }
        val folders = nodes.values.filter { it.parent == number && it.number != number }.map {
            val childId = ViderClient.encodeId(it.number)
            ViderPage.Folder(childId, it.name.ifEmpty { childId }, it.folders, it.files)
        }
        return ViderPage(listOf(user) + path, folders, videos)
    }

    private fun count(item: JSONObject, name: String) = item.optString(name).toIntOrNull() ?: -1

    companion object {
        private const val VIDEO = "7"
        private val DURATION = Regex("(?:(\\d+):)?(\\d+):(\\d+)")

        /** PHP makes a list of it if the keys are numbers, or if there is nothing. */
        private fun items(data: Any?): List<JSONObject> = when (data) {
            is JSONObject -> data.keys().asSequence().mapNotNull { data.optJSONObject(it) }.toList()
            is JSONArray -> (0 until data.length()).mapNotNull { data.optJSONObject(it) }
            else -> emptyList()
        }

        fun parseVideos(data: Any?): List<CdaVideo> = items(data).mapNotNull { item ->
            val id = item.optString("id_url").ifEmpty { ViderClient.encodeId(item.optString("id")) }
            if (id.isEmpty() || item.optString("type", "f") != "f" || item.optString("type_fk", VIDEO) != VIDEO ||
                item.optString("trash", "0") == "1")
                return@mapNotNull null
            val (hours, minutes, seconds) = DURATION.matchEntire(item.optString("duration").trim())
                ?.groupValues?.drop(1)?.map { it.toLongOrNull() ?: 0 } ?: listOf(0L, 0L, 0L)
            CdaVideo(CdaUrl(id, VideoSite.VIDER), ViderClient.cleanTitle(ViderClient.unescape(item.optString("name")).trim().ifEmpty { id }),
                (hours * 3600 + minutes * 60 + seconds) * 1000, 0)
        }.distinctBy { it.url }
    }
}
