package `is`.xyz.mpv.look

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.Shader
import androidx.core.graphics.scale
import com.bumptech.glide.Glide
import `is`.xyz.mpv.cover.CustomCovers
import `is`.xyz.mpv.xtream.TitleIndexer
import `is`.xyz.mpv.xtream.TitleStore
import `is`.xyz.mpv.xtream.TmdbClient
import `is`.xyz.mpv.xtream.XtreamItem
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Makes what [BackdropView] shows. Everything here blocks. */
object BackdropArt {
    private const val WIDTH = 960
    private const val HEIGHT = 540
    private const val TIMEOUT = 20L

    /** @param model a wide picture, null if it can't be loaded */
    fun fromPicture(context: Context, model: Any): BackdropView.Art? = load(context, model, WIDTH, HEIGHT) { source ->
        create(context, source)
    }

    /** @param model a cover, of which only something blurred is left */
    fun fromCover(context: Context, model: Any): BackdropView.Art? = load(context, model, 90, 135) { source ->
        // the part that is seen
        var picture = Bitmap.createBitmap(30, 17, Bitmap.Config.ARGB_8888)
        Canvas(picture).drawBitmap(source, getCrop(source), Rect(0, 0, 30, 17), Paint(Paint.FILTER_BITMAP_FLAG))
        // in one step the pixels would be seen
        while (picture.width < WIDTH / 2)
            picture = picture.scale(picture.width * 2, picture.height * 2)
        create(context, picture)
    }

    /** @return the picture of a title, or its cover if there is none */
    fun fromTitle(context: Context, item: XtreamItem): BackdropView.Art? {
        val picture = try {
            TitleIndexer.getBackdrop(context, item)
        } catch (_: IOException) {
            ""
        }
        if (picture.isNotEmpty())
            fromPicture(context, TmdbClient.getBackdropUrl(picture))?.let { return it }
        return fromTitleCover(context, item)
    }

    fun fromTitleCover(context: Context, item: XtreamItem): BackdropView.Art? {
        CustomCovers.get(context, item)?.let { file -> fromCover(context, file)?.let { return it } }
        val poster = TitleStore.get(context)[item]?.poster.orEmpty()
        val urls = listOfNotNull(item.cover, if (poster.isEmpty()) null else TmdbClient.getPosterUrl(poster))
        // same as CoverAdapter.loadCover
        return (if (item.isCorrected) urls.reversed() else urls).firstNotNullOfOrNull { fromCover(context, it) }
    }

    private fun <T> load(context: Context, model: Any, width: Int, height: Int, use: (Bitmap) -> T): T? {
        val manager = Glide.with(context.applicationContext)
        // it's drawn on another bitmap, which hardware bitmaps don't support
        val target = manager.asBitmap().load(model).disallowHardwareConfig().centerInside().submit(width, height)
        return try {
            use(target.get(TIMEOUT, TimeUnit.SECONDS))
        } catch (_: ExecutionException) {
            null
        } catch (_: TimeoutException) {
            null
        } catch (_: CancellationException) {
            null
        } finally {
            manager.clear(target)
        }
    }

    private fun create(context: Context, source: Bitmap): BackdropView.Art {
        val picture = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(picture)
        canvas.drawBitmap(source, getCrop(source), Rect(0, 0, WIDTH, HEIGHT), Paint(Paint.FILTER_BITMAP_FLAG))
        val colors = getColors(picture)
        if (AppLook.isNew(context)) {
            // for the clock and the buttons on it
            canvas.drawPaint(Paint().apply {
                shader = LinearGradient(0f, 0f, 0f, HEIGHT * 0.45f, 0xB0101218.toInt(), 0x00101218, Shader.TileMode.CLAMP)
            })
            fade(canvas, LinearGradient(0f, 0f, WIDTH * 0.5f, 0f,
                intArrayOf(Color.TRANSPARENT, 0x60000000, Color.BLACK), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP))
            fade(canvas, LinearGradient(0f, HEIGHT * 0.5f, 0f, HEIGHT.toFloat(),
                intArrayOf(Color.BLACK, 0x70000000, Color.TRANSPARENT), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP))
        }
        return BackdropView.Art(picture, colors)
    }

    private fun fade(canvas: Canvas, gradient: Shader) = canvas.drawPaint(Paint().apply {
        shader = gradient
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
    })

    /** @return the middle, with the shape that is needed */
    private fun getCrop(source: Bitmap): Rect {
        val height = source.width * HEIGHT / WIDTH
        if (height <= source.height) {
            // faces and such tend to be in the upper part
            val top = (source.height - height) / 3
            return Rect(0, top, source.width, top + height)
        }
        val width = source.height * WIDTH / HEIGHT
        val left = (source.width - width) / 2
        return Rect(left, 0, left + width, source.height)
    }

    /** @return average of each quarter, dark enough for white text */
    private fun getColors(source: Bitmap): IntArray {
        val size = 16
        // halving it avoids that most pixels are skipped
        var small = source
        while (small.width > size * 2 && small.height > size * 2)
            small = small.scale(small.width / 2, small.height / 2)
        val pixels = IntArray(size * size)
        small.scale(size, size).getPixels(pixels, 0, size, 0, 0, size, size)
        return IntArray(4) { corner ->
            val left = corner % 2 * size / 2
            val top = corner / 2 * size / 2
            val sum = FloatArray(3)
            var weight = 0f
            for (y in top until top + size / 2) {
                for (x in left until left + size / 2) {
                    val pixel = pixels[y * size + x]
                    // a picture can be transparent
                    val alpha = Color.alpha(pixel) / 255f
                    sum[0] += Color.red(pixel) * alpha
                    sum[1] += Color.green(pixel) * alpha
                    sum[2] += Color.blue(pixel) * alpha
                    weight += alpha
                }
            }
            if (weight == 0f)
                return@IntArray 0xFF22252E.toInt()
            val hsv = FloatArray(3)
            Color.RGBToHSV((sum[0] / weight).toInt(), (sum[1] / weight).toInt(), (sum[2] / weight).toInt(), hsv)
            hsv[1] = (hsv[1] * 1.3f).coerceAtMost(0.8f)
            hsv[2] = (hsv[2] * 0.6f).coerceIn(0.14f, 0.33f)
            Color.HSVToColor(hsv)
        }
    }
}
