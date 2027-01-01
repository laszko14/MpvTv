package `is`.xyz.mpv.cda

import android.content.Context
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import `is`.xyz.mpv.R
import `is`.xyz.mpv.xtream.TitleSource

/**
 * Sites with videos that people have uploaded. They work the same way in the app, so most of what is
 * called "Cda…" is for both of them. Only [CDA] has an account and lists from files.
 * @param prefs name of the preferences with the [VideoList]
 * @param id what the addresses of videos in the app and the IDs of titles begin with
 */
enum class VideoSite(@param:StringRes val title: Int, @param:DrawableRes val icon: Int, val prefs: String, val id: String) {
    CDA(R.string.cda_title, R.drawable.ic_main_cda, "cda", "cda"),
    VIDER(R.string.vider_title, R.drawable.ic_main_vider, "vider", "vider");

    /** What [CdaUrl.toString] begins with */
    val urlPrefix = "$id://"
    /** What the IDs of items from [CdaCatalog] begin with */
    val itemPrefix = "$id:"

    val source get() = if (this == CDA) TitleSource.CDA else TitleSource.VIDER
    val list: VideoList get() = if (this == CDA) CdaList else ViderList
    val sync: VideoSync get() = if (this == CDA) CdaSync else ViderSync

    @get:StringRes
    val playError get() = if (this == CDA) R.string.cda_error_play else R.string.vider_error_play

    /** @param isCancelled see [CdaClient.getLink] */
    fun getLink(url: CdaUrl, isCancelled: () -> Boolean): CdaLink =
        CdaClient.getLink({ if (this == CDA) CdaClient.requestLink(url) else ViderClient.requestLink(url) }, isCancelled)

    /** Blocks. Any failure is an [java.io.IOException]. */
    fun getVideo(url: CdaUrl): CdaVideo = if (this == CDA) CdaClient.getVideo(url) else ViderClient.getVideo(url)
}

/** Reads the folders on a [VideoSite], one update at a time. Only for the UI thread. */
interface VideoSync {
    /** Called when something about the update has changed, or the list */
    var onChange: (() -> Unit)?

    /** Called before another screen of the app is opened, so that the user can come back to this one */
    var onOpenScreen: (() -> Unit)?

    val isRunning: Boolean

    /** What to show about the update, null for nothing */
    val status: String?

    /** Updates everything. Only called when the user asks for it, this is a lot of work for a TV. */
    fun start(activity: AppCompatActivity)

    /**
     * Adds folders of somebody else, or reads them again.
     * @param password empty if there is none
     * @param choose whether to ask which of the videos to add
     * @param isSeries see [VideoList.saveShare]
     */
    fun add(activity: AppCompatActivity, share: CdaShare, password: String, choose: Boolean = false, isSeries: Boolean? = null)

    /** Gives up the update, the old list stays. */
    fun cancel()
}

/**
 * For screens with titles from several sites, where the links can be changed too, see [CdaShareDialog.showSource].
 * They don't show how an update is going, so this only tells when one starts.
 * @param onOpenScreen see [VideoSync.onOpenScreen]
 * @param onChange called when one of the lists has changed
 */
class VideoListObserver(private val context: Context, private val onOpenScreen: (() -> Unit)?, private val onChange: () -> Unit) {
    private val observers = mutableMapOf<VideoSite, () -> Unit>()
    private val versions = mutableMapOf<VideoSite, Int>()

    /** Has to be called when the screen is resumed. */
    fun start() = VideoSite.entries.forEach { site ->
        var wasRunning = site.sync.isRunning
        val observer: () -> Unit = {
            val isRunning = site.sync.isRunning
            if (isRunning && !wasRunning)
                site.sync.status?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
            wasRunning = isRunning
            val version = site.list.version
            if (versions.put(site, version) != version)
                onChange()
        }
        observers[site] = observer
        site.sync.onChange = observer
        site.sync.onOpenScreen = onOpenScreen
        // it can have changed on a screen that was opened from here
        if (versions.getOrPut(site) { site.list.version } != site.list.version)
            observer()
    }

    /** Has to be called when the screen is paused. */
    fun stop() {
        for ((site, observer) in observers) {
            // another screen can have taken over
            if (site.sync.onChange !== observer)
                continue
            site.sync.onChange = null
            site.sync.onOpenScreen = null
        }
        observers.clear()
    }
}
