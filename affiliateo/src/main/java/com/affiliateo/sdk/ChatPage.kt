package com.affiliateo.sdk

import android.annotation.SuppressLint
import android.content.Context
import android.content.MutableContextWrapper
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.lang.ref.WeakReference
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The hosted chat page in its WebView (4.20.0; it used to live and die with
 * ChatActivity). LiveChat makes one ahead, off screen, while the bubble
 * shows; the chat screen puts it in its sheet (show) and lets it go again as
 * it closes (hide); ChatPageKeeper says when it may be used again and when it
 * is thrown away (destroy).
 *
 * The WebView is made with the app's own context in a wrapper: the chat
 * screen goes into that wrapper while the page is on it and comes out again
 * as it closes, so a kept page never holds on to a closed screen.
 *
 * Only this app's own chat page loads in it (4.15.4, review S18), and it
 * keeps nothing on the phone (4.15.1).
 */
internal class ChatPage(
    context: Context,
    made: ChatRules.PageKey?,
    private var url: String,
    private val apiUrl: String,
    private val appId: String,
    /** The sheet's color behind the page. */
    private val background: Int,
    debug: Boolean,
) : ChatPageKeeper.Page {
    companion object {
        /** A page was made since the app started: Android's web engine is up, so the next one is made in no time. */
        var engineUp = false
            private set
    }

    private enum class State {
        LOADING,

        /** The page said it is ready. */
        READY,

        /** It did not load. */
        FAILED,

        /** The server sent another page in its place (Cloudflare checking the visitor, "not found"): shown as it is. */
        OTHER,
    }

    private val main = Handler(Looper.getMainLooper())
    private val app = context.applicationContext
    private val around = MutableContextWrapper(app)
    // The sign-out count when this page was made (4.15.1): a key the page
    // hands over after a sign-out (or a switch of person) is not saved.
    private val signOuts = made?.signOuts ?: ChatSignOuts.current
    private var web: WebView? = null
    private var state = State.LOADING
    /** The chat screen it is on; null while it is hidden. */
    private var screen: ChatActivity? = null
    private var destroyed = false
    /** An older WebView's bridge key (4.15.4, review S18), handed to the chat page's main frame only; null with WebMessageListener. */
    private var fallbackKey: String? = null

    override var key: ChatRules.PageKey? = made
        private set
    override val madeAt = SystemClock.elapsedRealtime()
    override val onScreen: Boolean get() = screen != null

    /** It has something to show: the chat, or the page the server sent in its place. Until then the chat screen shows a spinner. */
    val showsSomething: Boolean get() = state == State.READY || state == State.OTHER
    val failed: Boolean get() = state == State.FAILED

    /** The page again, with the key the app saved since it was first loaded (the page keeps none itself). */
    private val again = Runnable {
        if (destroyed || !onScreen) return@Runnable
        url = ChatRules.reloadUrl(url, LiveChat.storedToken(app, appId))
        load()
    }

    init {
        if (debug) WebView.setWebContentsDebuggingEnabled(true)
        build()
    }

    /** Whether this is the page a chat screen for this app may show: its own app's, and nobody signed out since it was made. */
    fun isFor(apiUrl: String, appId: String): Boolean =
        !destroyed && this.apiUrl == apiUrl && this.appId == appId && signOuts == ChatSignOuts.current

    fun isOn(activity: ChatActivity): Boolean = screen === activity

    /** Lays the page out off screen at about the size it will have, so it does not arrange itself anew when it shows. */
    fun layOut(width: Int, height: Int) {
        val web = web ?: return
        if (onScreen || width <= 0 || height <= 0) return
        web.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        web.layout(0, 0, width, height)
    }

    /** On the chat screen, under whatever is already in [into]. Taken off another chat screen first, should one still have it. */
    fun show(activity: ChatActivity, into: ViewGroup) {
        val web = web ?: return
        screen = activity
        around.baseContext = activity
        place(web, into)
        tell()
    }

    private fun place(web: WebView, into: ViewGroup) {
        (web.parent as? ViewGroup)?.removeView(web)
        into.addView(web, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** Off the chat screen, kept as it is. */
    fun hide() {
        if (screen == null) return
        screen = null
        main.removeCallbacks(again)
        tell()
        web?.let {
            it.clearFocus()
            (it.parent as? ViewGroup)?.removeView(it)
        }
        around.baseContext = app
    }

    override fun destroy() {
        if (destroyed) return
        destroyed = true
        main.removeCallbacks(again)
        screen = null
        web?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            it.stopLoading()
            it.destroy()
        }
        web = null
        around.baseContext = app
    }

    /** Tells the page whether it is on screen: from then on it marks replies read, keeps its socket and counts, or stops. */
    private fun tell() {
        web?.evaluateJavascript(ChatRules.hostOpenScript(onScreen), null)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun build() {
        val web = WebView(around)
        engineUp = true
        web.setBackgroundColor(background)
        web.settings.javaScriptEnabled = true
        // The page keeps nothing on the phone (4.15.1): no copy of the
        // thread's key or of its last messages outlives a sign-out. The key
        // lives in the SDK's own storage only, which logout() clears.
        // (WebStorage.deleteOrigin would not clear localStorage, and
        // deleteAllData would wipe the app's other web content too.)
        web.settings.domStorageEnabled = false
        web.settings.setSupportMultipleWindows(false)
        web.settings.allowFileAccess = false
        web.settings.allowContentAccess = false
        addBridge(web)
        web.webViewClient = Client()
        this.web = web
        load()
    }

    private fun load() {
        state = State.LOADING
        web?.loadUrl(url)
        url = ChatRules.withoutFresh(url)
    }

    /** It did not load: tried again every PAGE_RETRY_MS while the chat is on screen, thrown away otherwise. */
    private fun loadFailed() {
        if (destroyed || state == State.READY) return
        state = State.FAILED
        val activity = screen
        main.removeCallbacks(again)
        if (activity != null) {
            activity.pageWaits()
            main.postDelayed(again, ChatRules.PAGE_RETRY_MS)
        } else {
            throwAway()
        }
    }

    /** Posted: a WebView is not destroyed in the middle of its own call. By then the chat may have opened with it. */
    private fun throwAway() {
        main.post {
            if (destroyed) return@post
            if (!onScreen) LiveChat.pageGone(this) else if (failed) again.run()
        }
    }

    private fun isReady() {
        state = State.READY
        // Again: a page still loading when the chat opened (or closed) missed the first one.
        tell()
        screen?.pageShows()
    }

    private inner class Client : WebViewClient() {
        /**
         * ChatRules.navigation decides (4.15.4, review S18): this app's
         * own chat page loads, frames stay on the chat's origin, and a
         * link leaves the sheet only when the person taps it, never for a
         * script or a redirect.
         */
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
            when (ChatRules.navigation(request.url.toString(), request.isForMainFrame, request.hasGesture(), apiUrl, appId)) {
                ChatRules.Navigation.LOAD -> false
                ChatRules.Navigation.OPEN_OUTSIDE -> {
                    screen?.openOutside(request.url)
                    true
                }
                ChatRules.Navigation.BLOCK -> true
            }

        override fun onPageCommitVisible(view: WebView, url: String?) {
            giveKey(view, url)
        }

        override fun onPageFinished(view: WebView, url: String?) {
            // An older WebView's page may have said it was ready before it had
            // its bridge: loaded counts as ready there.
            if (giveKey(view, url) && state == State.LOADING) isReady()
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (view === web && request.isForMainFrame) loadFailed()
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            // Refused, as Android does by itself.
            handler.cancel()
            if (view === web && ChatRules.isChatPage(error.url ?: "", apiUrl, appId)) loadFailed()
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
            if (view !== web || !request.isForMainFrame || destroyed) return
            if (ChatRules.pageFailed(response.statusCode)) {
                loadFailed()
                return
            }
            // A page the person may have to see (Cloudflare's check leads on
            // to the chat page). Nobody sees one loaded ahead: it goes.
            state = State.OTHER
            val activity = screen
            if (activity != null) activity.pageShows() else throwAway()
        }

        /**
         * The page's process ended (memory pressure). On screen it starts
         * again, without fresh=1 and with the key the app saved since it
         * opened (the page keeps none itself); not once closing or signed
         * out. A hidden page is thrown away.
         */
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            if (view !== web) return true
            val into = view.parent as? ViewGroup
            into?.removeView(view)
            view.destroy()
            web = null
            main.removeCallbacks(again)
            val activity = screen
            if (activity == null || into == null || activity.isClosing || signOuts != ChatSignOuts.current) {
                state = State.FAILED
                if (activity == null) LiveChat.pageGone(this@ChatPage)
                return true
            }
            url = ChatRules.reloadUrl(url, LiveChat.storedToken(app, appId))
            activity.pageWaits()
            try {
                build()
                web?.let { place(it, into) }
            } catch (e: Exception) {
                // No web engine to show it with any more.
                activity.finish()
            }
            return true
        }
    }

    /**
     * window.AffiliateoChatBridge for the chat page. ONLY THE CHAT PAGE ITSELF
     * (4.15.2, review E15): where the WebView can, the bridge is offered to
     * the page's own origin only and answers its main frame only (androidx
     * WebMessageListener), so a frame inside the page cannot reach the SDK.
     *
     * An older WebView (4.15.4, review S18) gets plain JavaScript
     * interfaces, which Android puts in every frame. So the one that listens
     * answers only messages that carry a random key, and only the chat page's
     * main frame gets the key: giveKey runs ChatRules.fallbackBridgeScript
     * there, which gives the page a window.AffiliateoChatBridge that adds it.
     * A frame from another site cannot read the main frame, so it never
     * learns the key. Until then window.AffiliateoChatBridge is HostSign,
     * which does nothing: it only tells the page an app opened it, as before.
     */
    private fun addBridge(web: WebView) {
        val origin = ChatRules.pageOrigin(apiUrl)
        if (origin != null && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            fallbackKey = null
            WebViewCompat.addWebMessageListener(web, ChatRules.BRIDGE_NAME, setOf(origin)) { _, message, _, isMainFrame, _ ->
                val json = message.data
                if (isMainFrame && json != null) received(json)
            }
        } else {
            val key = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
            fallbackKey = key
            web.addJavascriptInterface(HostSign(), ChatRules.BRIDGE_NAME)
            web.addJavascriptInterface(Bridge(this, key), ChatRules.FALLBACK_BRIDGE_NAME)
        }
    }

    /**
     * An older WebView (4.15.4, review S18): the chat page's main frame gets
     * window.AffiliateoChatBridge with the key, as soon as the page shows and
     * again once it has loaded (the same either time). Whether it did.
     */
    private fun giveKey(view: WebView, url: String?): Boolean {
        val key = fallbackKey ?: return false
        if (view !== web || url == null || !ChatRules.isChatPage(url, apiUrl, appId)) return false
        val script = ChatRules.fallbackBridgeScript(key, apiUrl) ?: return false
        view.evaluateJavascript(script, null)
        return true
    }

    private fun received(json: String) {
        // Signed out since this page was made: a late key is not kept, not
        // even while the sheet still slides down.
        if (destroyed || signOuts != ChatSignOuts.current) return
        // Only this app's own chat page may speak (4.15.4, review S18): never
        // another app's chat page, whose key would replace this person's.
        val current = web?.url ?: return
        if (!ChatRules.isChatPage(current, apiUrl, appId)) return
        when (val message = ChatRules.parseHostMessage(json)) {
            ChatRules.HostMessage.Ready -> isReady()
            is ChatRules.HostMessage.Token -> {
                LiveChat.saveToken(app, appId, message.token)
                key = key?.copy(token = message.token)
            }
            // Hidden, nobody has read anything.
            ChatRules.HostMessage.Read -> if (onScreen) LiveChat.setUnread(0)
            ChatRules.HostMessage.Close -> screen?.finish()
            // A reply while the page is hidden: the SDK's own socket counts it.
            ChatRules.HostMessage.Message, null -> {}
        }
    }

    /**
     * An older WebView's window.AffiliateoChatBridge until the chat page has
     * shown (4.15.4, review S18). The chat page reads its thread key from its
     * address only when an app opened it, which it tells by this name, so it
     * is there from the first line of the page, as before. Android puts it in
     * every frame, so it does nothing; the page's own replaces it.
     */
    private class HostSign {
        @Suppress("UNUSED_PARAMETER")
        @JavascriptInterface
        fun postMessage(json: String?) {
            // A frame inside the page, or the page before it has shown: nothing happens.
        }
    }

    /**
     * An older WebView's plain interface (window.__affiliateoChatNative),
     * called on a WebView thread by the page's window.AffiliateoChatBridge
     * with the key. Without the key (a frame inside the page), nothing happens.
     */
    private class Bridge(page: ChatPage, private val key: String) {
        private val ref = WeakReference(page)

        @JavascriptInterface
        fun postMessage(given: String?, json: String?) {
            if (given == null || json == null) return
            if (!MessageDigest.isEqual(given.toByteArray(Charsets.UTF_8), key.toByteArray(Charsets.UTF_8))) return
            val page = ref.get() ?: return
            page.main.post { page.received(json) }
        }
    }
}
