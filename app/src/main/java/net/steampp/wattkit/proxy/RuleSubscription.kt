package net.steampp.wattkit.proxy

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import net.steampp.wattkit.authenticator.SteamTotp
import org.json.JSONObject
import java.net.URI
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

/** A remote rule set that passed structural validation. */
data class SubscribedRuleSet(
    val version: Long,
    val name: String,
    val updatedAtMs: Long,
    val rules: List<AccelerationRule>
)

enum class RuleSetTrust { SIGNED, UNSIGNED }

data class RuleSetDiff(
    val added: List<String>,
    val updated: List<String>,
    val removed: List<String>
) {
    val isEmpty: Boolean get() = added.isEmpty() && updated.isEmpty() && removed.isEmpty()
}

/** A downloaded and verified rule set waiting for the user to review the diff before it is applied. */
data class StagedRuleSet(
    val ruleSet: SubscribedRuleSet,
    val trust: RuleSetTrust,
    val diff: RuleSetDiff,
    val fromVersion: Long
)

sealed interface RuleSetStageResult {
    data class Staged(val staged: StagedRuleSet) : RuleSetStageResult
    data class UpToDate(val installedVersion: Long) : RuleSetStageResult
    data class Rejected(val reason: String) : RuleSetStageResult
}

/**
 * Envelope codec for published rule sets. The document is
 * `{"format":"lenulane_rules_v1","payload":"<base64 JSON>","signature":"<base64 DER ECDSA>"}`.
 * The signature covers the exact decoded payload bytes, so publishers can sign with any
 * standard tool (e.g. `openssl dgst -sha256 -sign`) without a shared canonical JSON form.
 *
 * Every field of remote content is validated before it can become an [AccelerationRule]:
 * a rule set can only add or override hostnames/strategies, never IP literals or arbitrary patterns.
 */
internal object RuleSetCodec {
    const val FORMAT = "lenulane_rules_v1"
    private const val MAX_ENVELOPE_CHARS = 768 * 1024
    private const val MAX_PAYLOAD_BYTES = 1024 * 1024
    private const val MAX_RULES = 200
    private const val MAX_DOMAINS_PER_RULE = 500
    private const val MAX_NAME_LENGTH = 64
    private const val MAX_DESCRIPTION_LENGTH = 200
    private val RULE_ID_PATTERN = Regex("^[a-z0-9_]{1,64}$")
    private val HOSTNAME_PATTERN =
        Regex("""^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$""")
    private val DOMAIN_PATTERN =
        Regex("""^(\*\.)?[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)+$""")

    sealed interface DecodeResult {
        data class Success(val ruleSet: SubscribedRuleSet, val trust: RuleSetTrust) : DecodeResult
        data class Failure(val reason: String) : DecodeResult
    }

