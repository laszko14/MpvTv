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

/** Lets the user check the titles that should be shown. They're saved whichever way it is left. */
class HiddenTitlesActivity : AppCompatActivity() {
    /** @param words for the search */
    private class Row(val category: XtreamCategory, val words: String)

    private lateinit var binding: ActivityXtreamFoldersBinding
    private lateinit var titleAdapter: FolderAdapter
    private val loader = XtreamLoader(this)

    private val source by lazy { TitleSource.valueOf(intent.getStringExtra("source")!!) }
    private val kind by lazy { XtreamKind.valueOf(intent.getStringExtra("kind")!!) }

    /** Each as its [XtreamItem.original], null until loaded */
    private var items: List<XtreamItem>? = null
    private var rows = emptyList<Row>()
    /** IDs of those that are shown */
    private var checked = emptySet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityXtreamFoldersBinding.inflate(layoutInflater)
        setContentView(binding.root)
        PhoneLook.reduceMargins(binding.root)
        Utils.handleInsetsAsPadding(binding.root)

        titleAdapter = FolderAdapter(::changeName) { title ->
            setChecked(if (title.id in checked) checked - title.id else checked + title.id)
        }
        val isMovies = kind == XtreamKind.MOVIES
        with (binding) {
            title.setText(when (source) {
                TitleSource.CDA -> if (isMovies) R.string.cda_movies else R.string.cda_series
                TitleSource.ACCOUNT -> if (isMovies) R.string.xtream_movies else R.string.xtream_series
            })
            list.layoutManager = FocusGridLayoutManager(this@HiddenTitlesActivity, TITLES_PER_ROW,
                minWidth = PhoneLook.getItemWidth(this@HiddenTitlesActivity, R.dimen.phone_row_width))
            list.setHasFixedSize(true)
            list.adapter = titleAdapter
            // providers have thousands of titles, nobody wants to hide them all by mistake
            allBtn.isVisible = source == TitleSource.CDA
            doneBtn.isSelected = true
            doneBtn.setOnClickListener { finish() }
            allBtn.setOnClickListener {
                setChecked(if (checked.isEmpty()) items.orEmpty().mapTo(mutableSetOf()) { it.id } else emptySet())
            }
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

    private fun load() {
        showState(loading = true)
        loader.load({
            val all = XtreamLibrary.loadAllItems(this, source, kind)
            val hidden = HiddenTitles.Matcher(source, HiddenTitles.load(this, source, kind))
            val shown = all.filter { it !in hidden }.mapTo(mutableSetOf()) { it.id }
            // those that are hidden come first, they're hard to find otherwise
            Triple(all, createRows(all).sortedWith(compareBy({ it.category.id in shown }, { it.words })), shown)
        }) { result ->
            result.onSuccess { (all, rows, shown) ->
                items = all
                this.rows = rows
                setChecked(shown)
                showRows()
                showState()
                focusFirstRow()
            }.onFailure {
                binding.message.text = XtreamClient.describeError(this, it)
                showState(error = true)
                binding.retryBtn.requestFocus()
            }
        }
    }

    private fun showState(loading: Boolean = false, error: Boolean = false) {
        val isLoaded = !loading && !error
        with (binding) {
            progress.isVisible = loading
            message.isVisible = error
            retryBtn.isVisible = error
            list.isVisible = isLoaded
            field.isVisible = isLoaded
            buttons.isVisible = isLoaded
            summary.isVisible = isLoaded
        }
    }

    /** The same titles with the names that the user has given them */
    private fun rename(list: List<XtreamItem>) =
        TitleNames.apply(mapOf("" to list), TitleNames.load(this, source, kind)).getValue("")

    private fun createRows(list: List<XtreamItem>) = rename(list).map {
        val name = if (it.year == 0) it.name else "${it.name} (${it.year})"
        Row(XtreamCategory(it.id, name), TitleName.toWords(name))
    }

    /** Those with words that begin like the ones in the search field */
    private fun findRows(): List<XtreamCategory> {
        val words = TitleName.toWords(binding.field.text.toString()).split(' ').filter { it.isNotEmpty() }
        return rows.filter { row -> words.all { " $it" in " ${row.words}" } }.map { it.category }
    }

    private fun showRows() {
        titleAdapter.set(findRows(), checked)
        binding.list.scrollToPosition(0)
    }

    private fun focusFirstRow() = with (binding.list) {
        post { doOnLayout { findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() } }
    }

    private fun changeName(row: XtreamCategory) {
        val list = items ?: return
        val item = rename(list).find { it.id == row.id } ?: return
        TitleNameDialog.show(this, item) {
            // the order stays, nothing should move while browsing
            val new = createRows(list).associateBy { it.category.id }
            rows = rows.map { new.getValue(it.category.id) }
            val shown = titleAdapter.folders.map { new.getValue(it.id).category }
            titleAdapter.updateNames(shown)
        }
    }

    private fun setChecked(ids: Set<String>) {
        checked = ids
        titleAdapter.updateChecked(ids)
        binding.summary.text = getString(R.string.xtream_folders_summary, checked.size, items?.size ?: 0)
        binding.allBtn.setText(if (checked.isEmpty()) R.string.xtream_check_all else R.string.xtream_uncheck_all)
    }

    override fun onPause() {
        items?.let { HiddenTitles.setShown(this, source, kind, it, checked) }
        super.onPause()
    }

    companion object {
        private const val TITLES_PER_ROW = 3

        fun createIntent(context: Context, source: TitleSource, kind: XtreamKind): Intent =
            Intent(context, HiddenTitlesActivity::class.java).putExtra("source", source.name)
                .putExtra("kind", kind.name)
    }
}
