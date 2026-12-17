package com.affiliateo.sdk

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI

/** The chat page loaded ahead and kept after a close (4.20.0): when it is made, when it is used again, every reason it is thrown away, and who saw the bubble. */
class ChatPageTest {
    private val token = "lct_" + "A".repeat(43)
    private val answer = """{"enabled":true,"show_bubble":true,"online":false,"greeting":"Hi","bubble":{"color":"#7c3aed","label":"Chat with us"}}"""
    private val config = ChatRules.parseConfig(answer)
    private val env = ChatRules.Env("my-app", "https://affiliateo.com", "android-abc", "v_1", "user-1", optedOut = false, debug = false)

    private fun key(
        env: ChatRules.Env = this.env, signOuts: Int = 0, token: String? = null, theme: String = "light", language: String = "en-US",
        sendColor: String? = null, placeholder: String? = null, config: ChatRules.Config? = this.config,
    ) = ChatRules.pageKey(env, signOuts, token, theme, language, sendColor, placeholder, config)

    private class Page(override var key: ChatRules.PageKey?, override val madeAt: Long, override var onScreen: Boolean = false) : ChatPageKeeper.Page {
        var destroyed = 0
        override fun destroy() {
            destroyed++
        }
    }

    private var now = 1_000_000L
    private val keeper = ChatPageKeeper<Page> { now }
    private fun held(key: ChatRules.PageKey? = key(), onScreen: Boolean = false) = Page(key, now, onScreen).also { keeper.hold(it) }

    // ── The page's address ────────────────────────────────────────────────

    @Test
    fun aPageLoadedAheadSaysSo() {
        val first = URI(ChatRules.pageUrl(key(token = token, sendColor = "#007aff", placeholder = "Ask"), warm = true))
        val parts = first.rawFragment.split("&")
        assertEquals("warm=1", parts.last())
        assertTrue(parts.containsAll(listOf("p=android", "d=android-abc", "v=v_1", "u=user-1", "t=$token", "theme=light", "sc=%23007aff", "ph=Ask")))
        assertEquals("lang=en-US", first.rawQuery)
        // Opened by a tap with none waiting: the address as it always was.
        val tapped = ChatRules.pageUrl(key(), warm = false)
        assertFalse(tapped.contains("warm"))
        assertEquals(ChatRules.chatUrl(env, null, "android", "en-US", "light"), tapped)
    }

    @Test
    fun optedOutTheIdsStayOutOfThePage() {
        val quiet = key(env = env.copy(optedOut = true))
        assertNull(quiet.userId)
        assertNull(quiet.visitorId)
        assertNull(quiet.deviceId)
        assertEquals(ChatRules.chatUrl(env.copy(optedOut = true), null, "android", "en-US", "light"), ChatRules.pageUrl(quiet, warm = false))
    }

    @Test
    fun whatThePageIsToldExactly() {
        assertEquals("window.__affiliateoChatOpen=true;window.dispatchEvent(new Event('affiliateo-chat-host'))", ChatRules.hostOpenScript(true))
        assertEquals("window.__affiliateoChatOpen=false;window.dispatchEvent(new Event('affiliateo-chat-host'))", ChatRules.hostOpenScript(false))
    }

    // ── Used again ────────────────────────────────────────────────────────

    @Test
    fun theSamePageIsUsedWhileNothingChanged() {
        assertNull(keeper.wanted(key()))
        val page = held()
        assertSame(page, keeper.wanted(key()))
        now += 29 * 60_000L
        assertSame(page, keeper.wanted(key()))
        assertEquals(0, page.destroyed)
    }

    @Test
    fun whoIsOnlineChangesNothing() {
        val page = held()
        val online = ChatRules.parseConfig(answer.replace("\"online\":false", "\"online\":true").replace("\"show_bubble\":true", "\"show_bubble\":false"))
        assertEquals(config.fingerprint, online.fingerprint)
        assertSame(page, keeper.wanted(key(config = online)))
        // Nor does the order the fields come in.
        val turned = ChatRules.parseConfig("""{"bubble":{"label":"Chat with us","color":"#7c3aed"},"greeting":"Hi","enabled":true}""")
        assertEquals(config.fingerprint, turned.fingerprint)
    }

