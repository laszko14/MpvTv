package `is`.xyz.mpv.cda

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDialog
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import `is`.xyz.mpv.R
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Updates the list of videos from the site. The site has nothing for other programs and checks that
 * it's visited by a browser, so there is one that nobody sees. It logs in the same way as the user
 * would, then cda_sync.js reads the folders.
 *
 * Only for the UI thread. An update is given up when the user leaves the screen, for example to
 * watch something.
 */
object CdaSync : VideoSync {
    enum class Failure(@param:StringRes val message: Int) {
        LOGIN(R.string.cda_sync_error_login),
        CHECK(R.string.cda_sync_error_check),
        CONNECTION(R.string.cda_sync_error_connection),
        FOLDERS(R.string.cda_sync_error_folders),
        BROWSER(R.string.cda_sync_error_browser),
        SHARE(R.string.cda_share_error),
        EMPTY(R.string.cda_share_empty),
        PRIVATE(R.string.cda_share_private),
    }

    private const val TAG = "mpv"
    private const val SITE = "https://www.cda.pl"
    private const val INTERVAL = 500L
    private const val MAX_LOGIN_TIME = 60_000L
    private const val MAX_CHECK_TIME = 25_000L
    /** Without any progress */
    private const val MAX_SCAN_TIME = 60_000L
    /** Until the right page is there, if it exists at all */
    private const val MAX_OPEN_TIME = 15_000L

    private var session: Session? = null

    override var onChange: (() -> Unit)? = null

    override var onOpenScreen: (() -> Unit)? = null

    override val isRunning get() = session != null

    override val status: String? get() = session?.getStatus()

    /** Whether the page is shown to the user, because it asks for a human */
    val isShown get() = session?.isShown == true

    override fun start(activity: AppCompatActivity) = start(activity, isVisible = false)

    private fun start(activity: AppCompatActivity, isVisible: Boolean) {
        if (session != null)
            return
        val account = CdaAccountStore.load(activity)
        val shares = CdaShare.listComplete(activity).map { it to CdaShareStore.getPassword(activity, it) }
        if (account != null || shares.isNotEmpty())
            start(Session(activity, account, shares, isNew = false), isVisible)
    }

    override fun add(activity: AppCompatActivity, share: CdaShare, password: String, choose: Boolean, isSeries: Boolean?) {
        if (session == null)
            start(Session(activity, null, listOf(share to password), isNew = true, choose, isSeries), isVisible = false)
        else
            Toast.makeText(activity, R.string.cda_share_busy, Toast.LENGTH_LONG).show()
    }

    /**
     * Tries a password for some folders of a share. Nothing is saved.
     * @param keys of the folders
     * @param onDone gets only these, not called if it fails. Then the user was already told.
     */
    internal fun unlock(activity: AppCompatActivity, share: CdaShare, keys: Collection<String>, password: String,
        onDone: (CdaSyncResult) -> Unit) {
        if (session == null)
            start(Session(activity, null, listOf(share to ""), isNew = true, choose = true,
                unlock = Unlock(keys, password, onDone)), isVisible = false)
        else
            Toast.makeText(activity, R.string.cda_share_busy, Toast.LENGTH_LONG).show()
    }

    override fun cancel() {
        session?.finish()
    }

    private fun start(new: Session, isVisible: Boolean) {
        session = new
        new.start(isVisible)
        onChange?.invoke()
    }

    /** See [unlock] */
    private class Unlock(val keys: Collection<String>, val password: String, val onDone: (CdaSyncResult) -> Unit)

    /** [OPEN] and [SCAN_SHARE] are for folders of others. */
    private enum class Step { LOGIN, SCAN, OPEN, SCAN_SHARE }

