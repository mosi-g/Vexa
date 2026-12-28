package dev.cluvex.zedsecure

import android.Manifest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.rule.GrantPermissionRule
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Launch smoke tests: no network, no account, no VPN consent.
 *
 * A fresh install lands on onboarding ("Skip" / "Next"); an install that
 * already finished onboarding lands on the main UI ("Home" / "Connect" /
 * "Not connected"). App data is not cleared between instrumentation tests,
 * so assertions accept either state instead of assuming test order.
 * Texts are the English (default-locale) strings; the CI emulator runs
 * en-US. See docs/BUILD.md for how these run despite the arm64-only APK.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class MainActivitySmokeTest {

    // MainActivity requests POST_NOTIFICATIONS on launch (API 33+); grant it
    // up front so the system dialog cannot overlay the UI under test.
    @get:Rule(order = 0)
    val grantNotifications: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private fun anyTextPresent(texts: List<String>): Boolean = texts.any { text ->
        composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun waitForKnownUi() {
        composeRule.waitUntil(timeoutMillis = UI_TIMEOUT_MS) {
            anyTextPresent(ONBOARDING_TEXTS + MAIN_UI_TEXTS)
        }
    }

    @Test
    fun activityLaunchesAndStaysAlive() {
        waitForKnownUi()
        assertFalse(composeRule.activity.isFinishing)
        assertTrue(
            "unexpected package ${composeRule.activity.packageName}",
            composeRule.activity.packageName.startsWith("com.vexa.vpn"),
        )
    }

    @Test
    fun mainUiOrOnboardingIsDisplayed() {
        waitForKnownUi()
        composeRule.onRoot().assertIsDisplayed()
        assertTrue(anyTextPresent(ONBOARDING_TEXTS + MAIN_UI_TEXTS))
    }

    @Test
    fun activitySurvivesRecreation() {
        waitForKnownUi()
        composeRule.activityRule.scenario.recreate()
        waitForKnownUi()
        composeRule.onRoot().assertIsDisplayed()
        assertFalse(composeRule.activity.isFinishing)
    }

    private companion object {
        const val UI_TIMEOUT_MS = 20_000L
        val ONBOARDING_TEXTS = listOf("Skip", "Next")
        val MAIN_UI_TEXTS = listOf("Home", "Connect", "Not connected")
    }
}
