package `is`.xyz.mpv.cda

import android.content.Context
import android.view.LayoutInflater
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import `is`.xyz.mpv.R
import `is`.xyz.mpv.databinding.DialogCdaShareBinding
import `is`.xyz.mpv.look.DialogMenu
import `is`.xyz.mpv.xtream.TitleName
import `is`.xyz.mpv.xtream.XtreamItem
import `is`.xyz.mpv.xtream.XtreamKind
import `is`.xyz.mpv.xtream.XtreamLoader

/** Everything that the videos in the app are from: the list of the user and the links to folders of others and to single videos. */
object CdaShareDialog {
    /** Shows where a title is from, so that the user can add more of it or remove it. Nothing happens for those of the account. */
    fun showSource(activity: AppCompatActivity, item: XtreamItem) {
        val site = item.source.site ?: return
        val context = activity.applicationContext
        XtreamLoader(activity).load({ CdaCatalog.load(context, site).getVideos(item, site.list.loadAll(context)) }) { result ->
            val videos = result.getOrNull() ?: return@load
            // it can still be in the favorites or among what was watched
            if (videos.isEmpty())
                Toast.makeText(context, R.string.cda_go_to_list_missing, Toast.LENGTH_LONG).show()
            show(activity, site, videos)
        }
    }

    /** @param marked everything with one of these is marked, and the first one is selected */
    fun show(activity: AppCompatActivity, site: VideoSite, marked: Set<CdaUrl> = emptySet()) {
        val items = mutableListOf(
            DialogMenu.Item(activity.getString(R.string.cda_share_add), R.drawable.ic_tv_add, DialogMenu.Style.PRIMARY) { add(activity, site) })
        if (site.sync.isRunning)
            items.add(DialogMenu.Item(activity.getString(R.string.video_sync_cancel), R.drawable.ic_dialog_stop) { site.sync.cancel() })
        if (site == VideoSite.VIDER && ViderSync.isWaiting)
            items.add(DialogMenu.Item(activity.getString(R.string.vider_code_enter), R.drawable.ic_dialog_key) { ViderSync.enterCode(activity) })
        fun addSource(name: String, details: String, @DrawableRes icon: Int, videos: List<CdaVideo>, action: () -> Unit) {
            val isMarked = videos.any { it.url in marked }
            val text = name + "\n" + details + if (isMarked) "\n" + activity.getString(R.string.cda_share_marked) else ""
            items.add(DialogMenu.Item(text, icon, if (isMarked) DialogMenu.Style.MARKED else DialogMenu.Style.NORMAL, action))
        }
        val (foreign, own) = site.list.loadAll(activity).partition { it.isForeign }
        if (site == VideoSite.CDA && (own.isNotEmpty() || CdaAccountStore.exists(activity))) {
            val user = CdaAccountStore.loadUser(activity)
            val name = if (user.isEmpty()) activity.getString(R.string.cda_own_list) else
                activity.getString(R.string.cda_own_account, user)
            addSource(name, getCount(activity, own), R.drawable.ic_dialog_account, own.flatMap { it.videos }) {
                showOwnMenu(activity, name, own)
            }
        }
        for ((share, folders) in foreign.groupBy { CdaShare.of(it) }) {
            if (share == null)
                continue
            val name = describe(activity, share, folders)
            val user = CdaShare.getUser(name)
            val icon = if (folders.any { it.isSeries }) R.drawable.ic_main_series else R.drawable.ic_dialog_folder
            addSource(CdaShare.getTitle(name), listOf(user, getCount(activity, folders)).filter { it.isNotEmpty() }.joinToString(" · "),
                icon, folders.flatMap { it.videos }) { showMenu(activity, share, name, folders) }
        }
        for (video in site.list.loadVideos(activity))
            addSource(video.title, activity.getString(R.string.cda_video), R.drawable.ic_main_cda, listOf(video)) { confirmVideo(activity, video) }
        DialogMenu.show(activity, activity.getString(getLinksName(site)), site.icon, items)
    }

