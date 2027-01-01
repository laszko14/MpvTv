package `is`.xyz.mpv.xtream

import android.content.Context
import `is`.xyz.mpv.cda.CdaList
import java.io.IOException

/** Libraries that are needed to show what is in a [UserFolder], which can be from all of them */
class FolderLibraries private constructor(private val entries: Map<TitlePlace, Entry>) {
    /** @param version what the library was made of */
    private class Entry(val version: List<Any?>, val library: XtreamLibrary)

    constructor() : this(emptyMap())

    /** @return null if it isn't loaded, or can't be */
    operator fun get(place: TitlePlace) = entries[place]?.library

    /**
     * Blocks. Those that haven't changed are used again.
     * @return this if there is nothing new
     */
    fun update(context: Context, places: Set<TitlePlace>): FolderLibraries {
        val new = LinkedHashMap<TitlePlace, Entry>()
        for (place in places) {
            val version = getVersion(context, place)
            new[place] = entries[place]?.takeIf { it.version == version } ?: try {
                Entry(version, XtreamLibrary.load(context, place.source, place.kind))
            } catch (_: IOException) {
                // the rest can still be shown
                continue
            }
        }
        return if (new == entries) this else FolderLibraries(new)
    }

    private fun getVersion(context: Context, place: TitlePlace) = listOf(
        TitleChanges.load(context, place.source, place.kind),
        if (place.source == TitleSource.CDA) CdaList.load(context)
            else XtreamAccountStore.loadFolders(context, place.kind),
        if (place.source == TitleSource.CDA) 0 else XtreamItemCache.generation)

    /** Everything in the folder, each place has its own order */
    fun select(context: Context, folder: UserFolder): List<XtreamItem> = TitlePlace.entries.flatMap { place ->
        this[place]?.select(folder, XtreamAccountStore.loadOrder(context, place.source, place.kind), TitleFilter())
            .orEmpty()
    }

    companion object {
        /** Where the titles of these folders are from */
        fun getPlaces(folders: List<UserFolder>) = folders.flatMapTo(mutableSetOf()) { folder ->
            folder.titles.filterValues { it.isNotEmpty() }.keys
        }
    }
}
