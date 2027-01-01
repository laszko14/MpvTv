package `is`.xyz.mpv.cda

import android.os.SystemClock
import android.util.Base64
import `is`.xyz.mpv.xtream.TitleName
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.experimental.xor

/**
 * Page of a folder on vider.info
 * @param path the folders that it's in and its own name at the end, the first one is named like the person
 */
internal class ViderPage(val path: List<String>, val folders: List<Folder>, val videos: List<CdaVideo>) {
    /** @param videos how many files are in it, without those in other folders. -1 if unknown, like [folders]. */
    class Folder(val id: String, val name: String, val folders: Int, val videos: Int)
}

/**
 * Reads the pages of vider.info, which needs no account. After about eight pages the site wants to know
 * whether a person is asking, see [LimitException]. This is not so for the files.
 */
internal object ViderClient {
    const val SITE = "https://vider.info"
    /** Who is logged in is always sent there, with an address that logs in on this one, too */
    private const val ACCOUNT_SITE = "https://vider.pl"
    private val SITES = arrayOf(SITE, ACCOUNT_SITE)

    /** The server says that there is no such page. */
    class MissingException : IOException("no such page")

    /**
     * The site gives no more pages until the user has entered the code from a picture, or for some minutes.
     * @param page what was asked for
     * @param picture address of the one with the code
     * @param jar whom it asks
     */
    class LimitException internal constructor(val page: String = "", val picture: String = "", internal val jar: Jar = guest) : IOException("the site asks for a code")

    /**
     * The site doesn't accept the account.
     * @param text what it says about that, can be empty
     */
    class LoginException(val text: String) : IOException("not logged in")

    /** @param details what was wrong with the answer, for the user to pass on. Nothing from the account is in there. */
    class AnswerException(val details: String) : IOException(details)

    /** Cookies, by them the site knows who is logged in or has entered the code. Only needed for as long as the app runs. */
    internal class Jar {
        private val sites = SITES.associateWith { mutableMapOf<String, String>() }

        @get:Synchronized
        val names get() = sites.entries.joinToString("; ") { (site, cookies) -> "$site ${cookies.keys.joinToString()}" }

        @Synchronized
        fun clear(site: String) = sites.getValue(site).clear()

        @Synchronized
        fun clear() = sites.values.forEach { it.clear() }

        /** @return the header for an address of the site */
        @Synchronized
        fun format(site: String) = sites.getValue(site).entries.joinToString("; ") { "${it.key}=${it.value}" }

        @Synchronized
        fun save(site: String, connection: HttpURLConnection) {
            val cookies = sites.getValue(site)
            // it sends the same ones several times, the last one counts. The clock of a TV can be wrong.
            val now = parseDate(connection.getHeaderField("Date").orEmpty()) ?: System.currentTimeMillis()
            for (i in generateSequence(0) { it + 1 }.takeWhile { connection.getHeaderField(it) != null }) {
                if (!connection.getHeaderFieldKey(i).equals("Set-Cookie", true))
                    continue
                val parts = connection.getHeaderField(i).split(';')
                val name = parts[0].substringBefore('=').trim()
                // some of its servers only send the date
                val expires = parts.map { it.trim() }.find { it.startsWith("expires=", true) }?.let { parseDate(it.substringAfter('=')) }
                if (parts.any { it.trim().equals("Max-Age=0", true) } || (expires != null && expires <= now))
                    cookies -= name
                else
                    cookies[name] = parts[0].substringAfter('=', "").trim()
            }
        }
    }

    /** Whether the cookies for [SITE] are from somebody who is logged in */
    @Volatile
    private var wasAccepted = false

    private val guest = Jar()
    private val account = Jar()

    /** The site doesn't know anymore who is logged in. */
    class SessionException : IOException("logged out")

    private const val USER_AGENT =
        "Mozilla/5.0 (X11; Linux x86_64; rv:140.0) Gecko/20100101 Firefox/140.0"
    private const val TIMEOUT = 15_000
    private const val MAX_TRIES = 3
    private const val MAX_PARALLEL = 8
    /** What stands for 0 to 9 in IDs */
    private const val DIGITS = "mnxse815cv"
    private const val MAX_WAIT = 2000L
    private const val MAX_TITLE = 1000
    private const val MAX_PICTURE = 2_000_000
    private val PICTURE = Regex("<img\\s+src=\"(/streaming/[^\"]{1,200})\"")
    private val LOGGED_OUT = Regex("<head[^>]* data-logged=\"0?\"")
    private val TAG = Regex("<[^>]*>")
    private const val MAX_MESSAGE = 200
    private const val MAX_REDIRECTS = 5
    private const val CODE_FIELD = "name=\"captcha\""
    // there is nothing in the address that says for how long it works
    private const val LIFETIME = 12 * 3600_000L

