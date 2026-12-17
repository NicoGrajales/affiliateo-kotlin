package com.affiliateo.sdk

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ProgressBar

/**
 * Live Chat's screen (4.14.0): Affiliateo's hosted chat page in a WebView, in
 * a sheet that slides up over the dimmed app (4.15.0; it was full screen).
 * The page's close button, Back and a tap on the app around it close it, and
 * links the business sends open in the browser when the person taps them.
 * Only this app's own chat page loads in it (4.15.4, review S18). Declared in
 * the library's manifest (a see-through theme, so the app shows around the
 * sheet), so the app adds nothing.
 *
 * Since 4.20.0 the page is usually there before the tap: LiveChat loads it
 * ahead (ChatPage), this screen puts it in its sheet and gives it back as it
 * closes, so it is there at once the next time too. Until the page says it is
 * ready, a spinner shows in its place, never an empty sheet.
 */
class ChatActivity : Activity() {
    companion object {
        internal const val EXTRA_URL = "com.affiliateo.sdk.chat.URL"
        internal const val EXTRA_API_URL = "com.affiliateo.sdk.chat.API_URL"
        internal const val EXTRA_APP_ID = "com.affiliateo.sdk.chat.APP_ID"
        internal const val EXTRA_DARK = "com.affiliateo.sdk.chat.DARK"
        internal const val EXTRA_DEBUG = "com.affiliateo.sdk.chat.DEBUG"
        private const val SLIDE_MS = 250L

        /** The sheet's own color, behind the page and the spinner. */
        internal fun sheetColor(dark: Boolean): Int = if (dark) Color.parseColor("#111214") else Color.WHITE

        private fun px(context: Context, dp: Int) = (dp * context.resources.displayMetrics.density).toInt()

        /** A tablet gets a narrower sheet in the middle. */
        private fun sheetWidth(context: Context): Int =
            if (context.resources.configuration.smallestScreenWidthDp >= 600) px(context, 600) else ViewGroup.LayoutParams.MATCH_PARENT

        /** How far the sheet starts below the status bar, in dp. */
        private const val SHEET_TOP = 12

        /** About the size the page will have in a sheet over this screen, in px, for a page loaded ahead (4.20.0). */
        internal fun pageSize(activity: Activity): Pair<Int, Int> {
            val window = activity.window.decorView
            val bars = window.rootWindowInsets
            @Suppress("DEPRECATION")
            val covered = if (bars == null) 0 else bars.systemWindowInsetTop + bars.systemWindowInsetBottom
            return Pair(sheetWidth(activity).takeIf { it > 0 } ?: window.width, window.height - covered - px(activity, SHEET_TOP))
        }
    }

    private lateinit var url: String
    private lateinit var apiUrl: String
    private lateinit var appId: String
    private lateinit var root: FrameLayout
    private lateinit var scrim: View
    private lateinit var sheet: FrameLayout
    /** The chat page in the sheet; null until it is made, and once it was given back. */
    private var page: ChatPage? = null
    /** The spinner over the page's place, while there is one to show. */
    private var waiting: View? = null
    private var background = Color.WHITE
    private var dark = false
    private var leaving = false
    /** LiveChat counts the chat as open because of this screen. */
    private var counted = false

    /** On its way out: a page whose process ends now is not started again. */
    internal val isClosing: Boolean get() = isFinishing || leaving

    private fun dp(value: Int) = px(this, value)

