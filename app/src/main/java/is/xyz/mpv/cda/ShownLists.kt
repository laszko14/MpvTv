package `is`.xyz.mpv.cda

import android.content.Context
import androidx.appcompat.app.AlertDialog
import `is`.xyz.mpv.R

/**
 * Lets the user see only what is from one link, or from their own list. This isn't saved: when the app is
 * started again everything is shown.
 */
object ShownLists {
    /** Own folders of the user on CDA */
    private const val OWN = "own"
    /** Videos that were added one by one */
    private const val VIDEOS = "videos"

    /** @param id see [getId] */
    private class Choice(val id: String, val name: String, val folders: List<CdaFolder>)

    private val chosen = mutableMapOf<VideoSite, String>()

    /** The part that a folder belongs to */
    private fun getId(folder: CdaFolder) = when {
        !folder.isForeign -> OWN
        folder.key == CdaShare.VIDEOS -> VIDEOS
        else -> CdaShare.of(folder)?.prefix ?: folder.key
    }

    private fun list(context: Context, site: VideoSite): List<Choice> =
        site.list.loadAll(context).groupBy(::getId).filterValues { list -> list.any { it.videos.isNotEmpty() } }
            .map { (id, folders) ->
                val share = CdaShare.of(folders[0])
                Choice(id, when {
                    id == OWN -> CdaAccountStore.loadUser(context).let {
                        if (it.isEmpty()) context.getString(R.string.cda_own_list) else context.getString(R.string.cda_own_account, it)
                    }
                    share == null -> context.getString(R.string.cda_videos)
                    else -> CdaShareDialog.describe(context, share, folders)
                }, folders)
            }

    /** Whether there is more than one to choose from */
    fun hasSeveral(context: Context, site: VideoSite) =
        site.list.loadAll(context).filter { it.videos.isNotEmpty() }.distinctBy(::getId).size > 1

    /**
     * @return ID of the part that should be shown, null for everything. Another device can have removed the
     * one that was chosen, then it's forgotten.
     */
    @Synchronized
    fun get(context: Context, site: VideoSite): String? {
        val id = chosen[site] ?: return null
        if (site.list.loadAll(context).any { it.videos.isNotEmpty() && getId(it) == id })
            return id
        chosen -= site
        return null
    }

    /** What [get] is called, null for everything */
    fun getName(context: Context, site: VideoSite): String? =
        get(context, site)?.let { id -> list(context, site).find { it.id == id }?.name }

    /** @param id see [get] */
    fun select(context: Context, site: VideoSite, id: String): List<CdaFolder> =
        site.list.loadAll(context).filter { getId(it) == id }

    fun showDialog(context: Context, site: VideoSite, onChange: () -> Unit) {
        val choices = list(context, site)
        val ids = listOf(null) + choices.map { it.id }
        val names = listOf(context.getString(R.string.shown_list_all)) + choices.map { choice ->
            "${choice.name}\n" + context.getString(R.string.cda_share_count, CdaShareDialog.countVideos(choice.folders))
        }
        val current = get(context, site)
        with (AlertDialog.Builder(context)) {
            setTitle(R.string.shown_list_title)
            setSingleChoiceItems(names.toTypedArray(), ids.indexOf(current)) { dialog, which ->
                dialog.dismiss()
                val id = ids[which]
                if (id == current)
                    return@setSingleChoiceItems
                synchronized(ShownLists) { if (id == null) chosen -= site else chosen[site] = id }
                onChange()
            }
            show()
        }
    }
}
