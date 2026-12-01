package net.steampp.wattkit.vpn

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import net.steampp.wattkit.authenticator.SteamTotp
import net.steampp.wattkit.proxy.DoHResolver
import net.steampp.wattkit.proxy.ProxyConnectionDispatcher
import net.steampp.wattkit.proxy.RuleManager
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class DnsAndFakeIpTest {
    @Test fun fakeIpPoolAllocatesInRfc2544SubnetAndLooksUpDomain() {
        val pool = FakeIpPool()
        val ip1 = pool.allocate("steamcommunity.com.")
        val ip2 = pool.allocate("SteamCommunity.COM")
        val ip3 = pool.allocate("store.steampowered.com")

        check(ip1 == ip2) { "Same domain should reuse same Fake-IP" }
        check(ip1 != ip3) { "Distinct domains must get distinct Fake-IPs" }
        check(FakeIpPool.isFakeIp(ip1))
        check(DnsPacketCodec.ipIntToString(ip1).startsWith("198.18."))
        check(pool.lookupDomain(ip1) == "steamcommunity.com")
        check(pool.lookupDomain(ip3) == "store.steampowered.com")
    }

    @Test fun fakeIpPoolLruEvictsInactiveAndProtectsActiveSessions() {
        val pool = FakeIpPool(maxEntries = 3)
        val ipA = pool.allocate("a.example.com")
        val ipB = pool.allocate("b.example.com")
        val ipC = pool.allocate("c.example.com")

        // Pin oldest entry A as active; B is the oldest inactive entry so B should be evicted first.
        pool.acquire(ipA)
        val ipD = pool.allocate("d.example.com")

        check(ipD == ipB) { "Expected LRU inactive IP B to be recycled, got $ipD vs $ipB" }
        check(pool.lookupDomain(ipA) == "a.example.com") { "Active Fake-IP A must not be evicted" }
        check(pool.lookupDomain(ipD) == "d.example.com")
        check(pool.size() == 3)

        // Because lookupDomain(ipA) and lookupDomain(ipD) refreshed A and D, C is now the oldest inactive entry.
        pool.release(ipA)
        val ipE = pool.allocate("e.example.com")
        check(ipE == ipC) { "Expected oldest untouched entry C to be evicted first, got $ipE vs $ipC" }
        check(pool.lookupDomain(ipE) == "e.example.com")

        // Next eviction should recycle A (now oldest inactive after release).
        val ipF = pool.allocate("f.example.com")
        check(ipF == ipA) { "After release, oldest inactive IP A should be eligible for eviction" }
        check(pool.lookupDomain(ipF) == "f.example.com")
    }

    @Test fun fakeIpPoolCoversFullRfc2544Slash15Capacity() {
        // 198.18.0.10 .. 198.19.255.250 has 131,057 slots; 100,000 must be accepted.
        val pool = FakeIpPool(maxEntries = 100_000)
        val ip = pool.allocate("full-range.example.com")
        check(FakeIpPool.isFakeIp(ip))
        check(pool.lookupDomain(ip) == "full-range.example.com")
    }

    @Test fun happyEyeballsCancelsBlockingSocketPrimaryImmediately() = runBlocking {
        ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).use { blackhole ->
            val accepted = mutableListOf<Socket>()
            val acceptThread = Thread {
                try {
                    accepted += blackhole.accept()
                } catch (_: Exception) {}
            }.apply { start() }

            try {
                val primaryClosed = AtomicInteger(0)
                val t0 = System.currentTimeMillis()
                val res = ProxyConnectionDispatcher.raceStaggeredPair(
                    staggerMs = 40L,
                    primary = {
                        val sock = Socket("127.0.0.1", blackhole.localPort).apply { soTimeout = 30_000 }
                        val watcher = launch(Dispatchers.Unconfined) {
                            try {
                                awaitCancellation()
                            } finally {
                                primaryClosed.incrementAndGet()
                                try { sock.close() } catch (_: Exception) {}
                            }
                        }
                        try {
                            sock.getInputStream().read(ByteArray(16))
                            "primary"
                        } finally {
                            watcher.cancel()
                        }
                    },
                    secondary = {
                        delay(20L)
                        "secondary-fast"
                    }
                )
                val elapsed = System.currentTimeMillis() - t0
                check(res.getOrNull() == "secondary-fast") { "Expected secondary-fast, got $res" }
                check(elapsed < 1000L) { "Blocking primary stalled Happy Eyeballs for ${elapsed}ms" }
                check(primaryClosed.get() == 1) { "Expected primary socket to be closed immediately on cancel" }
            } finally {
                accepted.forEach { try { it.close() } catch (_: Exception) {} }
                acceptThread.join(500)
            }
        }
    }

    @Test fun happyEyeballsDiscardsExtraWinnerWhenBothSucceedSimultaneously() = runBlocking {
        val discarded = AtomicInteger(0)
        val res = ProxyConnectionDispatcher.raceStaggeredPair(
            staggerMs = 0L,
            primary = {
                delay(15L)
                "win-a"
            },
            secondary = {
                delay(15L)
                "win-b"
            },
            onDiscard = { discarded.incrementAndGet() }
        )
        check(res.isSuccess)
        // Allow losing coroutine to settle; discarded count is 0 (cancelled before finish) or 1 (finished and discarded).
        check(discarded.get() in 0..1)
    }

    @Test fun happyEyeballsStaggeredPairPrefersFastSecondaryWhenPrimaryStalls() = runBlocking {
        val t0 = System.currentTimeMillis()
        val res = ProxyConnectionDispatcher.raceStaggeredPair(
            staggerMs = 40L,
            primary = {
                delay(1500L)
                "primary"
            },
            secondary = {
                delay(15L)
                "secondary"
            }
        )
        val elapsed = System.currentTimeMillis() - t0
        check(res.getOrNull() == "secondary") { "Expected secondary to win when primary stalls, got $res" }
        check(elapsed < 500L) { "Expected fast failover, elapsed=${elapsed}ms" }
    }

    @Test fun happyEyeballsStartsSecondaryImmediatelyWhenPrimaryFailsFast() = runBlocking {
        val t0 = System.currentTimeMillis()
        val res = ProxyConnectionDispatcher.raceStaggeredPair(
            staggerMs = 1000L,
            primary = {
                throw IOException("ECONNREFUSED")
            },
            secondary = {
                "secondary-ok"
            }
        )
        val elapsed = System.currentTimeMillis() - t0
        check(res.getOrNull() == "secondary-ok") { "Expected secondary-ok, got $res" }
        check(elapsed < 400L) { "Expected secondary to start without waiting full stagger, elapsed=${elapsed}ms" }
    }

    @Test fun dnsPacketCodecRoundtripsQueryAndAResponse() {
        val query = DnsPacketCodec.buildQuery("i.pximg.net", DnsPacketCodec.TYPE_A, 0x55AA)
        val q = DnsPacketCodec.parseQuestion(query, query.size)
        check(q != null)
        check(q.transactionId == 0x55AA)
        check(q.qName == "i.pximg.net")
        check(q.qType == DnsPacketCodec.TYPE_A)

        val fakeIp = DnsPacketCodec.ipStringToInt("198.18.0.42")!!
        val resp = DnsPacketCodec.buildAResponse(query, query.size, q, fakeIp, ttlSeconds = 60)
        val records = DnsPacketCodec.extractARecords(resp, resp.size)
        check(records.size == 1)
        check(records[0].first == fakeIp)
        check(records[0].second == 60)
    }

    @Test fun dnsEmptyNoErrorResponseHasZeroAnswersForAaaaAndHttps() {
        for (qType in listOf(DnsPacketCodec.TYPE_AAAA, DnsPacketCodec.TYPE_HTTPS)) {
            val query = DnsPacketCodec.buildQuery("store.steampowered.com", qType, 0x1122)
            val q = DnsPacketCodec.parseQuestion(query, query.size)!!
            val resp = DnsPacketCodec.buildEmptyNoErrorResponse(query, query.size, q)
            check(resp.size >= 12)
            val flags = ((resp[2].toInt() and 0xFF) shl 8) or (resp[3].toInt() and 0xFF)
            val anCount = ((resp[6].toInt() and 0xFF) shl 8) or (resp[7].toInt() and 0xFF)
            check((flags and 0x800F) == 0x8000) { "Expected QR=1 RCODE=0, got flags=0x${flags.toString(16)}" }
            check(anCount == 0)
            check(DnsPacketCodec.extractARecords(resp, resp.size).isEmpty())
        }
    }

    @Test fun ignoresUnrelatedOrIncompleteDnsEvidence() {
        val query = DnsPacketCodec.buildQuery("first.example.org", transactionId = 123)
        val question = DnsPacketCodec.parseQuestion(query)!!
        val otherQuery = DnsPacketCodec.buildQuery("other.example.org", transactionId = 123)
        val otherQuestion = DnsPacketCodec.parseQuestion(otherQuery)!!
        val ip = DnsPacketCodec.ipStringToInt("0.0.0.0")!!
        val unrelated = DnsPacketCodec.buildAResponse(otherQuery, otherQuery.size, otherQuestion, ip)
        check(!DnsPacketCodec.matchesResponse(question, unrelated))

        val response = DnsPacketCodec.buildAResponse(query, query.size, question, ip)
        check(DnsPacketCodec.matchesResponse(question, response))
        check(DnsPacketCodec.extractARecords(response, answerHost = question.qName).size == 1)
        check(DnsPacketCodec.extractARecords(response, answerHost = otherQuestion.qName).isEmpty())
        check(DnsPacketCodec.extractARecords(response.copyOf(response.size - 1), answerHost = question.qName).isEmpty())
        response[2] = (response[2].toInt() or 0x02).toByte()
        check(DnsPacketCodec.extractARecords(response, answerHost = question.qName).isEmpty())
    }

    @Test fun dohFilterRejectsPoisonAndBogonButAllowsOfficialCdnIps() {
        val rejected = listOf(
            "0.0.0.0", "127.0.0.1", "10.0.2.15", "192.168.1.1", "172.16.0.1",
            "198.18.0.10", "198.19.1.5",
            "104.244.43.35", "157.240.17.41", "69.63.178.13", "103.252.115.53",
            "46.82.174.68", "108.160.165.141", "108.160.169.181", "128.121.243.228",
            "199.96.58.177", "103.97.176.73"
        )
        for (ip in rejected) {
            check(DoHResolver.isPoisonedOrBogon(ip)) { "Should reject $ip" }
        }

        val allowed = listOf(
            "23.15.140.216", "23.35.102.114", "172.64.145.17",
            "210.140.139.130", "162.159.137.232", "57.155.223.240", "20.205.243.166"
        )
        for (ip in allowed) {
            check(!DoHResolver.isPoisonedOrBogon(ip)) { "Should allow clean CDN IP $ip" }
        }
    }

    @Test fun dohLiteralIpAndFallbackPoolOrderWorkCleanly() {
        val lit = DoHResolver.resolveCandidates("1.1.1.1")
        check(lit.size == 1 && lit[0].ip == "1.1.1.1")
        check(DoHResolver.resolveCandidates("198.18.0.10").isEmpty())
        val fallbackList = DoHResolver.fallbackIps["steamcommunity.com"]
        check(fallbackList != null && fallbackList.size >= 2)
        val discordList = DoHResolver.fallbackIps["discord.com"]
        check(discordList != null && discordList.size >= 3)
    }

    @Test fun dohCandidateMergeAndEwmaScoringReorderHealthyLowestLatencyFirst() {
        DoHResolver.clearCache()
        val host = "unit.test.example.org"
        DoHResolver.recordIpSuccess(host, "1.2.3.4", 180L)
        DoHResolver.recordIpSuccess(host, "5.6.7.8", 42L)
        DoHResolver.markIpFailed(host, "9.9.9.9")

        val ranked = DoHResolver.mergeAndRankCandidates(
            hostname = host,
            discoveredIps = listOf("9.9.9.9", "1.2.3.4"),
            fallbackEdgePool = listOf("5.6.7.8", "1.2.3.4")
        )
        check(ranked == listOf("5.6.7.8", "1.2.3.4", "9.9.9.9")) { "Unexpected candidate order: $ranked" }
        DoHResolver.clearCache()
    }

    @Test fun relayConnectionReturnsFalseOnInitialPacketTimeout() = runBlocking {
        val timingOutStream = object : InputStream() {
            override fun read(): Int = throw SocketTimeoutException("TUN client stream idle timeout")
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                throw SocketTimeoutException("TUN client stream idle timeout")
        }
        val ok = ProxyConnectionDispatcher.relayConnection(
            clientIn = timingOutStream,
            clientOut = ByteArrayOutputStream(),
            initialHost = "steamcommunity.com",
            fallbackIp = "198.18.0.10",
            targetPort = 443,
            vpnProtect = null
        )
        check(!ok) { "Expected relayConnection to return false on initial packet SocketTimeoutException" }
    }

    @Test fun dohCandidateRankingIsSafeUnderConcurrentScoreMutations() {
        DoHResolver.clearCache()
        val host = "concurrent.rank.example.org"
        val candidates = (1..64).map { "203.0.113.$it" }
        val keepMutating = AtomicBoolean(true)
        val mutator = Thread {
            var i = 0
            while (keepMutating.get()) {
                val ip = candidates[i % candidates.size]
                if ((i and 1) == 0) {
                    DoHResolver.recordIpSuccess(host, ip, ((i * 37) % 1000 + 1).toLong())
                } else {
                    DoHResolver.markIpFailed(host, ip)
                }
                i++
            }
        }.apply { start() }

        try {
            repeat(400) {
                val ranked = DoHResolver.mergeAndRankCandidates(host, candidates, emptyList())
                check(ranked.size == candidates.size)
            }
        } finally {
            keepMutating.set(false)
            mutator.join(1000)
            DoHResolver.clearCache()
        }
    }

    @Test fun smartDnsWireCacheServesRepeatUnmatchedDomainWithPatchedTransactionId() {
        val pool = FakeIpPool()
        var upstreamCalls = 0
        val realIp = DnsPacketCodec.ipStringToInt("220.181.38.148")!!

        val engine = SmartDnsEngine(
            fakeIpPool = pool,
            protectUdp = { true },
            upstreamForwarder = { q, len, _ ->
                upstreamCalls++
                val question = DnsPacketCodec.parseQuestion(q, len)!!
                DnsPacketCodec.buildAResponse(q, len, question, realIp, ttlSeconds = 120)
            }
        )

        val q1 = DnsPacketCodec.buildQuery("baidu.com", DnsPacketCodec.TYPE_A, 0x1111)
        val r1 = engine.handleDnsQuery(q1, q1.size)!!
        check(upstreamCalls == 1)
        check(engine.cacheMisses.get() == 1L && engine.cacheHits.get() == 0L)
        check(((r1[0].toInt() and 0xFF) shl 8 or (r1[1].toInt() and 0xFF)) == 0x1111)

        val q2 = DnsPacketCodec.buildQuery("baidu.com", DnsPacketCodec.TYPE_A, 0x2222)
        val r2 = engine.handleDnsQuery(q2, q2.size)!!
        check(upstreamCalls == 1) { "Expected cached hit without extra upstream query" }
        check(engine.cacheHits.get() == 1L)
        check(((r2[0].toInt() and 0xFF) shl 8 or (r2[1].toInt() and 0xFF)) == 0x2222)
        val extracted = DnsPacketCodec.extractARecords(r2, r2.size)
        check(extracted.size == 1 && extracted[0].first == realIp)
    }

    @Test fun steamTotpOtpAuthUriParsingAndConfirmationHashWorkOnJvm() {
        val uri = "otpauth://totp/Steam:TestPlayer?secret=JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP&issuer=Steam"
        val acc = SteamTotp.parseOtpAuthUri(uri)
        check(acc != null && acc.accountName == "TestPlayer")
        check(SteamTotp.isValidBase64Secret(acc.sharedSecret))

        val code = SteamTotp.generateSteamGuardCode(acc.sharedSecret)
        check(code.length == 5 && code != "ERROR")

        val confHash = SteamTotp.generateConfirmationHash(acc.sharedSecret, 1_700_000_000L, "conf")
        check(!confHash.isNullOrBlank() && confHash.length == 28 && confHash.endsWith("="))

        // Batch-parsed accounts within the same millisecond must receive distinct IDs
        val ids = (1..20).mapNotNull { SteamTotp.parseOtpAuthUri(uri)?.id }.toSet()
        check(ids.size == 20) { "Expected 20 unique otpauth IDs, got ${ids.size}" }
    }

    @Test fun ruleManagerLockFreeDomainIndexMatchesExactSubdomainWildcardAndPriority() {
        check(RuleManager.findMatchingRule("steamcommunity.com")?.id == "steam_community")
        check(RuleManager.findMatchingRule("CDN.SteamCommunity.COM.")?.id == "steam_community")
        check(RuleManager.findMatchingRule("evilsteamcommunity.com") == null)

        val added = RuleManager.addCustomRule(
            name = "UnitTestOverride",
            domainInput = "*.example.test, api.steampowered.com"
        )
        check(added)
        val customId = RuleManager.allRules.first().id
        try {
            check(RuleManager.findMatchingRule("example.test")?.id == customId)
            check(RuleManager.findMatchingRule("sub.deep.example.test")?.id == customId)
            check(RuleManager.findMatchingRule("notexample.test") == null)
            // Custom rule inserted at index 0 must take precedence over default steam_store rule.
            check(RuleManager.findMatchingRule("api.steampowered.com")?.id == customId)

            RuleManager.setRuleEnabled(customId, false)
            check(RuleManager.findMatchingRule("sub.deep.example.test") == null)
            check(RuleManager.findMatchingRule("api.steampowered.com")?.id == "steam_store")
        } finally {
            RuleManager.removeCustomRule(customId)
        }
    }
}