    fun decode(envelope: String, publisherKey: ByteArray?): DecodeResult {
        if (envelope.length > MAX_ENVELOPE_CHARS) return DecodeResult.Failure("规则文件过大")
        val root = try {
            JSONObject(envelope)
        } catch (e: Exception) {
            return DecodeResult.Failure("规则文件不是有效的 JSON")
        }
        val format = root.optString("format")
        if (format != FORMAT) {
            return DecodeResult.Failure("不支持的规则格式：${format.ifBlank { "(缺失)" }}")
        }
        val payloadBytes = SteamTotp.decodeBase64(root.optString("payload").trim())
            ?: return DecodeResult.Failure("规则内容编码无效")
        if (payloadBytes.size > MAX_PAYLOAD_BYTES) return DecodeResult.Failure("规则内容过大")

        val trust = if (publisherKey != null) {
            val signatureText = root.optString("signature").trim()
            val signature = if (signatureText.isEmpty()) null else SteamTotp.decodeBase64(signatureText)
            if (signature == null) return DecodeResult.Failure("规则集缺少有效的发布者签名")
            if (!verifySignature(payloadBytes, signature, publisherKey)) {
                return DecodeResult.Failure("发布者签名校验失败，规则集未被采用")
            }
            RuleSetTrust.SIGNED
        } else {
            // No publisher key is configured yet: the transport (strict-TLS HTTPS) is the only
            // trust anchor, so the UI must label the rule set as unsigned and ask for confirmation.
            RuleSetTrust.UNSIGNED
        }

        val payload = try {
            JSONObject(String(payloadBytes, Charsets.UTF_8))
        } catch (e: Exception) {
            return DecodeResult.Failure("规则内容不是有效的 JSON")
        }
        val version = payload.optLong("version", -1L)
        if (version < 1L) return DecodeResult.Failure("规则集缺少有效的版本号")
        val rulesArray = payload.optJSONArray("rules") ?: return DecodeResult.Failure("规则集缺少 rules 列表")
        if (rulesArray.length() == 0) return DecodeResult.Failure("规则集为空")
        if (rulesArray.length() > MAX_RULES) return DecodeResult.Failure("规则数量超过上限 $MAX_RULES")

        val rules = ArrayList<AccelerationRule>(rulesArray.length())
        val seenIds = HashSet<String>()
        for (i in 0 until rulesArray.length()) {
            val obj = rulesArray.optJSONObject(i)
                ?: return DecodeResult.Failure("第 ${i + 1} 条规则格式无效")
            val id = obj.optString("id").trim()
            if (!RULE_ID_PATTERN.matches(id)) return DecodeResult.Failure("第 ${i + 1} 条规则 id 非法：$id")
            if (!seenIds.add(id)) return DecodeResult.Failure("规则 id 重复：$id")
            val name = obj.optString("name").trim()
            if (name.isEmpty() || name.length > MAX_NAME_LENGTH) {
                return DecodeResult.Failure("规则 $id 的名称为空或过长")
            }
            val category = RuleCategory.entries.firstOrNull {
                it != RuleCategory.ALL && it.name == obj.optString("category")
            } ?: RuleCategory.TOOLS
            val strategy = AccelerationStrategy.fromName(obj.optString("strategy"))
                ?: AccelerationStrategy.DOH_TLS_FRAGMENT
            val mirrorHost = obj.optString("mirrorHost").trim().takeIf { it.isNotEmpty() }
            if (mirrorHost != null && !HOSTNAME_PATTERN.matches(mirrorHost)) {
                return DecodeResult.Failure("规则 $id 的镜像主机非法")
            }
            val domainsArray = obj.optJSONArray("domains")
                ?: return DecodeResult.Failure("规则 $id 缺少域名列表")
            if (domainsArray.length() == 0 || domainsArray.length() > MAX_DOMAINS_PER_RULE) {
                return DecodeResult.Failure("规则 $id 的域名数量为 0 或超过 $MAX_DOMAINS_PER_RULE")
            }
            val domains = ArrayList<String>(domainsArray.length())
            for (j in 0 until domainsArray.length()) {
                val domain = domainsArray.optString(j).trim().lowercase()
                if (!DOMAIN_PATTERN.matches(domain)) {
                    return DecodeResult.Failure("规则 $id 含非法域名：$domain")
                }
                domains += domain
            }
            val description = obj.optString("description").trim().take(MAX_DESCRIPTION_LENGTH)
            rules += AccelerationRule(
                id = id,
                name = name,
                description = description.ifBlank { "订阅规则" },
                category = category,
                domains = domains.distinct(),
                strategy = strategy,
                mirrorHost = mirrorHost,
                targetPort = 443,
                isEnabled = true,
                isCustom = false,
                isSubscribed = true
            )
        }
        return DecodeResult.Success(
            ruleSet = SubscribedRuleSet(
                version = version,
                name = payload.optString("name").trim().take(MAX_NAME_LENGTH).ifBlank { "未命名规则集" },
                updatedAtMs = payload.optLong("updatedAt", 0L),
                rules = rules
            ),
            trust = trust
        )
    }

    fun verifySignature(payload: ByteArray, signature: ByteArray, publicKeyDer: ByteArray): Boolean = try {
        val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publicKeyDer))
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(publicKey)
        verifier.update(payload)
        verifier.verify(signature)
    } catch (e: Exception) {
        false
    }
}

/**
 * Online rule subscription (download only; nothing is applied without the user
 * reviewing a diff). Transport uses the app's own DoH + TLS-split pipeline with the
 * system CA, so a blocked GitHub/Gitee host still updates once acceleration is on.
 */
object RuleSubscription {
    private const val TAG = "RuleSubscription"
    private const val PREFS_NAME = "wattkit_rules"
    private const val KEY_URL = "subscription_url"
    private const val KEY_VERSION = "subscription_version"
    private const val KEY_NAME = "subscription_name"
    private const val KEY_UPDATED_AT = "subscription_updated_at_ms"
    private const val KEY_LAST_CHECK = "subscription_last_check_ms"
    private const val KEY_BACKUP_RULES = "subscription_backup_rules_json"
    private const val KEY_BACKUP_VERSION = "subscription_backup_version"
    private const val MAX_URL_LENGTH = 2048

    /**
     * X.509 SubjectPublicKeyInfo (EC P-256) of the rule publisher, as raw DER bytes.
     * While this is null no signature can be verified, so every rule set is reported as
     * [RuleSetTrust.UNSIGNED] and the UI must ask the user to confirm the diff explicitly.
     */
    @Volatile
    var publisherPublicKey: ByteArray? = null

    private val stateLock = Any()
    private var prefs: SharedPreferences? = null
    private var checkGeneration = 0L

