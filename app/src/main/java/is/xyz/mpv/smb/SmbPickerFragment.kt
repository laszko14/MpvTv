package `is`.xyz.mpv.smb

import android.content.Context
import android.net.Uri
import android.util.Log
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.loader.content.AsyncTaskLoader
import androidx.loader.content.Loader
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMBApiException
import `is`.xyz.filepicker.AbstractFilePickerFragment
import `is`.xyz.mpv.FilePickerActivity
import `is`.xyz.mpv.R
import `is`.xyz.mpv.Utils
import `is`.xyz.mpv.WatchProgress

/** File picker for a configured computer. */
class SmbPickerFragment : AbstractFilePickerFragment<SmbPath>() {
    /** Has to be set before anything else */
    var computer = SmbComputer.HOME

    var filterPredicate: ((SmbPath) -> Boolean)? = null
        set(value) {
            field = value
            refresh(mCurrentPath)
        }

    @Volatile
    private var lastError: Exception? = null

    /** Whether the contents of the topmost directory are shown on the screen that opened this one */
    var isRootElsewhere = false

    /** Set if a series is continued, see [FilePickerActivity.EXTRA_SERIES_TOP] */
    var seriesTop: SmbPath? = null

    val isBackTop
        get() = mCurrentPath == getRoot() || mCurrentPath == seriesTop || (isRootElsewhere && getParent(mCurrentPath) == getRoot())

    override fun isDir(path: SmbPath) = path.isDir
    override fun getName(path: SmbPath) = path.name
    override fun getParent(from: SmbPath) = if (from == getRoot()) from else from.parent
    override fun pathToString(path: SmbPath) = path.toUrl()
    override fun pathFromString(path: String) = SmbPath.fromUrl(path, true)
    override fun getRoot() = SmbClient.getRoot(computer)
    override fun getStorageKey(path: SmbPath) = path.toUrl()

    /** The first video that wasn't watched yet, or the next one of a series */
    override fun findStartIndex(data: List<SmbPath>): Int {
        fun isDone(file: SmbPath) = WatchProgress.get(requireContext(), file.toUrl())?.done == true

        val videos = data.filter {
            !it.isDir && it.name.substringAfterLast('.', "").lowercase() in Utils.VIDEO_EXTENSIONS
        }
        if (seriesTop != null) {
            val next = WatchProgress.findNext(requireContext(), videos.map { it.toUrl() })
            if (next != -1)
                return data.indexOf(videos[next])
        }
        val first = videos.firstOrNull { !isDone(it) } ?: return -1
        // don't skip the folders above if nothing was watched here
        if (first == videos[0] && data[0].isDir)
            return -1
        return data.indexOf(first)
    }

    override fun onClickCheckable(view: View, vh: FileViewHolder) {
        mListener.onDocumentPicked(Uri.parse(vh.file.toUrl()), false)
    }

    override fun onLongClickFile(vh: FileViewHolder): Boolean {
        val file = vh.file
        SmbFileMenu.show(requireContext(), file) {
            // the view could show a different file by now
            if (vh.file == file)
                vh.updateProgress()
        }
        return true
    }

    override fun onLongClickCheckable(view: View, vh: DirViewHolder): Boolean {
        SmbFileMenu.show(requireContext(), vh.file) {}
        return true
    }

    override fun refresh(nextPath: SmbPath?) {
        super.refresh(nextPath)
        // connecting can take a few seconds
        if (isLoading && context != null)
            setSubtitle(getString(R.string.smb_connecting))
    }

    override fun onChangePath(path: SmbPath?) {
        if (path == null || isLoading)
            return
        (activity as? AppCompatActivity)?.supportActionBar?.title =
            path.name.ifEmpty { getString(computer.title) }
        setSubtitle(listOf(path.share, path.path).filter { it.isNotEmpty() }
            .joinToString("/").replace("/", " / "))
    }

    private fun setSubtitle(text: String) {
        (activity as? AppCompatActivity)?.supportActionBar?.subtitle = text
    }

    override fun getLoader(): Loader<List<SmbPath>> {
        val dir = mCurrentPath
        val filter = filterPredicate
        return object : AsyncTaskLoader<List<SmbPath>>(requireContext()) {
            override fun loadInBackground(): List<SmbPath> {
                try {
                    lastError = null
                    return listSorted(dir, filter)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to list SMB directory", e)
                    lastError = e
                    return emptyList()
                }
            }

            override fun onStartLoading() {
                forceLoad()
            }
        }
    }

    override fun onLoadFinished(loader: Loader<List<SmbPath>>, data: List<SmbPath>) {
        super.onLoadFinished(loader, data)
        val error = lastError ?: return
        lastError = null
        // fragments can't be changed in this callback, dialogs like this one are fine though
        with (AlertDialog.Builder(requireContext())) {
            setTitle(R.string.smb_error_title)
            setMessage(describeError(requireContext(), computer, error))
            setPositiveButton(R.string.smb_retry) { _, _ -> refresh(mCurrentPath) }
            setNeutralButton(R.string.smb_change_settings) { _, _ ->
                SmbSettingsDialog.show(requireContext(), computer) { goToDir(getRoot()) }
            }
            setNegativeButton(R.string.dialog_cancel, null)
            show()
        }
    }

    companion object {
        private const val TAG = "mpv"

        fun describeError(context: Context, computer: SmbComputer, error: Throwable): String {
            val status = generateSequence(error) { it.cause }.take(10)
                .filterIsInstance<SMBApiException>().firstOrNull()?.status
            return when (status) {
                null -> context.getString(computer.connectError, error.message ?: error.toString())
                NtStatus.STATUS_LOGON_FAILURE -> context.getString(R.string.smb_error_login)
                NtStatus.STATUS_BAD_NETWORK_NAME -> context.getString(R.string.smb_error_share)
                NtStatus.STATUS_ACCESS_DENIED -> context.getString(R.string.smb_error_access)
                else -> context.getString(R.string.smb_error_other, status.name)
            }
        }

        fun listSorted(dir: SmbPath, filter: ((SmbPath) -> Boolean)?): List<SmbPath> {
            return SmbClient.list(dir)
                .filter { filter == null || filter(it) }
                .sortedWith { a, b ->
                    if (a.isDir != b.isDir)
                        if (a.isDir) -1 else 1
                    else
                        naturalCompare(a.name, b.name)
                }
        }
    }
}
