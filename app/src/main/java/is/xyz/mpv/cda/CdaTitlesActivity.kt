package `is`.xyz.mpv.cda

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import `is`.xyz.mpv.FocusGridLayoutManager
import `is`.xyz.mpv.R
import `is`.xyz.mpv.Utils
import `is`.xyz.mpv.databinding.ActivityXtreamFoldersBinding
import `is`.xyz.mpv.look.PhoneLook
import `is`.xyz.mpv.xtream.FolderAdapter
import `is`.xyz.mpv.xtream.TitleName
import `is`.xyz.mpv.xtream.XtreamCategory
import `is`.xyz.mpv.xtream.XtreamItem
import `is`.xyz.mpv.xtream.XtreamKind
import `is`.xyz.mpv.xtream.XtreamLoader

/** Lets the user check the titles that should be shown. They're saved whichever way it is left. */
class CdaTitlesActivity : AppCompatActivity() {
    private lateinit var binding: ActivityXtreamFoldersBinding
    private lateinit var kind: XtreamKind
    private lateinit var titleAdapter: FolderAdapter

    /** As [CdaCatalog] has them, null until loaded */
    private var items: List<XtreamItem>? = null
    /** IDs of those that are shown */
    private var checked = emptySet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        kind = XtreamKind.valueOf(intent.getStringExtra("kind")!!)
        binding = ActivityXtreamFoldersBinding.inflate(layoutInflater)
        setContentView(binding.root)
        PhoneLook.reduceMargins(binding.root)
        Utils.handleInsetsAsPadding(binding.root)

        titleAdapter = FolderAdapter(::changeName) { title ->
            setChecked(if (title.id in checked) checked - title.id else checked + title.id)
        }
        with (binding) {
            title.setText(if (kind == XtreamKind.MOVIES) R.string.cda_movies else R.string.cda_series)
            list.layoutManager = FocusGridLayoutManager(this@CdaTitlesActivity, TITLES_PER_ROW,
                minWidth = PhoneLook.getItemWidth(this@CdaTitlesActivity, R.dimen.phone_row_width))
            list.setHasFixedSize(true)
            list.adapter = titleAdapter
            doneBtn.isSelected = true
            doneBtn.setOnClickListener { finish() }
            allBtn.setOnClickListener {
                setChecked(if (checked.isEmpty()) items.orEmpty().mapTo(mutableSetOf()) { it.id } else emptySet())
            }
            progress.isVisible = true
            buttons.isVisible = false
        }
        XtreamLoader(this).load({
            CdaCatalog.load(this).getItems(kind).values.flatten().distinctBy { it.id }
                .let { list -> list.zip(rename(list)) }
                .map { (item, renamed) -> item to TitleName.toWords(renamed.name) }
                .sortedBy { it.second }.map { it.first }
        }) { result -> result.onSuccess(::showTitles) }
    }

    private fun showTitles(list: List<XtreamItem>) {
        items = list
        val hidden = CdaHidden.load(this, kind)
        checked = list.filterNot { item -> hidden.any { it.matches(item) } }.mapTo(mutableSetOf()) { it.id }
        titleAdapter.set(createRows(list), checked)
        updateHeader()
        with (binding) {
            progress.isVisible = false
            buttons.isVisible = true
            this.list.isVisible = true
            this.list.doOnLayout {
                this.list.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
            }
        }
    }

    /** The same titles with the names that the user has given them */
    private fun rename(list: List<XtreamItem>) =
        CdaNames.apply(mapOf("" to list), CdaNames.load(this, kind)).getValue("")

    private fun createRows(list: List<XtreamItem>) = rename(list).map {
        XtreamCategory(it.id, if (it.year == 0) it.name else "${it.name} (${it.year})")
    }

    private fun changeName(row: XtreamCategory) {
        val list = items ?: return
        val item = rename(list).find { it.id == row.id } ?: return
        // the order stays, nothing should move while browsing
        CdaNameDialog.show(this, item) { titleAdapter.updateNames(createRows(list)) }
    }

    private fun setChecked(ids: Set<String>) {
        checked = ids
        titleAdapter.updateChecked(ids)
        updateHeader()
    }

    private fun updateHeader() {
        binding.summary.text = getString(R.string.xtream_folders_summary, checked.size, items?.size ?: 0)
        binding.allBtn.setText(if (checked.isEmpty())
            R.string.xtream_check_all else R.string.xtream_uncheck_all)
    }

    override fun onPause() {
        items?.let { CdaHidden.setShown(this, kind, it, checked) }
        super.onPause()
    }

    companion object {
        private const val TITLES_PER_ROW = 3

        fun createIntent(context: Context, kind: XtreamKind): Intent =
            Intent(context, CdaTitlesActivity::class.java).putExtra("kind", kind.name)
    }
}
