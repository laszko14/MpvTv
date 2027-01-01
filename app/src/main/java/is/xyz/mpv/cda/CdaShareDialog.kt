package `is`.xyz.mpv.cda

import android.view.LayoutInflater
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import `is`.xyz.mpv.R
import `is`.xyz.mpv.databinding.DialogCdaShareBinding
import `is`.xyz.mpv.xtream.XtreamLoader

/** Everything that the videos in the app are from: the list of the user and the links to folders of others and to single videos. */
object CdaShareDialog {
    fun show(activity: AppCompatActivity) {
        val actions = mutableListOf<Pair<String, () -> Unit>>(activity.getString(R.string.cda_share_add) to { add(activity) })
        val (foreign, own) = CdaList.loadAll(activity).partition { it.isForeign }
        if (own.isNotEmpty() || CdaAccountStore.exists(activity)) {
            val user = CdaAccountStore.loadUser(activity)
            val name = if (user.isEmpty()) activity.getString(R.string.cda_own_list) else
                activity.getString(R.string.cda_own_account, user)
            actions.add(addCount(activity, name, own) to { showOwnMenu(activity, name, own) })
        }
        for ((share, folders) in foreign.groupBy { CdaShare.of(it) }) {
            if (share == null)
                continue
            val name = describe(activity, share, folders)
            actions.add(addCount(activity, name, folders) to { showMenu(activity, share, name, folders) })
        }
        for (video in CdaList.loadVideos(activity))
            actions.add(video.title + "\n" + activity.getString(R.string.cda_video) to { confirmVideo(activity, video) })
        with (AlertDialog.Builder(activity)) {
            setTitle(R.string.cda_shared)
            setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
            show()
        }
    }

    fun describe(activity: AppCompatActivity, share: CdaShare, folders: List<CdaFolder>) =
        if (share.isAll) activity.getString(R.string.cda_share_all, share.user) else
            folders.find { it.key == share.prefix + share.folder }?.name ?: CdaShare.createName(share.folder, share.user)

    fun countVideos(folders: List<CdaFolder>) = folders.flatMapTo(HashSet()) { folder -> folder.videos.map { it.url } }.size

    private fun addCount(activity: AppCompatActivity, name: String, folders: List<CdaFolder>) =
        name + "\n" + activity.getString(
            if (isChosen(folders)) R.string.cda_share_count_chosen else R.string.cda_share_count, countVideos(folders))

    private fun isChosen(folders: List<CdaFolder>) = folders.any { it.count == CdaFolder.CHOSEN }

    private fun showOwnMenu(activity: AppCompatActivity, name: String, folders: List<CdaFolder>) {
        val actions = mutableListOf<Pair<Int, () -> Unit>>()
        if (CdaAccountStore.exists(activity))
            actions.add(R.string.cda_sync to { CdaSync.start(activity) })
        actions.add(R.string.cda_account to { CdaAccountDialog.show(activity) { CdaSync.start(activity) } })
        actions.add(R.string.cda_share_remove to {
            confirm(activity, name, folders) {
                CdaAccountStore.remove(activity)
                CdaList.save(activity, emptyList(), "")
                CdaSync.onChange?.invoke()
            }
        })
        showActions(activity, name, actions)
    }

    private fun showMenu(activity: AppCompatActivity, share: CdaShare, name: String, folders: List<CdaFolder>) = showActions(activity, name, listOf(
        (if (isChosen(folders)) R.string.cda_share_start else R.string.cda_refresh) to { CdaSync.add(activity, share, CdaShareStore.getPassword(activity, share)) },
        R.string.cda_share_choose to {
            CdaSync.add(activity, share, CdaShareStore.getPassword(activity, share), choose = true)
        },
        R.string.cda_share_password to { ask(activity, share, CdaShareStore.getPassword(activity, share), null) },
        R.string.cda_share_remove to {
            confirm(activity, name, folders) {
                CdaShareStore.setPassword(activity, share, "")
                CdaList.saveShare(activity, share, emptyList())
                CdaSync.onChange?.invoke()
            }
        },
    ))

