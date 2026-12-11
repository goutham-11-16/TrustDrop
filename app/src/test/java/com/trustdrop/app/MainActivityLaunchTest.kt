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
import androidx.compose.ui.unit.dp
import com.trustdrop.app.data.PickedFileItem
import com.trustdrop.app.data.FileCategory
import com.trustdrop.app.data.TransferDirection
import com.trustdrop.app.data.TransferHistoryItem
import com.trustdrop.app.data.TransferPath
import com.trustdrop.app.data.TransferState
import com.trustdrop.app.state.TrustDropStore
import com.trustdrop.app.ui.screens.HistoryDetailsScreen
import com.trustdrop.app.ui.screens.ProfileScreen
import com.trustdrop.app.ui.screens.QuickTransferScreen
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

        // Device step -> Continue -> Passkey onboarding step with Add Passkey & Skip for now
        composeTestRule.onNodeWithText("Continue").performClick()
        repeat(12) { composeTestRule.mainClock.advanceTimeBy(50) }
        assertTrue(composeTestRule.onAllNodesWithText("Add Passkey").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("Skip for now").fetchSemanticsNodes().isNotEmpty())

        composeTestRule.onNodeWithText("Skip for now").performClick()
        repeat(12) { composeTestRule.mainClock.advanceTimeBy(50) }

        assertTrue(composeTestRule.onAllNodesWithText("Trusted Online").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("Design Partner").fetchSemanticsNodes().isEmpty())
        assertTrue(composeTestRule.onAllNodesWithContentDescription("Scan QR Code").fetchSemanticsNodes().isEmpty())
        assertTrue(composeTestRule.onAllNodesWithContentDescription("Add Trusted Device").fetchSemanticsNodes().isEmpty())
        assertTrue(composeTestRule.onAllNodesWithContentDescription("Refresh").fetchSemanticsNodes().isEmpty())

        composeTestRule.onNodeWithText("Devices").performClick()
        repeat(6) { composeTestRule.mainClock.advanceTimeBy(50) }
        assertTrue(composeTestRule.onAllNodesWithContentDescription("Scan QR Code").fetchSemanticsNodes().isEmpty())
        assertTrue(composeTestRule.onAllNodesWithContentDescription("Add Trusted Device").fetchSemanticsNodes().isEmpty())
        assertTrue(composeTestRule.onAllNodesWithContentDescription("Refresh").fetchSemanticsNodes().isEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("Send Request").fetchSemanticsNodes().isNotEmpty())

        composeTestRule.onNodeWithText("Groups").performClick()
        repeat(6) { composeTestRule.mainClock.advanceTimeBy(50) }
        assertTrue(composeTestRule.onAllNodesWithText("Project Team").fetchSemanticsNodes().isEmpty())
        assertTrue(composeTestRule.onAllNodesWithContentDescription("Refresh").fetchSemanticsNodes().isEmpty())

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
        composeTestRule.onNodeWithText("Continue").performClick()
        repeat(12) { composeTestRule.mainClock.advanceTimeBy(50) }
        composeTestRule.onNodeWithText("Skip for now").performClick()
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

    @Test
    fun homeQuickTransferAutoConnectionPathAndHistoryDetailsWork() {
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
        composeTestRule.onNodeWithText("Continue").performClick()
        repeat(12) { composeTestRule.mainClock.advanceTimeBy(50) }
        composeTestRule.onNodeWithText("Skip for now").performClick()
        repeat(12) { composeTestRule.mainClock.advanceTimeBy(50) }

        // Quick Transfer card is present on Home with Send and Receive
        assertTrue(composeTestRule.onAllNodesWithText("Quick Transfer").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("Send").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("Receive").fetchSemanticsNodes().isNotEmpty())

        // Open Quick Transfer chooser via header tap -> shows both Send & Receive descriptions
        composeTestRule.onNodeWithText("Quick Transfer").performClick()
        repeat(10) { composeTestRule.mainClock.advanceTimeBy(50) }
        assertTrue(composeTestRule.onAllNodesWithText("Instant one-time QR transfer without adding contacts").fetchSemanticsNodes().isNotEmpty())

        // Back button returns to Home
        composeTestRule.onNodeWithContentDescription("Back").performClick()
        repeat(10) { composeTestRule.mainClock.advanceTimeBy(50) }
        assertTrue(composeTestRule.onAllNodesWithText("Trusted Online").fetchSemanticsNodes().isNotEmpty())

        // Transfers -> Send Files no longer asks user to pick Connection Path manually
        composeTestRule.onNodeWithText("Transfers").performClick()
        repeat(10) { composeTestRule.mainClock.advanceTimeBy(50) }
        composeTestRule.onNodeWithText("Send Files").performClick()
        repeat(10) { composeTestRule.mainClock.advanceTimeBy(50) }
        assertTrue(composeTestRule.onAllNodesWithText("Connection Path").fetchSemanticsNodes().isEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("Pick Files from Device Storage").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun historyDetailsScreenDisplaysFullMetadata() {
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            val scope = rememberCoroutineScope()
            val store = remember {
                TrustDropStore(scope)
            }
            HistoryDetailsScreen(
                store = store,
                transferId = "tx_missing_check",
                contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                onBack = {},
            )
        }
        composeTestRule.mainClock.advanceTimeBy(100)
        assertTrue(composeTestRule.onAllNodesWithText("Transfer Details").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun androidTvModeRendersPairingQrAndDashboardCleanly() {
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            val scope = rememberCoroutineScope()
            val store = remember { TrustDropStore(scope) }
            TrustDropRoot(store = store, forceTvMode = true)
        }
        composeTestRule.mainClock.advanceTimeBy(150)
        assertTrue(composeTestRule.onAllNodesWithText("TV Glass Edition").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("Scan from Phone").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("Shared Household TV").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("Continue with Google").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun onboardingRestoreAccountAccessibleFromWelcomeAndIdentitySteps() {
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            val scope = rememberCoroutineScope()
            val store = remember { TrustDropStore(scope) }
            TrustDropRoot(store = store)
        }
        composeTestRule.mainClock.advanceTimeBy(100)
        assertTrue(composeTestRule.onAllNodesWithText("Continue with Google").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("Restore Existing Account").fetchSemanticsNodes().isNotEmpty())

        composeTestRule.onNodeWithText("Create Account").performClick()
        repeat(10) { composeTestRule.mainClock.advanceTimeBy(50) }
        assertTrue(composeTestRule.onAllNodesWithText("Already have an account? Restore Account").fetchSemanticsNodes().isNotEmpty())

        composeTestRule.onNodeWithText("Already have an account? Restore Account").performClick()
        repeat(10) { composeTestRule.mainClock.advanceTimeBy(50) }
        assertTrue(composeTestRule.onAllNodesWithText("Restore account.").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("Recovery").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("Device").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("Passkey").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("Google").fetchSemanticsNodes().isNotEmpty())

        composeTestRule.onNodeWithText("Passkey").performSemanticsAction(SemanticsActions.OnClick)
        repeat(8) { composeTestRule.mainClock.advanceTimeBy(50) }
        assertTrue(composeTestRule.onAllNodesWithText("1-Tap Passkey Sign-In").fetchSemanticsNodes().isNotEmpty())

        composeTestRule.onNodeWithText("Google").performSemanticsAction(SemanticsActions.OnClick)
        repeat(8) { composeTestRule.mainClock.advanceTimeBy(50) }
        assertTrue(composeTestRule.onAllNodesWithText("Continue with Google").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun profileScreenShowsGoogleSignInOptionWhenSkippedInOnboarding() {
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            val scope = rememberCoroutineScope()
            val store = remember { TrustDropStore(scope) }
            ProfileScreen(
                store = store,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                onOpenDevices = {},
                onOpenSecurity = {},
                onOpenSettings = {},
            )
        }
        composeTestRule.mainClock.advanceTimeBy(100)
        assertTrue(composeTestRule.onAllNodesWithText("Sign in with Google").fetchSemanticsNodes().isNotEmpty())
        assertTrue(composeTestRule.onAllNodesWithText("Link Gmail to map your previous & current data to Google").fetchSemanticsNodes().isNotEmpty())
    }

    @Test
    fun localStorageScannerFindsAppFilesAndIgnoresTvStubPicker() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        assertTrue(!com.trustdrop.app.data.hasRealDocumentPicker(ctx))
        val recvDir = java.io.File(ctx.filesDir, "received").apply { mkdirs() }
        val sample = java.io.File(recvDir, "tv_sample_clip.mp4").apply {
            writeBytes(ByteArray(2048) { 0x42 })
        }
        try {
            val entries = kotlinx.coroutines.runBlocking { com.trustdrop.app.data.scanLocalStorageEntries(ctx) }
            assertTrue(entries.any { it.name == "tv_sample_clip.mp4" && it.sizeBytes == 2048L })
        } finally {
            sample.delete()
        }
    }
}
