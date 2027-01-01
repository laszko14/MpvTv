package `is`.xyz.mpv.xtream

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import `is`.xyz.mpv.FocusLinearLayoutManager
import `is`.xyz.mpv.R
import `is`.xyz.mpv.Utils
import `is`.xyz.mpv.WatchProgress
import `is`.xyz.mpv.cda.CdaCatalog
import `is`.xyz.mpv.databinding.ActivityXtreamSeriesBinding
import `is`.xyz.mpv.look.AppLook
import `is`.xyz.mpv.look.PhoneLook
import `is`.xyz.mpv.look.PhonePage

/** Seasons and episodes of a series. */
class XtreamSeriesActivity : AppCompatActivity() {
    private lateinit var binding: ActivityXtreamSeriesBinding
    private lateinit var seasonAdapter: ChipAdapter
    private lateinit var episodeAdapter: EpisodeAdapter
    private val loader = XtreamLoader(this)
    private val detailsLoader = XtreamLoader(this)
    private val namesLoader = XtreamLoader(this)
    /** null unless this is a phone */
    private var phonePage: PhonePage? = null

    private lateinit var item: XtreamItem
    private val name get() = item.name
    private var details: TitleDetails? = null
    private var plotFromTmdb = ""
    /** The episodes as they're called by the provider */
    private var ownSeasons = emptyList<XtreamSeason>()
    private var episodeNames: EpisodeNames? = null
    private var seasons = emptyList<XtreamSeason>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        item = IntentCompat.getSerializableExtra(intent, "item", XtreamItem::class.java)!!
        seasonAdapter = ChipAdapter({ showSeasonMenu(it) }) { showSeason(it) }
        episodeAdapter = EpisodeAdapter(
            ::play,
            { XtreamPlayer.showMenu(this, it.url, it.title, ::updateProgress) },
        )
        if (PhoneLook.isActive(this))
            phonePage = PhonePage(this, item, XtreamLoader(this))
        createViews()
        detailsLoader.load({ TitleIndexer.getDetails(this, item) }) { result ->
            result.onSuccess(::showDetails)
            loadEpisodeNames()
        }
        load()
    }

    private fun createViews() {
        binding = ActivityXtreamSeriesBinding.bind(layoutInflater.inflate(AppLook.pick(this,
            R.layout.activity_xtream_series, R.layout.activity_xtream_series, R.layout.activity_xtream_series_phone), null))
        setContentView(binding.root)
        phonePage?.attach(binding.root)
        // the picture also reaches below the system bars
        Utils.handleInsetsAsPadding(binding.root.findViewById(R.id.phoneContent) ?: binding.root)
        with (binding) {
            title.text = name
            seasonList.layoutManager = FocusLinearLayoutManager(this@XtreamSeriesActivity,
                LinearLayoutManager.HORIZONTAL)
            seasonList.adapter = seasonAdapter
            episodeList.layoutManager = FocusLinearLayoutManager(this@XtreamSeriesActivity)
            episodeList.adapter = episodeAdapter
            retryBtn.setOnClickListener { load() }
            root.findViewById<View>(R.id.phoneContinueBtn)?.setOnClickListener {
                if (seasons.isNotEmpty())
                    play(findNextEpisode())
            }
        }
        showDetails(null)
    }

    /** On a phone there is another layout for each direction. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (phonePage == null)
            return
        val old = binding
        val position = (old.episodeList.layoutManager as LinearLayoutManager).findFirstVisibleItemPosition()
        // they can only be used by one list
        old.episodeList.adapter = null
        old.seasonList.adapter = null
        createViews()
        with (binding) {
            plot.text = old.plot.text
            message.text = old.message.text
            showState(old.progress.isVisible, old.message.isVisible, old.retryBtn.isVisible)
            episodeList.scrollToPosition(position.coerceAtLeast(0))
            seasonList.scrollToPosition(seasonAdapter.selected.coerceAtLeast(0))
        }
        updateProgress()
    }

    private fun play(episode: XtreamEpisode) {
        XtreamAccountStore.addRecentSeries(this, item.source, item.id)
        if (item.source == TitleSource.ACCOUNT) {
            val season = seasons.first { episode in it.episodes }.number
            XtreamAccountStore.addEpisode(this, episode.url,
                XtreamAccountStore.SeriesEpisode(item.id, season, episode.number))
        }
        XtreamPlayer.play(this, episode.url, playerTitle(episode))
    }

    override fun onResume() {
        super.onResume()
        updateProgress()
    }

    /** Shows what was watched. */
    private fun updateProgress() {
        episodeAdapter.updateProgress()
        seasonAdapter.setDone(seasons.indices.filterTo(mutableSetOf()) { i ->
            WatchProgress.isAllDone(this, seasons[i].episodes.map { it.url })
        })
        updateContinue()
    }

    /** On a phone there is a button for the episode to go on with. */
    private fun updateContinue() {
        val button = binding.root.findViewById<TextView>(R.id.phoneContinueBtn) ?: return
        button.isVisible = seasons.isNotEmpty()
        if (seasons.isEmpty())
            return
        val episode = findNextEpisode()
        button.text = if (seasons.size == 1)
            getString(R.string.phone_continue_episode, episode.number)
        else
            getString(R.string.phone_continue_season, seasonName(seasons.first { episode in it.episodes }), episode.number)
    }

    /** @param new null if nothing new is known */
    private fun showDetails(new: TitleDetails?) {
        details = new ?: details
        val details = details
        val info = TitleStore.get(this)[item]
        plotFromTmdb = details?.plot.orEmpty()
        with (binding) {
            CoverAdapter.loadCover(cover, item, info?.poster.orEmpty())
            if (plotFromTmdb.isNotEmpty())
                plot.text = plotFromTmdb
            XtreamMovieActivity.showFacts(facts, rating, item, info, 0)
            meta.isVisible = facts.isVisible || rating.isVisible
        }
    }

    /** To be called when it's known which series this is. */
    private fun loadEpisodeNames() {
        namesLoader.load({ TitleIndexer.getSavedEpisodeNames(this, item) }) { saved ->
            saved.onSuccess(::showEpisodeNames)
            namesLoader.load({ TitleIndexer.getNewEpisodeNames(this, item) }) { new ->
                new.onSuccess(::showEpisodeNames)
            }
        }
    }

    private fun showEpisodeNames(names: EpisodeNames?) {
        if (names == null || names.isEmpty)
            return
        episodeNames = names
        if (ownSeasons.isEmpty())
            return
        seasons = names.apply(name, ownSeasons)
        // only the names are different
        episodeAdapter.updateNames(seasons[seasonAdapter.selected.coerceAtLeast(0)].episodes)
    }

    private fun load() {
        showState(loading = true)
        loader.load({
            item.source.site?.let { return@load CdaCatalog.load(this, it).getSeries(this, item) }
            val account = XtreamAccountStore.load(this)
                ?: throw XtreamException(XtreamException.Reason.LOGIN)
            XtreamClient.getSeries(account, item.id)
        }) { result ->
            result.onSuccess(::showSeries).onFailure {
                binding.message.text = XtreamClient.describeError(this, it)
                showState(message = true, retry = true)
                binding.retryBtn.requestFocus()
            }
        }
    }

    private fun showState(loading: Boolean = false, message: Boolean = false, retry: Boolean = false) {
        binding.progress.isVisible = loading
        binding.message.isVisible = message
        binding.retryBtn.isVisible = retry
        binding.seasonList.isVisible = !loading && !message
        binding.episodeList.isVisible = !loading && !message
    }

    private fun showSeries(series: XtreamSeries) {
        binding.plot.text = plotFromTmdb.ifEmpty { series.plot }
        ownSeasons = series.seasons.map { season ->
            season.copy(episodes = season.episodes.map { it.copy(title = cleanTitle(it)) })
        }
        seasons = episodeNames?.apply(name, ownSeasons) ?: ownSeasons
        if (seasons.isEmpty()) {
            binding.message.setText(R.string.xtream_no_episodes)
            showState(message = true)
            return
        }
        val next = findNextEpisode()
        val season = seasons.indexOfFirst { next in it.episodes }
        seasonAdapter.set(seasons.map(::seasonName), season)
        showState()
        showSeason(season)
        val position = seasons[season].episodes.indexOf(next)
        with (binding.episodeList) {
            // leaves the previous episode in view
            (layoutManager as LinearLayoutManager)
                .scrollToPositionWithOffset((position - 1).coerceAtLeast(0), 0)
            doOnLayout { findViewHolderForAdapterPosition(position)?.itemView?.requestFocus() }
        }
        binding.seasonList.scrollToPosition(season)
        updateProgress()
    }

    private fun seasonName(season: XtreamSeason) =
        if (isSpecials(season)) getString(R.string.cda_specials) else getString(R.string.xtream_season, season.number)

    private fun showSeasonMenu(position: Int): Boolean {
        val season = seasons.getOrNull(position) ?: return false
        XtreamPlayer.showSeasonMenu(this, season.episodes.map { it.url }, "$name – ${seasonName(season)}",
            ::updateProgress)
        return true
    }

    private fun showSeason(position: Int) {
        seasonAdapter.select(position)
        episodeAdapter.set(seasons[position].episodes)
        binding.episodeList.scrollToPosition(0)
    }

    /** The episode to go on with */
    private fun findNextEpisode(): XtreamEpisode {
        val all = seasons.flatMap { it.episodes }
        return all[WatchProgress.findNext(this, all.map { it.url }).coerceAtLeast(0)]
    }

    /** Titles often look like "Name of series - S01E02 - Title". */
    private fun cleanTitle(episode: XtreamEpisode): String {
        val title = TITLE_PREFIX.replace(episode.title, "").trim(' ', '-', ':', '.', '|')
        return title.ifEmpty { getString(R.string.xtream_episode, episode.number) }
    }

    private fun isSpecials(season: XtreamSeason) =
        item.source.site != null && season.number == CdaCatalog.SPECIALS.toString()

    private fun playerTitle(episode: XtreamEpisode): String {
        val container = seasons.first { episode in it.episodes }
        if (isSpecials(container))
            return "$name - ${episode.title}"
        val season = container.number
        return "$name S${season.padStart(2, '0')}E${episode.number.toString().padStart(2, '0')} ${episode.title}"
    }

    companion object {
        private val TITLE_PREFIX = Regex("^.*\\bS\\d{1,3}\\s?E\\d{1,4}\\b", RegexOption.IGNORE_CASE)

        fun createIntent(context: Context, series: XtreamItem): Intent =
            Intent(context, XtreamSeriesActivity::class.java)
                .putExtra("item", series)
    }
}