    /**
     * @param account whose folders to read, null if only the shares are needed
     * @param shares with their passwords
     * @param isNew whether the user has asked for this share, and wants to know what is wrong with it
     * @param choose see [add]
     * @param isSeries see [add]
     * @param unlock if only some folders of the share are needed
     */
    private class Session(private val activity: AppCompatActivity, private val account: CdaAccount?,
        shares: List<Pair<CdaShare, String>>, private val isNew: Boolean,
        private val choose: Boolean = false, private val isSeries: Boolean? = null,
        private val unlock: Unlock? = null) : DefaultLifecycleObserver {
        private val handler = Handler(Looper.getMainLooper())
        private val script = activity.assets.open("cda_sync.js").bufferedReader().use { it.readText() }
        /** Some only show their folders to those who are logged in */
        private val login = account ?: CdaAccountStore.load(activity)
        private val home = "$SITE/${login?.user}/folder-glowny"
        private var hasLoggedIn = account != null
        private var webView: WebView? = null
        private var window: AppCompatDialog? = null

        private var step = Step.LOGIN
        private var stepTime = 0L
        private var checkTime = 0L
        private var wasSent = false
        /** How often the page with the folders was opened after logging in */
        private var visits = 0
        /** Whether to look only into folders that have another number of videos now */
        private var checkOnly = CdaAccountStore.canCheck(activity)
        private var done = 0
        private var total = 0
        private var pages = 0
        /** As far as it's known, this grows */
        private var allPages = 0
        private var videos = 0

        private val shares = ArrayDeque(shares)
        private var added = 0
        private var removed = 0
        /** Shares that could not be read */
        private val failed = mutableListOf<CdaShare>()

        val isShown get() = window != null

        fun getStatus(): String = when {
            (step != Step.SCAN && step != Step.SCAN_SHARE) || total == 0 -> activity.getString(R.string.cda_sync_connecting)
            // everything can be in one folder with hundreds of pages
            total == 1 && allPages > 0 -> activity.getString(R.string.cda_sync_pages, pages + 1, allPages + 1, videos)
            else -> activity.getString(R.string.cda_sync_folders, done, total, videos)
        }

        fun start(isVisible: Boolean) {
            val view = try {
                createWebView()
            } catch (e: RuntimeException) {
                // not every TV has one
                Log.w(TAG, "No WebView: ${e.javaClass.simpleName}")
                // the caller isn't done yet
                handler.post { fail(Failure.BROWSER) }
                return
            }
            webView = view
            // the update ends when the screen turns off
            view.keepScreenOn = true
            activity.lifecycle.addObserver(this)
            account?.let { CdaAccountStore.prepareSession(activity, it) }
            if (isVisible) showWindow(view) else hide(view)
            stepTime = now()
            if (account != null) view.loadUrl(home) else openShare(view)
            handler.postDelayed(::check, INTERVAL)
        }

        // Window

        /** It has to be a part of the screen, otherwise the page would be paused. */
        private fun hide(view: WebView) {
            view.isFocusable = false
            view.isFocusableInTouchMode = false
            view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            view.settings.loadsImagesAutomatically = false
            val parent = activity.findViewById<ViewGroup>(android.R.id.content)
            view.translationX = 10_000f
            parent.addView(view, 0, FrameLayout.LayoutParams(1280, 720))
        }

        /** For when the site wants to see a human. */
        private fun showWindow(view: WebView) {
            val dialog = AppCompatDialog(activity, R.style.CdaWindow)
            dialog.setContentView(R.layout.dialog_cda_window)
            dialog.findViewById<FrameLayout>(R.id.page)!!.addView(view)
            dialog.setOnCancelListener { finish() }
            dialog.show()
            dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            view.requestFocus()
            window = dialog
        }

        private fun closeWindow(view: WebView) {
            val dialog = window ?: return
            window = null
            (view.parent as ViewGroup).removeView(view)
            hide(view)
            dialog.dismiss()
        }

        @SuppressLint("SetJavaScriptEnabled")
        private fun createWebView() = WebView(activity).apply {
            with (settings) {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                useWideViewPort = true
                loadWithOverviewMode = true
                // the mobile site doesn't have the folders
                userAgentString = getDesktopUserAgent(WebSettings.getDefaultUserAgent(activity))
            }
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = Client()
        }

        private inner class Client : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) =
                request.isForMainFrame && !isSite(request.url)

