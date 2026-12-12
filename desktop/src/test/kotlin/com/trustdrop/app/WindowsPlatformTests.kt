package com.trustdrop.app

import com.google.crypto.tink.subtle.Ed25519Verify
import com.trustdrop.app.auth.DesktopBrowserGoogleAuth
import com.trustdrop.app.crypto.DeviceKeyManager
import com.trustdrop.app.data.AppSettingsState
import com.trustdrop.app.data.TransferPermission
import com.trustdrop.app.data.TrustDropSessionPrefs
import com.trustdrop.app.platform.PlatformInfo
import com.trustdrop.app.platform.SingleInstanceLock
import com.trustdrop.app.transfer.ChunkBitmap
import com.trustdrop.app.transfer.DriveChunker
import com.trustdrop.app.transfer.DriveFrame
import com.trustdrop.app.transfer.DriveWireCodec
import com.trustdrop.app.transfer.LocalSendLanNetwork
import com.trustdrop.app.ui.theme.ThemeMode
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class WindowsPlatformTests {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sanitizeFileNameHandlesWindowsReservedAndIllegalChars() {
        assertEquals("report_final_.pdf", PlatformInfo.sanitizeFileName("../../evil/report<final>.pdf"))
        assertEquals("_CON.txt", PlatformInfo.sanitizeFileName("CON.txt"))
        assertEquals("_nul", PlatformInfo.sanitizeFileName("nul"))
        assertEquals("_COM1.log", PlatformInfo.sanitizeFileName("COM1.log"))
        assertEquals("clean_name", PlatformInfo.sanitizeFileName("clean:name...   "))
        assertEquals("received_file.bin", PlatformInfo.sanitizeFileName("..."))
        assertEquals("c.mkv", PlatformInfo.sanitizeFileName("a\\b/c.mkv"))
        assertEquals("bad_name_.mkv", PlatformInfo.sanitizeFileName("bad|name?.mkv"))

        val longName = "x".repeat(250) + ".tar.gz"
        val sanitizedLong = PlatformInfo.sanitizeFileName(longName)
        assertTrue(sanitizedLong.length <= 200)
        assertTrue(sanitizedLong.endsWith(".gz"))
    }

    @Test
    fun deviceKeyManagerGeneratesVerifiableEd25519IdentityAndPersists() {
        val dataDir = tempFolder.newFolder("keys")
        val km1 = DeviceKeyManager(dataDir)
        val pubB64 = km1.getOrCreatePublicKeyBase64()
        val pubBytes = Base64.getDecoder().decode(pubB64)
        assertEquals(32, pubBytes.size)
        assertTrue(km1.getFingerprint().startsWith("ED25519: "))

        val nonce = DeviceKeyManager.randomNonce()
        val sigBytes = Base64.getDecoder().decode(km1.signChallengeNonce(nonce))
        Ed25519Verify(pubBytes).verify(sigBytes, nonce.toByteArray(StandardCharsets.UTF_8))

        // Reloading from disk keeps exact same public key & valid signature
        val km2 = DeviceKeyManager(dataDir)
        assertEquals(pubB64, km2.getOrCreatePublicKeyBase64())
        val sig2 = Base64.getDecoder().decode(km2.signChallengeNonce("next-nonce"))
        Ed25519Verify(pubBytes).verify(sig2, "next-nonce".toByteArray(StandardCharsets.UTF_8))
    }

    @Test
    fun sessionPrefsRoundTripsAndClearsAuthCleanly() {
        val cfg = tempFolder.newFolder("cfg")
        val data = tempFolder.newFolder("data")
        val prefs = TrustDropSessionPrefs(configDir = cfg, dataDir = data)

        prefs.saveSession(
            serverUrl = "https://example.org/",
            authToken = "tok-123",
            refreshToken = "ref-456",
            userId = "u_1",
            deviceId = "d_1",
            username = "winuser",
            displayName = "Windows User",
            inviteCode = "INV99",
        )
        prefs.saveSettings(
            AppSettingsState(
                backendUrl = "https://example.org",
                backupBackendUrl = "https://backup.example.org",
                themeMode = ThemeMode.SYSTEM,
                liquidGlassEnabled = true,
                reduceBlur = true,
                preferLanDirect = true,
                allowTurnFallback = false,
                autoVerifySha256 = true,
                autoAcceptOwnDevices = true,
                defaultPermission = TransferPermission.ALWAYS_ACCEPT,
                notificationsEnabled = true,
                saveDirectoryPath = File(data, "Downloads").absolutePath,
                alwaysReadyEnabled = true,
                minimizeToTrayOnClose = true,
                launchOnLogin = true,
            ),
        )

        val loaded = prefs.load()
        assertTrue(loaded.hasSession)
        assertEquals("tok-123", loaded.authToken)
        assertEquals("ref-456", loaded.refreshToken)
        assertEquals("d_1", loaded.deviceId)
        assertEquals(ThemeMode.SYSTEM, loaded.themeMode)
        assertEquals(TransferPermission.ALWAYS_ACCEPT, loaded.defaultPermission)
        assertTrue(loaded.launchOnLogin)

        prefs.clearAuth()
        val cleared = prefs.load()
        assertFalse(cleared.hasSession)
        assertNull(cleared.authToken)
        assertNull(cleared.refreshToken)
        assertNull(cleared.deviceId)
    }

    @Test
    fun lanNetworkFiltersWindowsVirtualAndVpnAdapters() {
        assertTrue(LocalSendLanNetwork.isVirtualOrTunnelAdapterName("eth4", "vEthernet (WSL)"))
        assertTrue(LocalSendLanNetwork.isVirtualOrTunnelAdapterName("eth5", "Hyper-V Virtual Ethernet Adapter"))
        assertTrue(LocalSendLanNetwork.isVirtualOrTunnelAdapterName("net1", "VirtualBox Host-Only Ethernet Adapter"))
        assertTrue(LocalSendLanNetwork.isVirtualOrTunnelAdapterName("wg0", "WireGuard Tunnel"))
        assertTrue(LocalSendLanNetwork.isVirtualOrTunnelAdapterName("tailscale0", "Tailscale Tunnel"))
        assertTrue(LocalSendLanNetwork.isVirtualOrTunnelAdapterName("tun0", "TAP-Windows Adapter V9"))

        assertFalse(LocalSendLanNetwork.isVirtualOrTunnelAdapterName("wlan0", "Intel(R) Wi-Fi 6E AX211 160MHz"))
        assertFalse(LocalSendLanNetwork.isVirtualOrTunnelAdapterName("eth0", "Realtek PCIe GbE Family Controller"))
    }

    @Test
    fun desktopGoogleAuthValidatesStateCsrfAndExtractsToken() {
        val ok = DesktopBrowserGoogleAuth.validateCallbackPayload(
            formBody = "idToken=jwt_abc&state=state_123&email=user%40gmail.com&name=Goutham",
            rawQuery = "",
            expectedState = "state_123",
        )
        assertTrue(ok.isSuccess)
        assertEquals("jwt_abc", ok.getOrThrow().idToken)
        assertEquals("user@gmail.com", ok.getOrThrow().email)
        assertEquals("Goutham", ok.getOrThrow().displayName)

        val badState = DesktopBrowserGoogleAuth.validateCallbackPayload(
            formBody = "idToken=jwt_abc&state=wrong",
            rawQuery = "",
            expectedState = "state_123",
        )
        assertTrue(badState.isFailure)

        val missingToken = DesktopBrowserGoogleAuth.validateCallbackPayload(
            formBody = "state=state_123",
            rawQuery = "",
            expectedState = "state_123",
        )
        assertTrue(missingToken.isFailure)
    }

    @Test
    fun driveChunkerBitmapAndFrameCodecRoundTrip() {
        val fileSize = 5 * 1024 * 1024L
        val chunkSize = DriveChunker.selectChunkSize(fileSize)
        assertEquals(256 * 1024, chunkSize)
        val count = DriveChunker.chunkCount(fileSize, chunkSize)
        assertEquals(20, count)

        val bitmap = ChunkBitmap(count)
        bitmap.set(0)
        bitmap.set(19)
        assertEquals(2, bitmap.count())
        val restored = ChunkBitmap.deserialize(count, bitmap.serialize())
        assertTrue(restored.get(0))
        assertTrue(restored.get(19))
        assertFalse(restored.get(1))

        val payload = "hello-windows-drive".toByteArray(StandardCharsets.UTF_8)
        val frame = DriveFrame.Chunk(
            transferId = "tx_win_1",
            index = 7,
            subOffset = 0,
            chunkTotalLength = payload.size,
            data = payload,
        )
        val decoded = DriveWireCodec.decode(DriveWireCodec.encode(frame)) as? DriveFrame.Chunk
        assertNotNull(decoded)
        assertEquals("tx_win_1", decoded!!.transferId)
        assertEquals(7, decoded.index)
        assertArrayEquals(payload, decoded.data)
    }

    @Test
    fun singleInstanceLockForwardsSecondaryFileArgs() {
        val dir = tempFolder.newFolder("lock")
        val latch = CountDownLatch(1)
        var receivedArgs: List<String> = emptyList()

        val primary = SingleInstanceLock(dir)
        val secondary = SingleInstanceLock(dir)
        try {
            assertTrue(
                primary.acquireOrForward(emptyArray()) { args ->
                    receivedArgs = args
                    latch.countDown()
                },
            )
            val secondaryAcquired = secondary.acquireOrForward(
                arrayOf("C:\\Users\\Test\\Downloads\\photo.png"),
            ) {}
            assertFalse(secondaryAcquired)
            assertTrue(latch.await(3, TimeUnit.SECONDS))
            assertEquals(listOf("C:\\Users\\Test\\Downloads\\photo.png"), receivedArgs)
        } finally {
            secondary.close()
            primary.close()
        }
    }
}
