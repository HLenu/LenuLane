package net.steampp.wattkit.proxy

import net.steampp.wattkit.authenticator.SteamTotp
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec

class RuleSubscriptionAndProfilesTest {

    @After
    fun restoreDefaults() {
        RuleManager.replaceSubscribedRules(emptyList())
        RuleManager.snapshotRules().filter { it.isCustom }.forEach { RuleManager.removeCustomRule(it.id) }
        RuleManager.profiles.value.filter { !it.isBuiltIn }.forEach { RuleManager.deleteCustomProfile(it.id) }
        RuleManager.applyProfile("profile_all")
        RuleManager.setRoutingMode(RoutingMode.SMART_SPLIT)
        RuleManager.setDoHProvider(DoHProvider.DNSPOD)
        RuleManager.setTlsFragmentEnabled(true)
        RuleManager.setTlsDesyncMode(TlsDesyncMode.ADAPTIVE)
        RuleManager.setAppSplitConfig(AppSplitMode.ALL_APPS, emptySet())
        RuleManager.setUpstreamProxy(UpstreamProxyConfig())
    }

    private fun buildPayloadBytes(
        version: Long = 2L,
        ruleId: String = "sub_hf",
        domains: List<String> = listOf("huggingface.co", "*.hf.co")
    ): ByteArray {
        val rulesArr = JSONArray().put(
            JSONObject().apply {
                put("id", ruleId)
                put("name", "HuggingFace 社区")
                put("description", "订阅测试规则")
                put("category", "DEV")
                put("strategy", "DOH_TLS_FRAGMENT")
                put("domains", JSONArray(domains))
            }
        )
        return JSONObject().apply {
            put("version", version)
            put("name", "Community Pack")
            put("updatedAt", 1_700_000_000_000L)
            put("rules", rulesArr)
        }.toString().toByteArray(Charsets.UTF_8)
    }

    private fun buildEnvelope(payloadBytes: ByteArray, signatureBytes: ByteArray? = null): String {
        return JSONObject().apply {
            put("format", RuleSetCodec.FORMAT)
            put("payload", SteamTotp.encodeBase64(payloadBytes))
            if (signatureBytes != null) {
                put("signature", SteamTotp.encodeBase64(signatureBytes))
            }
        }.toString()
    }

    @Test
    fun codecVerifiesValidEcdsaSignatureAndRejectsTampering() {
        val kpg = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }
        val keyPair = kpg.generateKeyPair()
        val payload = buildPayloadBytes(version = 5L)
        val signer = Signature.getInstance("SHA256withECDSA").apply {
            initSign(keyPair.private)
            update(payload)
        }
        val sig = signer.sign()
        val envelope = buildEnvelope(payload, sig)

        val ok = RuleSetCodec.decode(envelope, keyPair.public.encoded)
        assertTrue("Expected signed decode success, got $ok", ok is RuleSetCodec.DecodeResult.Success)
        val success = ok as RuleSetCodec.DecodeResult.Success
        assertEquals(RuleSetTrust.SIGNED, success.trust)
        assertEquals(5L, success.ruleSet.version)
        assertEquals(1, success.ruleSet.rules.size)
        assertTrue(success.ruleSet.rules.first().isSubscribed)