            /** Leaves out ads, which only make it slower. */
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val host = request.url.host.orEmpty()
                return if (ALLOWED_HOSTS.any { host == it || host.endsWith(".$it") }) null
                    else WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), "".byteInputStream())
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                checkTime = 0
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame)
                    handler.post { fail(Failure.CONNECTION) }
            }

            // without this the whole app would be closed
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                handler.post { fail(Failure.BROWSER) }
                return true
            }
        }

        // Steps

        /** Asks the page what is going on. */
        private fun check() {
            val view = webView ?: return
            val url = view.url?.let { Uri.parse(it) }
            if (url == null || !isSite(url)) {
                onAnswer("")
                return
            }
            val question = when (step) {
                Step.LOGIN -> "state()"
                Step.OPEN -> "stateAt(${JSONObject.quote(shares.first().first.path.lowercase())})"
                Step.SCAN, Step.SCAN_SHARE -> "progress()"
            }
            view.evaluateJavascript("$script;window.__mpvCda ? window.__mpvCda.$question : ''") {
                // it could have been finished in the meantime
                if (webView != null)
                    onAnswer(decode(it))
            }
        }

        private fun onAnswer(answer: String) {
            when (step) {
                Step.LOGIN -> onState(answer)
                Step.OPEN -> onShareState(answer)
                Step.SCAN, Step.SCAN_SHARE -> onProgress(answer)
            }
            if (webView != null)
                handler.postDelayed(::check, INTERVAL)
        }

        private fun onState(state: String) {
            val view = webView ?: return
            when (state) {
                "challenge" -> {
                    onChallenge()
                    return
                }
                "login" -> when {
                    !wasSent -> {
                        wasSent = true
                        view.evaluateJavascript("window.__mpvCda.login(${JSONObject.quote(login!!.user)}, " +
                                "${JSONObject.quote(login.password)})", null)
                    }
                    window != null -> {}
                    // the page after logging in doesn't tell much, this one does
                    visits == 0 -> openHome(view)
                    else -> fail(Failure.LOGIN)
                }
                "folders", "other" ->
                    if (state == "folders" && view.url?.let { Uri.parse(it).path }.equals(Uri.parse(home).path, true)) {
                        if (account != null) startScan(view) else openShare(view)
                        return
                    } else if (visits < 2) {
                        openHome(view)
                    } else if (window == null) {
                        fail(Failure.FOLDERS)
                    }
            }
            if (window == null && now() - stepTime > MAX_LOGIN_TIME)
                fail(Failure.CONNECTION)
        }

        private fun onChallenge() {
            if (checkTime == 0L)
                checkTime = now()
            // most of the time this goes away by itself
            if (window == null && now() - checkTime > MAX_CHECK_TIME)
                fail(Failure.CHECK)
        }

        private fun openShare(view: WebView) {
            step = Step.OPEN
            stepTime = now()
            done = 0
            total = 0
            pages = 0
            allPages = 0
            videos = 0
            view.loadUrl(SITE + shares.first().first.path)
        }

        private fun onShareState(state: String) {
            when (state) {
                "challenge" -> onChallenge()
                "folders" -> webView?.let(::startShareScan)
                // there is no such folder, or it's not for everyone
                "other" -> failShare(Failure.SHARE)
                "private" -> webView?.let(::logIn)
                "elsewhere" -> if (now() - stepTime > MAX_OPEN_TIME) failShare(Failure.SHARE)
                else -> if (window == null && now() - stepTime > MAX_LOGIN_TIME) fail(Failure.CONNECTION)
            }
        }

        /** For a share that can't be seen without it. Comes back to it after that. */
        private fun logIn(view: WebView) {
            if (login == null || hasLoggedIn) {
                failShare(Failure.PRIVATE)
                return
            }
            hasLoggedIn = true
            step = Step.LOGIN
            stepTime = now()
            CdaAccountStore.prepareSession(activity, login)
            view.loadUrl(home)
        }

        private fun startShareScan(view: WebView) {
            closeWindow(view)
            val (share, password) = shares.first()
            step = Step.SCAN_SHARE
            stepTime = now()
            val old = CdaList.loadAll(activity).filter { CdaShare.of(it) == share }
            val known = if (isNew || old.isEmpty()) null else JSONObject().apply {
                for (folder in old)
                    put(folder.key.removePrefix(share.prefix), folder.count)
            }
            val question = JSONObject().put("key", share.folder).put("password", password)
                .put("keepOrder", choose)
            val passwords = unlock?.run { keys.associateWith { this.password } } ?: CdaShareStore.getFolderPasswords(activity, share)
            question.put("passwords", JSONObject(passwords.mapKeys { it.key.removePrefix(share.prefix) }))
            if (unlock != null)
                question.put("only", JSONArray(unlock.keys.map { it.removePrefix(share.prefix) }))
            view.evaluateJavascript("window.__mpvCda.scan($known, $question)", null)
            onChange?.invoke()
        }

        private fun saveShare(json: JSONObject) {
            val (asked, password) = shares.first()
            // the same one can be written in several ways
            val share = json.optString("user").takeIf { it.equals(asked.user, true) }?.let { asked.copy(user = it) } ?: asked
            val (old, others) = CdaList.loadAll(activity).partition { CdaShare.of(it) == share }
            val result = CdaSyncResult.create(json, share, password, old, others.mapTo(HashSet()) { it.name })
            if (result == null) {
                failShare(Failure.SHARE)
                return
            }
            if (unlock != null) {
                finish()
                unlock.onDone(result)
                return
            }
            // the user can still enter passwords for some of them
            val canUnlock = choose && result.locked.size > 1
            if (isNew && !canUnlock && result.folders.all { it.videos.isEmpty() }) {
                if (result.locked.isNotEmpty())
                    askPassword(asked, password)
                else
                    failShare(Failure.EMPTY)
                return
            }
            if (choose) {
                finish()
                onOpenScreen?.invoke()
                CdaChoiceActivity.start(activity, share, password, result.all,
                    result.locked.mapTo(HashSet()) { it.key }, isSeries)
                return
            }
            // otherwise it's better to keep the old ones
            if (result.folders.any { it.videos.isNotEmpty() }) {
                CdaList.saveShare(activity, share, result.folders, isSeries)
                added += result.added
                removed += result.removed
            } else {
                failed += share
            }
            if (isNew) {
                // one that is wrong isn't worth keeping
                CdaShareStore.setPassword(activity, share, password)
                if (result.locked.isNotEmpty())
                    CdaChoiceActivity.showLocked(activity, result.locked.map { it.title })
            }
            nextShare()
        }

        private fun nextShare() {
            shares.removeFirst()
            val view = webView ?: return
            if (shares.isEmpty()) finishAll() else openShare(view)
        }

        /** One that can't be read must not keep the others from being updated. */
        private fun failShare(failure: Failure) {
            if (isNew) {
                fail(failure)
                return
            }
            failed += shares.first().first
            nextShare()
        }

        private fun askPassword(share: CdaShare, password: String) {
            finish()
            if (!activity.isFinishing)
                CdaShareDialog.ask(activity, share.site, share, password, activity.getString(
                    if (password.isEmpty()) R.string.cda_share_locked else R.string.cda_share_wrong_password),
                    isSeries == true)
        }

        private fun finishAll() {
            finish()
            val text = when {
                failed.isNotEmpty() -> activity.getString(R.string.cda_share_failed, failed.map { it.user }.distinct().joinToString(", "))
                added == 0 && removed == 0 -> activity.getString(R.string.cda_sync_no_changes)
                else -> activity.getString(R.string.cda_sync_done, added, removed)
            }
            Toast.makeText(activity.applicationContext, text, Toast.LENGTH_LONG).show()
        }

        private fun openHome(view: WebView) {
            visits++
            view.loadUrl(home)
        }

        private fun startScan(view: WebView) {
            CookieManager.getInstance().flush()
            closeWindow(view)
            step = Step.SCAN
            stepTime = now()
            val known = if (checkOnly) JSONObject().apply {
                for (folder in CdaList.loadAll(activity))
                    if (!folder.isForeign)
                        put(folder.key, folder.count)
            } else null
            view.evaluateJavascript("window.__mpvCda.scan($known, null)", null)
            onChange?.invoke()
        }

        private fun onProgress(answer: String) {
            val json = try {
                JSONObject(answer)
            } catch (_: JSONException) {
                // the page isn't there anymore
                fail(Failure.CONNECTION)
                return
            }
            val before = getStatus()
            // a large folder takes a while
            if (json.optInt("pages") != pages || json.optInt("done") != done || json.optInt("total") != total)
                stepTime = now()
            pages = json.optInt("pages")
            allPages = json.optInt("allPages")
            videos = json.optInt("videos")
            done = json.optInt("done")
            total = json.optInt("total")
            if (getStatus() != before)
                onChange?.invoke()
            val error = json.optString("error")
            val result = json.optJSONObject("result")
            when {
                result != null -> if (step == Step.SCAN_SHARE) saveShare(result) else save(result)
                error == "login" -> fail(Failure.LOGIN)
                error == "folders" -> if (step == Step.SCAN_SHARE) failShare(Failure.SHARE) else fail(Failure.FOLDERS)
                error.isNotEmpty() || now() - stepTime > MAX_SCAN_TIME -> fail(Failure.CONNECTION)
            }
        }

        private fun save(json: JSONObject) {
            val result = CdaSyncResult.create(json, CdaList.loadAll(activity).filterNot { it.isForeign })
            if (result == null) {
                fail(Failure.FOLDERS)
                return
            }
            CdaList.save(activity, result.folders, VideoList.ACCOUNT)
            if (result.full) {
                CdaAccountStore.onAllRead(activity)
            } else if (result.added == 0 && result.removed == 0) {
                // The user wouldn't have asked if there was nothing new
                checkOnly = false
                webView?.let(::startScan)
                return
            }
            added = result.added
            removed = result.removed
            if (shares.isEmpty()) finishAll() else webView?.let(::openShare)
        }

        private fun fail(failure: Failure) {
            if (session !== this)
                return
            Log.w(TAG, "Failed to update the list of videos: $failure")
            if (failure == Failure.LOGIN)
                CdaAccountStore.endSession(activity)
            finish()
            if (activity.isFinishing)
                return
            with (AlertDialog.Builder(activity)) {
                setTitle(if (isNew) R.string.cda_shared else R.string.cda_account)
                setMessage(failure.message)
                setPositiveButton(R.string.dialog_ok, null)
                if (failure == Failure.PRIVATE)
                    setNeutralButton(R.string.cda_account) { _, _ -> CdaAccountDialog.show(activity) { restart(isVisible = false) } }
                if (failure == Failure.CHECK || failure == Failure.LOGIN || failure == Failure.FOLDERS)
                    setNeutralButton(R.string.cda_sync_show) { _, _ ->
                        if (isNew)
                            restart(isVisible = true)
                        else
                            start(activity, isVisible = true)
                    }
                show()
            }
        }

        private fun restart(isVisible: Boolean) {
            if (CdaSync.session == null)
                start(Session(activity, null, shares, isNew, choose, isSeries, unlock), isVisible)
        }

        fun finish() {
            handler.removeCallbacksAndMessages(null)
            activity.lifecycle.removeObserver(this)
            window?.dismiss()
            window = null
            webView?.let {
                webView = null
                (it.parent as? ViewGroup)?.removeView(it)
                it.stopLoading()
                it.destroy()
            }
            if (session === this)
                session = null
            onChange?.invoke()
        }

        override fun onPause(owner: LifecycleOwner) {
            finish()
            Toast.makeText(activity.applicationContext, R.string.cda_sync_stopped, Toast.LENGTH_LONG).show()
        }
    }

    private fun now() = android.os.SystemClock.elapsedRealtime()

    private fun isSite(url: Uri) = url.scheme == "https" && (url.host == "cda.pl" || url.host?.endsWith(".cda.pl") == true)

    // the rest are the checks that ask whether you're a human
    private val ALLOWED_HOSTS = listOf("cda.pl", "2cda.pl", "cloudflare.com", "google.com", "gstatic.com",
        "recaptcha.net", "hcaptcha.com")

    /** Same as "Desktop site" in a browser */
    internal fun getDesktopUserAgent(default: String) = default.replace(Regex("\\(Linux; [^)]*\\)"), "(X11; Linux x86_64)")
        .replace(Regex(" Version/[0-9.]+"), "").replace(" Mobile ", " ")

    /** @param answer JSON of a string */
    private fun decode(answer: String?): String = try {
        JSONTokener(answer.orEmpty()).nextValue() as? String ?: ""
    } catch (_: JSONException) {
        ""
    }
}
