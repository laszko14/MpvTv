package `is`.xyz.mpv.tv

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
import `is`.xyz.mpv.xtream.XtreamAccountStore
import `is`.xyz.mpv.xtream.XtreamCategory
import `is`.xyz.mpv.xtream.XtreamClient
import `is`.xyz.mpv.xtream.XtreamException
import `is`.xyz.mpv.xtream.XtreamLoader

/** Lets the user check the groups of channels that should be shown. They're saved whichever way it is left. */
class TvGroupsActivity : AppCompatActivity() {
    private lateinit var binding: ActivityXtreamFoldersBinding
    private lateinit var list: TvList
    private lateinit var adapter: FolderAdapter
    private val loader = XtreamLoader(this)

    /** null until loaded */
    private var groups: List<XtreamCategory>? = null
    private var checked = emptySet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra("list")
        list = TvListStore.load(this).find { it.id == id } ?: return finish()
        binding = ActivityXtreamFoldersBinding.inflate(layoutInflater)
        setContentView(binding.root)
        PhoneLook.reduceMargins(binding.root)
        Utils.handleInsetsAsPadding(binding.root)

        adapter = FolderAdapter { group ->
            setChecked(if (group.id in checked) checked - group.id else checked + group.id)
        }
        with (binding) {
            title.setText(R.string.tv_groups_title)
            list.layoutManager = FocusGridLayoutManager(this@TvGroupsActivity, GROUPS_PER_ROW,
                minWidth = PhoneLook.getItemWidth(this@TvGroupsActivity, R.dimen.phone_row_width))
            list.setHasFixedSize(true)
            list.adapter = adapter
            doneBtn.isSelected = true
            doneBtn.setOnClickListener { finish() }
            allBtn.setOnClickListener {
                setChecked(if (checked.isEmpty()) groups.orEmpty().map { it.id }.toSet() else emptySet())
            }
            retryBtn.setOnClickListener { load() }
        }
        load()
    }

    private fun load() {
        showState(loading = true)
        loader.load({
            if (list.type == TvListType.XTREAM) {
                val account = XtreamAccountStore.load(this)
                    ?: throw XtreamException(XtreamException.Reason.LOGIN)
                XtreamClient.getLiveCategories(account)
            } else {
                val entry = TvChannels.getSaved(this, list) ?: TvChannels.load(this, list)
                entry.playlist.groups.map {
                    XtreamCategory(it.id, it.name.ifEmpty { getString(R.string.tv_no_group) })
                }
            }
        }) { result ->
            result.onSuccess(::showGroups).onFailure {
                binding.message.text = TvChannels.describeError(this, list, it)
                showState(error = true)
                binding.retryBtn.requestFocus()
            }
        }
    }

    private fun showGroups(all: List<XtreamCategory>) {
        groups = all
        checked = if (list.type == TvListType.XTREAM) {
            val ids = all.map { it.id }.toSet()
            TvListStore.loadChosenGroups(this, list).orEmpty().map { it.id }.filter { it in ids }.toSet()
        } else {
            all.map { it.id }.toSet() - TvListStore.loadHiddenGroups(this, list)
        }
        adapter.set(all, checked)
        updateHeader()
        showState()
        binding.list.doOnLayout {
            binding.list.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
        }
    }

    private fun showState(loading: Boolean = false, error: Boolean = false) {
        with (binding) {
            progress.isVisible = loading
            message.isVisible = error
            retryBtn.isVisible = error
            list.isVisible = !loading && !error
            buttons.isVisible = !loading && !error
            summary.isVisible = !loading && !error
        }
    }

    private fun setChecked(ids: Set<String>) {
        checked = ids
        adapter.updateChecked(ids)
        updateHeader()
    }

    private fun updateHeader() {
        binding.summary.text = getString(R.string.xtream_folders_summary, checked.size, groups?.size ?: 0)
        binding.allBtn.setText(if (checked.isEmpty()) R.string.xtream_check_all else R.string.xtream_uncheck_all)
    }

    override fun onPause() {
        groups?.let { all ->
            if (list.type == TvListType.XTREAM)
                TvListStore.saveChosenGroups(this, list, all.filter { it.id in checked })
            else
                TvListStore.saveHiddenGroups(this, list, all.map { it.id } - checked)
        }
        super.onPause()
    }

    companion object {
        private const val GROUPS_PER_ROW = 3

        fun createIntent(context: Context, list: TvList): Intent =
            Intent(context, TvGroupsActivity::class.java).putExtra("list", list.id)
    }
}