        // Tamper one byte in payload while keeping original signature
        val tamperedPayload = payload.copyOf().also { it[it.size - 2] = (it[it.size - 2].toInt() xor 1).toByte() }
        val tamperedEnvelope = buildEnvelope(tamperedPayload, sig)
        val failed = RuleSetCodec.decode(tamperedEnvelope, keyPair.public.encoded)
        assertTrue(failed is RuleSetCodec.DecodeResult.Failure)
    }

    @Test
    fun codecMarksUnsignedWhenNoPublisherKeyConfiguredAndRejectsMalformedRules() {
        val payload = buildPayloadBytes()
        val unsigned = RuleSetCodec.decode(buildEnvelope(payload), publisherKey = null)
        assertTrue(unsigned is RuleSetCodec.DecodeResult.Success)
        assertEquals(RuleSetTrust.UNSIGNED, (unsigned as RuleSetCodec.DecodeResult.Success).trust)

        // Invalid domain (IP literal / spaces) must be rejected
        val badDomains = buildPayloadBytes(domains = listOf("not a domain"))
        val rejected = RuleSetCodec.decode(buildEnvelope(badDomains), publisherKey = null)
        assertTrue(rejected is RuleSetCodec.DecodeResult.Failure)

        // Invalid rule id must be rejected
        val badId = buildPayloadBytes(ruleId = "Invalid-ID!")
        val rejectedId = RuleSetCodec.decode(buildEnvelope(badId), publisherKey = null)
        assertTrue(rejectedId is RuleSetCodec.DecodeResult.Failure)
    }

    @Test
    fun subscriptionUrlValidatorEnforcesHttps() {
        assertNull(RuleSubscription.validateUrl("https://raw.githubusercontent.com/org/repo/main/rules.json"))
        assertNotNull(RuleSubscription.validateUrl("http://example.com/rules.json"))
        assertNotNull(RuleSubscription.validateUrl(""))
        assertNotNull(RuleSubscription.validateUrl("not-a-url"))
    }

    @Test
    fun profilesToggleExpectedCategoriesAndClearActiveMarkerOnManualEdit() {
        assertTrue(RuleManager.applyProfile("profile_pixiv"))
        assertEquals("profile_pixiv", RuleManager.activeProfileId.value)
        assertTrue(RuleManager.isRuleEnabled("pixiv_web"))
        assertTrue(RuleManager.isRuleEnabled("pixiv_images"))
        assertTrue(RuleManager.isRuleEnabled("google_recaptcha"))
        assertFalse(RuleManager.isRuleEnabled("github"))
        assertFalse(RuleManager.isRuleEnabled("steam_community"))

        // Manual override drops active profile indicator so UI stays honest
        RuleManager.setRuleEnabled("github", true)
        assertNull(RuleManager.activeProfileId.value)

        val custom = RuleManager.saveCustomProfile("Night Session")
        assertNotNull(custom)
        assertEquals(custom!!.id, RuleManager.activeProfileId.value)
        assertTrue(RuleManager.deleteCustomProfile(custom.id))
        assertNull(RuleManager.activeProfileId.value)
    }

    @Test
    fun customRuleUpdateAndSubscribedRuleIsolation() {
        assertTrue(RuleManager.addCustomRule("MySite", "alpha.example.org", RuleCategory.TOOLS))
        val added = RuleManager.snapshotRules().first { it.isCustom && it.name == "MySite" }
        assertNotNull(RuleManager.findMatchingRule("sub.alpha.example.org"))

        assertTrue(
            RuleManager.updateCustomRule(
                id = added.id,
                name = "MySite v2",
                domainInput = "beta.example.org",
                category = RuleCategory.DEV,
                strategy = AccelerationStrategy.CLEAN_DNS_DIRECT
            )
        )
        assertNull(RuleManager.findMatchingRule("sub.alpha.example.org"))
        val matched = RuleManager.findMatchingRule("api.beta.example.org")
        assertNotNull(matched)
        assertEquals("MySite v2", matched!!.name)
        assertEquals(AccelerationStrategy.CLEAN_DNS_DIRECT, matched.strategy)

        // Subscribed rules cannot shadow an existing custom rule with the same id
        val applied = RuleManager.replaceSubscribedRules(
            listOf(
                AccelerationRule(
                    id = added.id,
                    name = "Shadow Attempt",
                    description = "Should be ignored",
                    category = RuleCategory.TOOLS,
                    domains = listOf("evil.example.org"),
                    isSubscribed = true
                ),
                AccelerationRule(
                    id = "sub_extra",
                    name = "Extra Sub",
                    description = "Accepted",
                    category = RuleCategory.DEV,
                    domains = listOf("extra-sub.example.org"),
                    isSubscribed = true
                )
            )
        )
        assertEquals(1, applied)
        assertNotNull(RuleManager.findMatchingRule("extra-sub.example.org"))
        assertNull(RuleManager.findMatchingRule("evil.example.org"))
    }

    @Test
    fun configJsonRoundTripPreservesPreferencesCustomRulesAndProfiles() {
        RuleManager.setRoutingMode(RoutingMode.GLOBAL_TUN)
        RuleManager.setDoHProvider(DoHProvider.ALIDNS)
        RuleManager.setTlsFragmentEnabled(false)
        RuleManager.setTlsDesyncMode(TlsDesyncMode.TCP_SEGMENT_SPLIT)
        RuleManager.setAppSplitConfig(AppSplitMode.ONLY_SELECTED, setOf("com.valvesoftware.android.steam.community"))
        RuleManager.setUpstreamProxy(UpstreamProxyConfig(enabled = true, host = "192.168.1.5", port = 10808, isSocks5 = false))
        RuleManager.addCustomRule("RoundTripRule", "roundtrip.example.org", RuleCategory.DEV)
        val savedProfile = RuleManager.saveCustomProfile("Exported Scene")!!

        val exported = RuleManager.exportConfigJson()

        // Mutate everything away from exported values
        restoreDefaults()
        assertEquals(RoutingMode.SMART_SPLIT, RuleManager.routingMode.value)
        assertNull(RuleManager.findMatchingRule("roundtrip.example.org"))

        val importResult = RuleManager.importConfigJson(exported)
        assertTrue(importResult.message, importResult.success)
        assertEquals(1, importResult.importedCustomRules)
        assertEquals(1, importResult.importedProfiles)
        assertEquals(RoutingMode.GLOBAL_TUN, RuleManager.routingMode.value)
        assertEquals(DoHProvider.ALIDNS, RuleManager.dohProvider.value)
        assertFalse(RuleManager.tlsFragmentEnabled.value)
        assertEquals(TlsDesyncMode.TCP_SEGMENT_SPLIT, RuleManager.tlsDesyncMode.value)
        assertEquals(AppSplitMode.ONLY_SELECTED, RuleManager.appSplitMode.value)
        assertTrue("com.valvesoftware.android.steam.community" in RuleManager.selectedAppPackages.value)
        assertEquals("192.168.1.5", RuleManager.upstreamProxy.value.host)
        assertEquals(10808, RuleManager.upstreamProxy.value.port)
        assertFalse(RuleManager.upstreamProxy.value.isSocks5)
        assertNotNull(RuleManager.findMatchingRule("roundtrip.example.org"))
        assertTrue(RuleManager.profiles.value.any { it.id == savedProfile.id && it.name == "Exported Scene" })
    }
}
