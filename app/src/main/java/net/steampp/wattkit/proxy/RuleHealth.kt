package net.steampp.wattkit.proxy

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class RuleHealthLevel { UNKNOWN, GOOD, DEGRADED, FAILING }

data class RuleHealthSnapshot(
    val attempts: Int = 0,
    val successes: Int = 0,
    val consecutiveFailures: Int = 0,
    val ewmaLatencyMs: Double = 0.0,
    val lastError: String = "",
    val lastFailureMs: Long = 0L,
    val learnedDesyncMode: TlsDesyncMode? = null
) {
    val successRate: Double?
        get() = if (attempts == 0) null else successes.toDouble() / attempts

    val level: RuleHealthLevel
        get() = when {
            attempts == 0 -> RuleHealthLevel.UNKNOWN
            consecutiveFailures >= RuleHealth.FAILING_THRESHOLD -> RuleHealthLevel.FAILING
            successRate!! < 0.5 -> RuleHealthLevel.FAILING
            consecutiveFailures >= 1 || successRate!! < 0.9 -> RuleHealthLevel.DEGRADED
            else -> RuleHealthLevel.GOOD
        }
}

/**
 * Per-rule connection health used for the rule list status dot and for choosing
 * which TLS split mode the first candidate tries under the ADAPTIVE strategy.
 *
 * Learning is deliberately narrow: it only reorders the two split modes that ADAPTIVE
 * already tries (record split vs TCP split). It never routes traffic to a mirror host,
 * an upstream proxy, or any destination the user did not pick, because that would change
 * who sees the connection. Those switches stay explicit in the rule detail sheet.
 */
object RuleHealth {
    const val FAILING_THRESHOLD = 3
    private const val MAX_TRACKED_RULES = 64
    private const val EWMA_ALPHA = 0.3
    private const val MAX_ERROR_LENGTH = 120
    private const val MAX_LATENCY_MS = 60_000.0

    /** Split mode ADAPTIVE tries first when nothing has been learned for a rule. */
    val DEFAULT_FIRST_MODE: TlsDesyncMode = TlsDesyncMode.TLS_RECORD_SPLIT

    private class MutableHealth(
        var attempts: Int = 0,
        var successes: Int = 0,
        var consecutiveFailures: Int = 0,
        var ewmaLatencyMs: Double = 0.0,
        var lastError: String = "",
        var lastFailureMs: Long = 0L,
        var learnedDesyncMode: TlsDesyncMode? = null,
        var lastTouchedMs: Long = 0L
    )

    private val lock = Any()
    private val health = HashMap<String, MutableHealth>()

    private val _snapshots = MutableStateFlow<Map<String, RuleHealthSnapshot>>(emptyMap())
    val snapshots = _snapshots.asStateFlow()

    private val _autoSwitchedModes = MutableStateFlow<Map<String, TlsDesyncMode>>(emptyMap())
    val autoSwitchedModes = _autoSwitchedModes.asStateFlow()

    /**
     * Mode the first candidate should try for an ADAPTIVE rule, or null when the
     * default (record split) should stay first.
     */
    fun learnedDesyncMode(ruleId: String): TlsDesyncMode? = synchronized(lock) {
        health[ruleId]?.learnedDesyncMode
    }

    fun recordOutcome(
        ruleId: String,
        strategy: AccelerationStrategy,
        desyncMode: TlsDesyncMode?,
        success: Boolean,
        latencyMs: Long,
        error: String?
    ) {
        synchronized(lock) {
            val now = System.currentTimeMillis()
            var entry = health[ruleId]
            if (entry == null) {
                if (health.size >= MAX_TRACKED_RULES) {
                    health.entries.minByOrNull { it.value.lastTouchedMs }?.let { health.remove(it.key) }
                }
                entry = MutableHealth()
                health[ruleId] = entry
            }
            entry.lastTouchedMs = now
            entry.attempts++
            if (success) {
                entry.successes++
                entry.consecutiveFailures = 0
                entry.ewmaLatencyMs = if (entry.ewmaLatencyMs == 0.0) {
                    latencyMs.toDouble()
                } else {
                    entry.ewmaLatencyMs + EWMA_ALPHA * (latencyMs - entry.ewmaLatencyMs)
                }.coerceIn(0.0, MAX_LATENCY_MS)
                if (strategy == AccelerationStrategy.DOH_TLS_FRAGMENT && desyncMode != null) {
                    entry.learnedDesyncMode = desyncMode
                }
            } else {
                entry.consecutiveFailures++
                entry.lastFailureMs = now
                entry.lastError = error.orEmpty().take(MAX_ERROR_LENGTH)
                // The learned preference did not pay off; let the next connection retry both modes.
                entry.learnedDesyncMode = null
            }
            publishLocked()
        }
    }

    /** Forgets learned modes and failure streaks when the device moves to another physical network. */
    fun onNetworkChanged() {
        synchronized(lock) {
            for (entry in health.values) {
                entry.learnedDesyncMode = null
                entry.consecutiveFailures = 0
            }
            publishLocked()
        }
    }

    fun reset() {
        synchronized(lock) {
            health.clear()
            publishLocked()
        }
    }

    private fun publishLocked() {
        val published = HashMap<String, RuleHealthSnapshot>(health.size)
        val switched = HashMap<String, TlsDesyncMode>()
        for ((id, entry) in health) {
            published[id] = RuleHealthSnapshot(
                attempts = entry.attempts,
                successes = entry.successes,
                consecutiveFailures = entry.consecutiveFailures,
                ewmaLatencyMs = entry.ewmaLatencyMs,
                lastError = entry.lastError,
                lastFailureMs = entry.lastFailureMs,
                learnedDesyncMode = entry.learnedDesyncMode
            )
            val learned = entry.learnedDesyncMode
            if (learned != null && learned != DEFAULT_FIRST_MODE && entry.consecutiveFailures == 0) {
                switched[id] = learned
            }
        }
        _snapshots.value = published
        _autoSwitchedModes.value = switched
    }

    /** Split modes for candidate attempts [0..] given the learned preference, alternating between the two. */
    fun adaptiveModeForAttempt(learned: TlsDesyncMode?, attemptIndex: Int): TlsDesyncMode {
        val first = learned ?: DEFAULT_FIRST_MODE
        val second = if (first == TlsDesyncMode.TLS_RECORD_SPLIT) {
            TlsDesyncMode.TCP_SEGMENT_SPLIT
        } else {
            TlsDesyncMode.TLS_RECORD_SPLIT
        }
        return if (attemptIndex % 2 == 0) first else second
    }
}
