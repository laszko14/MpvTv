package `is`.xyz.mpv.xtream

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

/** Lets the user check the folders that should be shown. They're saved whichever way it is left. */
class XtreamFoldersActivity : AppCompatActivity() {
    private lateinit var binding: ActivityXtreamFoldersBinding
    private lateinit var kind: XtreamKind
    private lateinit var folderAdapter: FolderAdapter
    private val loader = XtreamLoader(this)

    /** null until loaded */
    private var folders: List<XtreamCategory>? = null
    private var checked = emptySet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        kind = XtreamKind.valueOf(intent.getStringExtra("kind")!!)
        binding = ActivityXtreamFoldersBinding.inflate(layoutInflater)
        setContentView(binding.root)
        PhoneLook.reduceMargins(binding.root)
        Utils.handleInsetsAsPadding(binding.root)

        folderAdapter = FolderAdapter { folder ->
            setChecked(if (folder.id in checked) checked - folder.id else checked + folder.id)
        }
        with (binding) {
            title.setText(if (kind == XtreamKind.MOVIES)
                R.string.xtream_folders_movies else R.string.xtream_folders_series)
            list.layoutManager = FocusGridLayoutManager(this@XtreamFoldersActivity, FOLDERS_PER_ROW,
                minWidth = PhoneLook.getItemWidth(this@XtreamFoldersActivity, R.dimen.phone_row_width))
            list.setHasFixedSize(true)
            list.adapter = folderAdapter
            doneBtn.isSelected = true
            doneBtn.setOnClickListener { finish() }
            allBtn.setOnClickListener {
                setChecked(if (checked.isEmpty()) folders.orEmpty().map { it.id }.toSet() else emptySet())
            }
            retryBtn.setOnClickListener { load() }
        }
        load()
    }

    private fun load() {
        showState(loading = true)
        loader.load({
            val account = XtreamAccountStore.load(this)
                ?: throw XtreamException(XtreamException.Reason.LOGIN)
            XtreamClient.getCategories(account, kind)
        }) { result ->
            result.onSuccess(::showFolders).onFailure {
                binding.message.text = XtreamClient.describeError(this, it)
                showState(error = true)
                binding.retryBtn.requestFocus()
            }
        }
    }

    private fun showFolders(list: List<XtreamCategory>) {
        folders = list
        val ids = list.map { it.id }.toSet()
        checked = XtreamAccountStore.loadFolders(this, kind).orEmpty()
            .map { it.id }.filter { it in ids }.toSet()
        folderAdapter.set(list, checked)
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
        folderAdapter.updateChecked(ids)
        updateHeader()
    }

    private fun updateHeader() {
        binding.summary.text = getString(R.string.xtream_folders_summary, checked.size, folders?.size ?: 0)
        binding.allBtn.setText(if (checked.isEmpty())
            R.string.xtream_check_all else R.string.xtream_uncheck_all)
    }

    override fun onPause() {
        folders?.let { list ->
            XtreamAccountStore.saveFolders(this, kind, list.filter { it.id in checked })
        }
        super.onPause()
    }

    companion object {
        private const val FOLDERS_PER_ROW = 3

        fun createIntent(context: Context, kind: XtreamKind): Intent =
            Intent(context, XtreamFoldersActivity::class.java).putExtra("kind", kind.name)
    }
}
