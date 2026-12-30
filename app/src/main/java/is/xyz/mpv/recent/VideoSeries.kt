package `is`.xyz.mpv.recent

import `is`.xyz.mpv.cda.CdaTitle
import `is`.xyz.mpv.smb.SmbPath
import java.io.File

/**
 * A folder with episodes, on the TV or another computer. All paths are as in the watch progress.
 * @param id the same for all seasons
 * @param folder has the episodes
 * @param top the folder of the series, the same as [folder] if it isn't divided into seasons
 */
data class VideoSeries(val id: String, val name: String, val folder: String, val top: String) {
    companion object {
        private const val SEASON = "(?:sezon|season|s)[\\s._-]*\\d{1,2}|\\d{1,2}[\\s._-]*(?:sezon|season)"
        private val SEASON_FOLDER = Regex("$SEASON(?!\\d)(?:[^\\p{L}\\d].*)?", RegexOption.IGNORE_CASE)
        private val NAME_AND_SEASON = Regex("(.*\\p{L}.*?)[\\s,:._–(\\[-]+(?:sezon|season|s)[\\s._-]*\\d{1,2}(?!\\d)(?:[^\\p{L}\\d].*)?",
            RegexOption.IGNORE_CASE)
        // One digit isn't enough, there are movies like that: "8. mila", "Shrek 2"
        private val NUMBERED = Regex("\\d{2,3}(?:\\s*[.)_–-]\\s*\\D.*)?|0\\d{1,2}(?!\\d).*")
        private val NUMBER_AFTER_NAME = Regex("[^\\p{L}\\d]*\\d{2,3}(?!\\d).*")

        /** @return null if the video isn't an episode. A folder with movies is a collection, where every video counts. */
        fun find(path: String): VideoSeries? {
            val folder = getParent(path) ?: return null
            val folderName = getName(folder)
            val video = getName(path).substringBeforeLast('.')
            if (SEASON_FOLDER.matches(folderName)) {
                val top = getParent(folder) ?: folder
                return VideoSeries("$top/", getName(top), folder, top)
            }
            NAME_AND_SEASON.matchEntire(folderName)?.let {
                // seasons are next to each other
                val name = it.groupValues[1]
                return VideoSeries("${getParent(folder)}/${name.lowercase()}/", name, folder, folder)
            }
            if (CdaTitle.parseEpisode(video) == null && !isNumbered(video, folderName))
                return null
            return VideoSeries("$folder/", folderName, folder, folder)
        }

        private fun isNumbered(video: String, folder: String) = !CdaTitle.hasYear(video) &&
                (NUMBERED.matches(video) || (video.startsWith(folder, true) &&
                        NUMBER_AFTER_NAME.matches(video.substring(folder.length))))

        /** @return null at the top of a share or storage */
        private fun getParent(path: String): String? {
            if (SmbPath.isSmbUrl(path))
                return SmbPath.fromUrl(path, false).takeIf { it.path.isNotEmpty() }?.parent?.toUrl()
            return File(path).parent?.takeIf { it != "/" }
        }

        private fun getName(path: String) =
            if (SmbPath.isSmbUrl(path)) SmbPath.fromUrl(path, false).name else File(path).name
    }
}
