package `is`.xyz.mpv.xtream

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * Ratings from the files that IMDb offers for personal and non-commercial use.
 * See https://developer.imdb.com/non-commercial-datasets/
 */
object ImdbRatings {
    private const val TIMEOUT = 30_000

    /** Replaced in tests */
    internal var address = "https://datasets.imdbws.com/title.ratings.tsv.gz"

    /**
     * Downloads about 9 MB, of which only the wanted lines are kept.
     * @param waitWhilePaused called often
     * @return average rating and number of votes
     */
    fun load(ids: Set<String>, waitWhilePaused: () -> Unit): Map<String, Pair<Float, Int>> {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = TIMEOUT
        connection.readTimeout = TIMEOUT
        try {
            if (connection.responseCode != 200)
                throw IOException("HTTP ${connection.responseCode}")
            val out = HashMap<String, Pair<Float, Int>>()
            GZIPInputStream(connection.inputStream, 1 shl 16).bufferedReader().useLines { lines ->
                var count = 0
                for (line in lines) {
                    if (++count % 10_000 == 0)
                        waitWhilePaused()
                    // ID, average, votes
                    val end = line.indexOf('\t')
                    if (end == -1)
                        continue
                    val id = line.substring(0, end)
                    if (id !in ids)
                        continue
                    val parts = line.split('\t')
                    val rating = parts.getOrNull(1)?.toFloatOrNull() ?: continue
                    out[id] = rating to (parts.getOrNull(2)?.toIntOrNull() ?: 0)
                }
            }
            return out
        } finally {
            connection.disconnect()
        }
    }
}
