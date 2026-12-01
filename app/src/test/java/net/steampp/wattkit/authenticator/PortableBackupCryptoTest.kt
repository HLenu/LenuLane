package net.steampp.wattkit.authenticator

import net.steampp.wattkit.ui.screens.BoundedReadResult
import net.steampp.wattkit.ui.screens.readBoundedBytes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