    /** What the list of the links is called */
    @StringRes
    fun getLinksName(site: VideoSite) = if (site == VideoSite.CDA) R.string.cda_shared else R.string.vider_shared

    /** @param folders those that belong to the share */
    fun describe(context: Context, share: CdaShare, folders: List<CdaFolder>): String {
        if (share.isAll)
            return context.getString(R.string.cda_share_all, share.user)
        val name = folders.find { it.key == share.prefix + share.folder }?.name
            ?: return CdaShare.createName(share.folder, folders.firstOrNull()?.let { CdaShare.getUser(it.name) } ?: share.user)
        val title = CdaShare.getTitle(name)
        // on Vider the main folder is called like the person
        return if (share.site == VideoSite.VIDER && name.startsWith(CdaShare.createName(title, title)))
            context.getString(R.string.cda_share_all, title) else name
    }

    fun countVideos(folders: List<CdaFolder>) = folders.flatMapTo(HashSet()) { folder -> folder.videos.map { it.url } }.size

    private fun getCount(activity: AppCompatActivity, folders: List<CdaFolder>) =
        activity.getString(
            if (isChosen(folders)) R.string.cda_share_count_chosen else R.string.cda_share_count, countVideos(folders))

    private fun isChosen(folders: List<CdaFolder>) = folders.any { it.count == CdaFolder.CHOSEN }

    private fun showOwnMenu(activity: AppCompatActivity, name: String, folders: List<CdaFolder>) {
        val actions = mutableListOf<Pair<Int, () -> Unit>>()
        if (CdaAccountStore.exists(activity))
            actions.add(R.string.cda_sync to { CdaSync.start(activity) })
        actions.add(R.string.cda_account to { CdaAccountDialog.show(activity) { CdaSync.start(activity) } })
        actions.add(R.string.cda_share_remove to {
            confirm(activity, VideoSite.CDA, name, folders) {
                CdaAccountStore.remove(activity)
                CdaList.save(activity, emptyList(), "")
                CdaSync.onChange?.invoke()
            }
        })
        DialogMenu.showActions(activity, name, 0, actions)
    }

    private fun showMenu(activity: AppCompatActivity, share: CdaShare, name: String, folders: List<CdaFolder>) {
        val sync = share.site.sync
        val password = CdaShareStore.getPassword(activity, share)
        // the only folder can also have become one when its episodes were corrected
        val isCorrected = folders.filter { it.videos.isNotEmpty() }.let { it.size == 1 && it[0].series.isNotEmpty() }
        val isSeries = isCorrected || folders.any { it.isMarked }
        DialogMenu.showActions(activity, name, 0, listOfNotNull(
            (if (isChosen(folders)) R.string.cda_share_start else R.string.cda_refresh) to { sync.add(activity, share, password) },
            R.string.cda_share_choose to { sync.add(activity, share, password, choose = true) },
            R.string.cda_fix to { chooseSeries(activity, share, name, folders) },
            if (share.site == VideoSite.CDA)
                R.string.cda_share_password to { ask(activity, share.site, share, password, null) }
            else
                null,
            // everything of a person isn't one series
            if (share.isAll)
                null
            else
                (if (isSeries) R.string.cda_share_series_off else R.string.cda_share_series_on) to {
                    // what is being read right now would be saved without it
                    if (sync.isRunning) {
                        Toast.makeText(activity, R.string.cda_share_busy, Toast.LENGTH_LONG).show()
                    } else {
                        if (isCorrected)
                            share.site.list.saveShare(activity, share, folders, false, emptyMap(), emptyMap())
                        else
                            share.site.list.saveShare(activity, share, folders, !isSeries)
                        sync.onChange?.invoke()
                        Toast.makeText(activity, if (isSeries) R.string.cda_share_series_off_done else
                            R.string.cda_share_series_on_done, Toast.LENGTH_LONG).show()
                    }
                },
            R.string.cda_share_remove to {
                confirm(activity, share.site, name, folders) {
                    CdaShareStore.setPassword(activity, share, "")
                    CdaShareStore.setFolderPasswords(activity, share, emptyMap())
                    share.site.list.saveShare(activity, share, emptyList())
                    sync.onChange?.invoke()
                }
            },
        ))
    }

