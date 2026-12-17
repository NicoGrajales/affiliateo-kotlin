package com.affiliateo.sdk

/**
 * The one chat page the SDK holds (4.20.0): loaded ahead while the bubble
 * shows, on screen while the chat is open, kept hidden after it closes.
 * This decides when it may be used again and when it is thrown away; what a
 * page is (a WebView) is ChatPage's, so this runs in plain JVM unit tests.
 * Main thread only.
 */
internal class ChatPageKeeper<P : ChatPageKeeper.Page>(
    /** A clock that only goes forward, in milliseconds. */
    private val clock: () -> Long,
) {
    interface Page {
        /** What it was made with, its token the one it has handed over since; null when nobody knows (it is never used again). */
        val key: ChatRules.PageKey?
        /** When it was made, on the keeper's clock. */
        val madeAt: Long
        /** The chat screen is showing it. */
        val onScreen: Boolean
        fun destroy()
    }

    /** The page there is, whatever its state. */
    var page: P? = null
        private set

    /**
     * The page for a chat wanted now. One that no longer fits (the person, a
     * sign-out, the look, the language, the owner's words or colors, its age)
     * is thrown away, and the answer is null. One on screen always fits.
     */
    fun wanted(key: ChatRules.PageKey): P? {
        val kept = page ?: return null
        if (kept.onScreen || ChatRules.keepsPage(kept.key, key, clock() - kept.madeAt)) return kept
        drop()
        return null
    }

    /** A new page; whatever was there before goes. */
    fun hold(next: P) {
        val before = page
        page = next
        if (before != null && before !== next) before.destroy()
    }

    /** The kept page goes (a sign-out, the chat switched off, the phone short of memory). One on screen stays: the person is looking at it. */
    fun drop() {
        val kept = page ?: return
        if (!kept.onScreen) discard(kept)
    }

    /** This page goes, wherever it is: its process ended, it did not load, or its chat closed and it is not to be kept. */
    fun discard(gone: P) {
        if (page === gone) page = null
        gone.destroy()
    }
}