    private val _subscriptionUrl = MutableStateFlow<String?>(null)
    val subscriptionUrl = _subscriptionUrl.asStateFlow()

    private val _installedVersion = MutableStateFlow(0L)
    val installedVersion = _installedVersion.asStateFlow()

    private val _installedName = MutableStateFlow("")
    val installedName = _installedName.asStateFlow()

    private val _installedAtMs = MutableStateFlow(0L)
    val installedAtMs = _installedAtMs.asStateFlow()

    private val _lastCheckMs = MutableStateFlow(0L)
    val lastCheckMs = _lastCheckMs.asStateFlow()

    private val _canRollback = MutableStateFlow(false)
    val canRollback = _canRollback.asStateFlow()

    private val _staged = MutableStateFlow<StagedRuleSet?>(null)
    val staged = _staged.asStateFlow()

    fun initialize(context: Context) {
        synchronized(stateLock) {
            val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs = sp
            _subscriptionUrl.value = sp.getString(KEY_URL, null)?.takeIf { validateUrl(it) == null }
            _installedVersion.value = sp.getLong(KEY_VERSION, 0L)
            _installedName.value = sp.getString(KEY_NAME, null).orEmpty()
            _installedAtMs.value = sp.getLong(KEY_UPDATED_AT, 0L)
            _lastCheckMs.value = sp.getLong(KEY_LAST_CHECK, 0L)
            _canRollback.value = sp.contains(KEY_BACKUP_RULES)
        }
    }

