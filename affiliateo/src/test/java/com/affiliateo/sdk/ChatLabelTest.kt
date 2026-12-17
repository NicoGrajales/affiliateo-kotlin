package com.affiliateo.sdk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The words on the bubble, the pill they make of it, and the see-through gaps around its badges (4.20.0): the numbers and rules every SDK shares (KEEP IN STEP). */
class ChatLabelTest {
    private val bubble = ChatRules.Bubble(label = "Chat with us", labels = mapOf("es" to "Habla con nosotros", "pt" to "Fale conosco"))

    private fun label(code: String? = null, bubble: ChatRules.Bubble = this.bubble, language: String = "en-US", opened: Boolean = false, hasToken: Boolean = false) =
        ChatRules.bubbleLabel(code, bubble, language, opened, hasToken)

    // ── The words ─────────────────────────────────────────────────────────

    @Test
    fun theConfigsWords() {
        val b = ChatRules.parseConfig("""{"enabled":true,"bubble":{"label":" Chat with us ","labels":{"ES":"Habla con nosotros","de":"  ","fr":3}}}""").bubble
        assertEquals("Chat with us", b.label)
        assertEquals(mapOf("es" to "Habla con nosotros"), b.labels)
        // An older server, or words switched off.
        for (bubble in listOf("""{}""", """{"label":null}""", """{"label":null,"labels":{}}""", """{"label":"","labels":null}""")) {
            val none = ChatRules.parseConfig("""{"enabled":true,"bubble":$bubble}""").bubble
            assertNull(bubble, none.label)
            assertNull(bubble, label(bubble = none))
        }
    }

    @Test
    fun theLanguagesWordsElseTheMainOnes() {
        assertEquals("Habla con nosotros", label(language = "es-MX"))
        assertEquals("Fale conosco", label(language = "PT-br"))
        assertEquals("Chat with us", label(language = "en-US"))
        assertEquals("Chat with us", label(language = "sv"))
        assertEquals("Chat with us", label(language = ""))
        // Only a version in another language: nothing to show here.
        assertNull(label(bubble = ChatRules.Bubble(labels = mapOf("es" to "Hola")), language = "en"))
        assertEquals("Hola", label(bubble = ChatRules.Bubble(labels = mapOf("es" to "Hola")), language = "es"))
    }

    @Test
    fun theAppsOwnWordsWin() {
        assertEquals("Ask us", label(code = " Ask us ", language = "es"))
        // "" is no words, whatever the dashboard says; null leaves it to the dashboard.
        assertNull(label(code = ""))
        assertNull(label(code = "   "))
        assertEquals("Chat with us", label(code = null))
        assertEquals("Ask us", label(code = "Ask us", bubble = ChatRules.Bubble.STANDARD))
    }

    @Test
    fun cutAt24Characters() {
        assertEquals("a".repeat(24), ChatRules.cleanLabel("a".repeat(24)))
        assertEquals("a".repeat(24), ChatRules.cleanLabel("a".repeat(25)))
        assertEquals("a".repeat(24), label(bubble = ChatRules.Bubble(label = "a".repeat(40))))
        // Trimmed first, on one line, never ending in a space.
        assertEquals("a".repeat(23), ChatRules.cleanLabel("  " + "a".repeat(23) + " bcd"))
        assertEquals("Chat with us", ChatRules.cleanLabel("Chat\n with\tus"))
        // Never half an emoji.
        assertEquals("a".repeat(23), ChatRules.cleanLabel("a".repeat(23) + "👋"))
        assertEquals("a".repeat(22) + "👋", ChatRules.cleanLabel("a".repeat(22) + "👋b"))
        assertNull(ChatRules.cleanLabel(null))
        assertNull(ChatRules.cleanLabel(" \n "))
    }

    @Test
    fun noWordsOnceTheChatWasOpened() {
        assertNull(label(opened = true))
        assertNull(label(hasToken = true))
        // The app's own words do not bring them back.
        assertNull(label(code = "Ask us", opened = true))
        assertNull(label(code = "Ask us", hasToken = true))
        assertEquals("affiliateo_chat_opened_my-app", ChatRules.openedKey("my-app"))
        // Not the list of notification taps, which has no app in its name.
        assertFalse(ChatRules.openedKey("my-app") == ChatRules.OPENED_KEY)
    }

    // ── The pill ──────────────────────────────────────────────────────────

    @Test
    fun thePillsParts() {
        val pill = ChatRules.pillMetrics(56)
        assertEquals(25.76f, pill.icon, 0.001f)
        assertEquals(16.24f, pill.leading, 0.001f)
        assertEquals(7.84f, pill.gap, 0.001f)
        assertEquals(16f, pill.font, 0.01f)
        assertEquals(20.16f, pill.trailing, 0.001f)
        assertEquals(70f, pill.around, 0.001f)
    }

