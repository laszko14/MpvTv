package `is`.xyz.mpv.cda

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import `is`.xyz.mpv.R
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Reads the folders from vider.info that the user has added with links. Unlike [CdaSync] this needs no
 * browser, so it goes on while the user does something else in the app.
 */
object ViderSync : VideoSync {
    private const val TAG = "mpv"
    private const val INTERVAL = 500L

    private val executor = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    private var session: Session? = null

    override var onChange: (() -> Unit)? = null
    override var onOpenScreen: (() -> Unit)? = null

    override val isRunning get() = session != null
    override val status get() = session?.getStatus()

    override fun start(activity: AppCompatActivity) {
        val shares = CdaShare.listComplete(activity, VideoSite.VIDER)
        if (session == null && shares.isNotEmpty())
            start(Session(activity, shares, isNew = false, choose = false))
    }

    override fun add(activity: AppCompatActivity, share: CdaShare, password: String, choose: Boolean, isSeries: Boolean?) {
        if (session == null)
            start(Session(activity, listOf(share), isNew = true, choose, isSeries))
        else
            Toast.makeText(activity, R.string.cda_share_busy, Toast.LENGTH_LONG).show()
    }

    private fun start(new: Session) {
        session = new
        ViderAccountStore.resetLogins()
        new.start()
        onChange?.invoke()
    }

    override fun cancel() {
        session?.cancel()
    }

    /** Whether it waits for the site although the user could enter the code from the picture */
    val isWaiting get() = session?.isWaiting == true

    /** Asks for the code again. */
    fun enterCode(activity: AppCompatActivity) {
        session?.enterCode(activity)
    }

