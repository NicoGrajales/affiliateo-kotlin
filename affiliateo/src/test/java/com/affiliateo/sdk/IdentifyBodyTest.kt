package com.affiliateo.sdk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What /identify is sent (4.21.2). Android starts an app's process for many
 * reasons with no screen, and each start identifies: the SDK's identify says
 * starts_session false, so the server records who the phone is but no open.
 * The open is the session_start sent when a screen comes up.
 */
class IdentifyBodyTest {
    private val device = DeviceInfo(
        deviceModel = "vivo V2555",
        os = "Android",
        osVersion = "16",
        appVersion = "3.5.33",
        screenWidth = 1080,
        screenHeight = 2400,
        timezone = "Asia/Manila",
        language = "en",
    )

    @Test
    fun `an identify that opens no session says so`() {
        val body = identifyBody("app-1", "android-1", device, null, null, startsSession = false)
        assertTrue(body.has("starts_session"))
        assertFalse(body.getBoolean("starts_session"))
        assertEquals("android-1", body.getString("device_id"))
        assertEquals("vivo V2555", body.getString("device_model"))
    }

    @Test
    fun `an identify that opens a session sends what it sent before 4_21_2`() {
        val body = identifyBody("app-1", "android-1", device, "utm_source=meta", mapOf("ad_tracking_allowed" to false, "ad_id" to null), startsSession = true)
        assertFalse(body.has("starts_session"))
        assertEquals("utm_source=meta", body.getString("install_referrer"))
        assertFalse(body.getBoolean("ad_tracking_allowed"))
        // A value the person did not allow is left out, not sent as null.
        assertFalse(body.has("ad_id"))
    }
}
