package `is`.xyz.mpv.cda

import androidx.annotation.StringRes
import `is`.xyz.filepicker.AbstractFilePickerFragment.naturalCompare
import `is`.xyz.mpv.R
import `is`.xyz.mpv.xtream.TitleName
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * What the user has corrected about the episodes in a folder, see [EpisodeFixActivity]. It's kept with the
 * folder, so that it also applies to what is added to it later.
 * @param season of all episodes, null if the names tell
 * @param find what is replaced in the names before anything is read from them, empty for nothing
 * @param single by the ID of the video, these win over everything else
 */
data class EpisodeFixes(val reading: Reading = Reading.AUTO, val season: Int? = null, val find: String = "",
    val replacement: String = "", val single: Map<String, Single> = emptyMap()) {
    /** What the numbers in the names mean */
    enum class Reading(@param:StringRes val title: Int) {
        AUTO(R.string.cda_fix_reading_auto),
        SEASON_FIRST(R.string.cda_fix_reading_season_first),
        EPISODE_FIRST(R.string.cda_fix_reading_episode_first),
        ONLY_LAST(R.string.cda_fix_reading_only_last),
        ONLY_FIRST(R.string.cda_fix_reading_only_first),
        ORDER(R.string.cda_fix_reading_order),
    }

    /** @param title null to leave it as it is */
    data class Single(val season: Int, val number: Int, val title: String? = null)

    /** Whether the user has said which seasons there are, so that nothing should be guessed */
    val hasSeasons get() = reading != Reading.AUTO || season != null

    /** @return the folder with other titles of its videos */
    internal fun rename(folder: CdaFolder): CdaFolder = if (find.isEmpty()) folder else
        folder.copy(videos = folder.videos.map { video ->
            video.copy(title = video.title.replace(find, replacement, ignoreCase = true).trim().ifEmpty { video.title })
        })

    /**
     * Reads the titles as [reading] says, which has to be another one than [Reading.AUTO].
     * @param number the season if the titles don't tell
     * @param clean removes what isn't part of the title of an episode
     */
    internal fun read(videos: List<CdaVideo>, number: Int?, clean: (String) -> String): List<CdaCatalog.Episode> {
        if (reading == Reading.ORDER) {
            return videos.sortedWith { a, b -> naturalCompare(TitleName.toWords(a.title), TitleName.toWords(b.title)) }
                .mapIndexed { i, it -> CdaCatalog.Episode(number, i + 1, i + 1, clean(it.title), it) }
        }
        val found = videos.map { findNumbers(it.title) }
        val needsBoth = reading == Reading.SEASON_FIRST || reading == Reading.EPISODE_FIRST
        // the first season is often written without its number
        val default = if (needsBoth && found.any { it.size > 1 }) 1 else number
        return videos.zip(found) { video, numbers ->
            if (numbers.isEmpty())
                return@zip CdaCatalog.Episode(CdaCatalog.SPECIALS, 0, 0, clean(video.title), video)
            val first = numbers.first()
            val last = numbers.last()
            val (season, episode) = when {
                needsBoth && numbers.size == 1 -> null to first
                reading == Reading.SEASON_FIRST -> first to last
                reading == Reading.EPISODE_FIRST -> last to first
                reading == Reading.ONLY_FIRST -> null to first
                else -> null to last
            }
            val end = if (reading == Reading.ONLY_FIRST) first else last
            CdaCatalog.Episode(season?.value?.toInt() ?: default, episode.value.toInt(), episode.value.toInt(),
                clean(video.title.substring(end.range.last + 1)), video)
        }
    }

    internal fun correct(episode: CdaCatalog.Episode): CdaCatalog.Episode {
        val fix = single[episode.video.url.id] ?: return episode
        return episode.copy(season = fix.season, number = fix.number, last = fix.number, title = fix.title ?: episode.title)
    }

    fun format(): JSONArray {
        val videos = JSONObject()
        for ((id, fix) in single) {
            val values = JSONArray().put(fix.season).put(fix.number)
            videos.put(id, if (fix.title == null) values else values.put(fix.title))
        }
        return JSONArray().put(reading.name).put(season ?: -1).put(find).put(replacement).put(videos)
    }

    companion object {
        val NONE = EpisodeFixes()

        const val MAX_SEASON = 99
        const val MAX_NUMBER = 9999

        private val NUMBER = Regex("(?<!\\d)\\d{1,4}(?!\\d)")
        /** Years and what describes the file */
        private val OTHER_NUMBER = Regex("(?<!\\d)(?:19|20)\\d{2}(?!\\d)|(?<!\\d)\\d{3,4}[pi](?![\\p{L}\\d])|[xh]\\.?26[45](?!\\d)",
            RegexOption.IGNORE_CASE)
        private val EXTENSION = Regex("\\.(?:mkv|mp4|avi|ts)$", RegexOption.IGNORE_CASE)

        private fun findNumbers(title: String): List<MatchResult> {
            val text = EXTENSION.replace(title, "")
            val others = OTHER_NUMBER.findAll(text).map { it.range }.toList()
            return NUMBER.findAll(text).filter { match -> others.none { match.range.first in it } }.toList()
        }

        /** Opposite of [format], [NONE] if it can't be read */
        fun parse(array: JSONArray): EpisodeFixes = try {
            val single = mutableMapOf<String, Single>()
            val videos = array.getJSONObject(4)
            for (id in videos.keys()) {
                val values = videos.getJSONArray(id)
                single[id] = Single(values.getInt(0).coerceIn(0, MAX_SEASON), values.getInt(1).coerceIn(0, MAX_NUMBER),
                    if (values.length() > 2) values.getString(2) else null)
            }
            EpisodeFixes(Reading.entries.find { it.name == array.getString(0) } ?: Reading.AUTO,
                array.getInt(1).takeIf { it in 0..MAX_SEASON }, array.getString(2), array.getString(3), single)
        } catch (_: JSONException) {
            NONE
        }
    }
}