    private fun showActions(activity: AppCompatActivity, name: String, actions: List<Pair<Int, () -> Unit>>) {
        with (AlertDialog.Builder(activity)) {
            setTitle(name)
            setItems(actions.map { activity.getString(it.first) }.toTypedArray()) { _, which -> actions[which].second() }
            show()
        }
    }

    private fun confirm(activity: AppCompatActivity, name: String, folders: List<CdaFolder>, remove: () -> Unit) {
        // what is being read right now would be added again
        if (CdaSync.isRunning) {
            Toast.makeText(activity, R.string.cda_share_busy, Toast.LENGTH_LONG).show()
            return
        }
        with (AlertDialog.Builder(activity)) {
            setTitle(name)
            setMessage(activity.getString(R.string.cda_share_remove_message, countVideos(folders)))
            setPositiveButton(R.string.cda_share_remove) { _, _ -> remove() }
            setNegativeButton(R.string.dialog_cancel, null)
            show()
        }
    }

    private fun confirmVideo(activity: AppCompatActivity, video: CdaVideo) = with (AlertDialog.Builder(activity)) {
        setTitle(video.title)
        setMessage(R.string.cda_video_remove_message)
        setPositiveButton(R.string.cda_video_remove) { _, _ ->
            CdaList.saveVideos(activity, CdaList.loadVideos(activity).filter { it.url != video.url })
            CdaSync.onChange?.invoke()
        }
        setNegativeButton(R.string.dialog_cancel, null)
        show()
    }

    /** The page says what it's called. */
    private fun addVideo(activity: AppCompatActivity, url: CdaUrl) {
        val context = activity.applicationContext
        fun tell(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()

        CdaList.loadVideos(context).find { it.url == url }?.let {
            tell(context.getString(R.string.cda_video_known, it.title))
            return
        }
        tell(context.getString(R.string.cda_video_loading))
        XtreamLoader(activity).load({ CdaClient.getVideo(url) }) { result ->
            result.onSuccess { video ->
                CdaList.saveVideos(context, CdaList.loadVideos(context).filter { it.url != url } + video)
                CdaSync.onChange?.invoke()
                tell(context.getString(R.string.cda_video_added, video.title))
            }
            result.onFailure { tell(context.getString(R.string.cda_video_error)) }
        }
    }

    /** What is shared from an app can have a title before the link. */
    private fun <T> findLink(text: CharSequence, parse: (String) -> T?): T? =
        text.split(Regex("\\s+")).firstNotNullOfOrNull(parse)

    private fun add(activity: AppCompatActivity) = ask(activity, null, "", null)

    /**
     * @param share null to ask for a link
     * @param error what was wrong the last time
     */
    fun ask(activity: AppCompatActivity, share: CdaShare?, password: String, error: String?) {
        val builder = AlertDialog.Builder(activity)
        val binding = DialogCdaShareBinding.inflate(LayoutInflater.from(builder.context))
        binding.error.isVisible = error != null
        binding.error.text = error
        if (share != null)
            binding.link.setText("https://www.cda.pl${share.path}")
        binding.password.setText(password)
        builder.setTitle(R.string.cda_share_add)
        builder.setView(binding.root)
        fun add(choose: Boolean) {
            val video = findLink(binding.link.text, CdaUrl::parsePage)
            if (video != null)
                addVideo(activity, video)
            else findLink(binding.link.text, CdaShare::parse)?.let {
                CdaSync.add(activity, it, binding.password.text.toString().trim(), choose)
            }
        }
        builder.setPositiveButton(R.string.cda_share_start) { _, _ -> add(choose = false) }
        builder.setNeutralButton(R.string.cda_share_choose) { _, _ -> add(choose = true) }
        builder.setNegativeButton(R.string.dialog_cancel) { dialog, _ -> dialog.cancel() }
        val dialog = builder.create()
        fun validate() {
            val isVideo = findLink(binding.link.text, CdaUrl::parsePage) != null
            val isShare = findLink(binding.link.text, CdaShare::parse) != null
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