    override fun onCreate(savedInstanceState: Bundle?) {
        dark = intent.getBooleanExtra(EXTRA_DARK, false)
        super.onCreate(savedInstanceState)
        url = intent.getStringExtra(EXTRA_URL) ?: return finish()
        apiUrl = intent.getStringExtra(EXTRA_API_URL) ?: return finish()
        appId = intent.getStringExtra(EXTRA_APP_ID) ?: return finish()
        // Recreated (Android ended the app while it was away): the first load
        // already happened, and the thread it started is the key the app saved.
        if (savedInstanceState != null) url = ChatRules.reloadUrl(url, LiveChat.storedToken(this, appId))
        LiveChat.chatOpened(this)
        counted = true
        // Switched off in the dashboard since the tap.
        if (isFinishing) return

        background = sheetColor(dark)
        window.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        root = FrameLayout(this)
        // The app around the sheet, dimmed; a tap there closes the chat.
        scrim = View(this).apply {
            setBackgroundColor(Color.argb(102, 0, 0, 0))
            setOnClickListener { finish() }
        }
        root.addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val radius = dp(20).toFloat()
        sheet = FrameLayout(this).apply {
            background = GradientDrawable().apply {
                setColor(this@ChatActivity.background)
                cornerRadii = floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f)
            }
            outlineProvider = ViewOutlineProvider.BACKGROUND
            clipToOutline = true
            // Taps inside the sheet never reach the dimmed app behind it.
            isClickable = true
        }
        root.addView(sheet, FrameLayout.LayoutParams(sheetWidth(this), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        setContentView(root)
        fitInsideBars()

        // The page loaded ahead, or kept from the last time, is simply there.
        // The first one since the app started takes the phone a moment to
        // make, so the sheet comes up first, with the spinner.
        val ready = LiveChat.pageFor(apiUrl, appId)
        if (ready != null) putIn(ready) else pageWaits()
        val makeLater = ready == null && savedInstanceState == null && !ChatPage.engineUp
        if (ready == null && !makeLater) makePage()

        // Slides up the first time; a recreated screen is simply there.
        if (savedInstanceState == null) {
            scrim.alpha = 0f
            scrim.animate().alpha(1f).setDuration(SLIDE_MS).start()
            // Off the bottom from its very first frame.
            sheet.translationY = resources.displayMetrics.heightPixels.toFloat()
            sheet.post {
                if (isClosing) return@post
                sheet.translationY = sheet.height.toFloat()
                sheet.animate().translationY(0f).setDuration(SLIDE_MS).withEndAction { makePage() }.start()
            }
        }
    }

    /** Slides the sheet down, then closes. */
    override fun finish() {
        if (leaving || !::sheet.isInitialized || sheet.height == 0) {
            super.finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
            return
        }
        leaving = true
        scrim.animate().alpha(0f).setDuration(SLIDE_MS).start()
        sheet.animate().translationY(sheet.height.toFloat()).setDuration(SLIDE_MS).withEndAction {
            super.finish()
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }.start()
    }

    /**
     * The sheet starts a little below the status bar and keeps its page above
     * the navigation bar and the keyboard, whether or not the app draws edge
     * to edge.
     */
    private fun fitInsideBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            // Without this the two colors below do nothing in this theme, and
            // the bars are black strips over and under the chat (4.20.0).
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            window.isNavigationBarContrastEnforced = false
            @Suppress("DEPRECATION")
            window.statusBarColor = Color.TRANSPARENT
            @Suppress("DEPRECATION")
            window.navigationBarColor = Color.TRANSPARENT
            // Light icons over the dimmed app at the top; the navigation bar sits on the page.
            val lightNav = WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            window.insetsController?.setSystemBarsAppearance(
                if (dark) 0 else lightNav,
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or lightNav,
            )
            root.setOnApplyWindowInsetsListener { _, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                val keyboard = insets.getInsets(WindowInsets.Type.ime())
                (sheet.layoutParams as FrameLayout.LayoutParams).topMargin = bars.top + dp(SHEET_TOP)
                sheet.setPadding(bars.left, 0, bars.right, maxOf(bars.bottom, keyboard.bottom))
                sheet.requestLayout()
                WindowInsets.CONSUMED
            }
        } else {
            // adjustResize (the manifest) makes room for the keyboard here.
            root.fitsSystemWindows = true
            (sheet.layoutParams as FrameLayout.LayoutParams).topMargin = dp(SHEET_TOP)
        }
    }

    // ── The page (4.20.0) ──────────────────────────────────────────────────

    /** Makes the page here when none was waiting. */
    private fun makePage() {
        if (page != null || isClosing || isDestroyed) return
        val made = LiveChat.makePage(this, url, apiUrl, appId, background, intent.getBooleanExtra(EXTRA_DEBUG, false))
        // No web engine on this phone (it is being updated, or switched off).
        if (made == null) finish() else putIn(made)
    }

    private fun putIn(next: ChatPage) {
        page = next
        next.show(this, sheet)
        if (next.showsSomething) pageShows() else pageWaits()
    }

    /** The page is there: the spinner goes. */
    internal fun pageShows() {
        waiting?.let { sheet.removeView(it) }
        waiting = null
    }

    /** The page is not there (yet): the phone's own spinner, in the middle, over the sheet's color. */
    internal fun pageWaits() {
        if (waiting != null) return
        val theme = if (dark) android.R.style.Theme_DeviceDefault else android.R.style.Theme_DeviceDefault_Light
        val spinner = ProgressBar(ContextThemeWrapper(this, theme)).apply {
            isIndeterminate = true
            indeterminateTintList = ColorStateList.valueOf(Color.parseColor("#8E8E93"))
        }
        val cover = FrameLayout(this).apply {
            setBackgroundColor(this@ChatActivity.background)
            // Whatever is under it takes no taps.
            isClickable = true
            addView(spinner, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        waiting = cover
        sheet.addView(cover, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** Gives the page back, for the next time the chat opens, unless another chat screen has it by now. */
    private fun giveBack() {
        val mine = page ?: return
        page = null
        if (mine.isOn(this)) LiveChat.pageBack(mine)
    }

    /** A link the person tapped in the page. */
    internal fun openOutside(target: Uri) {
        if (!ChatRules.opensOutside(target.toString())) return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, target))
        } catch (e: ActivityNotFoundException) {
            // Nothing on the phone opens it.
        }
    }

    override fun onResume() {
        super.onResume()
        // In front (again): a reply's notification still up is being read here
        // (4.17.0). Once the sheet is up: it must not hold up the first frame.
        if (::root.isInitialized) root.postDelayed({ if (!isClosing) LiveChat.chatSeen(this) }, SLIDE_MS)
    }

    override fun onPause() {
        super.onPause()
        // Early, so the screen underneath gets its bubble back as it comes up,
        // and the page is free should the chat be opened again right away.
        if (isFinishing) closed()
    }

    override fun onDestroy() {
        // Closed while the app was away (a sign-out, say): nothing paused it on the way.
        if (isFinishing) closed()
        // Android makes this screen again, or took it while the app was away: the new one gets the page.
        giveBack()
        super.onDestroy()
    }

    /** Once: the page goes back and the chat counts as closed. */
    private fun closed() {
        giveBack()
        if (!counted) return
        counted = false
        LiveChat.chatClosed()
    }
}
