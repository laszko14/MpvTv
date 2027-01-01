package `is`.xyz.mpv.tv

import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import `is`.xyz.mpv.R
import `is`.xyz.mpv.Utils
import `is`.xyz.mpv.databinding.DialogTvAddListBinding
import `is`.xyz.mpv.databinding.DialogTvChannelBinding
import `is`.xyz.mpv.databinding.DialogTvListBinding

internal object TvDialogs {
    private const val WIDTH = 450f // dp
    private const val CHANNEL_WIDTH = 400f // dp
    private const val MARGIN = 14f // dp

    /** Asks where the channels should come from. */
    fun pickSource(context: Context, onPicked: (TvListType) -> Unit) {
        val binding = DialogTvAddListBinding.inflate(LayoutInflater.from(context))
        val dialog = AlertDialog.Builder(context).setView(binding.root).create()
        val sources = mapOf(
            binding.xtream to TvListType.XTREAM,
            binding.address to TvListType.URL,
            binding.computer to TvListType.SMB,
            binding.file to TvListType.FILE,
        )
        for ((view, type) in sources) {
            view.setOnClickListener {
                dialog.dismiss()
                onPicked(type)
            }
        }
        dialog.show()
        // the layout has its own background and size
        dialog.window?.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
        dialog.window?.setLayout(getWidth(context, WIDTH), ViewGroup.LayoutParams.WRAP_CONTENT)
        binding.xtream.requestFocus()
    }

    /**
     * What can be done with a channel
     * @param onArchive null if it has no archive
     * @param onSort null if that isn't possible here
     */
    fun showChannel(context: Context, channel: TvChannel, isFavorite: Boolean, onArchive: (() -> Unit)?,
        onFavorite: () -> Unit, onSort: (() -> Unit)?): AlertDialog {
        val binding = DialogTvChannelBinding.inflate(LayoutInflater.from(context))
        val dialog = AlertDialog.Builder(context).setView(binding.root).create()
        binding.title.text = channel.name
        binding.favoriteLabel.setText(if (isFavorite) R.string.tv_favorite_remove else R.string.tv_favorite_add)
        binding.archive.isVisible = onArchive != null
        binding.archive.setOnClickListener {
            dialog.dismiss()
            onArchive?.invoke()
        }
        binding.favorite.setOnClickListener {
            dialog.dismiss()
            onFavorite()
        }
        binding.sort.isVisible = onSort != null
        binding.sort.setOnClickListener {
            dialog.dismiss()
            onSort?.invoke()
        }
        dialog.show()
        dialog.window?.setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
        dialog.window?.setLayout(getWidth(context, CHANNEL_WIDTH), ViewGroup.LayoutParams.WRAP_CONTENT)
        (if (onArchive != null) binding.archive else binding.favorite).requestFocus()
        return dialog
    }

    /** On a phone there may be less room. */
    private fun getWidth(context: Context, width: Float) = minOf(Utils.convertDp(context, width),
        context.resources.displayMetrics.widthPixels - Utils.convertDp(context, 2 * MARGIN))

    /** Asks for the address of a new list. */
    fun askForList(context: Context, onEntered: (name: String, address: String) -> Unit) =
        show(context, R.string.tv_add_url, "", "", hasName = true, canBeEmpty = false, onEntered)

    fun askForName(context: Context, name: String, onEntered: (String) -> Unit) =
        show(context, R.string.tv_rename, name, null, hasName = true, canBeEmpty = false) { new, _ -> onEntered(new) }

    fun askForGuide(context: Context, address: String, onEntered: (String) -> Unit) =
        show(context, R.string.tv_guide_address, "", address, hasName = false, canBeEmpty = true) { _, new ->
            onEntered(new)
        }

    /** @param address null to only ask for a name */
    private fun show(context: Context, @StringRes title: Int, name: String, address: String?, hasName: Boolean,
        canBeEmpty: Boolean, onEntered: (String, String) -> Unit) {
        val builder = AlertDialog.Builder(context)
        val binding = DialogTvListBinding.inflate(LayoutInflater.from(builder.context))
        with (binding) {
            nameLabel.isVisible = hasName
            this.name.isVisible = hasName
            this.name.setText(name)
            addressLabel.isVisible = address != null && hasName
            this.address.isVisible = address != null
            this.address.setText(address)
            if (!hasName)
                this.address.setHint(R.string.tv_guide_address_hint)
        }
        builder.setTitle(title)
        builder.setView(binding.root)
        builder.setPositiveButton(R.string.dialog_save) { _, _ ->
            onEntered(binding.name.text.toString().trim(),
                parseAddress(binding.address.text.toString()).orEmpty())
        }
        builder.setNegativeButton(R.string.dialog_cancel) { dialog, _ -> dialog.cancel() }
        val dialog = builder.create()

        fun validate() {
            val text = binding.address.text
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled =
                address == null || (canBeEmpty && text.isBlank()) || parseAddress(text.toString()) != null
        }
        binding.address.doAfterTextChanged { validate() }
        dialog.setOnShowListener { validate() }
        dialog.show()
    }

    /** @return null if this isn't the address of something on the web */
    fun parseAddress(text: String): String? {
        var address = text.trim()
        if (address.isEmpty() || address.any { it.isWhitespace() })
            return null
        if (!address.contains("://"))
            address = "http://$address"
        val uri = Uri.parse(address)
        val scheme = uri.scheme?.lowercase()
        if ((scheme != "http" && scheme != "https") || uri.host.isNullOrEmpty() || uri.port > 65535)
            return null
        return address
    }
}
