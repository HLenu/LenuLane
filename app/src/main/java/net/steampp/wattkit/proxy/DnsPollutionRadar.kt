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
    val cachedCleanIps: List<String>,
    val occurrences: Int,
    val firstSeenAtMs: Long,
    val lastSeenAtMs: Long,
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
    private const val OBSERVATION_RETENTION_MS = 2 * 60 * 60 * 1000L
    private const val DISMISS_DURATION_MS = 6 * 60 * 60 * 1000L
    private const val SINKHOLE_THRESHOLD = 2
    private const val MISMATCH_THRESHOLD = 3

    private data class MutableObservation(
        val host: String,
        var sinkholeCount: Int = 0,
        var mismatchCount: Int = 0,
        var firstSeenAtMs: Long = 0L,
        var lastSeenAtMs: Long = 0L,
        var lastSampleAtMs: Long = 0L,
        var observedIps: List<String> = emptyList(),
        var cachedCleanIps: List<String> = emptyList()
    )

    private val lock = Any()
    private val observations = LinkedHashMap<String, MutableObservation>(32, 0.75f, true)
    private val dismissedUntil = HashMap<String, Long>()

    private val _alerts = MutableStateFlow<List<DnsPollutionAlert>>(emptyList())
    val alerts = _alerts.asStateFlow()

    fun observeResponse(hostname: String, upstreamIps: List<String>) {
        val host = hostname.lowercase().trim().trimEnd('.')
        if (!isMonitorableDnsHost(host) || isCoveredByConfiguredRule(host)) return

        val observedIps = upstreamIps.distinct().take(8)
        if (observedIps.isEmpty()) return

        // Read-only cache lookup. Never trigger a new DoH request from passive monitoring.
        val cachedCleanIps = DoHResolver.peekCachedCandidates(host).map { it.ip }.distinct()
        val assessment = assessDnsAnomaly(
            observedIps = observedIps,
            cachedCleanIps = cachedCleanIps,
            isPoisonedOrBogon = DoHResolver::isPoisonedOrBogon
        ) ?: return

        val now = System.currentTimeMillis()
        synchronized(lock) {
            pruneLocked(now)
            if ((dismissedUntil[host] ?: 0L) > now) return

            var observation = observations[host]
            if (observation == null || now - observation.lastSeenAtMs > OBSERVATION_RETENTION_MS) {
                if (observations.size >= MAX_TRACKED_HOSTS) {
                    observations.entries.minByOrNull { it.value.lastSeenAtMs }?.key?.let(observations::remove)
                }
                observation = MutableObservation(host = host, firstSeenAtMs = now)
                observations[host] = observation
            }

            if (now - observation.lastSampleAtMs < SAMPLE_COOLDOWN_MS) return

            when (assessment.kind) {
                DnsAnomalyKind.KNOWN_SINKHOLE_OR_BOGON -> observation.sinkholeCount++
                DnsAnomalyKind.CACHED_DOH_MISMATCH -> observation.mismatchCount++
            }
            observation.lastSampleAtMs = now
            observation.lastSeenAtMs = now
            observation.observedIps = observedIps
            observation.cachedCleanIps = cachedCleanIps

            val alertKind = when {
                observation.sinkholeCount >= SINKHOLE_THRESHOLD -> DnsAnomalyKind.KNOWN_SINKHOLE_OR_BOGON
                observation.mismatchCount >= MISMATCH_THRESHOLD -> DnsAnomalyKind.CACHED_DOH_MISMATCH
                else -> null
            } ?: return

            val occurrences = when (alertKind) {
                DnsAnomalyKind.KNOWN_SINKHOLE_OR_BOGON -> observation.sinkholeCount
                DnsAnomalyKind.CACHED_DOH_MISMATCH -> observation.mismatchCount
            }
            val reason = when (alertKind) {
                DnsAnomalyKind.KNOWN_SINKHOLE_OR_BOGON ->
                    "多次收到不可路由、保留或已知异常 IPv4 地址，建议加入加速规则后再验证。"
                DnsAnomalyKind.CACHED_DOH_MISMATCH ->
                    "多次与近期 DoH 缓存结果无交集；CDN 和地理调度也会造成差异，建议先手动诊断。"
            }
            val alert = DnsPollutionAlert(
                host = host,
                kind = alertKind,
                observedIps = observation.observedIps,
                cachedCleanIps = observation.cachedCleanIps,
                occurrences = occurrences,
                firstSeenAtMs = observation.firstSeenAtMs,
                lastSeenAtMs = observation.lastSeenAtMs,
                reason = reason
            )
            _alerts.value = (_alerts.value.filterNot { it.host == host } + alert)
                .sortedByDescending { it.lastSeenAtMs }
                .take(MAX_VISIBLE_ALERTS)
        }
    }

    fun pruneExpired() {
        synchronized(lock) {
            pruneLocked(System.currentTimeMillis())
        }
    }

    fun dismiss(hostname: String) {
        val host = hostname.lowercase().trim().trimEnd('.')
        synchronized(lock) {
            dismissedUntil[host] = System.currentTimeMillis() + DISMISS_DURATION_MS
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

    private fun pruneLocked(now: Long) {
        observations.entries.removeIf {
            now - it.value.lastSeenAtMs > OBSERVATION_RETENTION_MS || isCoveredByConfiguredRule(it.key)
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
    cachedCleanIps: List<String>,
    isPoisonedOrBogon: (String) -> Boolean
): DnsAnomalyAssessment? {
    val observed = observedIps.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    if (observed.isEmpty()) return null

    val suspicious = observed.filter(isPoisonedOrBogon)
    if (suspicious.isNotEmpty()) {
        return DnsAnomalyAssessment(
            kind = DnsAnomalyKind.KNOWN_SINKHOLE_OR_BOGON,
            suspiciousIps = suspicious
        )
    }

    val clean = cachedCleanIps.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    if (clean.isNotEmpty() && observed.none { it in clean }) {
        return DnsAnomalyAssessment(kind = DnsAnomalyKind.CACHED_DOH_MISMATCH)
    }
    return null
}
