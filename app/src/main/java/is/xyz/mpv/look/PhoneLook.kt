package `is`.xyz.mpv.look

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Point
import android.graphics.Rect
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.LinearLayout
import androidx.core.content.getSystemService
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import `is`.xyz.mpv.R

/**
 * The new look on a phone, which is held in both directions and used by touch. It has layouts of its
 * own (*_phone.xml). The activities aren't created again when the phone is turned, so those layouts are
 * either arranged or inflated again by the code. Televisions, tablets and the old look aren't affected.
 */
object PhoneLook {
    /** From here on it's a tablet, in dp */
    private const val MAX_WIDTH = 600

    fun isActive(context: Context) = AppLook.isNew(context) && isPhone(context)

    /** Whatever the look is */
    fun isPhone(context: Context): Boolean {
        val isTv = context.getSystemService<UiModeManager>()?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
        val features = context.packageManager
        // the width doesn't depend on how the phone is held
        return !isTv && !features.hasSystemFeature(PackageManager.FEATURE_LEANBACK) &&
                features.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN) &&
                context.resources.configuration.smallestScreenWidthDp < MAX_WIDTH
    }

    fun isLandscape(context: Context) =
        context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /** Size of the whole window, also below the system bars */
    fun getWindowSize(context: Context): Point {
        val manager = context.getSystemService<WindowManager>()!!
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
            return manager.currentWindowMetrics.bounds.let { Point(it.width(), it.height()) }
        @Suppress("DEPRECATION")
        return Point().also { manager.defaultDisplay.getRealSize(it) }
    }

    /** The holes in the screen for cameras, empty if nothing is known about them */
    fun getCameras(insets: WindowInsetsCompat): List<Rect> = insets.displayCutout?.boundingRects ?: emptyList()

    /**
     * Space that a page has to leave free. Usually everything next to a camera is left empty, but one in
     * the corner at the top right is only as high as the status bar, so it's enough to start below it.
     */
    fun getPageInsets(context: Context, insets: WindowInsetsCompat): Insets {
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
        val camera = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
        val all = Insets.max(bars, camera)
        if (camera.right <= bars.right || bars.top == 0 || !isActive(context) || !isLandscape(context))
            return all
        val size = getWindowSize(context)
        val bottom = getCameras(insets).filter { it.left > size.x / 2 }.maxOfOrNull { it.bottom } ?: return all
        if (bottom > size.y / 4)
            return all
        // pages have a margin of their own
        val top = bottom - context.resources.getDimensionPixelSize(R.dimen.phone_margin)
        return Insets.of(all.left, maxOf(all.top, top), bars.right, all.bottom)
    }

    /** Makes the margins of a screen smaller, those on a TV are too large here. Before insets are added. */
    fun reduceMargins(root: View) {
        if (!isActive(root.context))
            return
        val space = root.resources.getDimensionPixelSize(R.dimen.phone_margin)
        root.updatePadding(left = space, top = space, right = space)
        // there is no room for these next to the title when the phone is held upright
        val buttons = root.findViewById<View>(R.id.buttons) ?: return
        val header = buttons.parent as? LinearLayout ?: return
        val title = header.getChildAt(0)
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val isStacked = !isLandscape(root.context)
            if (isStacked == (header.orientation == LinearLayout.VERTICAL))
                return@addOnLayoutChangeListener
            header.orientation = if (isStacked) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            header.gravity = if (isStacked) Gravity.START else Gravity.CENTER_VERTICAL
            title.updateLayoutParams<LinearLayout.LayoutParams> {
                width = if (isStacked) ViewGroup.LayoutParams.MATCH_PARENT else 0
                weight = if (isStacked) 0f else 1f
            }
            // can't be requested during a layout
            header.post { header.requestLayout() }
        }
    }

    /** @return width that an item of a grid should have at least, 0 for a fixed number of columns */
    fun getItemWidth(context: Context, dimen: Int) =
        if (isActive(context)) context.resources.getDimensionPixelSize(dimen) else 0
}