    private val PATH = Regex("underLogoHeaderText['\"]>\\s*<a [^>]*><span itemprop=\"name\">([^<]*)</span>")
    private const val ITEM = "<p class=\"title\">"
    private val ITEM_LINK = Regex("^\\s*<a href=\"/(dir/\\+d|vid/\\+f)([0-9a-z]{1,20})\"[^>]*>([^<]*)</a>")
    private val COUNTS = Regex("Katalogów:\\s*(\\d+)\\s*/\\s*Plików:\\s*(\\d+)")
    private val DURATION = Regex("class=\"duration\">\\s*(?:(\\d+):)?(\\d+):(\\d+)\\s*<")
    private val TIME = Regex("<time\\s+datetime=\"(\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d)")
    private val ENTITY = Regex("&(?:#(\\d{1,7})|#x([0-9a-fA-F]{1,6})|([a-z]+));")
    private val ENTITIES = mapOf("quot" to "\"", "apos" to "'", "lt" to "<", "gt" to ">", "amp" to "&", "nbsp" to " ")

    private val LANGUAGE = Regex("(?:[\\s,._-]+(?:lektor|dubbing)(?:\\s+(?:pl|ivo))?)+\\s*$", RegexOption.IGNORE_CASE)
    private val YEARS = Regex("\\(((?:19|20)\\d\\d)\\s*[-–]\\s*(?:(?:19|20)\\d\\d)?\\s*\\)")
    private val SEASON = Regex("(?:sezon|season|seria|series|s)[\\s.]*(\\d{1,2})(?!\\d).*", RegexOption.IGNORE_CASE)

    fun getAddress(folder: String) = "$SITE/dir/+d$folder"

    /**
     * Blocks. Any failure is an [IOException], a [SessionException] if it's necessary to log in again.
     * With an account this is read in another way, see [ViderTree]. If that fails it works like without one.
     */
    fun getPage(folder: String): ViderPage {
        if (!isLoggedIn || problem != null)
            return getGuestPage(folder)
        val error = try {
            return getAccountPage(folder)
        } catch (e: IOException) {
            // if others could be read then it's not because of the account
            if (e is LimitException || e is SessionException || hasFiles || Thread.currentThread().isInterrupted)
                throw e
            e
        }
        val page = getGuestPage(folder)
        // so it was because of the account
        problem = (error as? AnswerException)?.details ?: error.javaClass.simpleName
        return page
    }

    private fun getGuestPage(folder: String) =
        parsePage(retry { readPage(getAddress(folder), guest) { ITEM_START in it } })

    /** Those that were read since the user has started something */
    private val trees = mutableListOf<ViderTree>()
    /** Whether the account was good for the files of a folder since then */
    @Volatile
    private var hasFiles = false
    /** Changes each time somebody logs in */
    @Volatile
    private var loginCount = 0

    /** How many folders can be read at the same time. Only who is logged in gets as many as wanted. */
    val parallel get() = if (isLoggedIn && problem == null) MAX_PARALLEL else 1

    private fun getAccountPage(folder: String): ViderPage {
        val tree = synchronized(trees) { trees.find { folder in it } } ?: getTree(folder)
        val videos = if (tree.countFiles(folder) == 0) emptyList() else {
            val data = requestData("directory/directory_data/get/${encode(tree.user)}/$folder", "files") {
                it.optJSONObject("data")?.takeIf { data -> data.has("data") }
            }
            hasFiles = true
            ViderTree.parseVideos(data.opt("data"))
        }
        return tree.createPage(folder, videos)
    }

