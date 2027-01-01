package `is`.xyz.mpv.cda

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.getSystemService
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import `is`.xyz.filepicker.AbstractFilePickerFragment.naturalCompare
import `is`.xyz.mpv.FocusLinearLayoutManager
import `is`.xyz.mpv.R
import `is`.xyz.mpv.Utils
import `is`.xyz.mpv.databinding.ActivityXtreamFoldersBinding
import `is`.xyz.mpv.databinding.DialogCdaMergeBinding
import `is`.xyz.mpv.databinding.DialogCdaUnlockBinding
import `is`.xyz.mpv.look.DialogMenu
import `is`.xyz.mpv.look.PhoneLook
import `is`.xyz.mpv.xtream.FolderAdapter
import `is`.xyz.mpv.xtream.TitleName
import `is`.xyz.mpv.xtream.XtreamCategory

/**
 * Lets the user check which videos of a [CdaShare] to add. If there are several folders then only these are
 * shown, and some can be made into one series. Nothing changes if it's left in another way.
 */
class CdaChoiceActivity : AppCompatActivity() {
    /**
     * @param folders everything there is
     * @param locked keys of those that need a password, most have no videos here until then
     * @param isSeries see [VideoList.saveShare]
     */
    private class Question(val share: CdaShare, val password: String, var folders: List<CdaFolder>,
        var locked: Set<String>, val isSeries: Boolean?) {
        /** What the user has entered here, by the key of the folder */
        val passwords = mutableMapOf<String, String>()
        /** Names of series by the keys of their folders */
        val series = mutableMapOf<String, String>()
        /** By the key of the folder, only for those in [series] */
        val fixes = mutableMapOf<String, EpisodeFixes>()
        /** What was corrected and has to be shown yet, a key from [series] */
        var changed: String? = null
    }

    /**
     * @param folders what it stands for, several for a series. For a video it's the one that it's in.
     * @param videos what is added with it
     * @param words the name for searching and sorting
     */
    private class Row(val id: String, val name: String, val folders: List<CdaFolder>, val videos: List<CdaUrl>,
        val words: String, val isVideo: Boolean) {
        /** Whether nothing of it can be seen without a password */
        val isLocked get() = videos.isEmpty()
    }

    private enum class Order(@param:StringRes val title: Int) {
        SITE(R.string.cda_choice_order_site), NAMES(R.string.cda_choice_order_names)
    }

    private lateinit var binding: ActivityXtreamFoldersBinding
    private lateinit var adapter: FolderAdapter
    private lateinit var question: Question

    /** Those with videos */
    private var folders = emptyList<CdaFolder>()
    /** Whether the files have to be opened first */
    private val hasFolders by lazy { folders.size + question.folders.count(::isLocked) > 1 }
    /** The files of each folder by its key */
    private var files = emptyMap<String, List<Row>>()
    private val series get() = question.series
    private var order = Order.SITE
    /** The row with the folders whose files are shown, null if it's the list of folders */
    private var opened: Row? = null
    /** Everything on this level */
    private var rows = emptyList<Row>()
    /** Those that match the search, in the right order */
    private var shown = emptyList<Row>()
    private var checked = emptySet<CdaUrl>()
    private var all = emptySet<CdaUrl>()
    /** What was searched for before a folder was opened */
    private var folderSearch = ""

    /** While passwords are tried */
    private var progress: AlertDialog? = null
    private val syncObserver: () -> Unit = ::showProgress

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = closeFolder()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        question = pending ?: run {
            // the app was closed in the meantime
            finish()
            return
        }
        readFolders()
        binding = ActivityXtreamFoldersBinding.inflate(layoutInflater)
        setContentView(binding.root)
        PhoneLook.reduceMargins(binding.root)
        Utils.handleInsetsAsPadding(binding.root)
        onBackPressedDispatcher.addCallback(this, backCallback)

