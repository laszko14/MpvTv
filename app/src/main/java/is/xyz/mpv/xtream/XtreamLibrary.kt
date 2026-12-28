package `is`.xyz.mpv.xtream

import android.content.Context
import androidx.annotation.StringRes
import `is`.xyz.mpv.R
import `is`.xyz.mpv.WatchProgress

enum class TitleOrder(@param:StringRes val label: Int) {
    ADDED(R.string.order_added),
    RATING(R.string.order_rating),
    YEAR(R.string.order_year),
    NAME(R.string.order_name),
}

enum class YearRange(@param:StringRes val label: Int, val years: IntRange) {
    ANY(R.string.filter_year_any, Int.MIN_VALUE..Int.MAX_VALUE),
    SINCE_2020(R.string.filter_year_2020, 2020..Int.MAX_VALUE),
    SINCE_2010(R.string.filter_year_2010, 2010..2019),
    SINCE_2000(R.string.filter_year_2000, 2000..2009),
    // 0 means unknown
    OLDER(R.string.filter_year_older, 1..1999),
}

/**
 * @param minRating 0 for any
 * @param folder ID of the only folder to show, null for all
 */
data class TitleFilter(val minRating: Int = 0, val years: YearRange = YearRange.ANY, val folder: String? = null)

/** The titles of all chosen folders. */
class XtreamLibrary private constructor(val folders: List<XtreamCategory>,
    private val itemsByFolder: Map<String, List<XtreamItem>>, private val store: TitleStore) {
    /** Some titles are in several folders */
    val items = itemsByFolder.values.flatten().distinctBy { it.id }
    private val itemsById = items.associateBy { it.id }

    fun getInfo(item: XtreamItem) = store[item]

    fun getYear(item: XtreamItem) = if (item.year != 0) item.year else store[item]?.year ?: 0

    fun getGenres(item: XtreamItem) = getGenres(item, store[item])

    /** Genres of which there is at least one title */
    fun getGenres(): List<Genre> {
        val all = items.flatMapTo(mutableSetOf()) { getGenres(it) }
        // If nothing is known then this one doesn't tell anything
        return if (all.size == 1 && Genre.OTHER in all) emptyList() else Genre.entries.filter { it in all }
    }

    /** @param genre null for all */
    fun select(genre: Genre?, order: TitleOrder, filter: TitleFilter): List<XtreamItem> {
        val list = (if (filter.folder == null) items else itemsByFolder[filter.folder].orEmpty())
            .filter { (genre == null || genre in getGenres(it)) && matches(it, filter) }
        return if (order == TitleOrder.ADDED) list.sortedByDescending { it.added } else sort(list, order)
    }

    /** What the user has put on their list, where [TitleOrder.ADDED] means added to that list */
    fun selectMyList(context: Context, kind: XtreamKind, order: TitleOrder, filter: TitleFilter): List<XtreamItem> {
        val folder = filter.folder?.let { id -> itemsByFolder[id].orEmpty().mapTo(mutableSetOf()) { it.id } }
        // the provider may have changed something since the title was added
        val list = MyList.list(context, kind).map { itemsById[it.id] ?: it }
            .filter { (folder == null || it.id in folder) && matches(it, filter) }
        return sort(list, order)
    }

    /** The folder isn't checked here. */
    private fun matches(item: XtreamItem, filter: TitleFilter) =
        (filter.minRating == 0 || (store[item]?.rating ?: 0f) >= filter.minRating) &&
                getYear(item) in filter.years.years

    private fun sort(list: List<XtreamItem>, order: TitleOrder): List<XtreamItem> {
        return when (order) {
            TitleOrder.ADDED -> list
            TitleOrder.RATING -> sortByRating(list)
            TitleOrder.YEAR -> list.sortedByDescending { getYear(it) }
            TitleOrder.NAME -> list.map { it to TitleName.toWords(it.name) }.sortedBy { it.second }.map { it.first }
        }
    }

    /** A perfect rating by ten people doesn't say much, such titles come last. */
    private fun sortByRating(list: List<XtreamItem>) = list.map { it to store[it] }
        .sortedWith(compareByDescending<Pair<XtreamItem, TitleInfo?>> { (it.second?.votes ?: 0) >= MIN_VOTES }
            .thenByDescending { it.second?.rating ?: 0f }).map { it.first }

    fun getBest(count: Int) =
        sortByRating(items.filter { (store[it]?.votes ?: 0) >= MIN_VOTES }).take(count)

    /** What the user has started to watch, the last one first */
    fun getStarted(context: Context, kind: XtreamKind, count: Int): List<XtreamItem> {
        val ids = if (kind == XtreamKind.MOVIES)
            WatchProgress.listStarted(context, XtreamUrl.MOVIE_PREFIX).mapNotNull { XtreamUrl.parse(it)?.id }
        else
            XtreamAccountStore.loadRecentSeries(context)
        return ids.asSequence().distinct().mapNotNull { itemsById[it] }.take(count).toList()
    }

    /** Titles that have words starting with all of the given ones, in any of their names */
    fun search(text: String, count: Int): List<XtreamItem> {
        val words = TitleName.toWords(text).split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty())
            return emptyList()
        return items.map { it to " " + TitleName.toWords(it.name) + " " + store[it]?.words.orEmpty() }
            .filter { (_, names) -> words.all { " $it" in names } }
            // those that begin with the text come first
            .sortedByDescending { (_, names) -> names.startsWith(" " + words.first()) }
            .take(count).map { it.first }
    }

    companion object {
        private const val MIN_VOTES = 500

        fun getGenres(item: XtreamItem, info: TitleInfo?): Set<Genre> =
            info?.genres.orEmpty().ifEmpty { Genre.fromNames(item.genres) }.ifEmpty { setOf(Genre.OTHER) }

        /** Blocks. Folders that were loaded before are remembered. */
        fun load(context: Context, kind: XtreamKind): XtreamLibrary {
            val account = XtreamAccountStore.load(context)
                ?: throw XtreamException(XtreamException.Reason.LOGIN)
            val folders = XtreamAccountStore.loadFolders(context, kind).orEmpty()
            val store = TitleStore.get(context)
            store.load()
            val library = XtreamLibrary(folders,
                folders.associate { it.id to XtreamClient.getItems(account, kind, it.id) }, store)
            MyList.findIds(context, kind, library.items)
            return library
        }
    }
}
