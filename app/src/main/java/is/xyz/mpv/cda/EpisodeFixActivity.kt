package `is`.xyz.mpv.cda

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.activity.OnBackPressedCallback
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import `is`.xyz.filepicker.AbstractFilePickerFragment.naturalCompare
import `is`.xyz.mpv.FocusLinearLayoutManager
import `is`.xyz.mpv.R
import `is`.xyz.mpv.Utils
import `is`.xyz.mpv.databinding.ActivityXtreamFoldersBinding
import `is`.xyz.mpv.databinding.DialogCdaFixBinding
import `is`.xyz.mpv.databinding.DialogCdaFixFieldBinding
import `is`.xyz.mpv.look.DialogMenu
import `is`.xyz.mpv.look.PhoneLook
import `is`.xyz.mpv.xtream.FolderAdapter
import `is`.xyz.mpv.xtream.TitleName
import `is`.xyz.mpv.xtream.XtreamCategory

/**
 * Shows which episode each video of a series is taken for, and lets the user correct that for whole folders
 * or for single videos. Nothing changes if it's left without saving.
 */
class EpisodeFixActivity : AppCompatActivity() {
    /** @param folders what the series is made of */
    private class Question(val folders: List<CdaFolder>, val oldName: String, val onSave: (String, Map<String, EpisodeFixes>) -> Unit) {
        var name = oldName
        /** By the key of the folder */
        var fixes = folders.associate { it.key to it.fixes }
        val isChanged get() = name != oldName || folders.any { fixes[it.key] != it.fixes }
    }

    private enum class Problem { NONE, COPY, REPEATED, UNKNOWN }

    /** @param original what the video is called on the site */
    private class Row(val folder: CdaFolder, val episode: CdaCatalog.Episode, val original: String, val problem: Problem) {
        val id get() = episode.video.url.toString()
    }

    /** @param max the largest number that can be entered, null for text */
    private class Field(@param:StringRes val label: Int, val value: String, val isRequired: Boolean, val max: Int? = null)

