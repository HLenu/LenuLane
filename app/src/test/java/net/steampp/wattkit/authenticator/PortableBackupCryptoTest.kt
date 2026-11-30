package net.steampp.wattkit.authenticator

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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

        assertFalse(PortableBackupCrypto.isBackupFile(byteArrayOf(1, 2, 3)))
        assertNull(PortableBackupCrypto.decrypt(tampered, "correct horse battery".toCharArray()))
    }
}
