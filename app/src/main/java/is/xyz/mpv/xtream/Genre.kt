package `is`.xyz.mpv.xtream

import androidx.annotation.StringRes
import `is`.xyz.mpv.R

/**
 * In the order in which they're shown
 * @param ids those of TMDB for movies and series
 * @param words beginnings of names as used by providers, see [TitleName.toWords]
 */
enum class Genre(@param:StringRes val label: Int, private val ids: Set<Int>, private vararg val words: String) {
    ACTION(R.string.genre_action, setOf(28, 10759), "action", "akcj"),
    COMEDY(R.string.genre_comedy, setOf(35), "comed", "komed"),
    DRAMA(R.string.genre_drama, setOf(18), "drama"),
    THRILLER(R.string.genre_thriller, setOf(53), "thriller"),
    CRIME(R.string.genre_crime, setOf(80), "crim", "krymin"),
    HORROR(R.string.genre_horror, setOf(27), "horror"),
    SCI_FI(R.string.genre_sci_fi, setOf(878, 10765), "sci fi", "science fiction"),
    FANTASY(R.string.genre_fantasy, setOf(14, 10765), "fantasy"),
    ADVENTURE(R.string.genre_adventure, setOf(12, 10759), "adventure", "przygod"),
    ANIMATION(R.string.genre_animation, setOf(16), "animat", "animac", "animow"),
    FAMILY(R.string.genre_family, setOf(10751, 10762), "family", "familij", "kids", "dziec"),
    ROMANCE(R.string.genre_romance, setOf(10749), "roman"),
    MYSTERY(R.string.genre_mystery, setOf(9648), "myster", "tajemnic"),
    HISTORY(R.string.genre_history, setOf(36), "histor"),
    WAR(R.string.genre_war, setOf(10752, 10768), "war", "wojen"),
    WESTERN(R.string.genre_western, setOf(37), "western"),
    DOCUMENTARY(R.string.genre_documentary, setOf(99), "document", "dokument"),
    MUSIC(R.string.genre_music, setOf(10402), "music", "muzy"),
    REALITY(R.string.genre_reality, setOf(10764), "reality"),
    TALK(R.string.genre_talk, setOf(10767, 10763), "talk", "news"),
    SOAP(R.string.genre_soap, setOf(10766), "soap", "telenowel"),
    /** Titles without any of the above */
    OTHER(R.string.genre_other, emptySet());

    companion object {
        private val SEPARATORS = Regex("[,/&|;]")

        fun fromIds(ids: Set<Int>) = entries.filter { genre -> genre.ids.any { it in ids } }.toSet()

        /** @param names as sent by the provider */
        fun fromNames(names: String): Set<Genre> {
            if (names.isBlank())
                return emptySet()
            val parts = names.split(SEPARATORS).map { TitleName.toWords(it) }
            return entries.filter { genre ->
                genre.words.any { word -> parts.any { it.startsWith(word) } }
            }.toSet()
        }
    }
}
