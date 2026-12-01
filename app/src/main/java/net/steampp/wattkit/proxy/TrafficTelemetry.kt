package net.steampp.wattkit.proxy

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.concurrent.atomic.AtomicLong

data class RuleRuntimeStats(
    val dnsHits: Long = 0,
    val activeConnections: Int = 0,
    val totalConnections: Long = 0,
    val rxBytes: Long = 0,
    val txBytes: Long = 0,
    val lastResolvedIp: String = "",
    val lastLatencyMs: Long = 0L
)

data class ConnectionLogEntry(
    val id: Long,
    val timestampMs: Long,
    val host: String,
    val ruleName: String,
    val strategyBadge: String,
    val targetIp: String,
    val latencyMs: Long,
    val status: String, // "ACTIVE", "OK", "ERR"
    val rxBytes: Long = 0,
    val txBytes: Long = 0
)

/** One throughput sample for the home sparkline. */
data class SpeedSample(
    val timestampMs: Long,
    val rxBps: Long,
    val txBps: Long
)

/**
 * Aggregated counters for one calendar day. Only byte/hit/connection totals are
 * persisted; hostnames never leave the in-memory connection log.
 */
data class DailyUsage(
    val dayKey: String,
    val acceleratedBytes: Long = 0L,
    val hits: Long = 0L,
    val connections: Long = 0L,
    val ruleConnectionCounts: Map<String, Long> = emptyMap()
)

/** Storage seam so the aggregation logic stays JVM-testable without Android preferences. */
interface UsagePersistence {
    fun load(dayKey: String): String?
    fun save(dayKey: String, json: String)
    fun pruneKeepingNewest(keepDays: Int)
}

class DailyUsageStore(private val persistence: UsagePersistence) {
    fun load(dayKey: String): DailyUsage {
        val raw = persistence.load(dayKey) ?: return DailyUsage(dayKey)
        return try {
            val obj = JSONObject(raw)
            val rules = mutableMapOf<String, Long>()
            obj.optJSONObject("rules")?.let { counts ->
                val keys = counts.keys()
                while (keys.hasNext()) {
                    val id = keys.next()
                    rules[id] = counts.optLong(id, 0L)
                }
            }
            DailyUsage(
                dayKey = dayKey,
                acceleratedBytes = obj.optLong("bytes", 0L),
                hits = obj.optLong("hits", 0L),
                connections = obj.optLong("connections", 0L),
                ruleConnectionCounts = rules
            )
        } catch (_: Exception) {
            DailyUsage(dayKey)
        }
    }

    fun save(usage: DailyUsage): String {
        val obj = JSONObject().apply {
            put("day", usage.dayKey)
            put("bytes", usage.acceleratedBytes)
            put("hits", usage.hits)
            put("connections", usage.connections)
            val counts = JSONObject()
            for ((id, count) in usage.ruleConnectionCounts) {
                counts.put(id, count)
            }
            put("rules", counts)
        }
        val json = obj.toString()
        persistence.save(usage.dayKey, json)
        persistence.pruneKeepingNewest(30)
        return json
    }
}

/**
 * Thread-safe runtime telemetry for rule DNS/TCP hits, per-rule byte counters,
 * a 60-entry live connection event log displayed in the UI, the recent speed
 * samples behind the home sparkline, and persisted per-day usage totals.
 */
object TrafficTelemetry {
    private const val MAX_LOG_ENTRIES = 60
    private const val SPEED_WINDOW_MS = 60_000L
    private const val DAILY_FLUSH_INTERVAL_MS = 60_000L
    private const val MAX_DAILY_RULE_ENTRIES = 64