    private fun getTree(folder: String): ViderTree {
        // the address of the folder doesn't say whose it is
        val user = requestData("people/get_container_dir/$folder", "person") {
            it.optJSONObject("people_data")?.optString("userLogin")?.ifEmpty { null }
        }
        val tree = ViderTree(user, requestData("directory/directory_data/get_tree/${encode(user)}", "tree") { it.optJSONObject("data") })
        if (folder !in tree)
            throw AnswerException(if (tree.isEmpty) "tree: empty" else "tree: no such folder")
        synchronized(trees) { trees += tree }
        return tree
    }

    private fun describe(json: JSONObject): String = json.keys().asSequence().take(8).joinToString { name ->
        when (val value = json.opt(name)) {
            is JSONObject -> name + value.keys().asSequence().take(8).joinToString(prefix = "{", postfix = "}")
            is JSONArray -> "$name[${value.length()}]"
            else -> name
        }
    }

    private fun encode(text: String) = URLEncoder.encode(text, "UTF-8").replace("+", "%20")

    /**
     * Blocks. Asks for what the scripts of the site need if somebody is logged in.
     * @param name what it's called if something is wrong with it
     * @param find takes what is needed from the answer, null if that isn't there
     */
    private fun <T : Any> requestData(path: String, name: String, find: (JSONObject) -> T?): T = retry {
        val login = loginCount
        open("$ACCOUNT_SITE/$path", referrer = "$ACCOUNT_SITE/", isScript = true, jar = account) { connection ->
            val text = readText(connection)
            // the code can only be sent to a page
            findLimit("$ACCOUNT_SITE/", text, account)?.let { throw it }
            val type = "$name: ${connection.responseCode} ${connection.contentType.orEmpty().substringBefore(';')}"
            val json = parseAnswer(text) ?: throw AnswerException("$type, ${text.length}")
            val response = json.optJSONObject("response")
            if (!isTrue(json.optString("success", "true"))) {
                if ("zalogowan" in response?.optString("info").orEmpty()) {
                    // another thread can have logged in again in the meantime
                    if (login == loginCount)
                        isLoggedIn = false
                    throw SessionException()
                }
                throw AnswerException("$type, success=false")
            }
            // only the names, what is in there is nobody's business
            response?.let(find) ?: throw AnswerException("$type, " + describe(response ?: json))
        }
    }

    /** Blocks, see [VideoSite.getVideo] */
    fun getVideo(url: CdaUrl): CdaVideo {
        val page = getPlayerPage(url)
        val title = unescape(findValue(page, "file-name")).trim()
        if (title.isEmpty())
            throw IOException("no title")
        return CdaVideo(url, cleanTitle(title.take(MAX_TITLE)),
            (findValue(page, "duration").toLongOrNull() ?: 0).coerceIn(0, 1_000_000) * 1000)
    }

    /**
     * Blocks. The pages of the site can fail for a long time while the files work, so the page with the
     * player is only asked if the address can't be found without it.
     */
    fun requestLink(url: CdaUrl): CdaLink {
        val file = try {
            findFile(createAddress(url.id) ?: throw IOException("unknown ID"))
        } catch (_: IOException) {
            if (Thread.currentThread().isInterrupted)
                throw IOException("cancelled")
            findFile(decodeAddress(findValue(getPlayerPage(url), "video-url")))
        }
        return CdaLink(file, SystemClock.elapsedRealtime() + LIFETIME, "$SITE/")
    }

    /** The ID is the number of the file with other characters for the digits. */
    internal fun createAddress(id: String): String? {
        val number = decodeId(id)
        return if (number.isEmpty()) null else "https://stream.vider.info/video/$number/v.mp4?uid=0"
    }

    /** @return the number of a folder or file, empty if this can't be an ID */
    fun decodeId(id: String) = id.map { DIGITS.indexOf(it) }.let { if (-1 in it) "" else it.joinToString("") }

    /** Opposite of [decodeId] */
    fun encodeId(number: String) = if (number.all { it in '0'..'9' }) number.map { DIGITS[it - '0'] }.joinToString("") else ""

    /** Blocks. The address redirects to the file, which is done here because that often fails, too. */
    private fun findFile(address: String): String = retry {
        open(address) { connection ->
            val code = connection.responseCode
            val file = when {
                code in 300..399 -> URL(URL(address), connection.getHeaderField("Location").orEmpty()).toString()
                // there is an empty page if the file doesn't exist
                code in 200..299 && connection.contentType.orEmpty().startsWith("video/") -> address
                else -> throw IOException("no file, server answered $code")
            }
            if (!isSite(file))
                throw IOException("no address for this video")
            file
        }
    }

