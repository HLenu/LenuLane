package net.steampp.wattkit.vpn

import net.steampp.wattkit.proxy.DoHResolver
import net.steampp.wattkit.proxy.DnsPollutionRadar
import net.steampp.wattkit.proxy.RuleManager
import net.steampp.wattkit.proxy.TrafficTelemetry
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicLong

/**
 * In-process DNS engine attached to the virtual TUN gateway (10.0.0.1:53).
 * - Matched acceleration domains: return Fake-IP (198.18.x.y) immediately for A queries,
 *   NODATA for AAAA/HTTPS/SVCB queries, and prefetch DoH records.
 * - Unmatched everyday domains: served from a 512-entry TTL wire cache on repeat hits (0ms),
 *   or relayed over a protected UDP socket with fast failover.
 */
class SmartDnsEngine(
    private val fakeIpPool: FakeIpPool,
    private val protectUdp: (DatagramSocket) -> Boolean,
    private val upstreamForwarder: ((ByteArray, Int, List<String>) -> ByteArray?)? = null
) {
    companion object {
        private const val MAX_DNS_CACHE_SIZE = 512
        private const val DEFAULT_CACHE_TTL_SEC = 120
        private const val UPSTREAM_BATCH = 2
        private const val UPSTREAM_BATCH_TIMEOUT_MS = 600L
    }

    private data class DnsCacheKey(val qType: Int, val qName: String)
    private data class DnsCacheEntry(val wireResponse: ByteArray, val expiresAtMs: Long)

    private val cacheLock = Any()
    private var networkGeneration = 0L
    private val wireCache = object : LinkedHashMap<DnsCacheKey, DnsCacheEntry>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<DnsCacheKey, DnsCacheEntry>?): Boolean =
            size > MAX_DNS_CACHE_SIZE
    }

    val cacheHits = AtomicLong(0L)
    val cacheMisses = AtomicLong(0L)

    @Volatile
    private var upstreamServers: List<String> = listOf("223.5.5.5", "119.29.29.29")

    @Volatile
    private var lastGoodUpstream: String? = null

    fun clearCache() {
        synchronized(cacheLock) {
            resetNetworkLocked()
        }
    }

    private fun resetNetworkLocked() {
        networkGeneration++
        wireCache.clear()
        lastGoodUpstream = null
        DoHResolver.clearCache()
        DnsPollutionRadar.onNetworkChanged()
    }

    fun updateUpstreamServers(physicalDnsAddresses: List<String>, networkChanged: Boolean = false) {
        val cleaned = mutableListOf<String>()
        val deferredFakeDns = mutableListOf<String>()
        for (addr in physicalDnsAddresses) {
            val ip = addr.trim()
            val ipInt = DnsPacketCodec.ipStringToInt(ip) ?: continue
            if (ip == "10.0.0.1" || ((ipInt ushr 24) and 0xFF) == 127) continue
            if (FakeIpPool.isFakeIp(ipInt)) {
                deferredFakeDns += ip
            } else if (ip !in cleaned) {
                cleaned += ip
            }
        }
        for (pub in listOf("223.5.5.5", "119.29.29.29")) {
            if (pub !in cleaned) cleaned += pub
        }
        for (f in deferredFakeDns) {
            if (f !in cleaned) cleaned += f
        }
        synchronized(cacheLock) {
            if (upstreamServers == cleaned && !networkChanged) return
            resetNetworkLocked()
            upstreamServers = cleaned
        }
    }

    fun handleDnsQuery(queryBytes: ByteArray, length: Int): ByteArray? {
        val question = DnsPacketCodec.parseQuestion(queryBytes, length) ?: return null
        val matchedRule = if (question.qClass == DnsPacketCodec.CLASS_IN) {
            RuleManager.findMatchingRule(question.qName)
        } else null

        if (matchedRule != null) {
            when (question.qType) {
                DnsPacketCodec.TYPE_A -> {
                    TrafficTelemetry.recordDnsHit(matchedRule.id, question.qName)
                    val fakeIp = fakeIpPool.allocate(question.qName)
                    DoHResolver.prefetch(question.qName)
                    return DnsPacketCodec.buildAResponse(
                        query = queryBytes,
                        queryLen = length,
                        question = question,
                        ipInt = fakeIp,
                        ttlSeconds = 60
                    )
                }
                DnsPacketCodec.TYPE_AAAA,
                DnsPacketCodec.TYPE_HTTPS,
                DnsPacketCodec.TYPE_SVCB -> {
                    return DnsPacketCodec.buildEmptyNoErrorResponse(
                        query = queryBytes,
                        queryLen = length,
                        question = question
                    )
                }
            }
        }

        // Unmatched everyday domain: check in-memory wire cache first (0ms latency)
        val isCacheable = question.qClass == DnsPacketCodec.CLASS_IN &&
            (question.qType == DnsPacketCodec.TYPE_A || question.qType == DnsPacketCodec.TYPE_AAAA)
        val cacheKey = if (isCacheable) DnsCacheKey(question.qType, question.qName) else null
        if (cacheKey != null) {
            val now = System.currentTimeMillis()
            val cached = synchronized(cacheLock) {
                wireCache[cacheKey]?.takeIf { now < it.expiresAtMs }
            }
            if (cached != null) {
                cacheHits.incrementAndGet()
                val copy = cached.wireResponse.copyOf()
                copy[0] = queryBytes[0]
                copy[1] = queryBytes[1]
                return copy
            }
            cacheMisses.incrementAndGet()
        }

        val (generation, orderedServers) = synchronized(cacheLock) { networkGeneration to orderedUpstreamList() }
        val response = upstreamForwarder?.invoke(queryBytes, length, orderedServers)
            ?: forwardToUpstream(queryBytes, length, question, generation, orderedServers)
            ?: return null
        if (!DnsPacketCodec.matchesResponse(question, response)) return null

        val records = DnsPacketCodec.extractARecords(response, answerHost = question.qName)
        synchronized(cacheLock) {
            if (generation != networkGeneration) return null
            if (isCacheable && question.qType == DnsPacketCodec.TYPE_A && records.isNotEmpty()) {
                for ((ipInt, _) in records) {
                    fakeIpPool.recordSnoopedIp(ipInt, question.qName)
                }
                DnsPollutionRadar.observeResponse(
                    hostname = question.qName,
                    upstreamIps = records.map { DnsPacketCodec.ipIntToString(it.first) }
                )
            }

            if (cacheKey != null && (response[2].toInt() and 0x02) == 0 && (response[3].toInt() and 0x0F) == 0) {
                val minTtl = records.minOfOrNull { it.second }?.coerceIn(30, 300) ?: DEFAULT_CACHE_TTL_SEC
                wireCache[cacheKey] = DnsCacheEntry(
                    wireResponse = response.copyOf(),
                    expiresAtMs = System.currentTimeMillis() + minTtl * 1000L
                )
            }
        }
        return response
    }

    private fun orderedUpstreamList(): List<String> {
        val servers = upstreamServers
        val preferred = lastGoodUpstream
        return if (preferred != null && preferred in servers && servers.firstOrNull() != preferred) {
            listOf(preferred) + servers.filter { it != preferred }
        } else {
            servers
        }
    }

    /**
     * Sends the same query to [UPSTREAM_BATCH] upstreams over one socket and takes the first valid
     * answer. A dead physical resolver therefore costs one batch timeout instead of one per server.
     */
    private fun forwardToUpstream(
        queryBytes: ByteArray,
        length: Int,
        question: DnsQuestion,
        generation: Long,
        ordered: List<String>
    ): ByteArray? {
        var index = 0
        while (index < ordered.size) {
            val batch = ordered.subList(index, minOf(index + UPSTREAM_BATCH, ordered.size))
            index += batch.size
            val targets = ArrayList<Pair<String, InetAddress>>(batch.size)
            for (ip in batch) {
                try {
                    targets += ip to InetAddress.getByName(ip)
                } catch (_: Exception) {
                }
            }
            if (targets.isEmpty()) continue

            var socket: DatagramSocket? = null
            try {
                socket = DatagramSocket()
                protectUdp(socket)
                for ((_, address) in targets) {
                    socket.send(DatagramPacket(queryBytes, length, address, 53))
                }
                val recvBuf = ByteArray(2048)
                val deadlineMs = System.currentTimeMillis() + UPSTREAM_BATCH_TIMEOUT_MS
                while (true) {
                    val remaining = (deadlineMs - System.currentTimeMillis()).toInt()
                    if (remaining <= 0) break
                    socket.soTimeout = remaining
                    val recvPkt = DatagramPacket(recvBuf, recvBuf.size)
                    try {
                        socket.receive(recvPkt)
                    } catch (_: SocketTimeoutException) {
                        break
                    }
                    if (recvPkt.port != 53) continue
                    val responder = targets.firstOrNull { it.second == recvPkt.address }?.first ?: continue
                    if (!DnsPacketCodec.matchesResponse(question, recvBuf, recvPkt.length)) continue
                    synchronized(cacheLock) {
                        if (generation == networkGeneration) lastGoodUpstream = responder
                    }
                    return recvBuf.copyOf(recvPkt.length)
                }
            } catch (_: Exception) {
                synchronized(cacheLock) {
                    if (generation == networkGeneration) lastGoodUpstream = null
                }
            } finally {
                try { socket?.close() } catch (_: Exception) {}
            }
        }
        return null
    }
}
