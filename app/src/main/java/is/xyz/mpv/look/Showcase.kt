package `is`.xyz.mpv.look

import android.content.Context
import android.database.SQLException
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import androidx.lifecycle.LifecycleOwner
import `is`.xyz.mpv.R
import `is`.xyz.mpv.WatchProgress
import `is`.xyz.mpv.xtream.CoverAdapter
import `is`.xyz.mpv.xtream.Genre
import `is`.xyz.mpv.xtream.TitleDetails
import `is`.xyz.mpv.xtream.TitleIndexer
import `is`.xyz.mpv.xtream.TitleStore
import `is`.xyz.mpv.xtream.TmdbClient
import `is`.xyz.mpv.xtream.XtreamItem
import `is`.xyz.mpv.xtream.XtreamLibrary
import `is`.xyz.mpv.xtream.XtreamLoader
import java.io.IOException

/**
 * Shows what is focused on the main screen: its picture in the background, and in the new look
 * also its description in the [TitlePanel] of the section.
 */
class Showcase(private val backdrop: BackdropView, owner: LifecycleOwner) {
    /** What a cover stands for, see [bind] */
    sealed interface Subject {
        data class Title(val item: XtreamItem) : Subject

        /**
         * Something that isn't a movie or a series with a description
         * @param cover for Glide, null if there is none
         */
        data class Other(val name: String, val facts: String, val cover: Any?) : Subject
    }

    private val context = backdrop.context
    private val hasBackdrop = AppLook.hasBackdrop(context)
    private val textLoader = XtreamLoader(owner)
    private val artLoader = XtreamLoader(owner)
    private val coverLoader = XtreamLoader(owner)
    private val handler = Handler(Looper.getMainLooper())
    /** Also read in the background */
    @Volatile
    private var current: Subject? = null
    private var isLoading = false

    init {
        backdrop.tag = this
    }

    /** To be called with everything that gets the focus. Things without a subject change nothing. */
    fun onFocusChanged(view: View?) {
        (view?.getTag(R.id.showcase_subject) as? Subject)?.let { show(view, it) }
    }

    /** Goes back to the usual background. */
    fun clear() {
        cancel()
        current = null
        backdrop.show(null)
    }

    /**
     * To be called when the screen is back.
     * @param focused what has the focus, that didn't change
     */
    fun start(focused: View?) = onFocusChanged(focused)

    /** To be called when the screen goes away. What isn't there yet is loaded by [start]. */
    fun stop() {
        if (isLoading)
            current = null
        cancel()
    }

    private fun cancel() {
        isLoading = false
        handler.removeCallbacksAndMessages(null)
        textLoader.cancel()
        artLoader.cancel()
        coverLoader.cancel()
    }

    private fun show(view: View, subject: Subject) {
        val old = current
        val panel = generateSequence(view.parent as? View) { it.parent as? View }
            .firstNotNullOfOrNull { it.findViewById<TitlePanel>(R.id.titlePanel) }
        if (subject == old) {
            // what is known about it may have changed, but not its picture
            if (panel != null && subject is Subject.Title)
                loadText(panel, subject.item)
            return
        }
        current = subject
        // only the progress has changed
        if (old is Subject.Other && subject is Subject.Other && old.name == subject.name && old.cover == subject.cover) {
            panel?.show(TitlePanel.Text(subject.name, facts = subject.facts))
            return
        }
        cancel()
        when (subject) {
            is Subject.Title -> if (panel != null) {
                panel.show(createText(subject.item, null))
                loadText(panel, subject.item)
            }
            is Subject.Other -> panel?.show(TitlePanel.Text(subject.name, facts = subject.facts))
        }
        if (!hasBackdrop && panel == null)
            return
        if (hasBackdrop)
            backdrop.hidePicture()
        isLoading = true
        // not for everything that is passed while a key is held
        handler.postDelayed({ loadArt(panel, subject) }, DELAY)
        if (hasBackdrop && subject is Subject.Title)
            handler.postDelayed({ loadCoverArt(subject.item) }, SLOW_DELAY)
    }

    private fun loadText(panel: TitlePanel, item: XtreamItem) = textLoader.load({
        val store = TitleStore.get(context)
        store.load()
        store.getDetails(item)
    }) { result -> panel.show(createText(item, result.getOrNull())) }

    /** Until the picture is there, so that the colors of another title don't stay for long. */
    private fun loadCoverArt(item: XtreamItem) = coverLoader.load({ createCoverArt(item) }) { result ->
        if (isLoading)
            backdrop.show(result.getOrNull())
    }

    private fun loadArt(panel: TitlePanel?, subject: Subject) = artLoader.load({
        try {
            when (subject) {
                is Subject.Title -> {
                    // asks for it if that wasn't done yet
                    val details = TitleIndexer.getDetails(context, subject.item)
                    // something else may have been focused since then, whose picture shouldn't have to wait
                    details to if (hasBackdrop && current == subject) createArt(subject.item) else null
                }
                is Subject.Other -> null to subject.cover?.takeIf { hasBackdrop }?.let {
                    BackdropArt.fromCover(context, it)
                }
            }
        } catch (e: SQLException) {
            Log.w(TAG, "Failed to read about a title", e)
            throw IOException(e)
        }
    }) { result ->
        isLoading = false
        coverLoader.cancel()
        val (details, art) = result.getOrNull() ?: (null to null)
        if (panel != null && subject is Subject.Title && details != null)
            panel.show(createText(subject.item, details))
        if (hasBackdrop)
            backdrop.show(art)
    }

    private fun createArt(item: XtreamItem): BackdropView.Art? {
        val picture = try {
            TitleIndexer.getBackdrop(context, item)
        } catch (_: IOException) {
            ""
        }
        if (picture.isNotEmpty())
            BackdropArt.fromPicture(context, TmdbClient.getBackdropUrl(picture))?.let { return it }
        return createCoverArt(item)
    }

    private fun createCoverArt(item: XtreamItem): BackdropView.Art? {
        val poster = TitleStore.get(context)[item]?.poster.orEmpty()
        return item.cover?.let { BackdropArt.fromCover(context, it) }
            ?: if (poster.isEmpty()) null else BackdropArt.fromCover(context, TmdbClient.getPosterUrl(poster))
    }

    private fun createText(item: XtreamItem, details: TitleDetails?): TitlePanel.Text {
        val info = TitleStore.get(context)[item]
        val year = if (item.year != 0) item.year else info?.year ?: 0
        val minutes = details?.minutes ?: 0
        val facts = listOfNotNull(year.takeIf { it != 0 }?.toString(),
            minutes.takeIf { it > 0 }?.let { WatchProgress.formatDuration(context, it * 60_000L) })
        val genres = (XtreamLibrary.getGenres(item, info) - Genre.OTHER).take(MAX_GENRES)
        return TitlePanel.Text(item.name,
            info?.rating?.takeIf { it > 0 }?.let { CoverAdapter.formatRating(it) }.orEmpty(),
            facts.joinToString("   "), genres.joinToString(", ") { context.getString(it.label) },
            details?.plot.orEmpty(), details?.cast.orEmpty())
    }

    companion object {
        private const val TAG = "mpv"
        private const val DELAY = 300L
        private const val SLOW_DELAY = 900L
        private const val MAX_GENRES = 4

        /** Tells what an item of a list is. It may be the one that has the focus right now. */
        fun bind(view: View, subject: Subject) {
            view.setTag(R.id.showcase_subject, subject)
            if (view.isFocused)
                (view.rootView.findViewById<View>(R.id.backdrop)?.tag as? Showcase)?.show(view, subject)
        }
    }
}
