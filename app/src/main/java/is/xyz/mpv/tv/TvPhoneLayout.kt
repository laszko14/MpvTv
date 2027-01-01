package `is`.xyz.mpv.tv

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import `is`.xyz.mpv.FocusLinearLayoutManager
import `is`.xyz.mpv.R
import `is`.xyz.mpv.look.PhoneLook
import `is`.xyz.mpv.xtream.ChipAdapter

/**
 * What television has only on a phone: the groups in a row, buttons for what is done with keys on a TV,
 * and the picture above the channels, or at their left when the phone is held horizontally.
 */
internal class TvPhoneLayout(private val root: View, private val host: Host) {
    interface Host {
        /** Called when the picture has to be placed again. */
        fun onArranged()
        fun onGroupClick(position: Int)
        fun onSearchClick()
        fun onListsClick()
        fun onFavoriteClick()
        fun onZapClick(by: Int)
        fun onSeekClick(forward: Boolean)
        fun onPauseClick()
        fun onChannelListClick()
        fun onMenuClick()
        fun onExitClick()
    }

    private val resources = root.resources
    private val body = root.findViewById<LinearLayout>(R.id.phoneBody)
    private val top = root.findViewById<View>(R.id.phoneTop)
    private val channels = root.findViewById<View>(R.id.phoneChannels)
    private val videoSpace = root.findViewById<View>(R.id.phoneVideoSpace)
    private val groupList = root.findViewById<RecyclerView>(R.id.phoneGroups)
    private val groupAdapter = ChipAdapter { host.onGroupClick(it) }
    private var groups = emptyList<String>()
    private var width = 0
    private var videoWidth = 0
    private var videoStart = 0

    init {
        groupList.layoutManager = FocusLinearLayoutManager(root.context, LinearLayoutManager.HORIZONTAL)
        groupList.adapter = groupAdapter
        val actions = mapOf(
            R.id.phoneSearchBtn to host::onSearchClick,
            R.id.phoneListsBtn to host::onListsClick,
            R.id.infoFavorite to host::onFavoriteClick,
            R.id.barPrevBtn to { host.onZapClick(-1) },
            R.id.barNextBtn to { host.onZapClick(1) },
            R.id.barRewindBtn to { host.onSeekClick(false) },
            R.id.barForwardBtn to { host.onSeekClick(true) },
            R.id.barPauseBtn to host::onPauseClick,
            R.id.barListBtn to host::onChannelListClick,
            R.id.barMenuBtn to host::onMenuClick,
            R.id.barExitBtn to host::onExitClick,
        )
        for ((id, action) in actions)
            root.findViewById<View>(id).setOnClickListener { action() }
        root.addOnLayoutChangeListener { _, left, _, right, _, _, _, _, _ ->
            // layout parameters can't be changed during a layout
            if (right - left != width)
                root.post { arrange(right - left) }
        }
    }

    private fun arrange(newWidth: Int) {
        if (newWidth == width || newWidth <= 0)
            return
        width = newWidth
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        val isLandscape = PhoneLook.isLandscape(root.context)
        val topWidth = if (isLandscape) (width * TOP_PART).toInt() else width
        videoStart = if (isLandscape) resources.getDimensionPixelSize(R.dimen.phone_margin) else 0
        videoWidth = topWidth - videoStart
        body.orientation = if (isLandscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        top.updateLayoutParams {
            width = topWidth
            height = if (isLandscape) match else ViewGroup.LayoutParams.WRAP_CONTENT
        }
        channels.updateLayoutParams {
            width = if (isLandscape) 0 else match
            height = if (isLandscape) match else 0
        }
        videoSpace.updateLayoutParams { height = videoWidth * 9 / 16 }
        host.onArranged()
    }

    /** Puts the picture where the others leave room for it. */
    fun placeVideo(params: FrameLayout.LayoutParams) {
        params.width = videoWidth
        params.height = videoWidth * 9 / 16
        params.marginStart = videoStart
        params.topMargin = resources.getDimensionPixelSize(R.dimen.phone_header_height)
    }

    fun showGroups(names: List<String>, selected: Int) {
        if (names == groups) {
            groupAdapter.select(selected)
            return
        }
        groups = names
        groupAdapter.set(names, selected)
        groupList.scrollToPosition(selected.coerceAtLeast(0))
    }

    /** @param isArchived whether the user can move in time */
    fun updateBar(isArchived: Boolean, isPaused: Boolean) {
        for (id in intArrayOf(R.id.barPrevBtn, R.id.barNextBtn))
            root.findViewById<View>(id).isVisible = !isArchived
        for (id in intArrayOf(R.id.barRewindBtn, R.id.barPauseBtn, R.id.barForwardBtn))
            root.findViewById<View>(id).isVisible = isArchived
        root.findViewById<ImageButton>(R.id.barPauseBtn).setImageResource(
            if (isPaused) R.drawable.ic_player_play else R.drawable.ic_player_pause)
    }

    companion object {
        /** How much of the width the picture gets next to the channels */
        private const val TOP_PART = 0.43f
    }
}
