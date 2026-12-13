package io.github.hossamsanad.cardkit.demo

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.hossamsanad.cardkit.android.KeystoreSigner
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** End-to-end tests through the real UI, the real library and the real Android Keystore. */
@RunWith(AndroidJUnit4::class)
class AppTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Before
    fun startWithoutAKey() = KeystoreSigner.delete("cardkit-demo-device-key")

    @Test
    fun readingTheSimulatedCardShowsItsLabelItsDataAndTheTrace() {
        compose.onNodeWithTag(Tags.READ_SIMULATED).performClick()

        compose.waitUntil(5_000) { compose.onAllNodesWithTag(Tags.CARD_LABEL).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(Tags.CARD_LABEL).assertTextEquals(DemoCard.LABEL)

        // The first exchange of the trace is SELECT by the demo card's identifier.
        val list = compose.onNode(hasScrollAction())
        list.performScrollToNode(hasText("00 A4 04 00 06 F0 00 00 00 01 01 00"))
        // A record's content, decoded: the cardholder name tag with its text.
        list.performScrollToNode(hasText("Cardholder name"))
        list.performScrollToNode(hasText("\"DEMO HOLDER\"", substring = true))
    }

    @Test
    fun readingTwiceReplacesTheTraceInsteadOfAppending() {
        compose.onNodeWithTag(Tags.READ_SIMULATED).performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag(Tags.CARD_LABEL).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(Tags.READ_SIMULATED).performClick()
        compose.waitForIdle()

        // Checked before scrolling: a lazy list drops items that leave the screen.
        compose.onAllNodesWithTag(Tags.CARD_LABEL).assertCountEquals(1)
        // SELECT, 3 records, and one refusal for each of the 10 files tried: 14, not 28.
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("PROTOCOL TRACE · 14 EXCHANGES"))
    }

    @Test
    fun aKeyCanBeCreatedAndDeleted() {
        compose.onNodeWithText("Device key").performClick()
        compose.onNodeWithTag(Tags.KEY_STATUS).assertTextEquals("No key yet")

        compose.onNodeWithText("Create key").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Key ready")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Protection").assertExists()

        compose.onNodeWithText("Delete key").performClick()
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("No key yet")).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun aVerifierThatCannotBeReachedIsReportedNotCrashedOn() {
        compose.onNodeWithText("Device key").performClick()
        // Nothing listens on port 9 of the emulator itself.
        compose.onNodeWithTag(Tags.VERIFIER_URL).performTextReplacement("http://127.0.0.1:9")
        compose.onNodeWithText("Enrol and prove").performClick()

        compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag(Tags.KEY_RESULT)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(Tags.KEY_RESULT).assertTextEquals("The verifier could not be reached.")
    }

    @Test
    fun aCleartextAddressOutsideHttpIsRefused() {
        compose.onNodeWithText("Device key").performClick()
        compose.onNodeWithTag(Tags.VERIFIER_URL).performTextReplacement("ftp://example.com")
        compose.onNodeWithText("Enrol and prove").performClick()

        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag(Tags.KEY_RESULT)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(Tags.KEY_RESULT).assertTextEquals("Not a usable verifier address. It must start with https://")
    }

    /**
     * Against a running verifier. Skipped unless its address is given:
     * `./gradlew :app:connectedDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.verifierUrl=http://10.0.2.2:8080`
     */
    @Test
    fun theKeystoreKeyProvesPossessionToARealVerifier() {
        val verifierUrl = InstrumentationRegistry.getArguments().getString("verifierUrl")
        assumeTrue("no verifierUrl argument given", verifierUrl != null)

        compose.onNodeWithText("Device key").performClick()
        compose.onNodeWithTag(Tags.VERIFIER_URL).performTextReplacement(verifierUrl!!)
        compose.onNodeWithText("Enrol and prove").performClick()

        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag(Tags.KEY_RESULT)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasTestTag(Tags.KEY_RESULT) and hasText("Verified.", substring = true)).assertExists()
    }
}
