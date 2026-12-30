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
object CdaSync {
    enum class Failure(@param:StringRes val message: Int) {
        LOGIN(R.string.cda_sync_error_login),
        CHECK(R.string.cda_sync_error_check),
        CONNECTION(R.string.cda_sync_error_connection),
        FOLDERS(R.string.cda_sync_error_folders),
        BROWSER(R.string.cda_sync_error_browser),
    }

    private const val TAG = "mpv"
    private const val SITE = "https://www.cda.pl"
    private const val INTERVAL = 500L
    private const val MAX_LOGIN_TIME = 60_000L
    private const val MAX_CHECK_TIME = 25_000L
    /** Without any progress */
    private const val MAX_SCAN_TIME = 60_000L

    private var session: Session? = null

    /** Called when something about the update has changed, or the list */
    var onChange: (() -> Unit)? = null

    val isRunning get() = session != null

    /** What to show about the update, null for nothing */
    val status: String? get() = session?.getStatus()

    /** Only called when the user asks for it, this is a lot of work for a TV. */
    fun start(activity: AppCompatActivity) = start(activity, isVisible = false)

    private fun start(activity: AppCompatActivity, isVisible: Boolean) {
        if (session != null)
            return
        val account = CdaAccountStore.load(activity) ?: return
        val new = Session(activity, account)
        session = new
        new.start(isVisible)
        onChange?.invoke()
    }

    private enum class Step { LOGIN, SCAN }

    private class Session(private val activity: AppCompatActivity, private val account: CdaAccount) : DefaultLifecycleObserver {
        private val handler = Handler(Looper.getMainLooper())
        private val script = activity.assets.open("cda_sync.js").bufferedReader().use { it.readText() }
        private val home = "$SITE/${account.user}/folder-glowny"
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

        fun getStatus(): String = if (step == Step.SCAN && total > 0)
            activity.getString(R.string.cda_sync_folders, done, total)
        else
            activity.getString(R.string.cda_sync_connecting)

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
            activity.lifecycle.addObserver(this)
            CdaAccountStore.prepareSession(activity, account)
            if (isVisible) showWindow(view) else hide(view)
            view.loadUrl(home)
            stepTime = now()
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
            val question = if (step == Step.SCAN) "progress" else "state"
            view.evaluateJavascript("$script;window.__mpvCda ? window.__mpvCda.$question() : ''") {
                // it could have been finished in the meantime
                if (webView != null)
                    onAnswer(decode(it))
            }
        }

        private fun onAnswer(answer: String) {
            when (step) {
                Step.LOGIN -> onState(answer)
                Step.SCAN -> onProgress(answer)
            }
            if (webView != null)
                handler.postDelayed(::check, INTERVAL)
        }

        private fun onState(state: String) {
            val view = webView ?: return
            when (state) {
                "challenge" -> {
                    if (checkTime == 0L)
                        checkTime = now()
                    // most of the time this goes away by itself
                    if (window == null && now() - checkTime > MAX_CHECK_TIME)
                        fail(Failure.CHECK)
                    return
                }
                "login" -> when {
                    !wasSent -> {
                        wasSent = true
                        view.evaluateJavascript("window.__mpvCda.login(${JSONObject.quote(account.user)}, " +
                                "${JSONObject.quote(account.password)})", null)
                    }
                    window != null -> {}
                    // the page after logging in doesn't tell much, this one does
                    visits == 0 -> openHome(view)
                    else -> fail(Failure.LOGIN)
                }
                "folders", "other" ->
                    if (state == "folders" && view.url?.let { Uri.parse(it).path }.equals(Uri.parse(home).path, true)) {
                        startScan(view)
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
                    put(folder.key, folder.count)
            } else null
            view.evaluateJavascript("window.__mpvCda.scan($known)", null)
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
            if (json.optInt("done") != done || json.optInt("total") != total) {
                done = json.optInt("done")
                total = json.optInt("total")
                stepTime = now()
                onChange?.invoke()
            }
            val error = json.optString("error")
            val result = json.optJSONObject("result")
            when {
                result != null -> save(result)
                error == "login" -> fail(Failure.LOGIN)
                error == "folders" -> fail(Failure.FOLDERS)
                error.isNotEmpty() || now() - stepTime > MAX_SCAN_TIME -> fail(Failure.CONNECTION)
            }
        }

        private fun save(json: JSONObject) {
            val result = CdaSyncResult.create(json, CdaList.loadAll(activity))
            if (result == null) {
                fail(Failure.FOLDERS)
                return
            }
            CdaList.save(activity, result.folders, CdaList.ACCOUNT)
            if (result.full) {
                CdaAccountStore.onAllRead(activity)
            } else if (result.added == 0 && result.removed == 0) {
                // The user wouldn't have asked if there was nothing new
                checkOnly = false
                webView?.let(::startScan)
                return
            }
            finish()
            Toast.makeText(activity.applicationContext,
                if (result.added == 0 && result.removed == 0) activity.getString(R.string.cda_sync_no_changes)
                else activity.getString(R.string.cda_sync_done, result.added, result.removed),
                Toast.LENGTH_LONG).show()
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
                setTitle(R.string.cda_account)
                setMessage(failure.message)
                setPositiveButton(R.string.dialog_ok, null)
                if (failure != Failure.BROWSER && failure != Failure.CONNECTION)
                    setNeutralButton(R.string.cda_sync_show) { _, _ ->
                        start(activity, isVisible = true)
                    }
                show()
            }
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

        override fun onPause(owner: LifecycleOwner) = finish()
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
