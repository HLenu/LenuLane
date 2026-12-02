package net.steampp.wattkit.proxy

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.steampp.wattkit.vpn.DnsPacketCodec
import java.util.LinkedHashMap

enum class DnsAnomalyKind {
    KNOWN_SINKHOLE_OR_BOGON,
    CACHED_DOH_MISMATCH
}

data class DnsPollutionAlert(
    val host: String,
    val kind: DnsAnomalyKind,
    val observedIps: List<String>,
    val occurrences: Int,
    val reason: String
)

internal data class DnsAnomalyAssessment(
    val kind: DnsAnomalyKind,
    val suspiciousIps: List<String> = emptyList()
)

/**
 * Conservative, in-memory DNS anomaly radar.
 *
 * It inspects only ordinary A-record responses that bypass the acceleration rules.
 * Cross-checking uses an already-populated DoH cache only: the passive path does not
 * issue additional DNS requests, persist browsing history, or upload domain names.
 */
object DnsPollutionRadar {
    private const val MAX_TRACKED_HOSTS = 128
    private const val MAX_VISIBLE_ALERTS = 3
    private const val SAMPLE_COOLDOWN_MS = 30_000L
    private const val PRUNE_INTERVAL_MS = 15_000L
    private const val OBSERVATION_RETENTION_MS = 2 * 60 * 60 * 1000L
    private const val DISMISS_DURATION_MS = 6 * 60 * 60 * 1000L
    private const val SINKHOLE_THRESHOLD = 2
    private const val MISMATCH_THRESHOLD = 3

    private data class Observation(val kind: DnsAnomalyKind, val count: Int, val lastSeen: Long)

    private val lock = Any()
    private val startedAtNanos = System.nanoTime()
    private fun elapsedMillis() = (System.nanoTime() - startedAtNanos) / 1_000_000L
    private val observations = LinkedHashMap<String, Observation>()
    private val dismissedUntil = LinkedHashMap<String, Long>()
    private var lastPruneMs = 0L

    private val _alerts = MutableStateFlow<List<DnsPollutionAlert>>(emptyList())
    val alerts = _alerts.asStateFlow()

    fun observeResponse(hostname: String, upstreamIps: List<String>) {
        val cachedIps = DoHResolver.peekCachedCandidates(hostname).map { it.ip }
        observeSample(hostname, upstreamIps, cachedIps, elapsedMillis())
    }

    internal fun observeSample(hostname: String, upstreamIps: List<String>, cachedIps: List<String>, now: Long) {
        val host = hostname.lowercase().trim().trimEnd('.')
        if (!isMonitorableDnsHost(host) || isCoveredByConfiguredRule(host)) return
        val assessment = assessDnsAnomaly(upstreamIps, cachedIps)
        synchronized(lock) {
            pruneIfDueLocked(now)
            if ((dismissedUntil[host] ?: 0L) > now) return
            if (assessment == null) {
                observations.remove(host)
                _alerts.value = _alerts.value.filterNot { it.host == host }
                return
            }

            val previous = observations[host]
            if (previous?.kind == assessment.kind && now - previous.lastSeen < SAMPLE_COOLDOWN_MS) return
            val count = if (previous?.kind == assessment.kind) previous.count + 1 else 1
            if (previous == null && observations.size >= MAX_TRACKED_HOSTS) {
                val oldest = observations.minByOrNull { it.value.lastSeen }?.key
                observations.remove(oldest)
                _alerts.value = _alerts.value.filterNot { it.host == oldest }
            }
            observations[host] = Observation(assessment.kind, count, now)
            val sinkhole = assessment.kind == DnsAnomalyKind.KNOWN_SINKHOLE_OR_BOGON
            val threshold = if (sinkhole) SINKHOLE_THRESHOLD else MISMATCH_THRESHOLD
            val remaining = _alerts.value.filterNot { it.host == host }
            _alerts.value = if (count >= threshold) {
                val reason = if (sinkhole) {
                    "当前网络多次返回不可路由地址，可以先运行诊断。"
                } else {
                    "当前网络的 DNS 响应多次与 DoH 缓存不同。CDN 调度也会造成差异。"
                }
                (listOf(DnsPollutionAlert(host, assessment.kind, upstreamIps.distinct().take(8), count, reason)) + remaining)
                    .take(MAX_VISIBLE_ALERTS)
            } else remaining
        }
    }

    fun pruneExpired() {
        synchronized(lock) {
            pruneLocked(elapsedMillis())
        }
    }

    fun onNetworkChanged() {
        synchronized(lock) {
            observations.clear()
            _alerts.value = emptyList()
        }
    }

