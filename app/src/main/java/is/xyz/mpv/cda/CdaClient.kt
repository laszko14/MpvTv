package `is`.xyz.mpv.cda

import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Address of a video file, which works only for a limited time
 * @param deadline when it stops working, compare to [SystemClock.elapsedRealtime]
 */
class CdaLink(val address: String, private val deadline: Long) {
    /** @param time for how long it's still needed, in ms */
    fun isUsableFor(time: Long) = SystemClock.elapsedRealtime() + time < deadline
}

/** Asks cda.pl for the address of a video file, the same way as the player on its pages does. */
object CdaClient {
    // Depends on this: others are sent to the mobile page or get a stream instead of a file.
    private const val USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64; rv:140.0) Gecko/20100101 Firefox/140.0"
    private const val TIMEOUT = 10_000
    private const val DEFAULT_LIFETIME = 3600L // seconds

    private val PLAYER_DATA = Regex("player_data=(?:\"([^\"]+)\"|'([^']+)')")
    private val EXPIRY = Regex("/([12][0-9]{9})/")

    private val executor = Executors.newCachedThreadPool()

    /**
     * Blocks until there is an address, any failure is an [IOException].
     * @param isCancelled asked regularly, since the user may not want to wait for a slow connection
     */
    fun getLink(url: CdaUrl, isCancelled: () -> Boolean): CdaLink {
        val request = executor.submit<CdaLink> { requestLink(url) }
        while (true) {
            try {
                return request.get(100, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                if (isCancelled())
                    throw IOException("cancelled")
            } catch (e: ExecutionException) {
                throw IOException(e.cause?.message, e.cause)
            }
        }
    }

    private fun requestLink(url: CdaUrl): CdaLink {
        val page = request(url, null)
        val data = PLAYER_DATA.find(page)?.groupValues?.drop(1)?.first { it.isNotEmpty() }
            ?: throw IOException("no player on the page")
        try {
            val video = JSONObject(unescape(data)).getJSONObject("video")
            val time = video.getLong("ts")
            val quality = findBestQuality(video.getJSONObject("qualities"))
            val question = JSONObject()
                .put("jsonrpc", "2.0").put("method", "videoGetLink").put("id", 2)
                .put("params", JSONArray().put(url.id).put(quality).put(time)
                    .put(video.getString("hash2")).put(JSONObject()))
            val result = JSONObject(request(url, question.toString())).getJSONObject("result")
            var address = result.optString("resp")
            // the player can't open DASH, the same video is there as HLS too
            if (".mpd" in address)
                address = video.optString("manifest_apple")
            if (result.optString("status") != "ok" || !address.startsWith("https://"))
                throw IOException("no address for this video")
            // The clock of a TV can be wrong, so only that of the server is used
            val lifetime = EXPIRY.find(address)?.let { it.groupValues[1].toLong() - time }
                ?: DEFAULT_LIFETIME
            return CdaLink(address, SystemClock.elapsedRealtime() + lifetime * 1000)
        } catch (e: JSONException) {
            throw IOException("unknown answer", e)
        }
    }

    /** @param qualities such as "720p" to the name that the server has for it */
    private fun findBestQuality(qualities: JSONObject): String {
        val best = qualities.keys().asSequence()
            .filter { it.removeSuffix("p").toIntOrNull() != null }
            .maxByOrNull { it.removeSuffix("p").toInt() } ?: throw IOException("no known quality")
        return qualities.getString(best)
    }

    private fun unescape(text: String) = text.replace("&quot;", "\"").replace("&#039;", "'")
        .replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")

    /** @param question sent as JSON if not null */
    private fun request(url: CdaUrl, question: String?): String {
        val connection = URL(url.page).openConnection() as HttpURLConnection
        try {
            with (connection) {
                connectTimeout = TIMEOUT
                readTimeout = TIMEOUT
                setRequestProperty("User-Agent", USER_AGENT)
                if (question != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("X-Requested-With", "XMLHttpRequest")
                    outputStream.use { it.write(question.toByteArray()) }
                }
                if (responseCode != HttpURLConnection.HTTP_OK)
                    throw IOException("server answered $responseCode")
                return inputStream.use { it.bufferedReader().readText() }
            }
        } finally {
            connection.disconnect()
        }
    }
}