    @Test
    fun thePillsWidth() {
        assertEquals(160f, ChatRules.pillWidth(56, 90f, 360f), 0.001f)
        assertEquals(150f, ChatRules.pillWidth(48, 90f, 360f), 0.001f)
        // Never wider than the window less its margins, never narrower than the circle.
        assertEquals(320f, ChatRules.pillWidth(56, 400f, 320f), 0.001f)
        assertEquals(56f, ChatRules.pillWidth(56, 90f, 20f), 0.001f)
    }

    @Test
    fun arabicIsMirrored() {
        assertTrue(ChatRules.mirrorsPill("ar"))
        assertTrue(ChatRules.mirrorsPill("AR-eg"))
        assertFalse(ChatRules.mirrorsPill("en"))
        assertFalse(ChatRules.mirrorsPill(""))
    }

    @Test
    fun thePillHangsOnTheCircle() {
        // A window 400 wide, a circle of 56, a pill of 160.
        fun right(circle: Float, width: Float = 160f) = ChatRules.pillRight(circle, 56, width, 400f)
        // Right half: the right edges meet, and it grows to the left.
        assertEquals(20f, right(20f), 0f)
        // Left half: the left edges meet (the circle's is at 20), and it grows to the right.
        assertEquals(400f - 20f - 160f, right(400f - 20f - 56f), 0f)
        // The very middle counts as the right half.
        assertEquals(172f, right(172f), 0f)
        assertEquals(173f + 56f - 160f, right(173f), 0f)
        // The circle itself is where it is.
        for (at in listOf(8f, 100f, 172f, 173f, 336f)) assertEquals(at, right(at, width = 56f), 0f)
    }

    @Test
    fun lettingGoKeepsTheCircleOnThePillsSide() {
        fun circle(pill: Float, width: Float = 160f) = ChatRules.circleRight(pill, 56, width, 400f)
        assertEquals(20f, circle(20f), 0f)
        // The pill's middle left of the window's: the circle at its left end.
        assertEquals(220f + 160f - 56f, circle(220f), 0f)
        assertEquals(120f, circle(120f), 0f)
        assertEquals(121f + 104f, circle(121f), 0f)
        assertEquals(300f, circle(300f, width = 56f), 0f)
        // And back: the pill stays where it was let go.
        var at = 8f
        while (at <= 232f) {
            assertEquals("at $at", at, ChatRules.pillRight(circle(at), 56, 160f, 400f), 0.001f)
            at += 0.5f
        }
    }

    @Test
    fun aPillTurnsLess() {
        assertEquals(1f, ChatRules.turnShare(56, 56f), 0f)
        assertEquals(0.35f, ChatRules.turnShare(56, 160f), 0.001f)
        assertEquals(0.5f, ChatRules.turnShare(48, 96f), 0f)
    }

    // ── The badges and their gaps ─────────────────────────────────────────

    @Test
    fun theDotShowsBesideTheNumber() {
        assertTrue(ChatRules.showsDot(online = true, hideMode = false))
        assertFalse(ChatRules.showsDot(online = true, hideMode = true))
        assertFalse(ChatRules.showsDot(online = false, hideMode = false))
    }

    @Test
    fun theHolesAreWhereTheWhiteRingsWere() {
        val badge = ChatRules.badgeMetrics(56)
        val (dot, number) = ChatRules.badgeHoles(56f, badge, number = 20f, dot = true)
        assertEquals(ChatRules.Hole(-2f, -2f, 14f, 14f), dot)
        assertEquals(8f, dot.radius, 0f)
        assertEquals(ChatRules.Hole(40f, -4f, 60f, 16f), number)
        assertEquals(10f, number.radius, 0f)
        // "9+" is wider: the hole grows to the left.
        assertEquals(ChatRules.Hole(34f, -4f, 60f, 16f), ChatRules.badgeHoles(56f, badge, number = 26f, dot = false).single())
        // On a pill they sit at the pill's own corners.
        val pill = ChatRules.badgeHoles(160f, badge, number = 20f, dot = true)
        assertEquals(listOf(dot, ChatRules.Hole(144f, -4f, 164f, 16f)), pill)
        assertEquals(emptyList<ChatRules.Hole>(), ChatRules.badgeHoles(56f, badge, number = null, dot = false))
        assertEquals(listOf(dot), ChatRules.badgeHoles(56f, badge, number = null, dot = true))
    }
}