    /** Asks of which folder or series in the share to correct the episodes. */
    private fun chooseSeries(activity: AppCompatActivity, share: CdaShare, name: String, folders: List<CdaFolder>) {
        val all = folders.filter { it.videos.isNotEmpty() }
            .groupBy { folder -> if (folder.series.isEmpty()) folder.key to "" else "" to TitleName.normalize(folder.series) }.values.toList()
        if (all.size == 1) {
            fixEpisodes(activity, share, all[0])
            return
        }
        DialogMenu.show(activity, name, 0, all.map { list ->
            val isSeries = list[0].series.isNotEmpty()
            DialogMenu.Item((if (isSeries) list[0].series else list[0].title) + "\n" + getCount(activity, list),
                if (isSeries) R.drawable.ic_main_series else R.drawable.ic_dialog_folder) { fixEpisodes(activity, share, list) }
        })
    }

    /** @param folders of one series, or a single one */
    private fun fixEpisodes(activity: AppCompatActivity, share: CdaShare, folders: List<CdaFolder>) {
        val site = share.site
        val context = activity.applicationContext
        // with another name it would be another series, without the cover and the name that the user has chosen
        XtreamLoader(activity).load({
            val catalog = CdaCatalog.load(context, site)
            folders.flatMap { it.videos }.mapNotNull { catalog.getItem(it.url) }.filter { it.kind == XtreamKind.SERIES }
                .groupingBy { it.name }.eachCount().maxByOrNull { it.value }?.key
        }) { result ->
            val name = folders[0].series.ifEmpty { result.getOrNull() ?: CdaCatalog.findSeriesName(folders[0].title) }
            site.sync.onOpenScreen?.invoke()
            EpisodeFixActivity.start(activity, folders, name) { newName, fixes ->
                // it can have been updated in the meantime
                val all = site.list.loadAll(context).filter { CdaShare.of(it) == share }
                site.list.saveShare(context, share, all, null,
                    all.associate { it.key to it.series } + folders.associate { it.key to newName },
                    all.associate { it.key to it.fixes } + fixes)
                Toast.makeText(context, R.string.cda_fix_saved, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun confirm(activity: AppCompatActivity, site: VideoSite, name: String, folders: List<CdaFolder>, remove: () -> Unit) {
        // what is being read right now would be added again
        if (site.sync.isRunning) {
            Toast.makeText(activity, R.string.cda_share_busy, Toast.LENGTH_LONG).show()
            return
        }
        with (AlertDialog.Builder(activity)) {
            setTitle(name)
            setMessage(activity.getString(R.string.cda_share_remove_message, countVideos(folders), activity.getString(site.title)))
            setPositiveButton(R.string.cda_share_remove) { _, _ -> remove() }
            setNegativeButton(R.string.dialog_cancel, null)
            show()
        }
    }

    private fun confirmVideo(activity: AppCompatActivity, video: CdaVideo) = with (AlertDialog.Builder(activity)) {
        setTitle(video.title)
        setMessage(activity.getString(R.string.cda_video_remove_message, activity.getString(video.url.site.title)))
        setPositiveButton(R.string.cda_video_remove) { _, _ ->
            val site = video.url.site
            site.list.saveVideos(activity, site.list.loadVideos(activity).filter { it.url != video.url })
            site.sync.onChange?.invoke()
        }
        setNegativeButton(R.string.dialog_cancel, null)
        show()
    }

    /** The page says what it's called. */
    private fun addVideo(activity: AppCompatActivity, url: CdaUrl) {
        val context = activity.applicationContext
        val list = url.site.list
        fun tell(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()

        list.loadVideos(context).find { it.url == url }?.let {
            tell(context.getString(R.string.cda_video_known, it.title))
            return
        }
        tell(context.getString(R.string.cda_video_loading))
        loadVideo(activity, url, false) { result ->
            result.onSuccess { video ->
                list.saveVideos(context, list.loadVideos(context).filter { it.url != url } + video)
                url.site.sync.onChange?.invoke()
                tell(context.getString(R.string.cda_video_added, video.title))
            }
            result.onFailure { tell(context.getString(when {
                url.site == VideoSite.CDA -> R.string.cda_video_error
                it is ViderClient.LimitException -> R.string.vider_error_limit
                else -> R.string.vider_video_error
            })) }
        }
    }

    /** @param isAnswered whether the user has just entered a code for it */
    private fun loadVideo(activity: AppCompatActivity, url: CdaUrl, isAnswered: Boolean, onDone: (Result<CdaVideo>) -> Unit) {
        val context = activity.applicationContext
        XtreamLoader(activity).load({
            if (url.site == VideoSite.VIDER)
                ViderAccountStore.logIn(context)
            url.site.getVideo(url)
        }) { result ->
            val limit = result.exceptionOrNull() as? ViderClient.LimitException
            if (limit == null) {
                onDone(result)
                return@load
            }
            ViderCodeDialog(activity, limit, isAnswered) { if (it) loadVideo(activity, url, true, onDone) else onDone(result) }
        }
    }

    /** What is shared from an app can have a title before the link. */
    private fun <T> findLink(text: CharSequence, parse: (String) -> T?): T? =
        text.split(Regex("\\s+")).firstNotNullOfOrNull(parse)

    private fun add(activity: AppCompatActivity, site: VideoSite) = ask(activity, site, null, "", null)

    /**
     * @param share null to ask for a link
     * @param error what was wrong the last time
     * @param isSeries whether it's marked as a series
     */
    fun ask(activity: AppCompatActivity, site: VideoSite, share: CdaShare?, password: String, error: String?,
        isSeries: Boolean = false) {
        val builder = AlertDialog.Builder(activity)
        val binding = DialogCdaShareBinding.inflate(LayoutInflater.from(builder.context))
        binding.error.isVisible = error != null
        binding.error.text = error
        if (share != null)
            binding.link.setText(share.address)
        binding.password.setText(password)
        binding.series.isChecked = isSeries
        if (site == VideoSite.VIDER) {
            binding.link.setHint(R.string.vider_share_link_hint)
            binding.passwordLabel.isVisible = false
            binding.password.isVisible = false
            binding.link.imeOptions = EditorInfo.IME_ACTION_DONE
        }
        builder.setTitle(R.string.cda_share_add)
        builder.setView(binding.root)
        fun add(choose: Boolean) {
            val video = findLink(binding.link.text) { CdaUrl.parsePage(it, site) }
            if (video != null)
                addVideo(activity, video)
            else findLink(binding.link.text) { CdaShare.parse(it, site) }?.let {
                val mark = binding.series.isChecked && binding.series.isVisible
                // if it was marked before then only the menu of the link takes that back
                site.sync.add(activity, it, binding.password.text.toString().trim(), choose, if (mark) true else null)
            }
        }
        builder.setPositiveButton(R.string.cda_share_start) { _, _ -> add(choose = false) }
        builder.setNeutralButton(R.string.cda_share_choose) { _, _ -> add(choose = true) }
        builder.setNegativeButton(R.string.dialog_cancel) { dialog, _ -> dialog.cancel() }
        val dialog = builder.create()
        fun validate() {
            val isVideo = findLink(binding.link.text) { CdaUrl.parsePage(it, site) } != null
            val found = findLink(binding.link.text) { CdaShare.parse(it, site) }
            val isShare = found != null
            binding.series.isVisible = !isVideo && found?.isAll != true
            with (dialog.getButton(AlertDialog.BUTTON_POSITIVE)) {
                isEnabled = isVideo || isShare
                setText(if (isVideo) R.string.cda_video_add else R.string.cda_share_start)
            }
            with (dialog.getButton(AlertDialog.BUTTON_NEUTRAL)) {
                isEnabled = isShare
                isVisible = !isVideo
            }
        }
        binding.link.doAfterTextChanged { validate() }
        dialog.setOnShowListener {
            validate()
            // only this is missing
            if (share != null)
                binding.password.requestFocus()
        }
        dialog.show()
    }
}
