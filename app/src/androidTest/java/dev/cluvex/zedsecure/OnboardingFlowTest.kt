package dev.cluvex.zedsecure

import android.Manifest
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.rule.GrantPermissionRule
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * First-run flow, offline: skipping onboarding must reach the main UI.
 * If a previous test already completed onboarding (app data persists
 * across instrumentation tests), the main UI must already be showing.
 * Deliberately does not tap Connect: that needs a server config and the
 * system VPN-consent dialog, neither of which belongs in a smoke test.
 */
@RunWith(AndroidJUnit4::class)
@LargeTest
class OnboardingFlowTest {

    @get:Rule(order = 0)
    val grantNotifications: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private fun anyTextPresent(texts: List<String>): Boolean = texts.any { text ->
        composeRule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun skippingOnboardingReachesMainUi() {
        composeRule.waitUntil(timeoutMillis = UI_TIMEOUT_MS) {
            anyTextPresent(listOf("Skip") + MAIN_UI_TEXTS)
        }

        val skipShown =
            composeRule.onAllNodesWithText("Skip").fetchSemanticsNodes().isNotEmpty()
        if (skipShown) {
            composeRule.onNodeWithText("Skip").performClick()
            composeRule.waitUntil(timeoutMillis = UI_TIMEOUT_MS) {
                anyTextPresent(MAIN_UI_TEXTS)
            }
        }

        assertTrue(
            "main UI not shown after onboarding",
            anyTextPresent(MAIN_UI_TEXTS),
        )
    }

    private companion object {
        const val UI_TIMEOUT_MS = 20_000L
        val MAIN_UI_TEXTS = listOf("Home", "Connect", "Not connected")
    }
}
