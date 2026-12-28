package `is`.xyz.mpv.smb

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
import `is`.xyz.mpv.R

/** File picker for the configured computer. */
class SmbPickerFragment : AbstractFilePickerFragment<SmbPath>() {
    var filterPredicate: ((SmbPath) -> Boolean)? = null
        set(value) {
            field = value
            refresh(mCurrentPath)
        }

    @Volatile
    private var lastError: Exception? = null

    val isBackTop
        get() = mCurrentPath == getRoot()

    override fun isDir(path: SmbPath) = path.isDir
    override fun getName(path: SmbPath) = path.name
    override fun getParent(from: SmbPath) = if (from == getRoot()) from else from.parent
    override fun pathToString(path: SmbPath) = path.toUrl()
    override fun pathFromString(path: String) = SmbPath.fromUrl(path, true)
    override fun getRoot() = SmbClient.root
    override fun getStorageKey(path: SmbPath) = path.toUrl()

    override fun onClickCheckable(view: View, vh: FileViewHolder) {
        mListener.onDocumentPicked(Uri.parse(vh.file.toUrl()), false)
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
            path.name.ifEmpty { getString(R.string.action_open_smb) }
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
            setMessage(describeError(error))
            setPositiveButton(R.string.smb_retry) { _, _ -> refresh(mCurrentPath) }
            setNeutralButton(R.string.smb_change_settings) { _, _ ->
                SmbSettingsDialog.show(requireContext()) { goToDir(getRoot()) }
            }
            setNegativeButton(R.string.dialog_cancel, null)
            show()
        }
    }

    private fun describeError(error: Exception): String {
        val status = generateSequence<Throwable>(error) { it.cause }.take(10)
            .filterIsInstance<SMBApiException>().firstOrNull()?.status
        return when (status) {
            null -> getString(R.string.smb_error_connect, error.message ?: error.toString())
            NtStatus.STATUS_LOGON_FAILURE -> getString(R.string.smb_error_login)
            NtStatus.STATUS_BAD_NETWORK_NAME -> getString(R.string.smb_error_share)
            NtStatus.STATUS_ACCESS_DENIED -> getString(R.string.smb_error_access)
            else -> getString(R.string.smb_error_other, status.name)
        }
    }

    companion object {
        private const val TAG = "mpv"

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