    private fun getPlayerPage(url: CdaUrl) = request("$SITE/embed/video/${url.id}") { "data-video-url=" in it }

    private fun findValue(page: String, name: String) =
        page.substringAfter("data-$name=\"", "").substringBefore('"')

    /** The player on the page does the same: the text is reversed, and there are five letters around the address. */
    internal fun decodeAddress(text: String): String {
        val bytes = try {
            Base64.decode(text.reversed(), Base64.DEFAULT)
        } catch (_: IllegalArgumentException) {
            throw IOException("unknown address")
        }
        val address = String(ByteArray(bytes.size) { bytes[it] xor 7 }).drop(5).dropLast(5)
        if (!isSite(address))
            throw IOException("unknown address")
        return address
    }

    private fun isSite(address: String) = Regex("https://([a-z0-9-]+\\.)*vider\\.(info|pl)/\\S+").matches(address)

    /** @return null if it's an address of something else, like a file */
    private fun findSite(address: String) = SITES.find { address.startsWith("$it/") }

    // Folders

    /** Ends the head of every page of a folder, also an empty one. The one that says that there is none doesn't have it. */
    private const val ITEM_START = "underLogoHeaderText"

    internal fun parsePage(html: String): ViderPage {
        val path = PATH.findAll(html).map { unescape(it.groupValues[1]).trim() }.toList()
        val folders = mutableListOf<ViderPage.Folder>()
        val videos = mutableListOf<CdaVideo>()
        for (text in html.split(ITEM).drop(1)) {
            val (type, id, title) = (ITEM_LINK.find(text) ?: continue).destructured
            val name = unescape(title).trim().take(MAX_TITLE).ifEmpty { id }
            if (type == "dir/+d") {
                val counts = COUNTS.find(text)?.groupValues
                folders.add(ViderPage.Folder(id, name, counts?.get(1)?.toIntOrNull() ?: -1, counts?.get(2)?.toIntOrNull() ?: -1))
            } else {
                videos.add(CdaVideo(CdaUrl(id, VideoSite.VIDER), cleanTitle(name),
                    DURATION.find(text)?.let(::parseDuration) ?: 0, TIME.find(text)?.let { parseTime(it.groupValues[1]) } ?: 0))
            }
        }
        return ViderPage(path, folders.distinctBy { it.id }, videos.distinctBy { it.url })
    }

    private fun parseDuration(match: MatchResult): Long {
        val (hours, minutes, seconds) = match.groupValues.drop(1).map { it.toLongOrNull() ?: 0 }
        return (hours * 3600 + minutes * 60 + seconds) * 1000
    }

