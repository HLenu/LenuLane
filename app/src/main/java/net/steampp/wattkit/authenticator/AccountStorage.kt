package net.steampp.wattkit.authenticator

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class SteamAccount(
    val id: String,
    val accountName: String,
    val sharedSecret: String,
    val identitySecret: String = "",
    /** SteamID64 taken from the maFile `Session.SteamID`; empty when the source did not carry one. */
    val steamId: String = ""
)

internal sealed interface BackupImportResult {
    data class Imported(val accounts: Int) : BackupImportResult
    data object InvalidBackup : BackupImportResult
    data object VaultUnreadable : BackupImportResult
    data object WriteFailed : BackupImportResult
}

/**
 * Encrypts/decrypts the Steam account secrets with an AES-256-GCM key held
 * in Android Keystore. Hardware backing depends on the device.
 */
object KeystoreCrypto {
    private const val TAG = "KeystoreCrypto"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "wattkit_master_key"
    private const val GCM_TAG_BITS = 128
    private const val IV_SIZE = 12

    @Volatile
    private var cachedKey: SecretKey? = null

    private fun getOrCreateKey(): SecretKey {
        cachedKey?.let { return it }
        return synchronized(this) {
            cachedKey?.let { return it }
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = (keyStore.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey
            val key = existing ?: run {
                val generator = KeyGenerator.getInstance(
                    KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE
                )
                generator.init(
                    KeyGenParameterSpec.Builder(
                        KEY_ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .setRandomizedEncryptionRequired(true)
                        .build()
                )
                generator.generateKey()
            }
            cachedKey = key
            key
        }
    }

    fun encrypt(plain: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plain)
        // iv (12 bytes) || ciphertext+tag, base64 encoded for storage
        val blob = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, blob, 0, iv.size)
        System.arraycopy(encrypted, 0, blob, iv.size, encrypted.size)
        return Base64.encodeToString(blob, Base64.NO_WRAP)
    }