    @Test
    fun theKeyThePageHandedOverIsItsOwn() {
        // Opened without a thread, the person wrote, and the page handed over the key the app now keeps.
        val page = held(key(token = null))
        page.key = page.key?.copy(token = token)
        assertSame(page, keeper.wanted(key(token = token)))
    }

    // ── Thrown away ───────────────────────────────────────────────────────

    @Test
    fun anythingItWasMadeWithThatChanged() {
        val changes = mapOf(
            "the server" to key(env = env.copy(apiUrl = "https://staging.example.com")),
            "the app" to key(env = env.copy(appId = "other")),
            "the user" to key(env = env.copy(userId = "user-2")),
            "nobody signed in" to key(env = env.copy(userId = null)),
            "the visitor" to key(env = env.copy(visitorId = "v_2")),
            "the device" to key(env = env.copy(deviceId = "android-def")),
            "opted out" to key(env = env.copy(optedOut = true)),
            "a sign-out" to key(signOuts = 1),
            "the theme" to key(theme = "dark"),
            "the language" to key(language = "es-ES"),
            "the send color" to key(sendColor = "#007aff"),
            "the placeholder" to key(placeholder = "Ask us"),
            "the thread's key" to key(token = token),
            "the owner's words" to key(config = ChatRules.parseConfig(answer.replace("Hi", "Hello"))),
            "the owner's colors" to key(config = ChatRules.parseConfig(answer.replace("7c3aed", "000000"))),
            "a field this SDK does not read" to key(config = ChatRules.parseConfig(answer.replace("\"greeting\"", "\"business\":{\"name\":\"New\"},\"greeting\""))),
        )
        for ((what, wanted) in changes) {
            val page = held()
            assertNull(what, keeper.wanted(wanted))
            assertEquals(what, 1, page.destroyed)
            assertNull(what, keeper.page)
        }
    }

    @Test
    fun olderThanHalfAnHour() {
        val page = held()
        now += 30 * 60_000L
        assertSame(page, keeper.wanted(key()))
        now += 1
        assertNull(keeper.wanted(key()))
        assertEquals(1, page.destroyed)
    }

    @Test
    fun neverWhileItIsOnScreen() {
        val page = held(onScreen = true)
        now += 60 * 60_000L
        assertSame(page, keeper.wanted(key(theme = "dark")))
        keeper.drop()
        assertEquals(0, page.destroyed)
        // Hidden again, it is too old.
        page.onScreen = false
        assertNull(keeper.wanted(key()))
        assertEquals(1, page.destroyed)
    }

    @Test
    fun droppedOnASignOutTheSwitchOffOrAMemoryWarning() {
        val page = held()
        keeper.drop()
        keeper.drop()
        assertEquals(1, page.destroyed)
        assertNull(keeper.page)
    }

    @Test
    fun discardedWhenItsProcessEndsOrItDoesNotLoad() {
        val page = held(onScreen = true)
        keeper.discard(page)
        assertEquals(1, page.destroyed)
        assertNull(keeper.page)
        // An older page's late end leaves the newer one alone.
        val newer = held()
        keeper.discard(page)
        assertSame(newer, keeper.page)
        assertEquals(0, newer.destroyed)
    }

    @Test
    fun aNewPageTakesTheOldOnesPlace() {
        val first = held()
        val second = held()
        assertEquals(1, first.destroyed)
        assertSame(second, keeper.page)
        keeper.hold(second)
        assertEquals(0, second.destroyed)
    }

    @Test
    fun aPageNobodyKnowsTheMakingOfIsNeverUsedAgain() {
        val page = held(key = null)
        assertNull(keeper.wanted(key()))
        assertEquals(1, page.destroyed)
    }

