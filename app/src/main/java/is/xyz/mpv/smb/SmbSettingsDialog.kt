package `is`.xyz.mpv.smb

import android.content.Context
import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import `is`.xyz.mpv.R
import `is`.xyz.mpv.databinding.DialogSmbSettingsBinding

/** Asks for the address of a computer and the credentials. */
object SmbSettingsDialog {
    fun show(context: Context, computer: SmbComputer, onSaved: () -> Unit = {}) {
        val builder = AlertDialog.Builder(context)
        val binding = DialogSmbSettingsBinding.inflate(LayoutInflater.from(builder.context))
        with (binding) {
            host.setHint(computer.hostHint)
            host.setText(SmbAccountStore.loadField(context, computer, "host"))
            user.setText(SmbAccountStore.loadField(context, computer, "user"))
            password.setText(SmbAccountStore.load(context, computer)?.password ?: "")
            shares.setText(SmbAccountStore.loadField(context, computer, "shares"))
        }

        fun account() = SmbAccount(
            binding.host.text.toString().trim().trim('\\', '/'),
            binding.user.text.toString().trim(),
            binding.password.text.toString(),
            SmbAccountStore.parseShares(binding.shares.text.toString()),
        )

        builder.setTitle(computer.title)
        builder.setView(binding.root)
        builder.setPositiveButton(R.string.dialog_save) { _, _ ->
            SmbAccountStore.save(context, computer, account())
            onSaved()
        }
        builder.setNegativeButton(R.string.dialog_cancel) { dialog, _ -> dialog.cancel() }
        val dialog = builder.create()

        fun validate() {
            val a = account()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = a.host.isNotEmpty() &&
                    a.user.isNotEmpty() && a.password.isNotEmpty() && a.shares.isNotEmpty()
        }
        for (field in arrayOf(binding.host, binding.user, binding.password, binding.shares))
            field.doAfterTextChanged { validate() }
        dialog.setOnShowListener { validate() }
        dialog.show()
    }
}