    private lateinit var binding: ActivityXtreamFoldersBinding
    private lateinit var adapter: FolderAdapter
    private lateinit var question: Question
    private var rows = emptyList<Row>()

    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = confirmLeave()
    }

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
        onBackPressedDispatcher.addCallback(this, backCallback)

        adapter = FolderAdapter(isCheckable = false) { category -> askEpisode(rows.indexOfFirst { it.id == category.id }) }
        with (binding) {
            list.layoutManager = FocusLinearLayoutManager(this@EpisodeFixActivity)
            list.setHasFixedSize(true)
            list.adapter = adapter
            list.isVisible = true
            allBtn.isVisible = false
            mergeBtn.isVisible = true
            mergeBtn.setText(R.string.cda_fix_options)
            mergeBtn.setOnClickListener { chooseFolder() }
            doneBtn.setText(R.string.dialog_save)
            doneBtn.isSelected = true
            doneBtn.setOnClickListener { save() }
        }
        show(null)
    }

    /** @param focused ID of a row, null for the first one */
    private fun show(focused: String?) {
        rows = createRows()
        backCallback.isEnabled = question.isChanged
        binding.title.text = question.name
        binding.summary.text = describeAll()
        adapter.set(rows.map { XtreamCategory(it.id, describe(it)) }, emptySet())
        val index = rows.indexOfFirst { it.id == focused }.coerceAtLeast(0)
        with (binding.list) {
            scrollToPosition(index)
            post { doOnLayout { findViewHolderForAdapterPosition(index)?.itemView?.requestFocus() } }
        }
    }

    private fun createRows(): List<Row> {
        val originals = question.folders.flatMap { it.videos }.associate { it.url to it.title }
        val folders = question.folders.map { it.copy(fixes = question.fixes.getValue(it.key)) }
        val episodes = CdaCatalog.listEpisodes(folders, question.name)
            .flatMap { (folder, list) -> list.map { folder to it } }
            .distinctBy { it.second.video.url }
            .sortedWith(compareBy<Pair<CdaFolder, CdaCatalog.Episode>>({ it.second.season == CdaCatalog.SPECIALS },
                { it.second.season }, { it.second.number }).thenComparator { a, b ->
                naturalCompare(TitleName.toWords(a.second.video.title), TitleName.toWords(b.second.video.title)) })
        val same = episodes.groupBy { it.second.season to it.second.number }
        return episodes.map { (folder, episode) ->
            val others = same.getValue(episode.season to episode.number).map { it.second }
            val before = others.subList(0, others.indexOfFirst { it === episode })
            Row(folder, episode, originals.getValue(episode.video.url), when {
                episode.number == 0 -> Problem.UNKNOWN
                before.any { CdaCatalog.isCopy(it, episode) } -> Problem.COPY
                others.any { it !== episode && !CdaCatalog.isCopy(it, episode) } -> Problem.REPEATED
                else -> Problem.NONE
            })
        }
    }

    private fun describe(row: Row): String {
        val episode = row.episode
        val number = when {
            episode.number == 0 -> "?"
            episode.last > episode.number -> "S%02dE%02d-%02d".format(episode.season, episode.number, episode.last)
            else -> "S%02dE%02d".format(episode.season, episode.number)
        }
        return listOfNotNull("$number  ←  ${row.original}",
            // otherwise it says nothing new
            episode.title.takeIf { it.isNotEmpty() && !row.original.contains(it) },
            row.folder.title.takeIf { question.folders.size > 1 },
            when (row.problem) {
                Problem.NONE -> null
                Problem.COPY -> getString(R.string.cda_fix_copy)
                Problem.REPEATED -> getString(R.string.cda_fix_repeated)
                Problem.UNKNOWN -> getString(R.string.cda_fix_unknown)
            }).joinToString("  ·  ")
    }

    /** How many episodes each season has and what is wrong */
    private fun describeAll(): String {
        val seasons = rows.filter { it.problem != Problem.UNKNOWN && it.episode.season != CdaCatalog.SPECIALS }
            .groupBy { it.episode.season ?: 1 }.toSortedMap().map { (season, list) ->
                val numbers = list.flatMapTo(sortedSetOf()) { it.episode.number..maxOf(it.episode.number, it.episode.last) }
                // some are counted from the beginning of the series
                val missing = (minOf(numbers.first(), if (numbers.first() <= MAX_GAP) 1 else numbers.first())..numbers.last())
                    .asSequence().filter { it !in numbers }.take(MAX_MISSING + 1).toList()
                if (missing.isEmpty())
                    getString(R.string.cda_fix_season_count, season, numbers.size)
                else
                    getString(R.string.cda_fix_season_missing, season, numbers.size,
                        missing.take(MAX_MISSING).joinToString(", ") + if (missing.size > MAX_MISSING) "…" else "")
            }
        val repeated = rows.count { it.problem == Problem.REPEATED }
        val unknown = rows.count { it.problem == Problem.UNKNOWN }
        return (seasons + listOfNotNull(
            if (repeated > 0) getString(R.string.cda_fix_repeated_count, repeated) else null,
            if (unknown > 0) getString(R.string.cda_fix_unknown_count, unknown) else null,
        )).joinToString("  ·  ") + "\n" + getString(R.string.cda_fix_hint)
    }

    // Rules

    /** The rules are for one folder or for all of them. */
    private fun chooseFolder() {
        val folders = question.folders
        if (folders.size == 1) {
            showRules(folders)
            return
        }
        DialogMenu.show(this, getString(R.string.cda_fix_options), 0,
            listOf(DialogMenu.Item(getString(R.string.cda_fix_all_folders), R.drawable.ic_main_series) { showRules(folders) }) +
                    folders.map { DialogMenu.Item(it.title, R.drawable.ic_dialog_folder) { showRules(listOf(it)) } })
    }

    private fun showRules(folders: List<CdaFolder>) {
        val fixes = question.fixes.getValue(folders[0].key)
        fun change(edit: (EpisodeFixes) -> EpisodeFixes) {
            question.fixes += folders.associate { it.key to edit(question.fixes.getValue(it.key)) }
            show(null)
        }
        fun createItem(name: Int, value: String, icon: Int, onClick: () -> Unit) =
            DialogMenu.Item(getString(name) + "\n" + value, icon, onClick = onClick)

        DialogMenu.show(this, if (folders.size == 1) folders[0].title else getString(R.string.cda_fix_all_folders), 0, listOf(
            createItem(R.string.cda_fix_reading, getString(fixes.reading.title), R.drawable.ic_dialog_choose) {
                chooseReading(fixes.reading) { reading -> change { it.copy(reading = reading) } }
            },
            createItem(R.string.cda_fix_season, fixes.season?.toString() ?: getString(R.string.cda_fix_season_auto), R.drawable.ic_dialog_folder) {
                ask(getString(R.string.cda_fix_season), listOf(Field(R.string.cda_fix_season_number, fixes.season?.toString().orEmpty(),
                    false, EpisodeFixes.MAX_SEASON))) { (season) -> change { it.copy(season = season.toIntOrNull()) } }
            },
            createItem(R.string.cda_fix_replace, if (fixes.find.isEmpty()) getString(R.string.cda_fix_replace_none) else
                getString(R.string.cda_fix_replace_value, fixes.find, fixes.replacement), R.drawable.ic_dialog_refresh) {
                ask(getString(R.string.cda_fix_replace), listOf(Field(R.string.cda_fix_replace_find, fixes.find, false),
                    Field(R.string.cda_fix_replace_with, fixes.replacement, false))) { (find, replacement) ->
                    change { it.copy(find = find, replacement = if (find.isEmpty()) "" else replacement) }
                }
            },
            createItem(R.string.cda_rename_series, question.name, R.drawable.ic_main_series) {
                ask(getString(R.string.cda_rename_series), listOf(Field(R.string.cda_merge_name, question.name, true))) { (name) ->
                    question.name = name.trim()
                    show(null)
                }
            },
            DialogMenu.Item(getString(R.string.cda_fix_reset), R.drawable.ic_dialog_remove, DialogMenu.Style.REMOVE) {
                change { EpisodeFixes.NONE }
            },
        ))
    }

    private fun chooseReading(old: EpisodeFixes.Reading, onChoose: (EpisodeFixes.Reading) -> Unit) {
        val all = EpisodeFixes.Reading.entries
        with (AlertDialog.Builder(this)) {
            setTitle(R.string.cda_fix_reading)
            setSingleChoiceItems(all.map { getString(it.title) }.toTypedArray(), all.indexOf(old)) { dialog, which ->
                dialog.dismiss()
                onChoose(all[which])
            }
            show()
        }
    }

    // Single episodes

    private fun askEpisode(index: Int) {
        val row = rows.getOrNull(index) ?: return
        val episode = row.episode
        val season = (episode.season ?: 1).let { if (episode.number == 0 && it == CdaCatalog.SPECIALS) "" else it.toString() }
        val isFixed = row.episode.video.url.id in question.fixes.getValue(row.folder.key).single
        ask(row.original, listOf(
            Field(R.string.cda_fix_episode_season, season, true, EpisodeFixes.MAX_SEASON),
            Field(R.string.cda_fix_episode_number, if (episode.number == 0) "" else episode.number.toString(), true, EpisodeFixes.MAX_NUMBER),
            Field(R.string.cda_fix_episode_title, episode.title, false),
            Field(R.string.cda_fix_episode_count, "1", true, rows.size - index),
        ), if (isFixed) ({ setSingle(row, null) ; show(row.id) }) else null) { (newSeason, number, title, count) ->
            for ((i, next) in rows.drop(index).take(count.toInt().coerceAtLeast(1)).withIndex()) {
                val known = question.fixes.getValue(next.folder.key).single[next.episode.video.url.id]?.title
                setSingle(next, EpisodeFixes.Single(newSeason.toInt(), (number.toInt() + i).coerceAtMost(EpisodeFixes.MAX_NUMBER),
                    if (i == 0 && title != episode.title) title.trim() else known))
            }
            show(row.id)
        }
    }

    private fun setSingle(row: Row, fix: EpisodeFixes.Single?) {
        val old = question.fixes.getValue(row.folder.key)
        val id = row.episode.video.url.id
        question.fixes += row.folder.key to old.copy(single = if (fix == null) old.single - id else old.single + (id to fix))
    }

    /** @param onReset null if there is nothing to take back */
    private fun ask(title: String, fields: List<Field>, onReset: (() -> Unit)? = null, onSave: (List<String>) -> Unit) {
        val builder = AlertDialog.Builder(this)
        val inflater = LayoutInflater.from(builder.context)
        val dialogBinding = DialogCdaFixBinding.inflate(inflater)
        val views = fields.mapIndexed { i, field ->
            val fieldBinding = DialogCdaFixFieldBinding.inflate(inflater, dialogBinding.fields, true)
            fieldBinding.value.apply {
                // there are several
                id = View.generateViewId()
                fieldBinding.label.labelFor = id
                if (field.max != null) {
                    inputType = InputType.TYPE_CLASS_NUMBER
                    filters = arrayOf(InputFilter.LengthFilter(field.max.toString().length))
                }
                imeOptions = if (i == fields.lastIndex) EditorInfo.IME_ACTION_DONE else EditorInfo.IME_ACTION_NEXT
                setText(field.value)
                setSelection(length())
            }
            fieldBinding.label.setText(field.label)
            fieldBinding.value
        }
        builder.setTitle(title)
        builder.setView(dialogBinding.root)
        builder.setPositiveButton(R.string.dialog_ok) { _, _ -> onSave(views.map { it.text.toString() }) }
        builder.setNegativeButton(R.string.dialog_cancel, null)
        if (onReset != null)
            builder.setNeutralButton(R.string.cda_fix_episode_reset) { _, _ -> onReset() }
        val dialog = builder.create()
        fun isValid(field: Field, view: EditText) =
            if (view.text.isBlank()) !field.isRequired else field.max == null || view.text.toString().toInt() <= field.max
        fun validate() {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = fields.zip(views).all { (field, view) -> isValid(field, view) }
        }
        views.forEach { it.doAfterTextChanged { validate() } }
        dialog.setOnShowListener { validate() }
        dialog.show()
    }

    private fun confirmLeave() = with (AlertDialog.Builder(this)) {
        setTitle(R.string.cda_fix_leave)
        setPositiveButton(R.string.dialog_save) { _, _ -> save() }
        setNegativeButton(R.string.cda_fix_discard) { _, _ -> finish() }
        show()
        Unit
    }

    private fun save() {
        if (question.isChanged)
            question.onSave(question.name, question.fixes)
        finish()
    }

    override fun onDestroy() {
        if (isFinishing)
            pending = null
        super.onDestroy()
    }

    companion object {
        /** Seasons that begin with a higher number aren't incomplete */
        private const val MAX_GAP = 20
        private const val MAX_MISSING = 5

        /** Too large for an intent */
        private var pending: Question? = null

        /**
         * @param folders all with the same series, with what was corrected until now
         * @param onSave called with the name and what belongs to each folder by its key, only if something has changed.
         * The activity from which this was started may not be there anymore.
         */
        fun start(context: Context, folders: List<CdaFolder>, name: String, onSave: (String, Map<String, EpisodeFixes>) -> Unit) {
            pending = Question(folders, name, onSave)
            context.startActivity(Intent(context, EpisodeFixActivity::class.java))
        }
    }
}