    fun decrypt(encoded: String): ByteArray? {
        return try {
            val blob = Base64.decode(encoded, Base64.NO_WRAP)
            if (blob.size <= IV_SIZE) return null
            val iv = blob.copyOfRange(0, IV_SIZE)
            val encrypted = blob.copyOfRange(IV_SIZE, blob.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.doFinal(encrypted)
        } catch (e: Exception) {
            cachedKey = null
            // GCM tag failure (tampered data or changed key) or keystore issue
            Log.w(TAG, "Failed to decrypt blob: ${e.message}")
            null
        }
    }
}

/**
 * Encrypted at-rest storage for Steam Guard accounts.
 *
 * Secrets are serialized to JSON and sealed with KeystoreCrypto before
 * touching SharedPreferences. Legacy plaintext data (written by earlier
 * versions under "accounts_json") is transparently migrated on first read.
 */
class AccountStorage private constructor(context: Context) {
    companion object {
        private const val TAG = "AccountStorage"
        private const val PREFS_NAME = "wattkit_steam_accounts"
        private const val KEY_BLOB = "accounts_blob"
        private const val KEY_BLOB_BACKUP = "accounts_blob_backup"
        private const val KEY_LEGACY_JSON = "accounts_json"

        @Volatile
        private var instance: AccountStorage? = null

        fun get(context: Context): AccountStorage =
            instance ?: synchronized(this) {
                instance ?: AccountStorage(context.applicationContext).also { instance = it }
            }
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun getAccounts(): List<SteamAccount> {
        return readAccounts()
    }

    private fun saveAccounts(accounts: List<SteamAccount>): Boolean {
        val jsonArray = JSONArray()
        for (acc in accounts) {
            jsonArray.put(accountToJson(acc))
        }
        val plain = jsonArray.toString().toByteArray(Charsets.UTF_8)
        return try {
            val stored = prefs.edit()
                .putString(KEY_BLOB, KeystoreCrypto.encrypt(plain))
                .remove(KEY_LEGACY_JSON)
                .commit()
            if (!stored) Log.e(TAG, "Failed to persist the encrypted token vault")
            stored
        } catch (e: Exception) {
            Log.e(TAG, "Unable to write the encrypted token vault (${e.javaClass.simpleName})")
            false
        } finally {
            plain.fill(0)
        }
    }

    @Volatile
    private var lastReadDecryptFailed = false

    fun hasDecryptionError(): Boolean = lastReadDecryptFailed

    @Synchronized
    fun addAccount(account: SteamAccount): Boolean {
        val current = readAccounts().toMutableList()
        if (lastReadDecryptFailed) {
            Log.e(TAG, "Refusing to overwrite encrypted account blob after decryption failure")
            return false
        }
        return saveAccounts(mergeImportedAccounts(current, listOf(account)).first)
    }

    @Synchronized
    fun removeAccount(id: String): Boolean {
        val current = readAccounts().toMutableList()
        if (lastReadDecryptFailed) {
            Log.e(TAG, "Refusing to overwrite encrypted account blob after decryption failure")
            return false
        }
        if (!current.removeAll { it.id == id }) return false
        return saveAccounts(current)
    }

    /**
     * Renames an account. Names are the merge key for imports, so a rename that would
     * collide with another account (case-insensitive) is rejected instead of silently merging.
     */
    @Synchronized
    fun renameAccount(id: String, newName: String): Boolean {
        val cleanName = newName.trim()
        if (cleanName.isEmpty()) return false
        val current = readAccounts().toMutableList()
        if (lastReadDecryptFailed) {
            Log.e(TAG, "Refusing to overwrite encrypted account blob after decryption failure")
            return false
        }
        val index = current.indexOfFirst { it.id == id }
        if (index == -1) return false
        if (current.any { it.id != id && it.accountName.equals(cleanName, ignoreCase = true) }) return false
        current[index] = current[index].copy(accountName = cleanName)
        return saveAccounts(current)
    }

    fun parseMaFile(jsonStr: String): SteamAccount? {
        return try {
            val obj = JSONObject(jsonStr)
            val sharedSecret = obj.optString("shared_secret")
            if (sharedSecret.isEmpty()) return null
            val accountName = obj.optString("account_name", "Steam Account")
            val identitySecret = obj.optString("identity_secret", "")
            val steamId = obj.optJSONObject("Session")?.optString("SteamID").orEmpty()
            SteamAccount(
                id = UUID.randomUUID().toString(),
                accountName = accountName,
                sharedSecret = sharedSecret,
                identitySecret = identitySecret,
                steamId = steamId
            )
        } catch (_: Exception) {
            null
        }
    }

    /** maFile-compatible JSON for one account, used by the explicit per-account export action. */
    fun exportAccountMaFile(account: SteamAccount): String {
        val obj = accountToJson(account)
        if (account.steamId.isNotBlank()) {
            obj.put("Session", JSONObject().put("SteamID", account.steamId))
        }
        return obj.toString(2)
    }

    private fun accountToJson(acc: SteamAccount): JSONObject = JSONObject().apply {
        put("id", acc.id)
        put("account_name", acc.accountName)
        put("shared_secret", acc.sharedSecret)
        put("identity_secret", acc.identitySecret)
        put("steam_id", acc.steamId)
    }

    @Synchronized
    fun exportEncryptedBackup(passphrase: CharArray): ByteArray? {
        val current = readAccounts()
        if (lastReadDecryptFailed || current.isEmpty()) return null

        val arr = JSONArray()
        for (acc in current) {
            arr.put(accountToJson(acc))
        }
        val plain = arr.toString().toByteArray(Charsets.UTF_8)
        return try {
            PortableBackupCrypto.encrypt(plain, passphrase)
        } finally {
            plain.fill(0)
        }
    }

    @Synchronized
    internal fun importEncryptedBackup(blob: ByteArray, passphrase: CharArray): BackupImportResult {
        val plain = PortableBackupCrypto.decrypt(blob, passphrase) ?: return BackupImportResult.InvalidBackup
        val incoming = try {
            parseAccounts(String(plain, Charsets.UTF_8))
        } finally {
            plain.fill(0)
        } ?: return BackupImportResult.InvalidBackup

        val validAccounts = incoming.filter {
            it.accountName.isNotBlank() && SteamTotp.isValidBase64Secret(it.sharedSecret)
        }
        if (validAccounts.isEmpty()) return BackupImportResult.InvalidBackup

        val current = readAccounts().toMutableList()
        if (lastReadDecryptFailed) {
            Log.e(TAG, "Refusing to import encrypted backup while local vault cannot be decrypted")
            return BackupImportResult.VaultUnreadable
        }

        val (merged, count) = mergeImportedAccounts(current, validAccounts)
        return if (saveAccounts(merged)) BackupImportResult.Imported(count) else BackupImportResult.WriteFailed
    }

    @Synchronized
    fun importFlexibleText(rawInput: String): Int {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return 0

        val current = readAccounts().toMutableList()
        if (lastReadDecryptFailed) {
            Log.e(TAG, "Refusing to import accounts while existing encrypted vault cannot be decrypted")
            return 0
        }

        val toImport: List<SteamAccount> = when {
            trimmed.startsWith("[") -> {
                parseAccounts(trimmed)
                    ?.filter { SteamTotp.isValidBase64Secret(it.sharedSecret) }
                    ?: emptyList()
            }
            trimmed.startsWith("{") -> {
                val single = parseMaFile(trimmed)
                if (single != null && SteamTotp.isValidBase64Secret(single.sharedSecret)) {
                    listOf(single)
                } else {
                    emptyList()
                }
            }
            else -> {
                trimmed.lineSequence()
                    .mapNotNull { SteamTotp.parseOtpAuthUri(it) }
                    .toList()
            }
        }

        if (toImport.isEmpty()) return 0
        val (merged, count) = mergeImportedAccounts(current, toImport)
        return if (saveAccounts(merged)) count else 0
    }

    private fun readAccounts(): List<SteamAccount> {
        val list = mutableListOf<SteamAccount>()

        lastReadDecryptFailed = false
        // 1. Encrypted blob (current format)
        val blob = prefs.getString(KEY_BLOB, null)
        if (blob != null) {
            val plain = KeystoreCrypto.decrypt(blob)
            if (plain != null) {
                try {
                    parseAccounts(String(plain, Charsets.UTF_8))?.let { return it }
                } finally {
                    plain.fill(0)
                }
            }
            // Either Keystore decryption failed or decrypted JSON was corrupted;
            // preserve the raw blob untouched and refuse destructive overwrites.
            lastReadDecryptFailed = true
            if (!prefs.contains(KEY_BLOB_BACKUP)) {
                prefs.edit().putString(KEY_BLOB_BACKUP, blob).apply()
            }
            Log.e(TAG, "Encrypted Steam account blob failed to decrypt or parse; preserved raw blob without overwriting")
            return list
        }

        // 2. Legacy plaintext JSON (pre-encryption format), migrate if found
        val legacy = prefs.getString(KEY_LEGACY_JSON, null)
        if (legacy != null) {
            val parsed = parseAccounts(legacy) ?: emptyList()
            if (parsed.isNotEmpty()) {
                saveAccounts(parsed) // rewrites encrypted, removes legacy key
                return parsed
            }
            prefs.edit().remove(KEY_LEGACY_JSON).apply()
        }
        return list
    }

    private fun parseAccounts(raw: String): List<SteamAccount>? {
        return try {
            val jsonArray = JSONArray(raw)
            val entries = (0 until jsonArray.length()).map(jsonArray::getJSONObject)
            val reserved = entries.mapTo(HashSet()) { it.optString("id") }
            val list = mutableListOf<SteamAccount>()
            val ids = mutableSetOf<String>()
            for ((index, obj) in entries.withIndex()) {
                var id = obj.optString("id")
                if (id.isBlank() || !ids.add(id)) {
                    var suffix = 0
                    do {
                        id = UUID.nameUUIDFromBytes("account:$index:${suffix++}".toByteArray()).toString()
                    } while (id in reserved || !ids.add(id))
                }
                list.add(
                    SteamAccount(
                        id = id,
                        accountName = obj.optString("account_name", "Steam User"),
                        sharedSecret = obj.optString("shared_secret", ""),
                        identitySecret = obj.optString("identity_secret", ""),
                        steamId = obj.optString("steam_id", "")
                    )
                )
            }
            list
        } catch (_: Exception) {
            null
        }
    }
}

/** Incoming IDs are file data. Only a matching local account can keep its existing row ID. */
internal fun mergeImportedAccounts(current: List<SteamAccount>, incoming: List<SteamAccount>): Pair<List<SteamAccount>, Int> {
    val byName = java.util.TreeMap<String, SteamAccount>(String.CASE_INSENSITIVE_ORDER)
    current.forEach { byName[it.accountName] = it }
    val replacements = java.util.TreeMap<String, SteamAccount>(String.CASE_INSENSITIVE_ORDER)
    val ordered = LinkedHashMap<String, SteamAccount>()
    for (account in incoming) {
        val existing = replacements[account.accountName] ?: byName[account.accountName]
        val updated = account.copy(id = existing?.id ?: UUID.randomUUID().toString())
        replacements[account.accountName] = updated
        ordered.remove(updated.id)
        ordered[updated.id] = updated
    }
    return (current.filterNot { replacements.containsKey(it.accountName) } + ordered.values) to ordered.size
}