    fun dismiss(hostname: String) {
        val host = hostname.lowercase().trim().trimEnd('.')
        synchronized(lock) {
            val now = elapsedMillis()
            pruneIfDueLocked(now)
            if (observations.remove(host) == null) return
            if (dismissedUntil.size >= MAX_TRACKED_HOSTS) {
                dismissedUntil.remove(dismissedUntil.keys.first())
            }
            dismissedUntil[host] = now + DISMISS_DURATION_MS
            _alerts.value = _alerts.value.filterNot { it.host == host }
        }
    }

    fun markRuleAdded(hostname: String) {
        val host = hostname.lowercase().trim().trimEnd('.')
        synchronized(lock) {
            observations.remove(host)
            dismissedUntil.remove(host)
            observations.entries.removeIf { isCoveredByConfiguredRule(it.key) }
            _alerts.value = _alerts.value.filterNot {
                it.host == host || isCoveredByConfiguredRule(it.host)
            }
        }
    }

    private fun isCoveredByConfiguredRule(host: String): Boolean =
        RuleManager.findMatchingRule(host) != null

    /**
     * Retention and dismissals are time-based, so pruning on every DNS response would walk the
     * whole table (and re-run rule matching per entry) on the DNS hot path. Once per
     * [PRUNE_INTERVAL_MS] is enough for both.
     */
    private fun pruneIfDueLocked(now: Long) {
        if (now - lastPruneMs < PRUNE_INTERVAL_MS) return
        lastPruneMs = now
        pruneLocked(now)
    }

    private fun pruneLocked(now: Long) {
        observations.entries.removeIf {
            now - it.value.lastSeen > OBSERVATION_RETENTION_MS || isCoveredByConfiguredRule(it.key)
        }
        dismissedUntil.entries.removeIf { now >= it.value }
        val activeHosts = observations.keys
        _alerts.value = _alerts.value
            .filter {
                it.host in activeHosts &&
                    (dismissedUntil[it.host] ?: 0L) <= now &&
                    !isCoveredByConfiguredRule(it.host)
            }
            .take(MAX_VISIBLE_ALERTS)
    }
}

private val DNS_LABEL_PATTERN = Regex("^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$")
private val LOCAL_DNS_SUFFIXES = listOf(
    ".localhost", ".local", ".lan", ".internal", ".home", ".home.arpa",
    ".test", ".invalid", ".example", ".arpa"
)

internal fun isMonitorableDnsHost(hostname: String): Boolean {
    val host = hostname.lowercase().trim().trimEnd('.')
    if (host.length !in 3..253 || !host.contains('.')) return false
    if (DnsPacketCodec.ipStringToInt(host) != null) return false
    if (host == "localhost" || LOCAL_DNS_SUFFIXES.any(host::endsWith)) return false

    val labels = host.split('.')
    return labels.size >= 2 && labels.all { DNS_LABEL_PATTERN.matches(it) }
}

internal fun assessDnsAnomaly(
    observedIps: List<String>,
    cachedCleanIps: List<String>
): DnsAnomalyAssessment? {
    val observed = observedIps.mapNotNull(DnsPacketCodec::ipStringToInt).distinct()
    if (observed.isEmpty()) return null
    if (observed.any(::isPrivateDnsAddress)) return null

    // Public IP ranges in the active resolver's filter can be legitimate DNS answers.
    // Treat only entirely unroutable answers as sinkhole evidence.
    if (observed.all(::isUnroutableDnsAddress)) {
        return DnsAnomalyAssessment(
            kind = DnsAnomalyKind.KNOWN_SINKHOLE_OR_BOGON,
            suspiciousIps = observed.map(DnsPacketCodec::ipIntToString)
        )
    }

    val clean = cachedCleanIps.mapNotNull(DnsPacketCodec::ipStringToInt).toSet()
    if (clean.isNotEmpty() && observed.none { it in clean }) {
        return DnsAnomalyAssessment(kind = DnsAnomalyKind.CACHED_DOH_MISMATCH)
    }
    return null
}

private fun isPrivateDnsAddress(ip: Int): Boolean {
    val first = ip ushr 24
    val second = (ip ushr 16) and 0xFF
    return first == 10 || (first == 172 && second in 16..31) ||
        (first == 192 && second == 168) || (first == 169 && second == 254) ||
        (first == 100 && second in 64..127) || (first == 198 && second in 18..19)
}

private fun isUnroutableDnsAddress(ip: Int): Boolean {
    val first = ip ushr 24
    return first == 0 || first == 127 || first >= 224 ||
        (ip ushr 8 == 0xC00002 || ip ushr 8 == 0xC63364 || ip ushr 8 == 0xCB0071) // RFC 5737
}
