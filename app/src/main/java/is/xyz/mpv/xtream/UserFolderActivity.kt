package `is`.xyz.mpv.xtream

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.getSystemService
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import `is`.xyz.mpv.FocusGridLayoutManager
import `is`.xyz.mpv.R
import `is`.xyz.mpv.Utils
import `is`.xyz.mpv.databinding.ActivityXtreamFoldersBinding
import `is`.xyz.mpv.look.PhoneLook

/** Lets the user check the titles that should be in a [UserFolder]. They're saved whichever way it is left. */
class UserFolderActivity : AppCompatActivity() {
    private class Row(val category: XtreamCategory, val words: String)

    private lateinit var binding: ActivityXtreamFoldersBinding
    private lateinit var titleAdapter: FolderAdapter
    private val loader = XtreamLoader(this)

    private val source by lazy { TitleSource.valueOf(intent.getStringExtra("source")!!) }
    private val kind by lazy { XtreamKind.valueOf(intent.getStringExtra("kind")!!) }
    private val folderId by lazy { intent.getStringExtra("folder")!! }

    /** null until loaded */
    private var library: XtreamLibrary? = null
    private var rows = emptyList<Row>()
    /** IDs of the titles in the folder, the last one added comes last */
    private var checked = emptySet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val folder = findFolder()
        if (folder == null) {
            finish()
            return
        }
        binding = ActivityXtreamFoldersBinding.inflate(layoutInflater)
        setContentView(binding.root)
        PhoneLook.reduceMargins(binding.root)
        Utils.handleInsetsAsPadding(binding.root)

        titleAdapter = FolderAdapter { title ->
            checked = if (title.id in checked) checked - title.id else checked + title.id
            titleAdapter.updateChecked(checked)
            updateSummary()
        }
        with (binding) {
            title.text = folder.name
            list.layoutManager = FocusGridLayoutManager(this@UserFolderActivity, TITLES_PER_ROW,
                minWidth = PhoneLook.getItemWidth(this@UserFolderActivity, R.dimen.phone_row_width))
            list.setHasFixedSize(true)
            list.adapter = titleAdapter
            allBtn.isVisible = false
            doneBtn.isSelected = true
            doneBtn.setOnClickListener { finish() }
            retryBtn.setOnClickListener { load() }
            field.doAfterTextChanged { showRows() }
            field.setOnEditorActionListener { view, action, _ ->
                if (action != EditorInfo.IME_ACTION_SEARCH)
                    return@setOnEditorActionListener false
                getSystemService<InputMethodManager>()?.hideSoftInputFromWindow(view.windowToken, 0)
                focusFirstRow()
                true
            }
        }
        load()
    }

    private fun findFolder() = UserFolders.load(this, source, kind).find { it.id == folderId }

    private fun load() {
        showState(loading = true)
        loader.load({
            val library = XtreamLibrary.load(this, source, kind)
            library to library.items.map {
                val name = if (it.year == 0) it.name else "${it.name} (${it.year})"
                Row(XtreamCategory(it.id, name), TitleName.toWords(name))
            }.sortedBy { it.words }
        }) { result ->
            result.onSuccess { (library, rows) -> showTitles(library, rows) }.onFailure {
                binding.message.text = XtreamClient.describeError(this, it)
                showState(error = true)
                binding.retryBtn.requestFocus()
            }
        }
    }

    private fun showTitles(library: XtreamLibrary, all: List<Row>) {
        this.library = library
        checked = library.findTitles(findFolder()?.titles.orEmpty()).filterNotNull().mapTo(mutableSetOf()) { it.id }
        // what is in the folder already comes first
        rows = all.sortedByDescending { it.category.id in checked }
        showRows()
        updateSummary()
        showState()
        focusFirstRow()
    }

    /** Shows those with words that begin like the ones in the search field. */
    private fun showRows() {
        val words = TitleName.toWords(binding.field.text.toString()).split(' ').filter { it.isNotEmpty() }
        val shown = rows.filter { row -> words.all { " $it" in " ${row.words}" } }
        titleAdapter.set(shown.map { it.category }, checked)
        binding.list.scrollToPosition(0)
    }

    private fun focusFirstRow() = with (binding.list) {
        post { doOnLayout { findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() } }
    }

    private fun showState(loading: Boolean = false, error: Boolean = false) {
        with (binding) {
            progress.isVisible = loading
            message.isVisible = error
            retryBtn.isVisible = error
            list.isVisible = !loading && !error
            field.isVisible = !loading && !error
            buttons.isVisible = !loading && !error
            summary.isVisible = !loading && !error
        }
    }

    private fun updateSummary() {
        binding.summary.text = getString(R.string.user_folder_summary, checked.size)
    }

    override fun onPause() {
        library?.let(::save)
        super.onPause()
    }

    private fun save(library: XtreamLibrary) {
        val byId = library.items.associateBy { it.id }
        UserFolders.update(this, source, kind, folderId) { folder ->
            // what isn't available right now can come back
            val missing = folder.titles.zip(library.findTitles(folder.titles))
                .filter { it.second == null }.map { it.first }
            folder.copy(titles = missing + checked.mapNotNull { byId[it] }
                .map { UserFolder.Title(it.id, library.getStableKey(it)) })
        }
    }

    companion object {
        private const val TITLES_PER_ROW = 3

        fun createIntent(context: Context, source: TitleSource, kind: XtreamKind, folder: String): Intent =
            Intent(context, UserFolderActivity::class.java).putExtra("source", source.name)
                .putExtra("kind", kind.name).putExtra("folder", folder)
    }
}