    /** @return in seconds */
    private fun parseTime(text: String) = try {
        val format = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.ROOT)
        format.timeZone = TimeZone.getTimeZone("UTC")
        (format.parse(text)?.time ?: 0) / 1000
    } catch (_: ParseException) {
        0
    }

    internal fun unescape(text: String) = ENTITY.replace(text) { match ->
        val (number, hex, name) = match.destructured
        val code = number.toIntOrNull() ?: hex.toIntOrNull(16)
        if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else ENTITIES[name] ?: match.value
    }

    /** What is after the number of an episode would be taken for its title. For movies [TitleName] takes care of it. */
    internal fun cleanTitle(title: String) =
        if (CdaTitle.parseEpisode(title) == null) title else title.replace(LANGUAGE, "").ifEmpty { title }

    /**
     * What to call a folder. Those with a season are in one with the name of the series.
     * @param path see [ViderPage.path]
     */
    fun createName(path: List<String>): String {
        val name = path.lastOrNull().orEmpty()
        val season = SEASON.matchEntire(name) ?: return cleanName(name)
        val series = path.drop(1).dropLast(1).lastOrNull { SEASON.matchEntire(it) == null } ?: return name
        return "${cleanName(series)} Sezon ${season.groupValues[1]}"
    }

    /** The year in which a series has begun is enough to find it. */
    private fun cleanName(name: String) = name.replace(LANGUAGE, "").replace(YEARS, "($1)").trim().ifEmpty { name }

    // Requests

    /** What the site has said about it on the last page */
    @Volatile
    var isLoggedIn = false
        private set

    private fun readText(connection: HttpURLConnection): String {
        val stream = if (connection.responseCode >= 400) connection.errorStream else connection.inputStream
        return stream?.use { it.bufferedReader().readText() }.orEmpty()
    }

    /** Every page says at its beginning whether somebody is logged in, also those with an error. */
    private fun updateLogin(html: String) {
        if ("data-logged=" in html)
            isLoggedIn = !isLoggedOut(html)
    }

    internal fun isLoggedOut(html: String) = LOGGED_OUT.containsMatchIn(html)

    /**
     * Blocks. Does what the button on the site does. Any failure is an [IOException], a [LoginException]
     * if the account is the reason, a [LimitException] if it wants a code before.
     */
    fun logIn(user: CdaAccount) {
        // who is logged in already gets sent away from this site. Without that the cookies stay, it could
        // know by them that a code was entered.
        if (wasAccepted)
            account.clear(SITE)
        wasAccepted = false
        val form = JSONObject().put("email_login", user.user).put("password_login", user.password)
            .put("remember_login", 1).put("provider_login", "")
        open("$SITE/account/signin_set", form.toString(), isScript = true, jar = account) { connection ->
            val text = readText(connection)
            // the code can only be sent to a page
            findLimit("$SITE/", text, account)?.let { throw it }
            checkAnswer(text, "${connection.responseCode} ${connection.contentType.orEmpty().substringBefore(';')}")
        }
        wasAccepted = true
        // this goes to the other site, which has to know it as well
        isLoggedIn = false
        var address = "$SITE/"
        for (i in 1..MAX_REDIRECTS) {
            address = open(address, jar = account) { connection ->
                val text = readText(connection)
                // the address has the account in it
                findLimit("${findSite(address)}/", text, account)?.let { throw it }
                updateLogin(text)
                if (connection.responseCode in 300..399) findTarget(connection) else ""
            }
            if (findSite(address) == null)
                break
        }
        if (!isLoggedIn)
            throw AnswerException("session: ${account.names}")
        loginCount++
    }

    private fun isTrue(value: String) = value.lowercase() in arrayOf("true", "1")

    /** @return null if it's something else, like a page */
    private fun parseAnswer(answer: String) = try {
        // errors of the server can be in front of it
        if ("<html" in answer) null else JSONObject(answer.substring(answer.indexOf('{').coerceAtLeast(0)))
    } catch (_: JSONException) {
        null
    }

    /** @param type what to say about it if it isn't known */
    private fun checkAnswer(answer: String, type: String) {
        val json = parseAnswer(answer) ?: throw AnswerException("login: $type, ${answer.length}")
        if (isTrue(json.optString("success")))
            return
        val text = json.optJSONObject("response")?.optString("info").orEmpty()
        throw LoginException(unescape(text.replace(TAG, " ")).trim().take(MAX_MESSAGE))
    }

    fun endSession() {
        account.clear()
        isLoggedIn = false
    }

    /**
     * Why pages are read without the account although somebody is logged in, null if they aren't.
     * Nothing from the account is in there.
     */
    @Volatile
    var problem: String? = null
        private set

    /** To be called when the user starts something new, then pages are tried with the account again. */
    fun resetProblem() {
        problem = null
        hasFiles = false
        synchronized(trees) { trees.clear() }
    }

    /**
     * A page for everybody. Who is logged in may get another one, then it's asked for without the account.
     * @param isValid whether the page is what it should be
     */
    private fun request(address: String, isValid: (String) -> Boolean): String {
        if (isLoggedIn) {
            try {
                return readPage(address, account, isValid)
            } catch (e: IOException) {
                if (e is LimitException || Thread.currentThread().isInterrupted)
                    throw e
            }
        }
        return retry { readPage(address, guest, isValid) }
    }

    /** Blocks. Goes where the site sends it to. */
    private fun readPage(address: String, jar: Jar, isValid: (String) -> Boolean): String {
        var next = address
        for (i in 0..MAX_REDIRECTS) {
            val (page, target) = open(next, jar = jar) { connection ->
                val code = connection.responseCode
                val text = readText(connection)
                if (jar === account)
                    updateLogin(text)
                if (code == HttpURLConnection.HTTP_NOT_FOUND)
                    throw findLimit(next, text, jar) ?: MissingException()
                if (code !in 300..399) {
                    if (code != HttpURLConnection.HTTP_OK)
                        throw AnswerException("page: $code")
                    if (!isValid(text))
                        throw MissingException()
                    text to ""
                } else {
                    null to findTarget(connection)
                }
            }
            if (page != null)
                return page
            if (findSite(target) == null)
                throw AnswerException("page: redirect to ${target.substringAfter("://").substringBefore('/').take(50)}")
            next = target
        }
        throw AnswerException("page: redirects")
    }

    /** Browsers know that there's always encryption on this site, whatever it says. */
    private fun findTarget(connection: HttpURLConnection) =
        URL(connection.url, connection.getHeaderField("Location").orEmpty()).toString().replaceFirst(Regex("^http:"), "https:")

    /** The page with the code is also the one for what doesn't exist, only the form tells them apart. */
    private fun findLimit(address: String, html: String, jar: Jar): LimitException? {
        if (CODE_FIELD !in html)
            return null
        // the logo is there too, the one with the code is right before the field
        val picture = PICTURE.findAll(html.substringBefore(CODE_FIELD)).lastOrNull()
        return LimitException(address, picture?.let { findSite(address) + unescape(it.groupValues[1]) }.orEmpty(), jar)
    }

    /** Blocks. @return the picture with the code */
    fun loadPicture(limit: LimitException): ByteArray = open(limit.picture, referrer = limit.page, jar = limit.jar) { connection ->
        if (connection.responseCode != HttpURLConnection.HTTP_OK)
            throw IOException("server answered ${connection.responseCode}")
        val bytes = connection.inputStream.use { input ->
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (out.size() <= MAX_PICTURE) {
                val count = input.read(buffer)
                if (count == -1)
                    break
                out.write(buffer, 0, count)
            }
            out.toByteArray()
        }
        if (bytes.size > MAX_PICTURE)
            throw IOException("too large")
        bytes
    }

    /** Blocks. Whether the [code] was right shows the next page that is asked for. */
    fun sendCode(limit: LimitException, code: String) {
        val text = "captcha=" + URLEncoder.encode(code, "UTF-8")
        open(limit.page, text, limit.page, jar = limit.jar) { connection ->
            if (connection.responseCode >= 500)
                throw IOException("server answered ${connection.responseCode}")
        }
    }

    private fun parseDate(text: String): Long? = try {
        SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US).parse(text.replace('-', ' '))?.time
    } catch (_: ParseException) {
        null
    }

    private fun <T> retry(action: () -> T): T {
        for (i in 1..MAX_TRIES) {
            try {
                return action()
            } catch (e: IOException) {
                if (i == MAX_TRIES || e is MissingException || e is LimitException || e is SessionException)
                    throw e
            }
            try {
                Thread.sleep((i * 300L).coerceAtMost(MAX_WAIT))
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("cancelled", e)
            }
        }
        throw IOException()
    }

    /**
     * A connection that has worked is used again, so that not every page needs a new one.
     * @param form sent if not null
     * @param isScript whether it's what the scripts of the site ask for, then the form and the answer are JSON
     */
    private fun <T> open(address: String, form: String? = null, referrer: String = "$SITE/", isScript: Boolean = false,
        jar: Jar = guest, action: (HttpURLConnection) -> T): T {
        val connection = URL(address).openConnection() as HttpURLConnection
        var isGood = false
        try {
            with (connection) {
                connectTimeout = TIMEOUT
                readTimeout = TIMEOUT
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Referer", referrer)
                // those of the files need none
                val site = findSite(address)
                if (site != null) {
                    val text = jar.format(site)
                    if (text.isNotEmpty())
                        setRequestProperty("Cookie", text)
                }
                if (isScript) {
                    setRequestProperty("Accept", "application/json, text/javascript, */*; q=0.01")
                    setRequestProperty("X-Requested-With", "XMLHttpRequest")
                }
                if (form != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", if (isScript) "application/json" else "application/x-www-form-urlencoded")
                    outputStream.use { it.write(form.toByteArray()) }
                }
                if (site != null)
                    jar.save(site, this)
            }
            return action(connection).also { isGood = connection.responseCode == HttpURLConnection.HTTP_OK }
        } finally {
            // the next try should have the chance to reach another server
            if (!isGood)
                connection.disconnect()
        }
    }
}
