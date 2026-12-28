package `is`.xyz.mpv

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.Button
import androidx.recyclerview.widget.RecyclerView

/** Tiles with the favorite folders on the main screen. */
class FavoritesAdapter(
    private val onClick: (String) -> Unit,
    private val onLongClick: (String) -> Unit,
) : RecyclerView.Adapter<FavoritesAdapter.ViewHolder>() {
    class ViewHolder(val button: Button) : RecyclerView.ViewHolder(button)

    private var folders = emptyList<String>()

    fun setFolders(new: List<String>) {
        // don't disturb the focus without need
        if (new == folders)
            return
        folders = new
        notifyDataSetChanged()
    }

    fun remove(folder: String) {
        val position = folders.indexOf(folder)
        if (position == -1)
            return
        folders = folders - folder
        notifyItemRemoved(position)
    }

    override fun getItemCount() = folders.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val button = LayoutInflater.from(parent.context)
            .inflate(R.layout.favorite_item, parent, false) as Button
        // four tiles fill the screen, further ones can be scrolled to
        val minWidth = Utils.convertDp(parent.context, MIN_WIDTH_DP)
        button.layoutParams.width = maxOf(parent.width / 4, minWidth)
        return ViewHolder(button)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val folder = folders[position]
        with (holder.button) {
            text = Favorites.displayName(folder)
            setOnClickListener { onClick(folder) }
            setOnLongClickListener { onLongClick(folder); true }
        }
    }

    companion object {
        private const val MIN_WIDTH_DP = 120f
    }
}
