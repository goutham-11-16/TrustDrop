package com.trustdrop.app

import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import com.trustdrop.app.state.TrustDropStore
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
    fun previewAppNowTransitionsAndNavigatesWithoutCrashing() {
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            val scope = rememberCoroutineScope()
            val store = remember { TrustDropStore(scope) }
            TrustDropRoot(store = store)
        }
        composeTestRule.mainClock.advanceTimeBy(100)
        composeTestRule.onNodeWithText("Preview App Now").performClick()
        repeat(10) { composeTestRule.mainClock.advanceTimeBy(50) }

        assert(composeTestRule.onAllNodesWithText("Trusted Online").fetchSemanticsNodes().isNotEmpty())

        composeTestRule.onNodeWithText("Devices").performClick()
        repeat(6) { composeTestRule.mainClock.advanceTimeBy(50) }
        assert(composeTestRule.onAllNodesWithText("Design Partner").fetchSemanticsNodes().isNotEmpty())

        composeTestRule.onNodeWithText("Groups").performClick()
        repeat(6) { composeTestRule.mainClock.advanceTimeBy(50) }
        assert(composeTestRule.onAllNodesWithText("Project Team").fetchSemanticsNodes().isNotEmpty())

        composeTestRule.onNodeWithText("Transfers").performClick()
        repeat(6) { composeTestRule.mainClock.advanceTimeBy(50) }
        assert(composeTestRule.onAllNodesWithText("Send Files").fetchSemanticsNodes().isNotEmpty())
        assert(composeTestRule.onAllNodesWithText("Pause").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun fullOnboardingFlowTransitionsWithoutCrashing() {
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

        assert(composeTestRule.onAllNodesWithText("Trusted Online").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun qrSheetAndScanQrFlowWorkWithoutCrashing() {
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            val scope = rememberCoroutineScope()
            val store = remember { TrustDropStore(scope) }
            TrustDropRoot(store = store)
        }
        composeTestRule.mainClock.advanceTimeBy(100)
        composeTestRule.onNodeWithText("Preview App Now").performClick()
        repeat(10) { composeTestRule.mainClock.advanceTimeBy(50) }

        composeTestRule.onNodeWithContentDescription("My QR Code").performClick()
        repeat(10) { composeTestRule.mainClock.advanceTimeBy(50) }
        assert(composeTestRule.onAllNodesWithText("My QR").fetchSemanticsNodes().isNotEmpty())
        assert(composeTestRule.onAllNodesWithText("Scan QR").fetchSemanticsNodes().isNotEmpty())

        composeTestRule.onNodeWithText("Scan QR").performSemanticsAction(SemanticsActions.OnClick)
        repeat(10) { composeTestRule.mainClock.advanceTimeBy(50) }
        assert(composeTestRule.onAllNodesWithText("SCANNER READY").fetchSemanticsNodes().isNotEmpty())

        composeTestRule.onNodeWithText("Scan Peer (@nova_9120)").performSemanticsAction(SemanticsActions.OnClick)
        repeat(10) { composeTestRule.mainClock.advanceTimeBy(50) }
        assert(composeTestRule.onAllNodesWithText("Trust request sent to @nova_9120").fetchSemanticsNodes().isNotEmpty())
    }
}
