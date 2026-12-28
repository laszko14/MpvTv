package `is`.xyz.mpv.smb

/**
 * Finds subtitles that lie next to a video. mpv only does this by itself for local files.
 */
class SubtitleFinder : Cancellable() {
    /**
     * @param languages preferred languages, best one first
     * @return matching files, best one first
     */
    fun find(video: SmbPath, languages: List<String>): List<SmbPath> {
        val files = interruptibly { SmbClient.list(video.parent) }
        return match(video, files, languages)
    }

    companion object {
        // no .idx since it consists of two files, which can't be opened this way
        private val EXTENSIONS = setOf("srt", "ass", "ssa", "sub", "txt", "vtt", "smi", "sup")

        fun match(video: SmbPath, files: List<SmbPath>, languages: List<String>): List<SmbPath> {
            val base = stem(video.name)
            val names = files.mapTo(mutableSetOf()) { it.name.lowercase() }

            // position in the preference list by what's between the video name and the extension
            fun rank(file: SmbPath): Int {
                val tags = stem(file.name).removePrefix(base).split('.').filter { it.isNotEmpty() }
                if (tags.isEmpty())
                    return -1
                val i = languages.indexOfFirst { it.lowercase() in tags }
                return if (i == -1) languages.size else i
            }

            return files.filter {
                val stem = stem(it.name)
                val ext = it.name.substringAfterLast('.', "").lowercase()
                !it.isDir && ext in EXTENSIONS && (stem == base || stem.startsWith("$base.")) &&
                        !(ext == "sub" && "$stem.idx" in names)
            }.sortedWith(compareBy({ rank(it) }, { it.name }))
        }

        private fun stem(name: String) = name.substringBeforeLast('.').lowercase()
    }
}
