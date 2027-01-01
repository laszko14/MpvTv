package `is`.xyz.mpv.xtream

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.getSystemService
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import `is`.xyz.mpv.FocusGridLayoutManager
import `is`.xyz.mpv.R
import `is`.xyz.mpv.Utils
import `is`.xyz.mpv.cda.CdaList
import `is`.xyz.mpv.cda.ViderList
import `is`.xyz.mpv.databinding.ActivityXtreamFoldersBinding
import `is`.xyz.mpv.look.PhoneLook

/** Lets the user check the titles that should be in a [UserFolder]. They're saved whichever way it is left. */
class UserFolderActivity : AppCompatActivity() {
    private class Row(val category: XtreamCategory, val words: String)

    private lateinit var binding: ActivityXtreamFoldersBinding
    private lateinit var titleAdapter: FolderAdapter
    private val loader = XtreamLoader(this)

    private val folderKey by lazy { intent.getStringExtra("folder")!! }
    /** Those that have titles */
    private val places by lazy { TitlePlace.entries.filter(::isAvailable) }
    /** What can be checked right now */
    private lateinit var place: TitlePlace

    /** null until loaded */
    private var library: XtreamLibrary? = null
    private var rows = emptyList<Row>()
    /** How many titles the folder has from other places */
    private var otherCount = 0
    /** IDs of the titles in the folder, the last one added comes last */
    private var checked = emptySet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val folder = findFolder()
        if (folder == null) {
            finish()
            return
        }
        val first = places.find { it.source.name == intent.getStringExtra("source") &&
                it.kind.name == intent.getStringExtra("kind") }
            ?: places.find { !folder.titles[it].isNullOrEmpty() } ?: places.firstOrNull()
        if (first == null) {
            Toast.makeText(this, R.string.user_folder_no_places, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        place = first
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
            allBtn.isVisible = places.size > 1
            allBtn.setOnClickListener { choosePlace() }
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

    private fun findFolder() = UserFolders.find(this, folderKey)

    private fun isAvailable(place: TitlePlace) = when (place.source) {
        TitleSource.ACCOUNT -> XtreamAccountStore.loadField(this, "server").isNotEmpty() &&
                !XtreamAccountStore.loadFolders(this, place.kind).isNullOrEmpty()
        TitleSource.CDA -> CdaList.getSource(this) != null
        TitleSource.VIDER -> ViderList.load(this).isNotEmpty()
    }

    /** Lets the user add titles from elsewhere to the same folder. */
    private fun choosePlace() {
        with (AlertDialog.Builder(this)) {
            setTitle(R.string.user_folder_place_title)
            setSingleChoiceItems(places.map { it.getName(context) }.toTypedArray(), places.indexOf(place)) { dialog, which ->
                dialog.dismiss()
                if (places[which] == place)
                    return@setSingleChoiceItems
                library?.let(::save)
                library = null
                place = places[which]
                binding.field.text.clear()
                load()
            }
            show()
        }
    }

    private fun load() {
        val place = place
        binding.allBtn.text = getString(R.string.user_folder_place, place.getName(this))
        showState(loading = true)
        loader.load({
            val library = XtreamLibrary.load(this, place.source, place.kind)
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
        val folder = findFolder()
        checked = library.findTitles(folder?.titles?.get(place).orEmpty()).filterNotNull().mapTo(mutableSetOf()) { it.id }
        otherCount = folder?.let { it.videos.size + (it.titles - place).values.sumOf { titles -> titles.size } } ?: 0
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
            // another place may work
            buttons.isVisible = !loading
            summary.isVisible = !loading && !error
        }
    }

    private fun updateSummary() {
        binding.summary.text = getString(R.string.user_folder_summary, checked.size + otherCount)
    }

    override fun onPause() {
        library?.let(::save)
        super.onPause()
    }

    private fun save(library: XtreamLibrary) {
        val byId = library.items.associateBy { it.id }
        UserFolders.updateTitles(this, folderKey, place) { titles ->
            // what isn't available right now can come back
            val missing = titles.zip(library.findTitles(titles))
                .filter { it.second == null }.map { it.first }
            missing + checked.mapNotNull { byId[it] }
                .map { UserFolder.Title(it.id, library.getStableKey(it)) }
        }
    }

    companion object {
        private const val TITLES_PER_ROW = 3

        /**
         * @param folder its [UserFolder.key]
         * @param place what to show first, null to choose one that the folder has titles from
         */
        fun createIntent(context: Context, folder: String, place: TitlePlace?): Intent =
            Intent(context, UserFolderActivity::class.java).putExtra("source", place?.source?.name)
                .putExtra("kind", place?.kind?.name).putExtra("folder", folder)
    }
}
