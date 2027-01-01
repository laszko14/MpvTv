package `is`.xyz.mpv.xtream

import android.content.Context
import androidx.annotation.StringRes
import `is`.xyz.mpv.R
import `is`.xyz.mpv.WatchProgress
import `is`.xyz.mpv.cda.CdaCatalog
import `is`.xyz.mpv.cda.ShownLists

enum class TitleOrder(@param:StringRes val label: Int) {
    /** Only for My List */
    WATCHED(R.string.order_watched),
    ADDED(R.string.order_added),
    RATING(R.string.order_rating),
    YEAR(R.string.order_year),
    NAME(R.string.order_name);

    companion object {
        /** Those for everything but My List */
        val GENERAL = entries - WATCHED
    }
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

/** What the user has hidden and renamed */
data class TitleChanges(val hidden: List<HiddenTitles.Title>, val names: List<TitleNames.Name>) {
    companion object {
        fun load(context: Context, source: TitleSource, kind: XtreamKind) =
            TitleChanges(HiddenTitles.load(context, source, kind), TitleNames.load(context, source, kind))
    }
}

/**
 * The titles of all chosen folders, without those that are hidden.
 * @param changes what this was made with
 * @param hasHidden whether there are titles that aren't shown
 */
class XtreamLibrary private constructor(private val source: TitleSource, private val kind: XtreamKind, val folders: List<XtreamCategory>,
    private val entries: Map<String, XtreamItemCache.Entry>, private val store: TitleStore,
    val changes: TitleChanges, val hasHidden: Boolean) {
    private val itemsByFolder = entries.mapValues { it.value.items }
    /** Some titles are in several folders */
    val items = itemsByFolder.values.flatten().distinctBy { it.id }
    private val itemsById = items.associateBy { it.id }

    /** Whether the provider may have new titles by now */
    val isOutdated get() = source == TitleSource.ACCOUNT && entries.values.any { it.isOutdated }

    fun getInfo(item: XtreamItem) = store[item]

    fun getYear(item: XtreamItem) = if (item.year != 0) item.year else store[item]?.year ?: 0

    fun getGenres(item: XtreamItem) = getGenres(item, store[item])

    /** What [XtreamItem.key] is without a name from the user, to find a title whose ID has changed */
    fun getStableKey(item: XtreamItem) = item.original.key

    /** @return null if there is no such title right now */
    operator fun get(id: String) = itemsById[id]

    operator fun contains(item: XtreamItem) = item.id in itemsById

    fun isInFolder(item: XtreamItem, folder: UserFolder) = findTitles(getTitles(folder)).any { it?.id == item.id }

    /** Those that are from here */
    private fun getTitles(folder: UserFolder) =
        folder.titles.entries.find { it.key.source == source && it.key.kind == kind }?.value.orEmpty()

    /** Finds what is in a [UserFolder], null for those that aren't there right now. */
    fun findTitles(titles: List<UserFolder.Title>): List<XtreamItem?> {
        // the last one wins, so that is the first title with the name
        val byKey by lazy { items.asReversed().associateBy(::getStableKey) }
        return titles.map { title ->
            // the same ID can be another title at another provider
            itemsById[title.id]?.takeIf { source.site != null || getStableKey(it) == title.key } ?: byKey[title.key]
        }
    }

    /** Genres of which there is at least one title */
    fun getGenres(): List<Genre> {
        val all = items.flatMapTo(mutableSetOf()) { getGenres(it) }
        // If nothing is known then this one doesn't tell anything
        return if (all.size == 1 && Genre.OTHER in all) emptyList() else Genre.entries.filter { it in all }
    }

    /** The first titles of each genre, much faster than one [select] for each */
    fun groupByGenre(list: List<XtreamItem>, count: Int): Map<Genre, List<XtreamItem>> {
        val groups = sortedMapOf<Genre, MutableList<XtreamItem>>()
        for (item in list) {
            for (genre in getGenres(item)) {
                val group = groups.getOrPut(genre) { mutableListOf() }
                if (group.size < count)
                    group.add(item)
            }
        }
        // see getGenres
        return if (groups.size == 1 && Genre.OTHER in groups) emptyMap() else groups
    }

    /** @param genre null for all */
    fun select(genre: Genre?, order: TitleOrder, filter: TitleFilter): List<XtreamItem> =
        selectSorted(order, filter) { genre == null || genre in getGenres(it) }

    /** What the folder has from here */
    fun select(folder: UserFolder, order: TitleOrder, filter: TitleFilter): List<XtreamItem> {
        val ids = findTitles(getTitles(folder)).mapNotNullTo(mutableSetOf()) { it?.id }
        return selectSorted(order, filter) { it.id in ids }
    }

    private fun selectSorted(order: TitleOrder, filter: TitleFilter, isWanted: (XtreamItem) -> Boolean): List<XtreamItem> {
        val list = (if (filter.folder == null) items else itemsByFolder[filter.folder].orEmpty())
            .filter { isWanted(it) && matches(it, filter) }
        return sortAll(list, order)
    }

    /** @param list can also have titles from elsewhere */
    fun sortAll(list: List<XtreamItem>, order: TitleOrder) =
        if (order == TitleOrder.ADDED) list.sortedByDescending { it.added } else sort(list, order)

    /**
     * What the user has put on their list, where [TitleOrder.ADDED] means added to that list.
     * With [TitleOrder.WATCHED] that is the order of those that were never watched, they come last.
     */
    fun selectMyList(context: Context, kind: XtreamKind, order: TitleOrder, filter: TitleFilter): List<XtreamItem> {
        val folder = filter.folder?.let { id -> itemsByFolder[id].orEmpty().mapTo(mutableSetOf()) { it.id } }
        // the provider may have changed something since the title was added
        val list = loadMyList(context, source, kind)
            .mapNotNull { itemsById[it.id] ?: if (source == TitleSource.ACCOUNT) it else null }
            .filter { (folder == null || it.id in folder) && matches(it, filter) }
        if (order == TitleOrder.WATCHED) {
            val ids = if (kind == XtreamKind.MOVIES)
                WatchProgress.listWatched(context, moviePrefix).mapNotNull(::getMovieId)
            else
                XtreamAccountStore.loadRecentSeries(context, source)
            val recent = ids.withIndex().associate { it.value to it.index }
            return list.sortedBy { recent[it.id] ?: Int.MAX_VALUE }
        }
        return sort(list, order)
    }

    private val moviePrefix
        get() = source.site?.urlPrefix ?: XtreamUrl.MOVIE_PREFIX

    private fun getMovieId(url: String) =
        if (source.site != null) CdaCatalog.getId(url) else XtreamUrl.parse(url)?.id

    /** The folder isn't checked here. */
    private fun matches(item: XtreamItem, filter: TitleFilter) =
        (filter.minRating == 0 || (store[item]?.rating ?: 0f) >= filter.minRating) &&
                getYear(item) in filter.years.years

    private fun sort(list: List<XtreamItem>, order: TitleOrder): List<XtreamItem> {
        return when (order) {
            TitleOrder.WATCHED, TitleOrder.ADDED -> list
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
            WatchProgress.listStarted(context, moviePrefix).mapNotNull(::getMovieId)
        else
            XtreamAccountStore.loadStartedSeries(context, source)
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

        /** What can be shown of My List without knowing what the folders have */
        fun loadMyList(context: Context, source: TitleSource, kind: XtreamKind): List<XtreamItem> {
            val changes = TitleChanges.load(context, source, kind)
            // those on the list are of this account, and what was saved of them can be out of date
            val hidden = changes.hidden.mapTo(mutableSetOf()) { it.id }
            val items = MyList.list(context, source, kind).filter { it.id !in hidden }
            return TitleNames.apply(mapOf("" to items), changes.names).getValue("")
        }

        /**
         * Blocks.
         * @param refresh ask the provider even for folders that are remembered from before
         * @param list the only one to take titles from, see [ShownLists.get]. null for all
         */
        fun load(context: Context, source: TitleSource, kind: XtreamKind, refresh: Boolean = false,
            list: String? = null): XtreamLibrary {
            val (folders, all) = loadFolders(context, source, kind, refresh, list)
            val store = TitleStore.get(context)
            store.load()
            val changes = TitleChanges.load(context, source, kind)
            val hidden = HiddenTitles.Matcher(source, changes.hidden)
            val shown = all.mapValues { (_, entry) -> entry.items.filter { it !in hidden } }
                // those of the account were chosen by the user
                .filterValues { source == TitleSource.ACCOUNT || it.isNotEmpty() }
            val items = TitleNames.apply(shown, changes.names)
            val library = XtreamLibrary(source, kind, folders.filter { it.id in items },
                items.mapValues { (id, list) -> all.getValue(id).copy(list) }, store, changes,
                all.any { (id, entry) -> entry.items.size != shown[id]?.size })
            // not on the UI thread
            library.items.forEach { it.key }
            if (source == TitleSource.ACCOUNT)
                MyList.findIds(context, kind, all.values.flatMap { it.items })
            return library
        }

        /** Blocks. Also those that are hidden, each as its [XtreamItem.original] */
        fun loadAllItems(context: Context, source: TitleSource, kind: XtreamKind) =
            loadFolders(context, source, kind, false, null).second.values.flatMap { it.items }.distinctBy { it.id }

        /** @return the folders, and what is in them by their ID */
        private fun loadFolders(context: Context, source: TitleSource, kind: XtreamKind,
            refresh: Boolean, list: String?): Pair<List<XtreamCategory>, Map<String, XtreamItemCache.Entry>> {
            if (source.site != null) {
                // read the file again
                if (refresh)
                    source.site.list.getFile(context)?.let { source.site.list.read(context, it) }
                val catalog = CdaCatalog.load(context, source.site)
                val items = if (list == null) catalog.getItems(kind) else
                    catalog.getItems(kind, ShownLists.select(context, source.site, list))
                return items.keys.map { XtreamCategory(it, it) } to items.mapValues { XtreamItemCache.Entry(it.value, 0) }
            }
            val generation = XtreamItemCache.generation
            // decrypting the password takes a while too, so only if needed
            val account by lazy {
                XtreamAccountStore.load(context) ?: throw XtreamException(XtreamException.Reason.LOGIN)
            }
            val folders = XtreamAccountStore.loadFolders(context, kind).orEmpty()
            return folders to folders.associate { folder ->
                val known = if (refresh) null else XtreamItemCache.get(context, kind, folder.id)
                folder.id to (known ?: run {
                    val items = XtreamClient.getItems(account, kind, folder.id)
                    XtreamItemCache.put(context, kind, folder.id, items, generation)
                    XtreamItemCache.Entry(items, System.currentTimeMillis())
                })
            }
        }
    }
}
