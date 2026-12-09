package com.trustdrop.app

import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.trustdrop.app.state.TrustDropStore
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h915dp")
class MainActivityLaunchTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun onboardingDoesNotExposePreviewModeAndNavigatesProductScreensCleanly() {
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            val scope = rememberCoroutineScope()
            val store = remember { TrustDropStore(scope) }
            TrustDropRoot(store = store)
        }
        composeTestRule.mainClock.advanceTimeBy(100)
        assertTrue(composeTestRule.onAllNodesWithText("Preview App Now").fetchSemanticsNodes().isEmpty())

        composeTestRule.onNodeWithText("Create Account").performClick()
        repeat(12) { composeTestRule.mainClock.advanceTimeBy(50) }

        // @ prefix stays locked outside the editable handle box
        assertTrue(composeTestRule.onAllNodesWithText("@").fetchSemanticsNodes().isNotEmpty())
        composeTestRule.onNodeWithText("TrustDrop User").performTextReplacement("Goutham Reddy")
        repeat(4) { composeTestRule.mainClock.advanceTimeBy(50) }

        composeTestRule.onNodeWithText("Continue").performClick()
        repeat(12) { composeTestRule.mainClock.advanceTimeBy(50) }
        assertTrue(composeTestRule.onAllNodesWithText("BACKEND SERVER URL").fetchSemanticsNodes().isEmpty())

        composeTestRule.onNodeWithText("Enter TrustDrop").performClick()
        repeat(12) { composeTestRule.mainClock.advanceTimeBy(50) }

        assertTrue(composeTestRule.onAllNodesWithText("Trusted Online").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("Design Partner").fetchSemanticsNodes().isEmpty())
        assertTrue(composeTestRule.onAllNodesWithContentDescription("Scan QR Code").fetchSemanticsNodes().isEmpty())
        assertTrue(composeTestRule.onAllNodesWithContentDescription("Add Trusted Device").fetchSemanticsNodes().isEmpty())
        assertTrue(composeTestRule.onAllNodesWithContentDescription("Refresh").fetchSemanticsNodes().isNotEmpty())

        composeTestRule.onNodeWithText("Devices").performClick()
        repeat(6) { composeTestRule.mainClock.advanceTimeBy(50) }
        assertTrue(composeTestRule.onAllNodesWithContentDescription("Scan QR Code").fetchSemanticsNodes().isEmpty())
        assertTrue(composeTestRule.onAllNodesWithContentDescription("Add Trusted Device").fetchSemanticsNodes().isEmpty())
        assertTrue(composeTestRule.onAllNodesWithContentDescription("Refresh").fetchSemanticsNodes().isNotEmpty())

        composeTestRule.onNodeWithText("Groups").performClick()
        repeat(6) { composeTestRule.mainClock.advanceTimeBy(50) }
        assertTrue(composeTestRule.onAllNodesWithText("Project Team").fetchSemanticsNodes().isEmpty())
        assertTrue(composeTestRule.onAllNodesWithContentDescription("Refresh").fetchSemanticsNodes().isNotEmpty())

        composeTestRule.onNodeWithText("Transfers").performClick()
        repeat(6) { composeTestRule.mainClock.advanceTimeBy(50) }
        assertTrue(composeTestRule.onAllNodesWithText("Send Files").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("Test Incoming").fetchSemanticsNodes().isEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("Start Sample Transfer").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun qrSheetAndManualPayloadFlowWorkInProductMode() {
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            val scope = rememberCoroutineScope()
            val store = remember { TrustDropStore(scope) }
            TrustDropRoot(store = store)
        }
        composeTestRule.mainClock.advanceTimeBy(100)
        composeTestRule.onNodeWithText("Create Account").performClick()
        repeat(12) { composeTestRule.mainClock.advanceTimeBy(50) }
        composeTestRule.onNodeWithText("Continue").performClick()
        repeat(12) { composeTestRule.mainClock.advanceTimeBy(50) }
        composeTestRule.onNodeWithText("Enter TrustDrop").performClick()
        repeat(12) { composeTestRule.mainClock.advanceTimeBy(50) }

        composeTestRule.onNodeWithContentDescription("My QR Code").performClick()
        repeat(10) { composeTestRule.mainClock.advanceTimeBy(50) }
        assertTrue(composeTestRule.onAllNodesWithText("My QR").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("Scan QR").fetchSemanticsNodes().isNotEmpty())

        composeTestRule.onNodeWithText("Scan QR").performSemanticsAction(SemanticsActions.OnClick)
        repeat(10) { composeTestRule.mainClock.advanceTimeBy(50) }
        assertTrue(composeTestRule.onAllNodesWithText("SCANNER READY").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("Scan Peer (@nova_9120)").fetchSemanticsNodes().isEmpty())

        composeTestRule.onNodeWithText("Or enter QR link / invite code").performTextInput("TD-REAL-1234")
        composeTestRule.onNodeWithText("Connect QR Payload").performClick()
        repeat(10) { composeTestRule.mainClock.advanceTimeBy(50) }
    }
}
