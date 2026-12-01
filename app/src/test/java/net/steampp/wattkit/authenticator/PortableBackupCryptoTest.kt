package net.steampp.wattkit.authenticator

import net.steampp.wattkit.ui.screens.BoundedReadResult
import net.steampp.wattkit.ui.screens.readBoundedBytes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream

class PortableBackupCryptoTest {
    @Test
    fun encryptedBackupRoundTripsAcrossInstances() {
        val original = """[{"account_name":"Steam","shared_secret":"c2VjcmV0"}]""".toByteArray()
        val password = "correct horse battery".toCharArray()

        val encrypted = PortableBackupCrypto.encrypt(original, password)

        assertTrue(PortableBackupCrypto.isBackupFile(encrypted))
        assertArrayEquals(original, PortableBackupCrypto.decrypt(encrypted, password))
    }

    @Test
    fun restoresLegacyV1BackupWithUnicodePassphrase() {
        // Generated independently using Python hashlib.pbkdf2_hmac and cryptography AESGCM.
        val fixture = "4c4e424b0100033450000102030405060708090a0b0c0d0e0f101112131415161718191a1b1be6683c46ed482ca9270845f0e676b055160335ff50271172651ed91bcc8e5ab2d4"
            .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        assertArrayEquals(
            "v1 Unicode fixture".toByteArray(),
            PortableBackupCrypto.decrypt(fixture, "安全备份 correct horse 🐎".toCharArray())
        )
    }

    @Test
    fun backupSizeLimitMatchesTheFilePicker() {
        val password = "correct horse battery".toCharArray()
        val maxSize = PortableBackupCrypto.MAX_FILE_BYTES
        assertThrows(PortableBackupCrypto.BackupTooLargeException::class.java) {
            PortableBackupCrypto.encrypt(ByteArray(maxSize), password)
        }
        assertNull(PortableBackupCrypto.decrypt(ByteArray(maxSize + 1), password))
        val truncated = "LNBK".toByteArray()
        assertTrue(PortableBackupCrypto.isBackupFile(truncated))
        assertNull(PortableBackupCrypto.decrypt(truncated, password))
    }

    @Test
    fun restoreKeepsLocalIdsAndDoesNotTrustCollidingFileIds() {
        val existing = SteamAccount("local-one", "One", "old")
        val second = SteamAccount("local-two", "Two", "old")
        val (merged, count) = mergeImportedAccounts(
            listOf(existing, second),
            listOf(
                SteamAccount(second.id, "ONE", "new-one"),
                SteamAccount(second.id, "Three", "new-three"),
                SteamAccount(second.id, "THREE", "final-three")
            )
        )
        assertEquals(2, count)
        assertEquals(listOf("Two", "ONE", "THREE"), merged.map { it.accountName })
        assertEquals(existing.id, merged[1].id)
        assertEquals("final-three", merged[2].sharedSecret)
        assertEquals(3, merged.map { it.id }.distinct().size)
    }

    @Test
    fun wrongPassphraseDoesNotReturnPlaintext() {
        val encrypted = PortableBackupCrypto.encrypt(
            "private account data".toByteArray(),
            "correct horse battery".toCharArray()
        )

        assertNull(PortableBackupCrypto.decrypt(encrypted, "incorrect passphrase".toCharArray()))
    }

    @Test
    fun tamperedHeaderOrCiphertextIsRejected() {
        val encrypted = PortableBackupCrypto.encrypt(
            "private account data".toByteArray(),
            "correct horse battery".toCharArray()
        )
        val tampered = encrypted.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        val tamperedHeader = encrypted.copyOf().also { it[10] = (it[10].toInt() xor 0xFF).toByte() }

        assertFalse(PortableBackupCrypto.isBackupFile(byteArrayOf(1, 2, 3)))
        assertNull(PortableBackupCrypto.decrypt(tampered, "correct horse battery".toCharArray()))
        assertNull(PortableBackupCrypto.decrypt(tamperedHeader, "correct horse battery".toCharArray()))
    }

    @Test
    fun shortPassphraseIsRejected() {
        var threw = false
        try {
            PortableBackupCrypto.encrypt("secret".toByteArray(), "short1234".toCharArray())
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }

    @Test
    fun readBoundedBytesAcceptsExactLimitAndAbortsOversizedStreams() {
        val exact = ByteArray(1024) { (it and 0xFF).toByte() }
        val exactResult = readBoundedBytes(ByteArrayInputStream(exact), 1024)
        assertTrue(exactResult is BoundedReadResult.Success)
        assertArrayEquals(exact, (exactResult as BoundedReadResult.Success).bytes)

        var bytesRead = 0
        val endlessStream = object : InputStream() {
            override fun read(): Int {
                bytesRead++
                return 0x41
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val chunk = len.coerceAtMost(4096)
                b.fill(0x41, off, off + chunk)
                bytesRead += chunk
                return chunk
            }
        }
        val oversized = readBoundedBytes(endlessStream, 10_000)
        assertEquals(BoundedReadResult.TooLarge, oversized)
        assertTrue("Stream should abort near limit instead of reading unbounded bytes, read=$bytesRead", bytesRead <= 20_000)
    }
}
