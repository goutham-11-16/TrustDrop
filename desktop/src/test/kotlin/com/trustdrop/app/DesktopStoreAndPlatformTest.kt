package com.trustdrop.app

import com.trustdrop.app.crypto.DeviceKeyManager
import com.trustdrop.app.data.AppSettingsState
import com.trustdrop.app.data.FileCategory
import com.trustdrop.app.data.TrustDropSessionPrefs
import com.trustdrop.app.platform.LinuxFilePicker
import com.trustdrop.app.transfer.ChunkBitmap
import com.trustdrop.app.transfer.DriveChunker
import com.trustdrop.app.transfer.DriveFrame
import com.trustdrop.app.transfer.DriveWireCodec
import com.trustdrop.app.ui.theme.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Base64

class DesktopStoreAndPlatformTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun deviceKeyManagerGeneratesAndSignsEd25519Challenge() {
        val dir = tempFolder.newFolder("keys")
        val km = DeviceKeyManager(dataDir = dir)
        val pubB64 = km.getOrCreatePublicKeyBase64()
        val pubBytes = Base64.getDecoder().decode(pubB64)
        assertEquals(32, pubBytes.size)
        assertTrue(km.getFingerprint().startsWith("ED25519: "))

        val sigB64 = km.signChallengeNonce("nonce_linux_123")
        val sigBytes = Base64.getDecoder().decode(sigB64)
        assertEquals(64, sigBytes.size)

        // Reload from disk preserves exact same public key
        val kmReloaded = DeviceKeyManager(dataDir = dir)
        assertEquals(pubB64, kmReloaded.getOrCreatePublicKeyBase64())
    }

    @Test
    fun sessionPrefsPersistsDesktopSettingsAndAuthCleanly() {
        val cfg = tempFolder.newFolder("cfg")
        val data = tempFolder.newFolder("data")
        val prefs = TrustDropSessionPrefs(configDir = cfg, dataDir = data)

        prefs.saveSession(
            serverUrl = "https://3000-agrfsfzpytccx5pfvelbqk77cu.instabox.tech",
            authToken = "jwt_abc",
            refreshToken = "rt_xyz",
            userId = "td_usr_1",
            deviceId = "dev_linux_1",
            username = "@linuxfox_1234",
            displayName = "Linux Tester",
            inviteCode = "TD-ABCD-1234",
        )
        prefs.saveLinkedGoogleEmail("tester@gmail.com")
        prefs.saveSettings(
            AppSettingsState(
                themeMode = ThemeMode.LIGHT,
                liquidGlassEnabled = false,
                autoAcceptOwnDevices = true,
                minimizeToTrayOnClose = false,
                saveDirectoryPath = data.absolutePath,
            ),
        )

        val loaded = prefs.load()
        assertTrue(loaded.hasSession)
        assertEquals("dev_linux_1", loaded.deviceId)
        assertEquals("tester@gmail.com", loaded.linkedGoogleEmail)
        assertEquals(ThemeMode.LIGHT, loaded.themeMode)
        assertFalse(loaded.liquidGlassEnabled)
        assertTrue(loaded.autoAcceptOwnDevices)
        assertFalse(loaded.minimizeToTrayOnClose)
        assertEquals(data.absolutePath, loaded.saveDirectoryPath)

        prefs.clearAuth()
        val afterClear = prefs.load()
        assertFalse(afterClear.hasSession)
        assertNull(afterClear.linkedGoogleEmail)
    }

    @Test
    fun filePickerMapsCategoriesAndDriveWireCodecRoundTrips() {
        val sample = File(tempFolder.newFolder("files"), "report.pdf").apply {
            writeBytes(ByteArray(2048) { 7 })
        }
        val items = LinuxFilePicker.toPickedFileItems(listOf(sample))
        assertEquals(1, items.size)
        assertEquals(FileCategory.DOCUMENT, items.first().category)
        assertEquals(2048L, items.first().sizeBytes)

        val frame = DriveFrame.Chunk(
            transferId = "tx_1",
            index = 0,
            subOffset = 0,
            chunkTotalLength = 2048,
            data = byteArrayOf(1, 2, 3, 4),
        )
        val encoded = DriveWireCodec.encode(frame)
        val decoded = DriveWireCodec.decode(encoded) as? DriveFrame.Chunk
        assertNotNull(decoded)
        assertEquals("tx_1", decoded?.transferId)
        assertEquals(4, decoded?.data?.size)

        val bm = ChunkBitmap(10)
        bm.set(3)
        assertFalse(bm.allSet())
        assertEquals(1, bm.count())
        assertEquals(9, bm.missingIndices().size)
        assertTrue(DriveChunker.selectChunkSize(1024L * 1024L) > 0)
    }

    @Test
    fun lanNetworkDiscoversAtLeastOneIpv4OrHandlesLoopbackCleanly() {
        val ips = com.trustdrop.app.transfer.LocalSendLanNetwork.collectLocalLanIpv4s()
        // All returned IPs must be valid non-empty IPv4 strings
        ips.forEach { ip ->
            assertTrue("Expected IPv4 address, got $ip", ip.count { it == '.' } == 3)
        }
    }
}