        adapter = FolderAdapter(
            onLongClick = { category -> showMenu(shown.first { it.id == category.id }) },
            getIcon = { category -> when {
                category.id.startsWith(SERIES) -> R.drawable.ic_main_series
                shown.any { it.id == category.id && it.isLocked } -> R.drawable.ic_dialog_key
                else -> 0
            } },
        ) { category ->
            val row = shown.first { it.id == category.id }
            val videos = row.videos
            if (row.isLocked)
                askPassword(row.folders[0])
            else
                setChecked(if (checked.containsAll(videos)) checked - videos.toSet() else checked + videos)
        }
        with (binding) {
            list.layoutManager = FocusLinearLayoutManager(this@CdaChoiceActivity)
            list.setHasFixedSize(true)
            list.adapter = adapter
            list.isVisible = true
            field.isVisible = true
            field.setHint(R.string.user_folder_search)
            sortBtn.isVisible = true
            sortBtn.setOnClickListener { chooseOrder() }
            mergeBtn.isVisible = true
            mergeBtn.setOnClickListener { if (hasFolders && opened == null) merge(null) else fix(opened?.folders ?: folders) }
            doneBtn.isSelected = true
            doneBtn.setOnClickListener { if (opened != null) closeFolder() else save() }
            allBtn.setOnClickListener {
                val videos = shown.flatMapTo(HashSet()) { it.videos }
                setChecked(if (checked.containsAll(videos)) checked - videos else checked + videos)
            }
            field.doAfterTextChanged { showRows() }
            field.setOnEditorActionListener { view, action, _ ->
                if (action != EditorInfo.IME_ACTION_SEARCH)
                    return@setOnEditorActionListener false
                getSystemService<InputMethodManager>()?.hideSoftInputFromWindow(view.windowToken, 0)
                focusRow(0)
                true
            }
            // there is no room for it next to the others on a phone
            if (PhoneLook.isActive(this@CdaChoiceActivity)) {
                buttons.removeView(mergeBtn)
                root.addView(mergeBtn, root.indexOfChild(field), LinearLayout.LayoutParams(mergeBtn.layoutParams).apply {
                    marginStart = Utils.convertDp(this@CdaChoiceActivity, 3f)
                    bottomMargin = Utils.convertDp(this@CdaChoiceActivity, 12f)
                })
            }
        }
        // what was added before
        val old = question.share.site.list.loadAll(this).filter { CdaShare.of(it) == question.share }
        checked = old.flatMapTo(HashSet()) { folder -> folder.videos.map { it.url } }
        // unless this is shown again
        if (series.isEmpty()) {
            old.filter { it.series.isNotEmpty() }.associateTo(series) { it.key to it.series }
            old.filter { it.series.isNotEmpty() }.associateTo(question.fixes) { it.key to it.fixes }
        }
        showLevel()
    }

    override fun onResume() {
        super.onResume()
        if (!isFinishing)
            showFixed()
        if (!isFinishing && question.share.site == VideoSite.CDA)
            CdaSync.onChange = syncObserver
    }

    override fun onPause() {
        // it's given up then, but may not have told yet
        if (CdaSync.onChange === syncObserver)
            CdaSync.onChange = null
        progress?.dismiss()
        progress = null
        super.onPause()
    }

    // Rows

    private fun isLocked(folder: CdaFolder) = folder.videos.isEmpty() && folder.key in question.locked

    private fun readFolders() {
        folders = question.folders.filter { it.videos.isNotEmpty() }
        files = folders.associate { it.key to createFiles(it) }
        all = folders.flatMapTo(HashSet()) { folder -> folder.videos.map { it.url } }
    }

    private fun createFiles(folder: CdaFolder) = folder.videos.map {
        Row("${folder.key}/${it.url.id}", it.title, listOf(folder), listOf(it.url), TitleName.toWords(it.title), true)
    }

    /** Folders of the same series are one row, where the first of them would be. */
    private fun createFolders(): List<Row> =
        question.folders.filter { it.videos.isNotEmpty() || isLocked(it) }.groupBy { folder -> series[folder.key]?.let { SERIES + TitleName.normalize(it) } ?: folder.key }.map { (id, list) ->
            val name = series[list[0].key] ?: list[0].title
            Row(id, name, list, list.flatMap { folder -> folder.videos.map { it.url } }.distinct(), TitleName.toWords(name), false)
        }

    /** Shows the folders, or the files of the one that is [opened]. */
    private fun showLevel(focused: String? = null) {
        val row = opened
        rows = when {
            row != null -> row.folders.flatMap { files.getValue(it.key) }
            hasFolders -> createFolders()
            else -> folders.flatMap { files.getValue(it.key) }
        }
        backCallback.isEnabled = row != null
        with (binding) {
            title.text = row?.name ?: CdaShareDialog.describe(this@CdaChoiceActivity, question.share, question.folders)
            mergeBtn.setText(if (hasFolders && row == null) R.string.cda_merge else R.string.cda_fix)
            doneBtn.setText(if (row != null) R.string.cda_choice_back else R.string.xtream_folders_done)
        }
        showRows()
        val index = shown.indexOfFirst { it.id == focused }.coerceAtLeast(0)
        binding.list.scrollToPosition(index)
        focusRow(index)
    }

    private fun openFolder(row: Row) {
        opened = row
        folderSearch = binding.field.text.toString()
        binding.field.setText("")
        showLevel()
    }

    private fun closeFolder() {
        val id = opened?.id
        opened = null
        binding.field.setText(folderSearch)
        showLevel(id)
    }

    private fun showRows() {
        val text = TitleName.toWords(binding.field.text.toString())
        shown = if (text.isEmpty()) sort(rows) else {
            val found = search(rows, text)
            // files only if they don't come with their folder anyway
            if (rows.none { it.isVideo }) {
                val known = found.flatMapTo(HashSet()) { row -> row.folders.map { it.key } }
                found + search(folders.filter { it.key !in known }.flatMap { files.getValue(it.key) }, text)
            } else {
                found
            }
        }
        adapter.set(shown.map(::describe), findChecked())
        showCount()
        binding.list.scrollToPosition(0)
    }

    /** What the list shows for it */
    private fun describe(row: Row): XtreamCategory {
        val total = row.videos.size
        val count = if (row.isVideo) 0 else row.videos.count { it in checked }
        val isPart = count in 1..<total
        return XtreamCategory(row.id, when {
            row.isLocked -> getString(R.string.cda_choice_locked, row.name, row.folders[0].count.coerceAtLeast(0))
            // without the folder nobody knows what "Episode 1" is from
            row.isVideo -> if (hasFolders && opened?.folders?.size != 1) "${row.name}  ·  ${row.folders[0].title}" else row.name
            row.id.startsWith(SERIES) -> if (isPart)
                getString(R.string.cda_choice_series_part, row.name, row.folders.size, count, total)
            else
                getString(R.string.cda_choice_series, row.name, row.folders.size, total)
            isPart -> getString(R.string.cda_choice_folder_part, row.name, count, total)
            else -> getString(R.string.cda_choice_folder, row.name, total)
        })
    }

    private fun sort(list: List<Row>): List<Row> =
        if (order == Order.SITE) list else list.sortedWith { a, b -> naturalCompare(a.words, b.words) }

    private fun search(list: List<Row>, text: String): List<Row> =
        // sorting keeps the order of those that match equally well
        sort(list).map { it to rate(it, text) }.filter { it.second < NO_MATCH }.sortedBy { it.second }.map { it.first }

    /** How well a row matches what the user is looking for, the best is 0 */
    private fun rate(row: Row, text: String): Int {
        val words = text.split(' ')
        return when {
            row.words.startsWith(text) -> 0
            // a single letter is somewhere in almost every name
            text.length == 1 -> NO_MATCH
            words.all { " $it" in " ${row.words}" } -> 1
            words.all { it in row.words } -> 2
            // the folder, or for a series what its folders are called
            words.all { word -> word in row.words || row.folders.any { " $word" in " " + TitleName.toWords(it.title) } } -> 3
            else -> NO_MATCH
        }
    }

    // Series

    private fun showMenu(row: Row) {
        if (row.isVideo)
            return
        if (row.isLocked) {
            askPassword(row.folders[0])
            return
        }
        val actions = mutableListOf<Pair<Int, () -> Unit>>(R.string.cda_choice_files to { openFolder(row) },
            R.string.cda_fix to { fix(row.folders) })
        if (row.id.startsWith(SERIES)) {
            actions.add(R.string.cda_rename_series to { askSeries(row.folders, row.name) })
            actions.add(R.string.cda_merge_split to {
                row.folders.forEach {
                    series -= it.key
                    question.fixes -= it.key
                }
                showLevel(row.folders[0].key)
            })
        } else {
            actions.add(R.string.cda_merge to { merge(row.folders[0]) })
        }
        // only what was added before is known of it
        row.folders.find { it.key in question.locked }?.let { actions.add(R.string.cda_unlock to { askPassword(it) }) }
        DialogMenu.showActions(this, row.name, 0, actions)
    }

    /** @param all folders of one series */
    private fun fix(all: List<CdaFolder>) {
        // it's still locked
        if (all.isEmpty())
            return
        // only these count, unless the user has just opened it
        val chosen = all.map { folder -> folder.copy(videos = folder.videos.filter { it.url in checked }) }.filter { it.videos.isNotEmpty() }
        val question = question
        // this screen can be another one when it's done
        EpisodeFixActivity.start(this, withFixes(chosen.ifEmpty { all }),
            series[all[0].key] ?: CdaCatalog.findSeriesName(all[0].title)) { name, fixes ->
            all.forEach { question.series[it.key] = name }
            question.fixes += fixes
            question.changed = all[0].key
        }
    }

    /** Shows what has come from [fix]. */
    private fun showFixed() {
        val key = question.changed ?: return
        question.changed = null
        val fixed = folders.filter { series[it.key] == series[key] }
        val videos = fixed.flatMapTo(HashSet()) { folder -> folder.videos.map { it.url } }
        if (videos.none { it in checked })
            checked = checked + videos
        if (opened != null)
            opened = createFolders().find { row -> row.folders.any { it.key == key } }
        showLevel(SERIES + TitleName.normalize(series.getValue(key)))
    }

    private fun withFixes(list: List<CdaFolder>) =
        list.map { it.copy(fixes = question.fixes[it.key] ?: EpisodeFixes.NONE) }

    // Passwords

    /** @param wrong the one that didn't work, null if it's the first try */
    private fun askPassword(folder: CdaFolder, wrong: String? = null) {
        val others = question.locked.size - 1
        val builder = AlertDialog.Builder(this)
        val dialogBinding = DialogCdaUnlockBinding.inflate(LayoutInflater.from(builder.context))
        with (dialogBinding) {
            error.isVisible = wrong != null
            password.setText(wrong)
            password.setSelection(password.length())
            this.others.isVisible = others > 0
            this.others.text = getString(R.string.cda_unlock_others, others)
        }
        builder.setTitle(folder.title)
        builder.setView(dialogBinding.root)
        builder.setPositiveButton(R.string.cda_unlock_start) { _, _ ->
            val isForAll = others > 0 && dialogBinding.others.isChecked
            val text = dialogBinding.password.text.toString().trim()
            CdaSync.unlock(this, question.share, if (isForAll) question.locked else setOf(folder.key), text) {
                onUnlocked(folder, text, it)
            }
        }
        builder.setNegativeButton(R.string.dialog_cancel, null)
        val dialog = builder.create()
        fun validate() {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = dialogBinding.password.text.isNotBlank()
        }
        dialogBinding.password.doAfterTextChanged { validate() }
        dialog.setOnShowListener { validate() }
        dialog.show()
    }

    /** @param asked the folder that the user has chosen, the password was maybe tried for others too */
    private fun onUnlocked(asked: CdaFolder, password: String, result: CdaSyncResult) {
        val locked = result.locked.mapTo(HashSet()) { it.key }
        val new = result.all.filter { it.key !in locked && it.videos.isNotEmpty() }.associateBy { it.key }
        val names = question.folders.filter { it.key !in new }.mapTo(HashSet()) { it.name }
        question.folders = question.folders.map { old ->
            val folder = new[old.key] ?: return@map old
            // another one can be called the same without the password in the name
            folder.copy(name = folder.name.takeIf { names.add(it) } ?: old.name)
        }
        question.locked -= new.keys
        new.keys.associateWithTo(question.passwords) { password }
        readFolders()
        // that's why it was chosen
        new[asked.key]?.let { folder -> checked = checked + folder.videos.map { it.url } }
        showLevel(shown.find { row -> row.folders.any { it.key == asked.key } }?.id)
        when {
            asked.key in new -> {}
            asked.key in locked -> askPassword(asked, password)
            else -> Toast.makeText(this, R.string.cda_share_empty, Toast.LENGTH_LONG).show()
        }
    }

    private fun showProgress() {
        val status = if (isFinishing || CdaSync.isShown) null else CdaSync.status
        if (status == null) {
            progress?.dismiss()
            progress = null
            return
        }
        val dialog = progress ?: AlertDialog.Builder(this)
            .setMessage(status)
            .setNegativeButton(R.string.dialog_cancel) { dialog, _ -> dialog.cancel() }
            .setOnCancelListener { CdaSync.cancel() }
            .create().also {
                it.setCanceledOnTouchOutside(false)
                progress = it
            }
        dialog.setMessage(status)
        dialog.show()
    }

    /** Makes one series of the folders that are checked. @param folder one that is meant even if it isn't */
    private fun merge(folder: CdaFolder?) {
        val chosen = folders.filter { it.key !in series && (it === folder || it.videos.all { video -> video.url in checked }) }
        if (chosen.isEmpty())
            Toast.makeText(this, R.string.cda_merge_hint, Toast.LENGTH_LONG).show()
        else
            askSeries(chosen, null)
    }

    /**
     * Asks what the series should be called.
     * @param old its name until now, null if it's a new one
     */
    private fun askSeries(chosen: List<CdaFolder>, old: String?) {
        fun findName(folder: CdaFolder) = CdaCatalog.findSeriesName(folder.title)
        val (key, sameName) = chosen.groupBy { TitleName.normalize(findName(it)) }.maxBy { it.value.size }
        // checking one season is enough
        val similar = if (old != null) emptyList() else
            folders.filter { it !in chosen && it.key !in series && TitleName.normalize(findName(it)) == key }

        val builder = AlertDialog.Builder(this)
        val dialogBinding = DialogCdaMergeBinding.inflate(LayoutInflater.from(builder.context))
        with (dialogBinding) {
            name.setText(old ?: findName(sameName[0]))
            name.setSelection(name.length())
            this.similar.isVisible = similar.isNotEmpty()
            this.similar.text = getString(R.string.cda_merge_similar, similar.size)
        }
        fun getFolders() = if (dialogBinding.similar.isChecked) chosen + similar else chosen
        fun showSeasons() {
            val name = dialogBinding.name.text.toString().trim()
            dialogBinding.seasons.text = CdaCatalog.listSeasons(withFixes(getFolders()), name).sortedBy { it.second.firstOrNull() }
                .joinToString("\n") { (folder, seasons) -> when (seasons.size) {
                    0 -> folder.title
                    1 -> getString(R.string.cda_merge_season, seasons[0], folder.title)
                    else -> getString(R.string.cda_merge_seasons, seasons.joinToString(", "), folder.title)
                } }
        }
        dialogBinding.similar.setOnCheckedChangeListener { _, _ -> showSeasons() }
        showSeasons()

        builder.setTitle(if (old != null) R.string.cda_rename_series else R.string.cda_merge)
        builder.setView(dialogBinding.root)
        builder.setPositiveButton(R.string.dialog_save) { _, _ ->
            val list = getFolders()
            list.forEach { series -= it.key }
            val text = dialogBinding.name.text.toString().trim()
            // it can be added to one that is there
            val name = series.values.find { TitleName.normalize(it) == TitleName.normalize(text) } ?: text
            list.forEach { series[it.key] = name }
            if (old == null)
                checked = checked + list.flatMap { folder -> folder.videos.map { it.url } }
            showLevel(SERIES + TitleName.normalize(name))
        }
        builder.setNegativeButton(R.string.dialog_cancel, null)
        val dialog = builder.create()
        fun validate() {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = dialogBinding.name.text.isNotBlank()
        }
        dialogBinding.name.doAfterTextChanged { validate() }
        dialog.setOnShowListener { validate() }
        dialog.show()
    }

    private fun chooseOrder() {
        val orders = Order.entries
        with (AlertDialog.Builder(this)) {
            setTitle(R.string.sort)
            setSingleChoiceItems(orders.map { getString(it.title) }.toTypedArray(), orders.indexOf(order)) { dialog, which ->
                order = orders[which]
                showRows()
                dialog.dismiss()
            }
            show()
        }
    }

    private fun focusRow(index: Int) = with (binding.list) {
        post { doOnLayout { findViewHolderForAdapterPosition(index)?.itemView?.requestFocus() } }
    }

    /** IDs of rows */
    private fun findChecked() = shown.filter { !it.isLocked && checked.containsAll(it.videos) }.mapTo(HashSet()) { it.id }

    private fun setChecked(new: Set<CdaUrl>) {
        checked = new
        adapter.updateNames(shown.map(::describe))
        adapter.updateChecked(findChecked())
        showCount()
    }

    private fun showCount() {
        val isMain = hasFolders && opened == null
        binding.summary.text = listOfNotNull(
            getString(R.string.cda_choice_summary, all.count { it in checked }, all.size),
            if (isMain) getString(R.string.cda_choice_folders_hint) else null,
            if (isMain && question.folders.any(::isLocked)) getString(R.string.cda_choice_locked_hint) else null,
        ).joinToString(". ") { it.removeSuffix(".") }
        val rows = shown.filterNot { it.isLocked }
        binding.allBtn.setText(if (rows.isNotEmpty() && rows.all { checked.containsAll(it.videos) })
            R.string.xtream_uncheck_all else R.string.xtream_check_all)
    }

    private fun save() {
        val share = question.share
        // on Vider only the folder of the link says what it's called
        val folders = question.folders.map { folder ->
            folder.copy(videos = folder.videos.filter { it.url in checked }
                // like everywhere else, whatever the order of the site is
                .sortedWith { a, b -> naturalCompare(TitleName.toWords(a.title), TitleName.toWords(b.title)) },
                count = CdaFolder.CHOSEN)
        }.filter { it.videos.isNotEmpty() || (share.site == VideoSite.VIDER && it.key == share.prefix + share.folder) }
        if (folders.all { it.videos.isEmpty() }) {
            Toast.makeText(this, R.string.cda_choice_empty, Toast.LENGTH_LONG).show()
            return
        }
        CdaShareStore.setPassword(this, share, question.password)
        if (question.passwords.isNotEmpty())
            CdaShareStore.setFolderPasswords(this, share, CdaShareStore.getFolderPasswords(this, share) + question.passwords)
        share.site.list.saveShare(this, share, folders, question.isSeries, series, question.fixes)
        Toast.makeText(applicationContext, getString(R.string.cda_choice_saved, CdaShareDialog.countVideos(folders), getString(share.site.title)),
            Toast.LENGTH_LONG).show()
        finish()
    }

    override fun onDestroy() {
        if (isFinishing)
            pending = null
        super.onDestroy()
    }

    companion object {
        private const val NO_MATCH = 4
        /** What the IDs of rows for several folders begin with, keys of folders don't */
        private const val SERIES = "series:"

        /** Too large for an intent */
        private var pending: Question? = null

        fun start(context: Context, share: CdaShare, password: String, result: List<CdaFolder>, locked: Set<String>,
            isSeries: Boolean?) {
            pending = Question(share, password, result, locked, isSeries)
            context.startActivity(Intent(context, CdaChoiceActivity::class.java))
        }

        fun showLocked(activity: AppCompatActivity, names: List<String>) {
            if (activity.isFinishing)
                return
            with (AlertDialog.Builder(activity)) {
                setTitle(R.string.cda_share_skipped)
                setMessage(activity.getString(R.string.cda_share_skipped_message, names.joinToString("\n")))
                setPositiveButton(R.string.dialog_ok, null)
                show()
            }
        }
    }
}
