package net.steampp.wattkit.proxy

import net.steampp.wattkit.vpn.WattVpnService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsPollutionRadarTest {
    @Test
    fun knownSinkholeOrBogonEvidenceTakesPriority() {
        val result = assessDnsAnomaly(
            observedIps = listOf("198.18.0.1", "203.0.113.8"),
            cachedCleanIps = listOf("1.1.1.1"),
            isPoisonedOrBogon = { it.startsWith("198.18.") }
        )

        assertEquals(DnsAnomalyKind.KNOWN_SINKHOLE_OR_BOGON, result?.kind)
        assertEquals(listOf("198.18.0.1"), result?.suspiciousIps)
    }

    @Test
    fun cachedDohMismatchIsOnlyWeakEvidence() {
        val result = assessDnsAnomaly(
            observedIps = listOf("1.1.1.1", "1.0.0.1"),
            cachedCleanIps = listOf("8.8.8.8"),
            isPoisonedOrBogon = { false }
        )

        assertEquals(DnsAnomalyKind.CACHED_DOH_MISMATCH, result?.kind)
    }

    @Test
    fun overlappingOrMissingDohCacheDoesNotCreateAnomaly() {
        val overlapping = assessDnsAnomaly(
            observedIps = listOf("1.1.1.1", "1.0.0.1"),
            cachedCleanIps = listOf("8.8.8.8", "1.1.1.1"),
            isPoisonedOrBogon = { false }
        )
        val noCache = assessDnsAnomaly(
            observedIps = listOf("1.1.1.1"),
            cachedCleanIps = emptyList(),
            isPoisonedOrBogon = { false }
        )

        assertNull(overlapping)
        assertNull(noCache)
    }

    @Test
    fun privateAndReservedHostnamesAreExcluded() {
        assertTrue(isMonitorableDnsHost("huggingface.co"))
        assertFalse(isMonitorableDnsHost("printer.local"))
        assertFalse(isMonitorableDnsHost("router.lan"))
        assertFalse(isMonitorableDnsHost("localhost"))
        assertFalse(isMonitorableDnsHost("192.168.1.1"))
    }

    @Test
    fun vpnTransitioningStatusHelperMatchesLifecycleStates() {
        assertTrue(WattVpnService.isTransitioningStatus(WattVpnService.STATUS_STARTING))
        assertTrue(WattVpnService.isTransitioningStatus(WattVpnService.STATUS_ESTABLISHING))
        assertTrue(WattVpnService.isTransitioningStatus(WattVpnService.STATUS_STOPPING))
        assertFalse(WattVpnService.isTransitioningStatus(WattVpnService.STATUS_IDLE))
        assertFalse(WattVpnService.isTransitioningStatus(WattVpnService.STATUS_RUNNING))
        assertFalse(WattVpnService.isTransitioningStatus(WattVpnService.STATUS_FAILED))
    }

    @Test
    fun markRuleAddedClearsCoveredSubdomainObservations() {
        val added = RuleManager.addCustomRule(
            name = "RadarTestRule",
            domainInput = "radar-unit-example.org"
        )
        assertTrue(added)
        val customId = RuleManager.allRules.first().id
        try {
            // Covered hosts must be ignored by passive radar
            DnsPollutionRadar.observeResponse("sub.radar-unit-example.org", listOf("0.0.0.0"))
            DnsPollutionRadar.markRuleAdded("radar-unit-example.org")
            assertTrue(DnsPollutionRadar.alerts.value.none { it.host.endsWith("radar-unit-example.org") })
        } finally {
            RuleManager.removeCustomRule(customId)
        }
    }
}