    /** Returns null when the URL is acceptable, otherwise a user-facing reason. */
    fun validateUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return "订阅地址为空"
        if (trimmed.length > MAX_URL_LENGTH) return "订阅地址过长"
        val uri = try {
            URI(trimmed)
        } catch (e: Exception) {
            return "订阅地址格式无效"
        }
        if (uri.scheme?.lowercase() != "https") return "订阅地址必须使用 https://"
        if (uri.rawUserInfo != null) return "订阅地址不能包含用户名或密码"
        if (uri.port != -1 && uri.port !in 1..65535) return "订阅地址端口无效"
        val host = uri.host
        if (host.isNullOrBlank()) return "订阅地址缺少主机名"
        return null
    }

    /** Pass null to clear the subscription address. */
    fun setSubscriptionUrl(rawUrl: String?) {
        val normalized = rawUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (normalized != null && validateUrl(normalized) != null) return
        synchronized(stateLock) {
            checkGeneration++
            _subscriptionUrl.value = normalized
            _staged.value = null
            prefs?.edit()?.apply {
                if (normalized == null) remove(KEY_URL) else putString(KEY_URL, normalized)
            }?.apply()
        }
    }

    fun discardStaged() {
        _staged.value = null
    }

    suspend fun checkForUpdates(): RuleSetStageResult {
        val (url, generation) = synchronized(stateLock) {
            val configuredUrl = _subscriptionUrl.value ?: return RuleSetStageResult.Rejected("尚未配置订阅地址")
            _staged.value = null
            configuredUrl to ++checkGeneration
        }
        return withContext(Dispatchers.IO) {
            val checkedAt = System.currentTimeMillis()
            val endpoint = try {
                URI(url)
            } catch (e: Exception) {
                return@withContext RuleSetStageResult.Rejected("订阅地址格式无效")
            }
            val host = endpoint.host
            if (host.isNullOrBlank()) return@withContext RuleSetStageResult.Rejected("订阅地址缺少主机名")

            val outcome = NetworkDiagnostics.executeWithPipeline(
                url = url,
                host = host,
                port = endpoint.port.takeIf { it != -1 } ?: 443,
                readBody = true,
                timeoutMs = 10_000L
            )
            synchronized(stateLock) {
                if (generation != checkGeneration) return@withContext RuleSetStageResult.Rejected("订阅来源已变更，请重新检查")
                _lastCheckMs.value = checkedAt
                prefs?.edit()?.putLong(KEY_LAST_CHECK, checkedAt)?.apply()
            }
            val downloadError = outcome.error
            if (downloadError != null) {
                Log.w(TAG, "Rule set download failed: $downloadError")
                return@withContext RuleSetStageResult.Rejected("下载失败：$downloadError")
            }
            if (outcome.httpCode !in 200..299) {
                return@withContext RuleSetStageResult.Rejected("下载失败：HTTP ${outcome.httpCode}")
            }

            val decoded = RuleSetCodec.decode(outcome.bodyText, publisherPublicKey)
            synchronized(stateLock) {
                if (generation != checkGeneration) return@synchronized RuleSetStageResult.Rejected("订阅来源已变更，请重新检查")
                when (decoded) {
                    is RuleSetCodec.DecodeResult.Failure -> RuleSetStageResult.Rejected(decoded.reason)
                    is RuleSetCodec.DecodeResult.Success -> {
                        val ruleSet = decoded.ruleSet
                        val diff = diffAgainstCurrent(ruleSet.rules)
                        val installed = _installedVersion.value
                        if (ruleSet.version <= installed && diff.isEmpty) {
                            return@synchronized RuleSetStageResult.UpToDate(installed)
                        }
                        val staged = StagedRuleSet(
                            ruleSet = ruleSet,
                            trust = decoded.trust,
                            diff = diff,
                            fromVersion = installed
                        )
                        _staged.value = staged
                        RuleSetStageResult.Staged(staged)
                    }
                }
            }
        }
    }

    fun diffAgainstCurrent(incoming: List<AccelerationRule>): RuleSetDiff {
        val currentById = RuleManager.snapshotRules().associateBy { it.id }
        val incomingIds = incoming.mapTo(HashSet()) { it.id }
        val added = mutableListOf<String>()
        val updated = mutableListOf<String>()
        for (rule in incoming) {
            val current = currentById[rule.id]
            when {
                current == null -> added += rule.id
                !sameRuleContent(rule, current) -> updated += rule.id
            }
        }
        val removed = RuleManager.getSubscribedRules().filter { it.id !in incomingIds }.map { it.id }
        return RuleSetDiff(added = added, updated = updated, removed = removed)
    }

    private fun sameRuleContent(a: AccelerationRule, b: AccelerationRule): Boolean =
        a.name == b.name &&
            a.description == b.description &&
            a.category == b.category &&
            a.strategy == b.strategy &&
            a.mirrorHost == b.mirrorHost &&
            a.domains == b.domains

    /** Applies the staged rule set. The previously installed set is kept so [rollback] can restore it. */
    fun applyStaged(expected: StagedRuleSet): Boolean {
        synchronized(stateLock) {
            val staged = _staged.value?.takeIf { it === expected } ?: return false
            val backupJson = RuleManager.serializeRules(RuleManager.getSubscribedRules())
            val applied = RuleManager.replaceSubscribedRules(staged.ruleSet.rules)
            if (applied == 0) return false
            prefs?.edit()
                ?.putString(KEY_BACKUP_RULES, backupJson)
                ?.putLong(KEY_BACKUP_VERSION, staged.fromVersion)
                ?.putLong(KEY_VERSION, staged.ruleSet.version)
                ?.putString(KEY_NAME, staged.ruleSet.name)
                ?.putLong(KEY_UPDATED_AT, staged.ruleSet.updatedAtMs)
                ?.apply()
            _installedVersion.value = staged.ruleSet.version
            _installedName.value = staged.ruleSet.name
            _installedAtMs.value = staged.ruleSet.updatedAtMs
            _canRollback.value = true
            _staged.value = null
            return true
        }
    }

    /** Restores the rule set that was installed before the last [applyStaged]. */
    fun rollback(): Boolean {
        synchronized(stateLock) {
            val sp = prefs ?: return false
            if (!sp.contains(KEY_BACKUP_RULES)) return false
            val backup = sp.getString(KEY_BACKUP_RULES, null) ?: return false
            val previousVersion = sp.getLong(KEY_BACKUP_VERSION, 0L)
            RuleManager.replaceSubscribedRules(RuleManager.parseSubscribedRules(backup))
            sp.edit()
                ?.putLong(KEY_VERSION, previousVersion)
                ?.putString(KEY_NAME, "")
                ?.putLong(KEY_UPDATED_AT, 0L)
                ?.remove(KEY_BACKUP_RULES)
                ?.remove(KEY_BACKUP_VERSION)
                ?.apply()
            _installedVersion.value = previousVersion
            _installedName.value = ""
            _installedAtMs.value = 0L
            _canRollback.value = false
            return true
        }
    }

    /** Removes the address and (optionally) every rule that came from the subscription. */
    fun clearSubscription(removeRules: Boolean) {
        synchronized(stateLock) {
            checkGeneration++
            _subscriptionUrl.value = null
            _staged.value = null
            if (removeRules) {
                RuleManager.replaceSubscribedRules(emptyList())
            }
            prefs?.edit()
                ?.remove(KEY_URL)
                ?.remove(KEY_BACKUP_RULES)
                ?.remove(KEY_BACKUP_VERSION)
                ?.apply()
            if (removeRules) {
                prefs?.edit()
                    ?.putLong(KEY_VERSION, 0L)
                    ?.putString(KEY_NAME, "")
                    ?.putLong(KEY_UPDATED_AT, 0L)
                    ?.apply()
                _installedVersion.value = 0L
                _installedName.value = ""
                _installedAtMs.value = 0L
            }
            _canRollback.value = false
        }
    }
}
