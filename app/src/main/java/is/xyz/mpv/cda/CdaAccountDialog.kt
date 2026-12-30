package `is`.xyz.mpv.cda

import android.content.Context
import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import `is`.xyz.mpv.R
import `is`.xyz.mpv.databinding.DialogCdaAccountBinding

/** Asks for the credentials that [CdaSync] needs. */
object CdaAccountDialog {
    fun show(context: Context, onSaved: () -> Unit = {}) {
        val builder = AlertDialog.Builder(context)
        val binding = DialogCdaAccountBinding.inflate(LayoutInflater.from(builder.context))
        binding.user.setText(CdaAccountStore.loadUser(context))
        binding.password.setText(CdaAccountStore.load(context)?.password.orEmpty())

        fun account() = CdaAccount(binding.user.text.toString().trim(), binding.password.text.toString())

        builder.setTitle(R.string.cda_account)
        builder.setView(binding.root)
        builder.setPositiveButton(R.string.dialog_save) { _, _ ->
            CdaAccountStore.save(context, account())
            onSaved()
        }
        builder.setNegativeButton(R.string.dialog_cancel) { dialog, _ -> dialog.cancel() }
        if (CdaAccountStore.exists(context))
            builder.setNeutralButton(R.string.cda_account_remove) { _, _ -> CdaAccountStore.remove(context) }
        val dialog = builder.create()

        fun validate() {
            val a = account()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled =
                CdaAccountStore.isValidUser(a.user) && a.password.isNotEmpty()
        }
        for (field in arrayOf(binding.user, binding.password))
            field.doAfterTextChanged { validate() }
        dialog.setOnShowListener { validate() }
        dialog.show()
    }
}
