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
            observedIps = listOf("0.0.0.0", "203.0.113.8"),
            cachedCleanIps = listOf("1.1.1.1")
        )

        assertEquals(DnsAnomalyKind.KNOWN_SINKHOLE_OR_BOGON, result?.kind)
        assertEquals(listOf("0.0.0.0", "203.0.113.8"), result?.suspiciousIps)
    }

    @Test
    fun cachedDohMismatchIsOnlyWeakEvidence() {
        val result = assessDnsAnomaly(
            observedIps = listOf("1.1.1.1", "1.0.0.1"),
            cachedCleanIps = listOf("8.8.8.8")
        )

        assertEquals(DnsAnomalyKind.CACHED_DOH_MISMATCH, result?.kind)
    }

    @Test
    fun overlappingOrMissingDohCacheDoesNotCreateAnomaly() {
        val overlapping = assessDnsAnomaly(
            observedIps = listOf("1.1.1.1", "1.0.0.1"),
            cachedCleanIps = listOf("8.8.8.8", "1.1.1.1")
        )
        val noCache = assessDnsAnomaly(
            observedIps = listOf("1.1.1.1"),
            cachedCleanIps = emptyList()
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
    fun privateAnswersAndPublicProviderRangesDoNotBecomeSinkholes() {
        assertNull(assessDnsAnomaly(listOf("192.168.20.2"), listOf("1.1.1.1")))
        assertNull(assessDnsAnomaly(listOf("157.240.1.2"), emptyList()))
        assertNull(assessDnsAnomaly(listOf("0.0.0.0", "1.1.1.1"), listOf("1.1.1.1")))
    }

    @Test
    fun repeatedSamplesMustBelongToTheCurrentNetworkAndClearOnCleanAnswer() {
        val host = "radar-observation.example.org"
        val radar = DnsPollutionRadar
        try {
            radar.onNetworkChanged()
            radar.observeSample(host, listOf("0.0.0.0"), emptyList(), 1L)
            radar.observeSample(host, listOf("0.0.0.0"), emptyList(), 10_000L)
            assertTrue(radar.alerts.value.isEmpty())
            radar.onNetworkChanged()
            radar.observeSample(host, listOf("0.0.0.0"), emptyList(), 40_000L)
            assertTrue(radar.alerts.value.isEmpty())
            radar.observeSample(host, listOf("0.0.0.0"), emptyList(), 70_000L)
            assertEquals(2, radar.alerts.value.single().occurrences)
            radar.observeSample(host, listOf("1.1.1.1"), emptyList(), 70_001L)
            assertTrue(radar.alerts.value.isEmpty())
        } finally {
            radar.onNetworkChanged()
        }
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
            DnsPollutionRadar.observeSample("sub.radar-unit-example.org", listOf("0.0.0.0"), emptyList(), 40_000)
            DnsPollutionRadar.markRuleAdded("radar-unit-example.org")
            assertTrue(DnsPollutionRadar.alerts.value.none { it.host.endsWith("radar-unit-example.org") })
        } finally {
            RuleManager.removeCustomRule(customId)
        }
    }
}
