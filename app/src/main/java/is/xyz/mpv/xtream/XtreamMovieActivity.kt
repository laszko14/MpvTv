package `is`.xyz.mpv.xtream

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import `is`.xyz.mpv.R
import `is`.xyz.mpv.Utils
import `is`.xyz.mpv.WatchProgress
import `is`.xyz.mpv.cda.CdaCatalog
import `is`.xyz.mpv.databinding.ActivityXtreamMovieBinding
import `is`.xyz.mpv.look.AppLook
import `is`.xyz.mpv.look.PhoneLook
import `is`.xyz.mpv.look.PhonePage
import java.io.IOException

/** Description of a movie, from where it can be played. */
class XtreamMovieActivity : AppCompatActivity() {
    private lateinit var binding: ActivityXtreamMovieBinding
    private lateinit var item: XtreamItem
    private val loader = XtreamLoader(this)
    /** null unless this is a phone */
    private var phonePage: PhonePage? = null
    private var showLoaded: () -> Unit = {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        item = IntentCompat.getSerializableExtra(intent, "item", XtreamItem::class.java)!!
        val url = XtreamPlayer.getUrl(item)
        if (url == null) {
            finish()
            return
        }
        if (PhoneLook.isActive(this))
            phonePage = PhonePage(this, item, XtreamLoader(this))
        createViews(url)
        loader.load({ load() }) { result ->
            result.onSuccess { (details, provided) ->
                showLoaded = { show(details, provided) }
                showLoaded()
            }
        }
    }

    private fun createViews(url: String) {
        binding = ActivityXtreamMovieBinding.bind(layoutInflater.inflate(AppLook.pick(this,
            R.layout.activity_xtream_movie, R.layout.activity_xtream_movie, R.layout.activity_xtream_movie_phone), null))
        setContentView(binding.root)
        phonePage?.attach(binding.root)
        // the picture also reaches below the system bars
        Utils.handleInsetsAsPadding(binding.root.findViewById(R.id.phoneContent) ?: binding.root)

        with (binding) {
            title.text = item.name
            playBtn.setOnClickListener { XtreamPlayer.play(this@XtreamMovieActivity, url, item.name) }
            restartBtn.setOnClickListener {
                // starts from the beginning after this
                WatchProgress.setDone(this@XtreamMovieActivity, url,
                    WatchProgress.get(this@XtreamMovieActivity, url)?.done == true)
                XtreamPlayer.play(this@XtreamMovieActivity, url, item.name)
            }
            playBtn.doOnLayout { it.requestFocus() }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (phonePage == null)
            return
        createViews(XtreamPlayer.getUrl(item) ?: return)
        showLoaded()
        showPosition()
    }

    override fun onResume() {
        super.onResume()
        showPosition()
    }

    private fun showPosition() {
        val url = XtreamPlayer.getUrl(item) ?: return
        val position = WatchProgress.get(this, url)?.position ?: 0
        with (binding) {
            playBtn.text = if (position > 0)
                getString(R.string.movie_resume, Utils.prettyTime((position / 1000).toInt()))
            else
                getString(R.string.movie_play)
            if (position == 0L && restartBtn.hasFocus())
                playBtn.requestFocus()
            restartBtn.isVisible = position > 0
        }
    }

    /** What the provider knows is only requested if there is no other description. */
    private fun load(): Pair<TitleDetails?, XtreamMovieInfo?> {
        val details = TitleIndexer.getDetails(this, item)
        if (details != null && details.plot.isNotEmpty())
            return details to null
        item.source.site?.let {
            return details to XtreamMovieInfo("", "", "", "", CdaCatalog.load(this, it).getDuration(item), 0)
        }
        val provided = try {
            XtreamAccountStore.load(this)?.let { XtreamClient.getMovieInfo(it, item.id) }
        } catch (_: IOException) {
            // the movie can be played without a description
            null
        }
        return details to provided
    }

    private fun show(details: TitleDetails?, provided: XtreamMovieInfo?) {
        val info = TitleStore.get(this)[item]
        val duration = details?.minutes?.takeIf { it > 0 }?.let { it * 60_000L } ?: provided?.duration ?: 0
        val people = mutableListOf<String>()
        details?.originalName?.let {
            if (it.isNotEmpty() && TitleName.normalize(it) != TitleName.normalize(item.name))
                people.add(getString(R.string.title_original, it))
        }
        val director = details?.director.orEmpty().ifEmpty { provided?.director.orEmpty() }
        if (director.isNotEmpty())
            people.add(getString(R.string.title_director, director))
        val cast = details?.cast.orEmpty().ifEmpty { provided?.cast.orEmpty() }
        if (cast.isNotEmpty())
            people.add(getString(R.string.title_cast, cast))
        with (binding) {
            CoverAdapter.loadCover(cover, item, info?.poster.orEmpty())
            plot.text = details?.plot.orEmpty().ifEmpty { provided?.plot.orEmpty() }
            this.people.text = people.joinToString("\n")
            val known = if (item.genres.isEmpty()) item.copy(genres = provided?.genres.orEmpty()) else item
            showFacts(facts, rating, known, info, duration)
        }
    }

    companion object {
        private const val MAX_GENRES = 3

        /** Fills in the line with the year, duration, genres and rating. */
        fun showFacts(facts: TextView, rating: TextView, item: XtreamItem, info: TitleInfo?, duration: Long) {
            val context = facts.context
            val parts = mutableListOf<String>()
            val year = if (item.year != 0) item.year else info?.year ?: 0
            if (year != 0)
                parts.add(year.toString())
            if (duration > 0)
                parts.add(WatchProgress.formatDuration(context, duration))
            val genres = XtreamLibrary.getGenres(item, info) - Genre.OTHER
            if (genres.isNotEmpty())
                parts.add(genres.take(MAX_GENRES).joinToString(", ") { context.getString(it.label) })
            facts.text = parts.joinToString("   ")
            facts.isVisible = parts.isNotEmpty()
            rating.isVisible = info != null && info.rating > 0
            rating.text = context.getString(R.string.title_rating, CoverAdapter.formatRating(info?.rating ?: 0f))
        }

        fun createIntent(context: Context, item: XtreamItem): Intent =
            Intent(context, XtreamMovieActivity::class.java).putExtra("item", item)
    }
}
