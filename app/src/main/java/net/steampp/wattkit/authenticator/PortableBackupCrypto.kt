package net.steampp.wattkit.authenticator

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Portable, password-protected backup format.
 *
 * The Android Keystore key is deliberately not used here: a backup must be
 * decryptable on another device. PBKDF2-HMAC-SHA256 derives a one-time AES-256
 * key from a user-supplied passphrase; AES-GCM authenticates both header and data.
 */
object PortableBackupCrypto {
    private val MAGIC = byteArrayOf(0x4c, 0x4e, 0x42, 0x4b) // LNBK
    private const val VERSION = 1
    private const val MIN_ACCEPTED_ITERATIONS = 210_000
    private const val ITERATIONS = 600_000
    const val MIN_PASSPHRASE_LENGTH = 10
    private const val SALT_SIZE = 16
    private const val IV_SIZE = 12
    private const val TAG_BITS = 128
    private const val HEADER_SIZE = 4 + 1 + 4 + SALT_SIZE + IV_SIZE
    private const val MAX_ACCEPTED_ITERATIONS = 1_000_000
    const val MAX_FILE_BYTES = 2 * 1024 * 1024
    private const val OVERHEAD = HEADER_SIZE + TAG_BITS / 8
    private val random = SecureRandom()

    class BackupTooLargeException : IllegalArgumentException()

    fun isBackupFile(data: ByteArray): Boolean {
        if (data.size < MAGIC.size) return false
        return MAGIC.indices.all { data[it] == MAGIC[it] }
    }

    fun encrypt(plainText: ByteArray, passphrase: CharArray): ByteArray {
        if (plainText.size > MAX_FILE_BYTES - OVERHEAD) throw BackupTooLargeException()
        require(passphrase.size >= MIN_PASSPHRASE_LENGTH) {
            "Backup passphrase must contain at least $MIN_PASSPHRASE_LENGTH characters"
        }

        val salt = ByteArray(SALT_SIZE).also(random::nextBytes)
        val iv = ByteArray(IV_SIZE).also(random::nextBytes)
        val header = ByteBuffer.allocate(HEADER_SIZE)
            .put(MAGIC)
            .put(VERSION.toByte())
            .putInt(ITERATIONS)
            .put(salt)
            .put(iv)
            .array()
        val key = deriveKey(passphrase, salt, ITERATIONS)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(header)
            header + cipher.doFinal(plainText)
        } finally {
            key.fill(0)
            salt.fill(0)
            iv.fill(0)
        }
    }

    fun decrypt(data: ByteArray, passphrase: CharArray): ByteArray? {
        if (data.size !in OVERHEAD..MAX_FILE_BYTES || !isBackupFile(data) ||
            passphrase.size < MIN_PASSPHRASE_LENGTH) return null
        return try {
            val buffer = ByteBuffer.wrap(data)
            val magic = ByteArray(MAGIC.size).also { buffer.get(it) }
            if (!magic.contentEquals(MAGIC)) return null
            val version = buffer.get().toInt() and 0xff
            if (version != VERSION) return null
            val iterations = buffer.int
            if (iterations !in MIN_ACCEPTED_ITERATIONS..MAX_ACCEPTED_ITERATIONS) return null
            val salt = ByteArray(SALT_SIZE).also { buffer.get(it) }
            val iv = ByteArray(IV_SIZE).also { buffer.get(it) }
            val header = data.copyOfRange(0, HEADER_SIZE)
            val cipherText = ByteArray(buffer.remaining()).also { buffer.get(it) }
            val key = deriveKey(passphrase, salt, iterations)
            try {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
                cipher.updateAAD(header)
                cipher.doFinal(cipherText)
            } finally {
                key.fill(0)
                salt.fill(0)
                iv.fill(0)
                cipherText.fill(0)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): ByteArray {
        val encoded = Charsets.UTF_8.encode(CharBuffer.wrap(passphrase))
        val passwordBytes = ByteArray(encoded.remaining()).also { encoded.get(it) }
        if (encoded.hasArray()) encoded.array().fill(0)
        val mac = Mac.getInstance("HmacSHA256")
        try {
            mac.init(SecretKeySpec(passwordBytes, "HmacSHA256"))
        } finally {
            passwordBytes.fill(0)
        }
        val blockInput = ByteArray(salt.size + 4)
        System.arraycopy(salt, 0, blockInput, 0, salt.size)
        blockInput[blockInput.lastIndex] = 1 // PBKDF2 block index 1, big-endian

        var u = mac.doFinal(blockInput)
        var next = ByteArray(u.size)
        val result = u.copyOf()
        try {
            repeat(iterations - 1) {
                mac.update(u)
                mac.doFinal(next, 0)
                val previous = u
                u = next
                next = previous
                for (index in result.indices) {
                    result[index] = (result[index].toInt() xor u[index].toInt()).toByte()
                }
            }
            return result
        } finally {
            blockInput.fill(0)
            u.fill(0)
            next.fill(0)
        }
    }
}