    @Test
    fun afterAClose() {
        val made = key(signOuts = 3)
        assertTrue(ChatRules.keepsAfterClose(made, signOuts = 3, failed = false, chatOn = true))
        assertFalse(ChatRules.keepsAfterClose(made, signOuts = 4, failed = false, chatOn = true))
        assertFalse(ChatRules.keepsAfterClose(made, signOuts = 3, failed = true, chatOn = true))
        assertFalse(ChatRules.keepsAfterClose(made, signOuts = 3, failed = false, chatOn = false))
        assertFalse(ChatRules.keepsAfterClose(null, signOuts = 3, failed = false, chatOn = true))
    }

    @Test
    fun whichMemoryLevelsCount() {
        // RUNNING_MODERATE and UI_HIDDEN (the app merely left the screen) do not.
        for (level in listOf(5, 20)) assertFalse("$level", ChatRules.isMemoryWarning(level))
        // RUNNING_LOW, RUNNING_CRITICAL, BACKGROUND, MODERATE, COMPLETE do.
        for (level in listOf(10, 15, 40, 60, 80)) assertTrue("$level", ChatRules.isMemoryWarning(level))
    }

    @Test
    fun whichAnswersMeanItDidNotLoad() {
        for (status in listOf(500, 502, 503, 408, 429)) assertTrue("$status", ChatRules.pageFailed(status))
        // Cloudflare checking the visitor, or a page that says why: shown.
        for (status in listOf(403, 404)) assertFalse("$status", ChatRules.pageFailed(status))
        assertEquals(3000L, ChatRules.PAGE_RETRY_MS)
    }

    // ── Made ahead, opened at once ────────────────────────────────────────

    @Test
    fun whenAPageIsLoadedAhead() {
        fun ahead(config: ChatRules.Config? = this.config, chatOpen: Boolean = false, appInFront: Boolean = true, powerSave: Boolean = false, optedOut: Boolean = false) =
            ChatRules.loadsAhead(config, chatOpen, appInFront, powerSave, optedOut)
        assertEquals(1500L, ChatRules.BUBBLE_SEEN_MS)
        assertTrue(ahead())
        assertFalse(ahead(config = null))
        assertFalse(ahead(config = ChatRules.Config.OFF))
        assertFalse(ahead(chatOpen = true))
        assertFalse(ahead(appInFront = false))
        assertFalse(ahead(powerSave = true))
        assertFalse(ahead(optedOut = true))
    }

    @Test
    fun theChatOpensWithoutWaitingOnceItIsKnownToBeOn() {
        assertTrue(ChatRules.opensAtOnce(config))
        // Nothing known, or known to be off: the server is asked first, as before.
        assertFalse(ChatRules.opensAtOnce(null))
        assertFalse(ChatRules.opensAtOnce(ChatRules.Config.OFF))
    }

    // ── Who saw the bubble ────────────────────────────────────────────────

    @Test
    fun seenGoesOutOnce() {
        assertEquals("affiliateo_chat_seen_my-app", ChatRules.seenKey("my-app"))
        assertTrue(ChatRules.countsSeen(counted = false, tried = false, optedOut = false))
        assertFalse(ChatRules.countsSeen(counted = true, tried = false, optedOut = false))
        // Tried this launch, whatever came of it: the next launch tries again.
        assertFalse(ChatRules.countsSeen(counted = false, tried = true, optedOut = false))
        assertFalse(ChatRules.countsSeen(counted = false, tried = false, optedOut = true))
    }

    @Test
    fun whatSeenSays() {
        val body = ChatRules.reachBody(env)!!
        assertEquals(setOf("app", "step", "person", "visitor_id", "platform"), body.keySet())
        assertEquals("my-app", body.getString("app"))
        assertEquals("seen", body.getString("step"))
        assertEquals("android-abc", body.getString("person"))
        assertEquals("v_1", body.getString("visitor_id"))
        assertEquals("android", body.getString("platform"))
        // No visitor id yet: it says null, it does not leave it out.
        val early = ChatRules.reachBody(env.copy(visitorId = null))
        assertNotNull(early)
        assertSame(JSONObject.NULL, early!!.get("visitor_id"))
        assertNull(ChatRules.reachBody(env.copy(deviceId = null)))
        assertNull(ChatRules.reachBody(env.copy(optedOut = true)))
    }
}
