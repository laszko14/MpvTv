package `is`.xyz.mpv.cda

import android.graphics.BitmapFactory
import android.view.LayoutInflater
import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import `is`.xyz.mpv.R
import `is`.xyz.mpv.databinding.DialogViderCodeBinding
import `is`.xyz.mpv.xtream.XtreamLoader

/**
 * Shows the picture with which vider.info makes sure that a person is asking, and sends what the user reads on it.
 * @param isWrong whether the last code wasn't right
 * @param onDone called once, with whether a code was sent
 */
internal class ViderCodeDialog(activity: AppCompatActivity, private val limit: ViderClient.LimitException,
    isWrong: Boolean, private val onDone: (Boolean) -> Unit) {
    private val loader = XtreamLoader(activity)
    private val binding: DialogViderCodeBinding
    private val dialog: AlertDialog
    private var isSent = false

    init {
        val builder = AlertDialog.Builder(activity)
        binding = DialogViderCodeBinding.inflate(LayoutInflater.from(builder.context))
        builder.setTitle(R.string.vider_code)
        builder.setView(binding.root)
        builder.setPositiveButton(R.string.dialog_ok, null)
        builder.setNeutralButton(R.string.vider_code_other, null)
        builder.setNegativeButton(R.string.vider_code_later) { dialog, _ -> dialog.cancel() }
        dialog = builder.create()
        // it takes a while to type, a touch next to it shouldn't end that
        dialog.setCanceledOnTouchOutside(false)

        // the window has to be gone before the activity
        val observer = object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) = close()
        }
        activity.lifecycle.addObserver(observer)
        dialog.setOnDismissListener {
            activity.lifecycle.removeObserver(observer)
            loader.cancel()
            onDone(isSent)
        }
        dialog.setOnShowListener {
            // these don't close it
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { send() }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { load() }
            load()
            binding.code.requestFocus()
        }
        binding.code.doAfterTextChanged { updateButtons() }
        binding.code.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE && canSend())
                send()
            false
        }
        if (isWrong)
            showError(R.string.vider_code_wrong)
        dialog.show()
    }

    fun close() {
        if (dialog.isShowing)
            dialog.dismiss()
    }

    private fun canSend() = binding.picture.drawable != null && !binding.progress.isVisible &&
            binding.code.text.isNotBlank()

    private fun updateButtons() {
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = canSend()
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.isEnabled = !binding.progress.isVisible
    }

    private fun showError(text: Int) {
        binding.error.setText(text)
        binding.error.isVisible = true
    }

    private fun setBusy(busy: Boolean) {
        binding.progress.isVisible = busy
        binding.picture.isInvisible = busy
        updateButtons()
    }

    private fun load() {
        setBusy(true)
        binding.code.text.clear()
        loader.load({ ViderClient.loadPicture(limit).let { BitmapFactory.decodeByteArray(it, 0, it.size) } }) { result ->
            val picture = result.getOrNull()
            binding.picture.setImageBitmap(picture)
            if (picture == null) {
                binding.picture.setImageDrawable(null)
                showError(R.string.vider_code_failed)
            }
            setBusy(false)
        }
    }

    private fun send() {
        setBusy(true)
        val code = binding.code.text.toString().trim()
        loader.load({ ViderClient.sendCode(limit, code) }) { result ->
            if (result.isFailure) {
                showError(R.string.vider_code_failed)
                setBusy(false)
                return@load
            }
            isSent = true
            close()
        }
    }
}
