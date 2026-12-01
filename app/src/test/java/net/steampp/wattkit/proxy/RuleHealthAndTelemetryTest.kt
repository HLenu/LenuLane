package net.steampp.wattkit.proxy

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

class RuleHealthAndTelemetryTest {

    private class InMemoryUsagePersistence : UsagePersistence {
        val data = LinkedHashMap<String, String>()
        var pruneCalls = 0
        override fun load(dayKey: String): String? = data[dayKey]
        override fun save(dayKey: String, json: String) {
            data[dayKey] = json
        }
        override fun pruneKeepingNewest(keepDays: Int) {
            pruneCalls++
            val ordered = data.keys.sortedDescending()
            for (stale in ordered.drop(keepDays)) {
                data.remove(stale)
            }
        }
    }

    @After
    fun tearDown() {
        RuleHealth.reset()
        TrafficTelemetry.reset()
        TrafficTelemetry.clearSpeedHistory()
        TrafficTelemetry.resetDailyUsage()
    }

    @Test
    fun ruleHealthLearnsWorkingSplitModeAndResetsOnConsecutiveFailures() {
        // Default first mode is TLS_RECORD_SPLIT
        assertEquals(TlsDesyncMode.TLS_RECORD_SPLIT, RuleHealth.adaptiveModeForAttempt(null, 0))
        assertEquals(TlsDesyncMode.TCP_SEGMENT_SPLIT, RuleHealth.adaptiveModeForAttempt(null, 1))

        // Record a success with TCP_SEGMENT_SPLIT -> becomes learned mode
        RuleHealth.recordOutcome(
            ruleId = "pixiv_web",
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT,
            desyncMode = TlsDesyncMode.TCP_SEGMENT_SPLIT,
            success = true,
            latencyMs = 120L,
            error = null
        )
        val goodSnap = RuleHealth.snapshots.value["pixiv_web"]
        assertNotNull(goodSnap)
        assertEquals(RuleHealthLevel.GOOD, goodSnap!!.level)
        assertEquals(TlsDesyncMode.TCP_SEGMENT_SPLIT, RuleHealth.learnedDesyncMode("pixiv_web"))
        assertEquals(TlsDesyncMode.TCP_SEGMENT_SPLIT, RuleHealth.autoSwitchedModes.value["pixiv_web"])
        assertEquals(TlsDesyncMode.TCP_SEGMENT_SPLIT, RuleHealth.adaptiveModeForAttempt(goodSnap.learnedDesyncMode, 0))
        assertEquals(TlsDesyncMode.TLS_RECORD_SPLIT, RuleHealth.adaptiveModeForAttempt(goodSnap.learnedDesyncMode, 1))

        // Three consecutive failures mark rule FAILING and clear learned preference
        repeat(RuleHealth.FAILING_THRESHOLD) {
            RuleHealth.recordOutcome(
                ruleId = "pixiv_web",
                strategy = AccelerationStrategy.DOH_TLS_FRAGMENT,
                desyncMode = TlsDesyncMode.TCP_SEGMENT_SPLIT,
                success = false,
                latencyMs = 4000L,
                error = "SocketTimeoutException"
            )
        }
        val failingSnap = RuleHealth.snapshots.value["pixiv_web"]!!
        assertEquals(RuleHealthLevel.FAILING, failingSnap.level)
        assertNull(RuleHealth.learnedDesyncMode("pixiv_web"))
        assertNull(RuleHealth.autoSwitchedModes.value["pixiv_web"])

        // Network change clears failure streak
        RuleHealth.onNetworkChanged()
        assertEquals(0, RuleHealth.snapshots.value["pixiv_web"]!!.consecutiveFailures)
    }

    @Test
    fun speedHistoryTrimsSamplesOlderThanSixtySeconds() {
        val base = 1_700_000_000_000L
        TrafficTelemetry.recordSpeedSample(1000L, 200L, nowMs = base)
        TrafficTelemetry.recordSpeedSample(2000L, 400L, nowMs = base + 30_000L)
        TrafficTelemetry.recordSpeedSample(3000L, 600L, nowMs = base + 65_000L)

        val history = TrafficTelemetry.speedHistory.value
        assertEquals(2, history.size)
        assertEquals(2000L, history.first().rxBps)
        assertEquals(3000L, history.last().rxBps)
    }

    @Test
    fun dailyUsageStoreRoundTripsAndPrunesOldDays() {
        val persistence = InMemoryUsagePersistence()
        val store = DailyUsageStore(persistence)
        for (day in 1..35) {
            val dayKey = String.format(java.util.Locale.US, "2026-01-%02d", day)
            store.save(
                DailyUsage(
                    dayKey = dayKey,
                    acceleratedBytes = day * 1024L,
                    hits = day.toLong(),
                    connections = day * 2L,
                    ruleConnectionCounts = mapOf("github" to day.toLong())
                )
            )
        }
        assertEquals(30, persistence.data.size)
        assertFalse(persistence.data.containsKey("2026-01-01"))
        val loaded = store.load("2026-01-35")
        assertEquals(35 * 1024L, loaded.acceleratedBytes)
        assertEquals(35L, loaded.hits)
        assertEquals(70L, loaded.connections)
        assertEquals(35L, loaded.ruleConnectionCounts["github"])
    }
}
