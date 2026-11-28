package net.steampp.wattkit.vpn

import java.util.LinkedHashMap

/**
 * Bidirectional Fake-IP allocator in the RFC 2544 benchmarking block (198.18.0.0/15),
 * with bounded LRU eviction that protects Fake-IPs currently held by active sessions,
 * plus a bounded reverse-lookup cache for snooped non-Fake-IP DNS responses.
 */
class FakeIpPool(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    companion object {
        // Range: 198.18.0.10 .. 198.19.255.250 (~131,050 slots)
        private const val START_IP: Int = (198 shl 24) or (18 shl 16) or 10
        private const val END_IP: Int = (198 shl 24) or (18 shl 16) or (255 shl 8) or 250
        private const val TOTAL_SLOTS: Int = END_IP - START_IP + 1
        private const val DEFAULT_MAX_ENTRIES = 4096
        private const val MAX_SNOOP_ENTRIES = 2048

        fun isFakeIp(ipInt: Int): Boolean {
            val b0 = (ipInt ushr 24) and 0xFF
            val b1 = (ipInt ushr 16) and 0xFF
            return b0 == 198 && (b1 == 18 || b1 == 19)
        }
    }

    init {
        require(maxEntries in 1..TOTAL_SLOTS) { "maxEntries must be between 1 and $TOTAL_SLOTS" }
    }

    private val lock = Any()
    // Access-ordered map: eldest entry is the least recently used domain.
    private val domainToFakeIp = LinkedHashMap<String, Int>(256, 0.75f, true)
    private val fakeIpToDomain = HashMap<Int, String>(256)
    private val activeRefCounts = HashMap<Int, Int>()
    private var cursor: Int = START_IP

    private val snoopedIpToDomain = object : LinkedHashMap<Int, String>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, String>?): Boolean =
            size > MAX_SNOOP_ENTRIES
    }

    fun allocate(domain: String): Int {
        val clean = domain.lowercase().trim().trimEnd('.')
        synchronized(lock) {
            domainToFakeIp[clean]?.let { return it }

            var allocated: Int? = null
            if (domainToFakeIp.size >= maxEntries) {
                val it = domainToFakeIp.entries.iterator()
                while (it.hasNext()) {
                    val entry = it.next()
                    val candidateIp = entry.value
                    if ((activeRefCounts[candidateIp] ?: 0) <= 0) {
                        it.remove()
                        fakeIpToDomain.remove(candidateIp)
                        allocated = candidateIp
                        break
                    }
                }
            }

            if (allocated == null) {
                allocated = nextAvailableIpLocked()
                fakeIpToDomain.remove(allocated)?.let { oldDomain ->
                    domainToFakeIp.remove(oldDomain)
                }
            }

            domainToFakeIp[clean] = allocated
            fakeIpToDomain[allocated] = clean
            return allocated
        }
    }

    private fun nextAvailableIpLocked(): Int {
        var scanned = 0
        while (scanned < TOTAL_SLOTS) {
            val candidate = cursor
            cursor = if (candidate >= END_IP) START_IP else candidate + 1
            if ((activeRefCounts[candidate] ?: 0) <= 0 && !fakeIpToDomain.containsKey(candidate)) {
                return candidate
            }
            scanned++
        }
        // Extreme fallback: every slot is mapped; pick the first non-active slot.
        scanned = 0
        while (scanned < TOTAL_SLOTS) {
            val candidate = cursor
            cursor = if (candidate >= END_IP) START_IP else candidate + 1
            if ((activeRefCounts[candidate] ?: 0) <= 0) {
                return candidate
            }
            scanned++
        }
        val fallback = cursor
        cursor = if (fallback >= END_IP) START_IP else fallback + 1
        return fallback
    }

    /**
     * Marks a Fake-IP as actively referenced by an open session so LRU eviction will skip it.
     */
    fun acquire(ipInt: Int) {
        if (!isFakeIp(ipInt)) return
        synchronized(lock) {
            activeRefCounts[ipInt] = (activeRefCounts[ipInt] ?: 0) + 1
        }
    }

    /**
     * Releases an active session reference previously acquired via [acquire].
     */
    fun release(ipInt: Int) {
        if (!isFakeIp(ipInt)) return
        synchronized(lock) {
            val cur = activeRefCounts[ipInt] ?: return
            if (cur <= 1) {
                activeRefCounts.remove(ipInt)
            } else {
                activeRefCounts[ipInt] = cur - 1
            }
        }
    }

    fun recordSnoopedIp(ipInt: Int, domain: String) {
        if (isFakeIp(ipInt)) return
        val clean = domain.lowercase().trim().trimEnd('.')
        if (clean.isEmpty()) return
        synchronized(lock) {
            snoopedIpToDomain[ipInt] = clean
        }
    }

    fun lookupDomain(ipInt: Int): String? {
        synchronized(lock) {
            val domain = fakeIpToDomain[ipInt]
            if (domain != null) {
                // Touch access-ordered map so actively used domains remain hot in LRU.
                domainToFakeIp[domain]
                return domain
            }
            return snoopedIpToDomain[ipInt]
        }
    }

    fun size(): Int = synchronized(lock) { domainToFakeIp.size }

    fun clear() {
        synchronized(lock) {
            domainToFakeIp.clear()
            fakeIpToDomain.clear()
            activeRefCounts.clear()
            snoopedIpToDomain.clear()
            cursor = START_IP
        }
    }
}
