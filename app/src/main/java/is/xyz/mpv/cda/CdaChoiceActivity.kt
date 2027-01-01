package `is`.xyz.mpv.cda

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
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
import `is`.xyz.mpv.look.PhoneLook
import `is`.xyz.mpv.xtream.FolderAdapter
import `is`.xyz.mpv.xtream.TitleName
import `is`.xyz.mpv.xtream.XtreamCategory

/** Lets the user check which videos of a [CdaShare] to add. Nothing changes if it's left in another way. */
class CdaChoiceActivity : AppCompatActivity() {
    /**
     * @param folders everything there is
     * @param locked names of folders that need a password
     * @param isSeries see [VideoList.saveShare]
     */
    private class Question(val share: CdaShare, val password: String, val folders: List<CdaFolder>,
        val locked: List<String>, val isSeries: Boolean?)

    /**
     * @param videos what it stands for, several if it's a folder
     * @param words the name for searching and sorting
     * @param folderWords the same of the folder
     */
    private class Row(val category: XtreamCategory, val isFolder: Boolean, val videos: List<CdaUrl>,
        val words: String, val folderWords: String)

    /** [FOLDERS] keeps the videos of each folder together. */
    private enum class Order(@param:StringRes val title: Int) {
        SITE(R.string.cda_choice_order_site), FOLDERS(R.string.cda_choice_order_folders), NAMES(R.string.cda_choice_order_names)
    }

    private lateinit var binding: ActivityXtreamFoldersBinding
    private lateinit var adapter: FolderAdapter
    private lateinit var question: Question

    private val folders by lazy { question.folders.filter { it.videos.isNotEmpty() } }
    private var rows = emptyList<Row>()
    private var order = Order.SITE
    /** Those that match the search, in the right order */
    private var shown = emptyList<Row>()
    private var checked = emptySet<CdaUrl>()
    private var total = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        question = pending ?: run {
            // the app was closed in the meantime
            finish()
            return
        }
        binding = ActivityXtreamFoldersBinding.inflate(layoutInflater)
        setContentView(binding.root)
        PhoneLook.reduceMargins(binding.root)
        Utils.handleInsetsAsPadding(binding.root)

        adapter = FolderAdapter { category ->
            val videos = rows.first { it.category.id == category.id }.videos
            setChecked(if (checked.containsAll(videos)) checked - videos.toSet() else checked + videos)
        }
        rows = createRows()
        total = rows.flatMapTo(HashSet()) { it.videos }.size
        with (binding) {
            title.text = CdaShareDialog.describe(this@CdaChoiceActivity, question.share, question.folders)
            list.layoutManager = FocusLinearLayoutManager(this@CdaChoiceActivity)
            list.setHasFixedSize(true)
            list.adapter = adapter
            list.isVisible = true
            field.isVisible = true
            field.setHint(R.string.user_folder_search)
            sortBtn.isVisible = true
            sortBtn.setOnClickListener { chooseOrder() }
            doneBtn.isSelected = true
            doneBtn.setOnClickListener { save() }
            allBtn.setOnClickListener {
                val videos = shown.flatMapTo(HashSet()) { it.videos }
                setChecked(if (checked.containsAll(videos)) checked - videos else checked + videos)
            }
            field.doAfterTextChanged { showRows() }
            field.setOnEditorActionListener { view, action, _ ->
                if (action != EditorInfo.IME_ACTION_SEARCH)
                    return@setOnEditorActionListener false
                getSystemService<InputMethodManager>()?.hideSoftInputFromWindow(view.windowToken, 0)
                focusFirstRow()
                true
            }
        }
        // what was added before
        checked = question.share.site.list.loadAll(this).filter { CdaShare.of(it) == question.share }
            .flatMapTo(HashSet()) { folder -> folder.videos.map { it.url } }
        showRows()
        focusFirstRow()
        if (savedInstanceState == null && question.locked.isNotEmpty())
            showLocked(this, question.locked)
    }

    private fun createRows(): List<Row> {
        return folders.flatMapIndexed { i, folder ->
            val name = TitleName.toWords(folder.title)
            val head = if (folders.size == 1) emptyList() else listOf(Row(XtreamCategory("$i",
                getString(R.string.cda_choice_folder, folder.title, folder.videos.size)), true,
                folder.videos.map { it.url }, name, name))
            head + folder.videos.mapIndexed { j, video -> Row(XtreamCategory("$i/$j", video.title), false,
                listOf(video.url), TitleName.toWords(video.title), name) }
        }
    }

    private fun showRows() {
        val text = TitleName.toWords(binding.field.text.toString())
        shown = if (text.isEmpty()) sort(rows) else
            // sorting keeps the order of those that match equally well
            sort(rows).map { it to rate(it, text) }.filter { it.second < NO_MATCH }.sortedBy { it.second }.map { it.first }
        // without the folder above it nobody knows what "Episode 1" is from
        val addFolder = (text.isNotEmpty() || order == Order.NAMES) && rows.any { it.isFolder }
        adapter.set(shown.map { row ->
            if (!addFolder || row.isFolder) row.category else
                row.category.copy(name = "${row.category.name}  ·  ${getFolder(row).title}")
        }, findChecked())
        showCount()
        binding.list.scrollToPosition(0)
    }

    private fun getFolder(row: Row) = folders[row.category.id.substringBefore('/').toInt()]

    private fun sort(list: List<Row>): List<Row> {
        val byName = Comparator<Row> { a, b -> naturalCompare(a.words, b.words) }
        return when (order) {
            Order.SITE -> list
            Order.FOLDERS -> list.groupBy { it.category.id.substringBefore('/') }.values
                .sortedWith { a, b -> naturalCompare(a[0].folderWords, b[0].folderWords) }
                .flatMap { group -> group.sortedWith(compareByDescending<Row> { it.isFolder }.then(byName)) }
            // folders are only in the way there
            Order.NAMES -> list.filter { !it.isFolder }.sortedWith(byName)
        }
    }

    /** How well a row matches what the user is looking for, the best is 0 */
    private fun rate(row: Row, text: String): Int {
        val words = text.split(' ')
        return when {
            row.words.startsWith(text) -> 0
            // a single letter is somewhere in almost every name
            text.length == 1 -> NO_MATCH
            words.all { " $it" in " ${row.words}" } -> 1
            words.all { it in row.words } -> 2
            !row.isFolder && words.all { it in row.words || " $it" in " ${row.folderWords}" } -> 3
            else -> NO_MATCH
        }
    }

    private fun chooseOrder() {
        val orders = Order.entries.filter { it != Order.FOLDERS || rows.any { row -> row.isFolder } }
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

    private fun focusFirstRow() = with (binding.list) {
        post { doOnLayout { findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() } }
    }

    /** IDs of rows */
    private fun findChecked() = rows.filter { checked.containsAll(it.videos) }.mapTo(HashSet()) { it.category.id }

    private fun setChecked(new: Set<CdaUrl>) {
        checked = new
        adapter.updateChecked(findChecked())
        showCount()
    }

    private fun showCount() {
        val count = rows.flatMapTo(HashSet()) { it.videos }.count { it in checked }
        binding.summary.text = getString(R.string.cda_choice_summary, count, total)
        binding.allBtn.setText(if (shown.isNotEmpty() && shown.all { checked.containsAll(it.videos) })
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
        share.site.list.saveShare(this, share, folders, question.isSeries)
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

        /** Too large for an intent */
        private var pending: Question? = null

        fun start(context: Context, share: CdaShare, password: String, result: List<CdaFolder>, locked: List<String>,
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