    private val lock = Any()
    private val nextEntryId = AtomicLong(1L)
    private val statsMap = HashMap<String, RuleRuntimeStats>()
    private val logs = ArrayDeque<ConnectionLogEntry>(MAX_LOG_ENTRIES)
    private var lastBytePublishMs = 0L
    private val dayKeyFormat = SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)

    private val _ruleStats = MutableStateFlow<Map<String, RuleRuntimeStats>>(emptyMap())
    val ruleStats = _ruleStats.asStateFlow()

    private val _recentConnections = MutableStateFlow<List<ConnectionLogEntry>>(emptyList())
    val recentConnections = _recentConnections.asStateFlow()

    private val _totalHits = MutableStateFlow(0L)
    val totalHits = _totalHits.asStateFlow()

    private val _activeConnectionCount = MutableStateFlow(0)
    val activeConnectionCount = _activeConnectionCount.asStateFlow()

    // ---- Speed sparkline ----
    private val speedSamples = ArrayDeque<SpeedSample>()
    private val _speedHistory = MutableStateFlow<List<SpeedSample>>(emptyList())
    val speedHistory = _speedHistory.asStateFlow()

    // ---- Persisted daily usage ----
    private var usageStore: DailyUsageStore? = null
    private var currentDayKey = ""
    private var dailyBytes = 0L
    private var dailyHits = 0L
    private var dailyConnections = 0L
    private val dailyRuleCounts = HashMap<String, Long>()
    private var lastDailyFlushMs = 0L
    private val _dailyUsage = MutableStateFlow(DailyUsage(dayKey = ""))
    val dailyUsage = _dailyUsage.asStateFlow()

    fun recordDnsHit(ruleId: String, @Suppress("UNUSED_PARAMETER") host: String) {
        synchronized(lock) {
            val prev = statsMap[ruleId] ?: RuleRuntimeStats()
            statsMap[ruleId] = prev.copy(dnsHits = prev.dnsHits + 1)
            _totalHits.value += 1
            touchDailyLocked()
            dailyHits++
            publishStatsLocked()
        }
    }

    fun onConnectionStarted(
        ruleId: String?,
        ruleName: String,
        strategyBadge: String,
        host: String,
        targetIp: String,
        latencyMs: Long
    ): Long {
        val id = nextEntryId.getAndIncrement()
        synchronized(lock) {
            if (ruleId != null) {
                val prev = statsMap[ruleId] ?: RuleRuntimeStats()
                statsMap[ruleId] = prev.copy(
                    activeConnections = prev.activeConnections + 1,
                    totalConnections = prev.totalConnections + 1,
                    lastResolvedIp = targetIp,
                    lastLatencyMs = latencyMs
                )
                if (prev.dnsHits == 0L) {
                    // HTTP/SOCKS/non-Fake-IP direct connection hit
                    _totalHits.value += 1
                }
                touchDailyLocked()
                dailyConnections++
                if (dailyRuleCounts.size < MAX_DAILY_RULE_ENTRIES || dailyRuleCounts.containsKey(ruleId)) {
                    dailyRuleCounts[ruleId] = (dailyRuleCounts[ruleId] ?: 0L) + 1L
                }
            }
            _activeConnectionCount.value += 1

            if (logs.size >= MAX_LOG_ENTRIES) {
                logs.removeLast()
            }
            logs.addFirst(
                ConnectionLogEntry(
                    id = id,
                    timestampMs = System.currentTimeMillis(),
                    host = host,
                    ruleName = ruleName,
                    strategyBadge = strategyBadge,
                    targetIp = targetIp,
                    latencyMs = latencyMs,
                    status = "ACTIVE"
                )
            )
            publishStatsLocked()
            publishLogsLocked()
        }
        return id
    }

    fun onConnectionBytes(entryId: Long, ruleId: String?, rxDelta: Long, txDelta: Long) {
        if (rxDelta <= 0L && txDelta <= 0L) return
        synchronized(lock) {
            if (ruleId != null) {
                val prev = statsMap[ruleId] ?: RuleRuntimeStats()
                statsMap[ruleId] = prev.copy(
                    rxBytes = prev.rxBytes + rxDelta,
                    txBytes = prev.txBytes + txDelta
                )
                touchDailyLocked()
                dailyBytes += rxDelta + txDelta
            }
            val idx = logs.indexOfFirst { it.id == entryId }
            if (idx >= 0) {
                val cur = logs[idx]
                logs[idx] = cur.copy(
                    rxBytes = cur.rxBytes + rxDelta,
                    txBytes = cur.txBytes + txDelta
                )
            }
            val now = System.currentTimeMillis()
            if (now - lastBytePublishMs >= 400L) {
                lastBytePublishMs = now
                publishStatsLocked()
                publishLogsLocked()
            }
        }
    }

    fun onConnectionFinished(
        entryId: Long,
        ruleId: String?,
        success: Boolean,
        latencyMs: Long? = null
    ) {
        synchronized(lock) {
            if (ruleId != null) {
                val prev = statsMap[ruleId] ?: RuleRuntimeStats()
                statsMap[ruleId] = prev.copy(
                    activeConnections = (prev.activeConnections - 1).coerceAtLeast(0),
                    lastLatencyMs = latencyMs ?: prev.lastLatencyMs
                )
            }
            _activeConnectionCount.value = (_activeConnectionCount.value - 1).coerceAtLeast(0)

            val idx = logs.indexOfFirst { it.id == entryId }
            if (idx >= 0) {
                val cur = logs[idx]
                logs[idx] = cur.copy(
                    status = if (success) "OK" else "ERR",
                    latencyMs = latencyMs ?: cur.latencyMs
                )
            }
            publishStatsLocked()
            publishLogsLocked()
        }
    }

    fun reset() {
        synchronized(lock) {
            statsMap.clear()
            logs.clear()
            _totalHits.value = 0L
            _activeConnectionCount.value = 0
            publishStatsLocked()
            publishLogsLocked()
        }
    }

    // ---- Speed sparkline ----

    fun recordSpeedSample(rxBps: Long, txBps: Long, nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            while (speedSamples.isNotEmpty() && nowMs - speedSamples.first().timestampMs > SPEED_WINDOW_MS) {
                speedSamples.removeFirst()
            }
            speedSamples.addLast(SpeedSample(timestampMs = nowMs, rxBps = rxBps.coerceAtLeast(0L), txBps = txBps.coerceAtLeast(0L)))
            _speedHistory.value = speedSamples.toList()
        }
    }

    fun clearSpeedHistory() {
        synchronized(lock) {
            speedSamples.clear()
            _speedHistory.value = emptyList()
        }
    }

    // ---- Persisted daily usage ----

    /** Call once from the VPN service so counters resume from what was already stored for today. */
    fun attachUsageStore(store: DailyUsageStore, nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            usageStore = store
            rolloverLocked(nowMs)
        }
    }

    fun flushDailyUsage(nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            flushDailyLocked(nowMs)
        }
    }

    fun resetDailyUsage() {
        synchronized(lock) {
            dailyBytes = 0L
            dailyHits = 0L
            dailyConnections = 0L
            dailyRuleCounts.clear()
            publishDailyLocked()
        }
    }

    private fun dayKeyFor(nowMs: Long): String = synchronized(dayKeyFormat) {
        dayKeyFormat.format(Date(nowMs))
    }

    /** Rolling daily counters forward at midnight and persisting at most once a minute. Call with [lock] held. */
    private fun touchDailyLocked() {
        val now = System.currentTimeMillis()
        rolloverLocked(now)
        if (now - lastDailyFlushMs >= DAILY_FLUSH_INTERVAL_MS) {
            flushDailyLocked(now)
        }
    }

    private fun rolloverLocked(nowMs: Long) {
        val key = dayKeyFor(nowMs)
        if (key == currentDayKey) return
        if (usageStore != null && currentDayKey.isNotEmpty()) {
            flushDailyLocked(nowMs)
        }
        currentDayKey = key
        val loaded = usageStore?.load(key)
        dailyBytes = loaded?.acceleratedBytes ?: 0L
        dailyHits = loaded?.hits ?: 0L
        dailyConnections = loaded?.connections ?: 0L
        dailyRuleCounts.clear()
        loaded?.ruleConnectionCounts?.let { dailyRuleCounts.putAll(it) }
        lastDailyFlushMs = nowMs
        publishDailyLocked()
    }

    private fun flushDailyLocked(nowMs: Long) {
        val store = usageStore ?: return
        if (currentDayKey.isEmpty()) return
        val usage = DailyUsage(
            dayKey = currentDayKey,
            acceleratedBytes = dailyBytes,
            hits = dailyHits,
            connections = dailyConnections,
            ruleConnectionCounts = HashMap(dailyRuleCounts)
        )
        store.save(usage)
        lastDailyFlushMs = nowMs
    }

    private fun publishDailyLocked() {
        _dailyUsage.value = DailyUsage(
            dayKey = currentDayKey,
            acceleratedBytes = dailyBytes,
            hits = dailyHits,
            connections = dailyConnections,
            ruleConnectionCounts = HashMap(dailyRuleCounts)
        )
    }

    private fun publishStatsLocked() {
        _ruleStats.value = HashMap(statsMap)
    }

    private fun publishLogsLocked() {
        _recentConnections.value = logs.toList()
    }
}
