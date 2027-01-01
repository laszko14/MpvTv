package `is`.xyz.mpv.sync

import android.util.JsonReader
import android.util.JsonToken
import `is`.xyz.mpv.BuildConfig
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** The server has refused a request. @param reason as it calls it, e.g. "EMAIL_EXISTS" */
class SyncException(val status: Int, val reason: String) : IOException("sync server: $status $reason")

/**
 * Accounts and data on Firebase, through its REST API because the library needs Google Play services.
 * All requests are blocking. Their addresses have tokens in them, so they must not be logged.
 */
object SyncClient {
    private const val TIMEOUT = 15_000

    // Accounts need an email address. This domain can't exist, so nobody can get a message with a new password.
    private const val EMAIL_DOMAIN = "mpvtv.invalid"
    private val LOGIN = Regex("[a-z0-9][a-z0-9_-]{2,29}")
    const val MIN_PASSWORD = 6

    /** Replaced in tests */
    internal var accountUrl = "https://identitytoolkit.googleapis.com/v1/accounts"
    internal var tokenUrl = "https://securetoken.googleapis.com/v1/token"
    internal var databaseUrl = BuildConfig.SYNC_URL
    internal var key = BuildConfig.SYNC_KEY

    /** Whether this app was built with the address of a server */
    val isAvailable get() = databaseUrl.isNotEmpty() && key.isNotEmpty()

    /** @param expires when a new [token] is needed, which [refreshToken] is for */
    class Session(val uid: String, val token: String, val refreshToken: String, val expires: Long)

    /** @param changed time of the server */
    class Item(val key: String, val value: String, val changed: Long)

    /** Upper and lower case are the same. @return null if it can't be used */
    fun cleanLogin(login: String) = login.trim().lowercase().takeIf { LOGIN.matches(it) }

    fun signUp(login: String, password: String) = authenticate("signUp", login, password)

    fun signIn(login: String, password: String) = authenticate("signInWithPassword", login, password)

    private fun authenticate(action: String, login: String, password: String): Session {
        val body = JSONObject().put("email", "$login@$EMAIL_DOMAIN").put("password", password)
            .put("returnSecureToken", true)
        val json = post("$accountUrl:$action?key=$key", "application/json", body.toString())
        return parse { Session(json.getString("localId"), json.getString("idToken"),
            json.getString("refreshToken"), getExpiry(json.getString("expiresIn"))) }
    }

    fun refresh(refreshToken: String): Session {
        val json = post("$tokenUrl?key=$key", "application/x-www-form-urlencoded",
            "grant_type=refresh_token&refresh_token=${URLEncoder.encode(refreshToken, "UTF-8")}")
        return parse { Session(json.getString("user_id"), json.getString("id_token"),
            json.getString("refresh_token"), getExpiry(json.getString("expires_in"))) }
    }

    // some time is left for the request itself
    private fun getExpiry(seconds: String) = System.currentTimeMillis() + (seconds.toLong() - 120) * 1000

    /** What was changed at this time or later */
    fun load(session: Session, since: Long): List<Item> {
        val url = "${getItemsUrl(session)}&orderBy=%22s%22&startAt=$since"
        return request(url, null, null) { stream ->
            val items = mutableListOf<Item>()
            val reader = JsonReader(stream.reader())
            // it's null if there is nothing
            if (reader.peek() != JsonToken.BEGIN_OBJECT)
                return@request items
            reader.beginObject()
            while (reader.hasNext()) {
                reader.nextName()
                readItem(reader)?.let { items += it }
            }
            reader.endObject()
            items
        }
    }

    private fun readItem(reader: JsonReader): Item? {
        var key: String? = null
        var value: String? = null
        var changed = 0L
        reader.beginObject()
        while (reader.hasNext()) {
            when (reader.nextName()) {
                "k" -> key = reader.nextString()
                "v" -> value = reader.nextString()
                "s" -> changed = reader.nextLong()
                else -> reader.skipValue()
            }
        }
        reader.endObject()
        return Item(key ?: return null, value ?: return null, changed)
    }

    /** @param items keys and values by the name they're saved under */
    fun save(session: Session, items: Map<String, Pair<String, String>>) {
        val body = JSONObject()
        for ((id, item) in items)
            body.put(id, JSONObject().put("k", item.first).put("v", item.second)
                .put("s", JSONObject().put(".sv", "timestamp")))
        request("${getItemsUrl(session)}&print=silent", "application/json", body.toString(), true) {}
    }

    private fun getItemsUrl(session: Session) =
        "${databaseUrl.trimEnd('/')}/users/${session.uid}/items.json?auth=${session.token}"

    private fun post(url: String, type: String, body: String): JSONObject {
        val text = request(url, type, body) { it.reader().readText() }
        return parse { JSONObject(text) }
    }

    private fun <T> parse(block: () -> T): T = try {
        block()
    } catch (_: JSONException) {
        throw IOException("unexpected answer")
    } catch (_: NumberFormatException) {
        throw IOException("unexpected answer")
    }

    private fun <T> request(url: String, type: String?, body: String?, isPatch: Boolean = false,
        read: (InputStream) -> T): T {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT
            connection.readTimeout = TIMEOUT
            if (body != null) {
                connection.requestMethod = "POST"
                // not every version of Android knows this method
                if (isPatch)
                    connection.setRequestProperty("X-HTTP-Method-Override", "PATCH")
                connection.setRequestProperty("Content-Type", type)
                connection.doOutput = true
                connection.outputStream.use { it.write(body.toByteArray()) }
            }
            val status = connection.responseCode
            if (status !in 200..299)
                throw SyncException(status, getReason(connection))
            return connection.inputStream.use(read)
        } catch (e: IOException) {
            throw e
        } catch (e: RuntimeException) {
            // JsonReader has several kinds
            throw IOException("unexpected answer: ${e.javaClass.simpleName}")
        } finally {
            connection.disconnect()
        }
    }

    /** Some have an explanation: "WEAK_PASSWORD : Password should be..." */
    private fun getReason(connection: HttpURLConnection): String = try {
        val text = connection.errorStream?.use { it.reader().readText() }.orEmpty()
        JSONObject(text).optJSONObject("error")?.optString("message").orEmpty().substringBefore(' ')
    } catch (_: JSONException) {
        ""
    } catch (_: IOException) {
        ""
    }
}