    /**
     * @param isNew whether the user has asked for this share, then all of it is read and it says what is wrong
     * @param choose see [VideoSync.add]
     * @param isSeries see [VideoSync.add]
     */
    private class Session(@Volatile private var activity: AppCompatActivity, private val shares: List<CdaShare>,
        private val isNew: Boolean, private val choose: Boolean, private val isSeries: Boolean? = null) {
        private val context: Context = activity.applicationContext
        @Volatile
        private var reader: ViderReader? = null
        @Volatile
        private var isCancelled = false
        private var shown = ""
        private var codeDialog: ViderCodeDialog? = null
        @Volatile
        private var isAsking = false
        val isWaiting get() = (reader?.waiting ?: 0) > 0

        private var added = 0
        private var removed = 0
        /** What could not be read */
        private val failed = mutableListOf<String>()

        fun getStatus(): String {
            val reader = reader
            return when {
                reader == null -> context.getString(R.string.vider_connecting)
                isAsking -> context.getString(R.string.vider_code_needed)
                reader.waiting > 0 -> context.getString(R.string.vider_waiting, reader.waiting, reader.done, reader.total)
                reader.total <= 1 -> context.getString(R.string.vider_connecting)
                else -> context.getString(R.string.cda_sync_folders, reader.done, reader.total, reader.videos)
            }
        }

        fun start() {
            val list = ViderList.loadAll(context)
            val old = shares.map { share -> if (isNew) emptyList() else list.filter { CdaShare.of(it) == share } }
            executor.execute {
                for ((share, folders) in shares.zip(old)) {
                    val reader = ViderReader(share, folders, { part ->
                        // what is there can be watched while it waits for the rest
                        if (!choose)
                            handler.post { if (!isCancelled) save(share, part) }
                    }, ::askCode, { folder -> ViderAccountStore.getPage(context, folder) },
                        { ViderClient.parallel })
                    this.reader = reader
                    val result = try {
                        if (isCancelled)
                            return@execute
                        Result.success(reader.read())
                    } catch (e: IOException) {
                        Result.failure(e)
                    }
                    handler.post { if (!isCancelled) onRead(share, result) }
                }
                handler.post { if (session === this) finishAll() }
            }
            handler.postDelayed(::showProgress, INTERVAL)
        }

        fun enterCode(activity: AppCompatActivity) {
            this.activity = activity
            reader?.resume()
        }

        /** Blocks until the user has answered, see [ViderReader]. */
        private fun askCode(limit: ViderClient.LimitException, isWrong: Boolean): Boolean {
            val answer = ArrayBlockingQueue<Boolean>(1)
            isAsking = true
            handler.post {
                whenResumed {
                    if (isAsking && !isCancelled)
                        codeDialog = ViderCodeDialog(activity, limit, isWrong) { answer.offer(it) }
                }
            }
            try {
                while (!isCancelled && activity.lifecycle.currentState != Lifecycle.State.DESTROYED)
                    answer.poll(INTERVAL, TimeUnit.MILLISECONDS)?.let { return it }
                return false
            } finally {
                isAsking = false
                handler.post { codeDialog?.close() }
            }
        }

        private fun showProgress() {
            if (session !== this)
                return
            val status = getStatus()
            if (status != shown) {
                shown = status
                onChange?.invoke()
            }
            handler.postDelayed(::showProgress, INTERVAL)
        }

        private fun onRead(share: CdaShare, result: Result<ViderReader.Result>) {
            val (old, others) = ViderList.loadAll(context).partition { CdaShare.of(it) == share }
            val new = result.getOrElse {
                Log.w(TAG, "Failed to read a folder: ${it.javaClass.simpleName}")
                if (isNew)
                    fail(when (it) {
                        is ViderClient.MissingException -> R.string.vider_error_missing
                        is ViderClient.LimitException -> R.string.vider_error_limit
                        else -> R.string.vider_error_connection
                    }, (it as? ViderClient.AnswerException)?.details)
                else
                    failed += old.firstOrNull()?.name ?: share.folder
                return
            }
            val folders = makeUnique(new.folders, others)
            if (folders.all { it.videos.isEmpty() }) {
                // it's better to keep the old ones
                if (isNew) fail(R.string.vider_error_empty) else failed += old.firstOrNull()?.name ?: share.folder
                return
            }
            failed += new.failed
            if (choose) {
                finish()
                whenResumed {
                    onOpenScreen?.invoke()
                    CdaChoiceActivity.start(activity, share, "", folders, emptyList(), isSeries)
                }
                return
            }
            save(share, new)
        }

        private fun save(share: CdaShare, new: ViderReader.Result) {
            val (old, others) = ViderList.loadAll(context).partition { CdaShare.of(it) == share }
            val keys = new.folders.mapTo(mutableSetOf()) { it.key }
            // as long as something is missing these can still be there
            val rest = if (new.failed.isEmpty()) emptyList() else old.filter { it.key !in keys }
            val folders = makeUnique(new.folders + rest, others)
            val now = getVideos(folders)
            val before = getVideos(old)
            ViderList.saveShare(context, share, folders, isSeries)
            added += (now - before).size
            removed += (before - now).size
            onChange?.invoke()
        }

        private fun getVideos(folders: List<CdaFolder>) =
            folders.flatMapTo(mutableSetOf()) { folder -> folder.videos.map { it.url } }

        /** Folders of other links can have the same names. */
        private fun makeUnique(folders: List<CdaFolder>, others: List<CdaFolder>): List<CdaFolder> {
            val names = others.mapTo(mutableSetOf()) { it.name }
            return folders.map { folder ->
                folder.copy(name = generateSequence(1) { it + 1 }
                    .map { if (it == 1) folder.name else "${folder.name} ($it)" }.first { names.add(it) })
            }
        }

        /** The user can be watching something by now. */
        private fun whenResumed(action: () -> Unit) {
            activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onResume(owner: LifecycleOwner) {
                    activity.lifecycle.removeObserver(this)
                    // the sections of the screen are resumed after it
                    handler.post(action)
                }
            })
        }

        private fun finishAll() {
            finish()
            val text = when {
                failed.isNotEmpty() -> context.getString(R.string.cda_share_failed, failed.take(MAX_NAMES).joinToString(", ") +
                        if (failed.size > MAX_NAMES) "…" else "")
                added == 0 && removed == 0 -> context.getString(R.string.vider_no_changes)
                else -> context.getString(R.string.vider_done, added, removed)
            }
            Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        }

        private fun fail(@StringRes message: Int, details: String? = null) {
            finish()
            if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                return
            }
            with (AlertDialog.Builder(activity)) {
                setTitle(R.string.vider_shared)
                setMessage(listOfNotNull(context.getString(message), details?.let { "($it)" }).joinToString("\n"))
                setPositiveButton(R.string.dialog_ok, null)
                show()
            }
        }

        fun cancel() {
            isCancelled = true
            reader?.cancel()
            finish()
        }

        private fun finish() {
            if (session === this)
                session = null
            // otherwise nobody would know why it asks for codes
            ViderClient.problem?.let {
                if (!isCancelled)
                    Toast.makeText(context, context.getString(R.string.vider_account_unused, it), Toast.LENGTH_LONG).show()
            }
            onChange?.invoke()
        }
    }

    /** How many folders are named if they couldn't be read */
    private const val MAX_NAMES = 3
}
