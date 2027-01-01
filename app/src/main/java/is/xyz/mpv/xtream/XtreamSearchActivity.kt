package `is`.xyz.mpv.xtream

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.getSystemService
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import `is`.xyz.mpv.R
import `is`.xyz.mpv.Utils
import `is`.xyz.mpv.cda.ShownLists
import `is`.xyz.mpv.cda.VideoListObserver
import `is`.xyz.mpv.databinding.ActivityXtreamSearchBinding
import `is`.xyz.mpv.look.PhoneLook
import java.io.IOException

/** Searches the movies and series of all chosen folders, or those from CDA. */
class XtreamSearchActivity : AppCompatActivity() {
    private lateinit var binding: ActivityXtreamSearchBinding
    private lateinit var shelfAdapter: ShelfAdapter
    private val loader = XtreamLoader(this)
    private val handler = Handler(Looper.getMainLooper())
    private val searchRunnable = Runnable { search() }

    private val source by lazy { TitleSource.valueOf(intent.getStringExtra("source")!!) }

    /** null until loaded */
    private var libraries: Map<XtreamKind, XtreamLibrary>? = null
    private var error: String? = null
    private val listObserver by lazy { VideoListObserver(applicationContext, null, ::loadLibraries) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityXtreamSearchBinding.inflate(layoutInflater)
        setContentView(binding.root)
        PhoneLook.reduceMargins(binding.root)
        Utils.handleInsetsAsPadding(binding.root)

        shelfAdapter = ShelfAdapter({ startActivity(XtreamPlayer.createPageIntent(this, it)) },
            ::showItemMenu, XtreamPlayer::getUrl)
        with (binding) {
            shelfList.layoutManager = ShelfLayoutManager(this@XtreamSearchActivity)
            shelfList.adapter = shelfAdapter
            field.doAfterTextChanged {
                handler.removeCallbacks(searchRunnable)
                handler.postDelayed(searchRunnable, SEARCH_DELAY)
            }
            field.setOnEditorActionListener { view, action, _ ->
                if (action != EditorInfo.IME_ACTION_SEARCH)
                    return@setOnEditorActionListener false
                getSystemService<InputMethodManager>()?.hideSoftInputFromWindow(view.windowToken, 0)
                handler.removeCallbacks(searchRunnable)
                search()
                shelfList.post { shelfList.requestFocus() }
                true
            }
            source.site?.let { ShownLists.getName(this@XtreamSearchActivity, it) }?.let {
                field.hint = getString(R.string.shown_list_search, it)
            }
            field.requestFocus()
            progress.isVisible = true
        }
        loadLibraries()
    }

    private fun loadLibraries() = loader.load({ load() }) { result ->
        result.onSuccess { (found, failure) ->
            libraries = found
            error = failure?.let { XtreamClient.describeError(this, it) }
            binding.progress.isVisible = false
            search()
        }
    }

    private fun showItemMenu(item: XtreamItem) = XtreamPlayer.showMenu(this, item, libraries?.get(item.kind)) {
        shelfAdapter.updateState()
        // the title may have been hidden or renamed
        if (libraries.orEmpty().any { (kind, library) -> library.changes != TitleChanges.load(this, source, kind) })
            loadLibraries()
    }

    override fun onResume() {
        super.onResume()
        shelfAdapter.updateState()
        listObserver.start()
    }

    override fun onPause() {
        listObserver.stop()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(searchRunnable)
        super.onDestroy()
    }

    private fun load(): Pair<Map<XtreamKind, XtreamLibrary>, IOException?> {
        var failure: IOException? = null
        val found = mutableMapOf<XtreamKind, XtreamLibrary>()
        for (kind in XtreamKind.entries) {
            try {
                found[kind] = XtreamLibrary.load(this, source, kind, list = source.site?.let { ShownLists.get(this, it) })
            } catch (e: IOException) {
                failure = e
            }
        }
        found.values.forEach { TitleIndexer.start(this, it.items) }
        return found to failure
    }

    private fun search() {
        val libraries = libraries ?: return
        val text = binding.field.text.toString()
        val shelves = libraries.mapNotNull { (kind, library) ->
            val items = library.search(text, MAX_RESULTS)
            if (items.isEmpty()) null else Shelf(kind, getString(
                if (kind == XtreamKind.MOVIES) R.string.xtream_movies else R.string.xtream_series), items)
        }
        shelfAdapter.update(shelves)
        val message = error ?: if (shelves.isEmpty() && text.isNotBlank())
            getString(R.string.search_nothing) else null
        binding.message.isVisible = message != null
        binding.message.text = message
    }

    companion object {
        private const val SEARCH_DELAY = 300L
        private const val MAX_RESULTS = 60

        fun createIntent(context: Context, source: TitleSource): Intent =
            Intent(context, XtreamSearchActivity::class.java).putExtra("source", source.name)
    }
}
