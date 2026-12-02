package net.steampp.wattkit.vpn

import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Semaphore
import net.steampp.wattkit.proxy.DoHResolver
import net.steampp.wattkit.proxy.ProxyConnectionDispatcher
import java.io.FileDescriptor
import java.io.FileInputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure-Kotlin in-process TUN packet engine (IPv4 TCP / UDP / ICMP).
 * Features:
 * - Os.poll() + Os.pipe() kernel wakeup (0% idle CPU, instant tear-down)
 * - RFC 7323 TCP Window Scaling (up to 512 KB sliding window)
 * - Dedicated background RTO retransmission timer & zombie session reaper
 * - Direct Os.write() syscall on TUN descriptor
 */
class TunPacketEngine(
    private val vpnInterface: ParcelFileDescriptor,
    private val smartDnsEngine: SmartDnsEngine,
    private val fakeIpPool: FakeIpPool,
    private val protectTcp: (Socket) -> Boolean,
    private val protectUdp: (DatagramSocket) -> Boolean
) {
    companion object {
        private const val TAG = "TunPacketEngine"
        private const val MAX_PACKET_SIZE = 32768
        private const val MAX_TCP_RELAYS = 128
        private const val MAX_HALF_OPEN_TCP = 512
        private const val MAX_TCP_TIME_WAIT = 4096
        private const val MAX_UDP_SESSIONS = 64
    }

    private fun tcpNow(): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime())

    private data class UdpKey(
        val srcIp: Int,
        val srcPort: Int,
        val dstIp: Int,
        val dstPort: Int
    )

    private val tunFd: FileDescriptor = vpnInterface.fileDescriptor
    private val tunWriteLock = Any()

    @Volatile
    private var running = false

    // Isolated scopes prevent blocked UDP NAT loops from starving DNS resolution or TCP RTO maintenance.
    private val maintenanceScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    @OptIn(ExperimentalCoroutinesApi::class)
    private val dnsScope = CoroutineScope(Dispatchers.IO.limitedParallelism(16) + SupervisorJob())
    private val tcpScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    // Each admitted relay can block in one upstream socket read and one socket write.
    // They run on separate IO views so idle reads cannot starve uploads or new connects.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val tcpSocketReads = Dispatchers.IO.limitedParallelism(MAX_TCP_RELAYS)
    @OptIn(ExperimentalCoroutinesApi::class)
    private val tcpSocketWrites = Dispatchers.IO.limitedParallelism(MAX_TCP_RELAYS)
    private val udpScope = CoroutineScope(SupervisorJob())
    @OptIn(ExperimentalCoroutinesApi::class)
    private val udpSends = Dispatchers.IO.limitedParallelism(16)
    // Every UDP flow parks one thread inside the blocking upstream socket read, so the receive
    // dispatcher must be wide enough for the whole session table or the oldest flows starve.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val udpReceives = Dispatchers.IO.limitedParallelism(MAX_UDP_SESSIONS)

    private val tcpSessions = ConcurrentHashMap<TunTcpKey, TunTcpSession>()
    private val tcpTimeWait = LinkedHashMap<TunTcpKey, TunTcpTimeWait>()
    private val tcpHalfOpen = Semaphore(MAX_HALF_OPEN_TCP)
    private val tcpRelays = Semaphore(MAX_TCP_RELAYS)
    private val tcpInitialSeq = SecureRandom()
    private val udpSessions = ConcurrentHashMap<UdpKey, UdpNatSession>()
    private var readerThread: Thread? = null
    private var wakePipeRead: FileDescriptor? = null
    private var wakePipeWrite: FileDescriptor? = null

    fun start() {
        if (running) return
        running = true

        val pipeFds = try {
            Os.pipe()
        } catch (e: Exception) {
            Log.w(TAG, "Os.pipe() unavailable: ${e.message}")
            null
        }
        wakePipeRead = pipeFds?.getOrNull(0)
        wakePipeWrite = pipeFds?.getOrNull(1)

        // Periodic TCP RTO retransmission & zombie session reaper (250ms tick)
        maintenanceScope.launch {
            var tickCount = 0
            while (running) {
                delay(250)
                if (!running) break
                val now = tcpNow()
                for (session in tcpSessions.values) {
                    session.tick(now)
                }
                tickCount++
                if (tickCount >= 60) {
                    tickCount = 0
                    synchronized(tcpTimeWait) {
                        tcpTimeWait.values.removeAll { it.expiresAt <= now }
                    }
                    val cutoff = System.currentTimeMillis() - 45_000L
                    val iterator = udpSessions.entries.iterator()
                    while (iterator.hasNext()) {
                        val entry = iterator.next()
                        if (entry.value.lastActiveMs < cutoff) {
                            entry.value.close()
                            iterator.remove()
                        }
                    }
                }
            }
        }

        readerThread = Thread({
            val buf = ByteArray(MAX_PACKET_SIZE)
            val wakeReadFd = wakePipeRead
            val pollFds = if (wakeReadFd != null) {
                arrayOf(
                    StructPollfd().apply {
                        fd = tunFd
                        events = OsConstants.POLLIN.toShort()
                    },
                    StructPollfd().apply {
                        fd = wakeReadFd
                        events = OsConstants.POLLIN.toShort()
                    }
                )
            } else {
                null
            }
            val fallbackIn = if (pollFds == null) FileInputStream(tunFd) else null
            Log.i(TAG, "In-process TUN packet engine started (poll=${pollFds != null}, WSOPT enabled)")
            try {
                while (running) {
                    if (pollFds != null) {
                        pollFds[0].revents = 0
                        pollFds[1].revents = 0
                        val ready = try {
                            Os.poll(pollFds, -1)
                        } catch (e: ErrnoException) {
                            if (e.errno == OsConstants.EINTR) continue
                            if (running) Log.d(TAG, "TUN poll stopped: ${e.message}")
                            break
                        } catch (_: Exception) {
                            break
                        }
                        if (!running || ready < 0) break

                        val wakeRevents = pollFds[1].revents.toInt()
                        if ((wakeRevents and (OsConstants.POLLIN or OsConstants.POLLHUP or OsConstants.POLLERR or OsConstants.POLLNVAL)) != 0) {
                            break
                        }
                        val tunRevents = pollFds[0].revents.toInt()
                        if ((tunRevents and (OsConstants.POLLERR or OsConstants.POLLHUP or OsConstants.POLLNVAL)) != 0) {
                            if (running) Log.d(TAG, "TUN descriptor closed")
                            break
                        }
                        if ((tunRevents and OsConstants.POLLIN) == 0) {
                            continue
                        }

                        val len = try {
                            Os.read(tunFd, buf, 0, buf.size)
                        } catch (e: ErrnoException) {
                            if (e.errno == OsConstants.EAGAIN || e.errno == OsConstants.EINTR) {
                                continue
                            }
                            if (running) Log.d(TAG, "TUN read ended: ${e.message}")
                            break
                        } catch (_: Exception) {
                            if (running) Log.d(TAG, "TUN read stream ended")
                            break
                        }
                        if (len < 0) break
                        if (len >= 20) {
                            dispatchPacket(buf, len)
                        }
                    } else {
                        val len = try {
                            fallbackIn?.read(buf) ?: -1
                        } catch (_: Exception) {
                            if (running) Log.d(TAG, "TUN read stream ended")
                            break
                        }
                        if (len < 0) break
                        if (len == 0) {
                            try {
                                Thread.sleep(2)
                            } catch (_: InterruptedException) {
                                break
                            }
                            continue
                        }
                        if (len >= 20) {
                            dispatchPacket(buf, len)
                        }
                    }
                }
            } finally {
                try { fallbackIn?.close() } catch (_: Exception) {}
            }
            Log.i(TAG, "TUN reader thread stopped")
        }, "LenuLane-TunReader").apply { start() }
    }

    fun stop() {
        running = false
        wakePipeWrite?.let { wfd ->
            try {
                Os.write(wfd, byteArrayOf(1), 0, 1)
            } catch (_: Exception) {}
        }
        val thread = readerThread
        readerThread = null
        thread?.interrupt()
        try {
            thread?.join(200)
        } catch (_: InterruptedException) {}

        tcpSessions.values.forEach { it.close() }
        synchronized(tcpTimeWait) { tcpTimeWait.clear() }

        udpSessions.values.forEach { it.close() }
        udpSessions.clear()

        maintenanceScope.cancel()
        dnsScope.cancel()
        tcpScope.cancel()
        udpScope.cancel()
        closeFdQuietly(wakePipeWrite); wakePipeWrite = null
        closeFdQuietly(wakePipeRead); wakePipeRead = null
    }

    private fun closeFdQuietly(fd: FileDescriptor?) {
        if (fd != null) {
            try {
                Os.close(fd)
            } catch (_: Exception) {}
        }
    }

    private fun writeTunPacket(packet: ByteArray) {
        if (!running) return
        synchronized(tunWriteLock) {
            if (!running || !tunFd.valid()) return
            try {
                Os.write(tunFd, packet, 0, packet.size)
            } catch (_: Exception) {
            }
        }
    }

    private fun dispatchPacket(pkt: ByteArray, readLen: Int) {
        val version = (pkt[0].toInt() ushr 4) and 0xF
        if (version != 4) return

        val ihl = (pkt[0].toInt() and 0x0F) * 4
        if (ihl < 20 || readLen < ihl) return

        val ipTotalLen = PacketChecksum.readUInt16(pkt, 2)
        val totalLen = ipTotalLen.coerceAtMost(readLen)
        val protocol = pkt[9].toInt() and 0xFF
        val srcIp = PacketChecksum.readInt32(pkt, 12)
        val dstIp = PacketChecksum.readInt32(pkt, 16)

        when (protocol) {
            PacketChecksum.PROTO_ICMP -> {
                PacketChecksum.buildIcmpEchoReply(pkt, totalLen)?.let { writeTunPacket(it) }
            }

            PacketChecksum.PROTO_UDP -> {
                if (totalLen < ihl + 8) return
                val srcPort = PacketChecksum.readUInt16(pkt, ihl)
                val dstPort = PacketChecksum.readUInt16(pkt, ihl + 2)
                val payloadOffset = ihl + 8
                val payloadLen = totalLen - payloadOffset

                if (dstPort == 53 && payloadLen > 0) {
                    val queryCopy = pkt.copyOfRange(payloadOffset, totalLen)
                    dnsScope.launch {
                        val resp = smartDnsEngine.handleDnsQuery(queryCopy, queryCopy.size)
                        if (resp != null) {
                            val ipPkt = PacketChecksum.buildIpv4UdpPacket(
                                srcIp = dstIp,
                                srcPort = 53,
                                dstIp = srcIp,
                                dstPort = srcPort,
                                payload = resp
                            )
                            writeTunPacket(ipPkt)
                        }
                    }
                    return
                }

                // Force immediate QUIC/HTTP3 fallback to TCP 443 for Fake-IP targets
                if (dstPort == 443 && FakeIpPool.isFakeIp(dstIp)) {
                    PacketChecksum.buildIcmpPortUnreachable(pkt, totalLen)?.let { writeTunPacket(it) }
                    return
                }

                if (payloadLen > 0) {
                    val key = UdpKey(srcIp, srcPort, dstIp, dstPort)
                    val dataCopy = pkt.copyOfRange(payloadOffset, totalLen)
                    if (!udpSessions.containsKey(key) && udpSessions.size >= MAX_UDP_SESSIONS) {
                        val oldest = udpSessions.entries.minByOrNull { it.value.lastActiveMs }
                        if (oldest != null && udpSessions.remove(oldest.key, oldest.value)) {
                            oldest.value.close()
                        }
                    }
                    val session = udpSessions.computeIfAbsent(key) {
                        UdpNatSession(it).also { created -> created.start() }
                    }
                    session.send(dataCopy)
                }
            }

            PacketChecksum.PROTO_TCP -> {
                if (totalLen < ihl + 20 || totalLen != ipTotalLen) return
                // This TCP path accepts complete IPv4 datagrams, not individual IP fragments.
                if (PacketChecksum.readUInt16(pkt, 6) and 0x3fff != 0) return
                val srcPort = PacketChecksum.readUInt16(pkt, ihl)
                val dstPort = PacketChecksum.readUInt16(pkt, ihl + 2)
                val seqNum = PacketChecksum.readUInt32(pkt, ihl + 4)
                val ackNum = PacketChecksum.readUInt32(pkt, ihl + 8)
                val dataOffset = ((pkt[ihl + 12].toInt() ushr 4) and 0xF) * 4
                if (dataOffset < 20 || ihl + dataOffset > totalLen) return
                val flags = pkt[ihl + 13].toInt() and 0xFF
                val window = PacketChecksum.readUInt16(pkt, ihl + 14)
                val payloadOffset = ihl + dataOffset
                val payloadLen = totalLen - payloadOffset

                val key = TunTcpKey(srcIp, srcPort, dstIp, dstPort)
                val session = tcpSessions[key]
                if (session != null) {
                    session.receive(pkt, payloadOffset, payloadLen, seqNum, ackNum, flags, window)
                    return
                }

                val now = tcpNow()
                val hasReset = flags and PacketChecksum.TCP_RST != 0
                val isSyn = flags and PacketChecksum.TCP_SYN != 0 &&
                    flags and (PacketChecksum.TCP_ACK or PacketChecksum.TCP_FIN or PacketChecksum.TCP_RST) == 0

                synchronized(tcpTimeWait) {
                    val waiting = tcpTimeWait[key]
                    if (waiting != null) {
                        if (waiting.expiresAt <= now) {
                            tcpTimeWait.remove(key)
                        } else {
                            when (val outcome = waiting.onSegment(seqNum, flags, payloadLen, now)) {
                                is TimeWaitOutcome.Reply -> {
                                    writeTunPacket(outcome.packet)
                                    return
                                }
                                TimeWaitOutcome.Ignore -> return
                                TimeWaitOutcome.Reopen -> tcpTimeWait.remove(key)
                            }
                        }
                    }
                }

                if (isSyn) {
                    if (!running || !tcpHalfOpen.tryAcquire()) return
                    val shift = PacketChecksum.parseTcpWindowScale(pkt, ihl, dataOffset)
                    val mss = PacketChecksum.parseTcpMss(pkt, ihl, dataOffset).coerceAtMost(TunTcpSession.MSS)
                    startTcpSession(key, seqNum, window, shift, mss)
                } else if (!hasReset) {
                    writeTunPacket(key.reset(seqNum, ackNum, flags, payloadLen))
                }
            }
        }
    }

    // Session callbacks are serialized by the session lock. Only the reader admits new SYNs.
    private fun startTcpSession(key: TunTcpKey, seq: Long, window: Int, shift: Int?, mss: Int) {
        var halfOpen = true
        var relayJob: Job? = null
        var relayOwners: AtomicInteger? = null
        fakeIpPool.acquire(key.dstIp)
        val session = TunTcpSession(
            key, seq, tcpInitialSeq.nextInt().toLong() and 0xffffffffL, window, shift, mss,
            clock = ::tcpNow,
            emit = ::writeTunPacket,
            onEstablished = { established ->
                halfOpen = false
                tcpHalfOpen.release()
                if (running && tcpRelays.tryAcquire()) {
                    // Keep the slot until TCP has closed and socket I/O has unwound.
                    val owners = AtomicInteger(2)
                    relayOwners = owners
                    val job = tcpScope.launch(start = CoroutineStart.LAZY) {
                        val ok = ProxyConnectionDispatcher.relayTunConnection(
                            client = established,
                            initialHost = fakeIpPool.lookupDomain(key.dstIp),
                            fallbackIp = DnsPacketCodec.ipIntToString(key.dstIp),
                            targetPort = key.dstPort,
                            vpnProtect = protectTcp,
                            socketReads = tcpSocketReads,
                            socketWrites = tcpSocketWrites
                        )
                        if (ok) established.relayFinished() else established.abort()
                    }
                    relayJob = job
                    job.invokeOnCompletion { failure ->
                        releaseTcpRelay(key, owners)
                        if (failure != null) established.abort()
                    }
                    job.start()
                } else {
                    false
                }
            },
            onClosed = { closed, timeWait ->
                if (halfOpen) tcpHalfOpen.release()
                val owners = relayOwners
                if (owners == null) fakeIpPool.release(key.dstIp) else releaseTcpRelay(key, owners)
                if (timeWait == null) {
                    relayJob?.cancel()
                } else {
                    synchronized(tcpTimeWait) {
                        if (running) {
                            if (tcpTimeWait.size >= MAX_TCP_TIME_WAIT) {
                                val oldest = tcpTimeWait.keys.iterator()
                                oldest.next()
                                oldest.remove()
                            }
                            tcpTimeWait[key] = timeWait
                        }
                    }
                }
                tcpSessions.remove(key, closed)
            }
        )
        tcpSessions[key] = session
        if (running) session.start() else session.close()
    }

    private fun releaseTcpRelay(key: TunTcpKey, owners: AtomicInteger) {
        if (owners.decrementAndGet() == 0) {
            fakeIpPool.release(key.dstIp)
            tcpRelays.release()
        }
    }

    private inner class UdpNatSession(private val key: UdpKey) {
        @Volatile
        var lastActiveMs: Long = System.currentTimeMillis()
        @Volatile
        private var socket: DatagramSocket? = null
        private val sendChannel = Channel<ByteArray>(capacity = 64)
        private var sendJob: Job? = null
        private var receiveJob: Job? = null

        @Volatile
        private var resolvedTarget: InetAddress? = null

        fun start() {
            // Initialize socket and drain outbound datagrams sequentially off the TUN reader thread.
            sendJob = udpScope.launch(udpSends) {
                val sock = try {
                    DatagramSocket().also {
                        protectUdp(it)
                        it.soTimeout = 10_000
                    }
                } catch (_: Exception) {
                    udpSessions.remove(key, this@UdpNatSession)
                    return@launch
                }
                socket = sock

                receiveJob = udpScope.launch(udpReceives) {
                    val buf = ByteArray(4096)
                    val pkt = DatagramPacket(buf, buf.size)
                    while (running && !sock.isClosed) {
                        try {
                            sock.receive(pkt)
                            lastActiveMs = System.currentTimeMillis()
                            val ipPkt = PacketChecksum.buildIpv4UdpPacket(
                                srcIp = key.dstIp,
                                srcPort = key.dstPort,
                                dstIp = key.srcIp,
                                dstPort = key.srcPort,
                                payload = buf,
                                payloadOffset = 0,
                                payloadLen = pkt.length
                            )
                            writeTunPacket(ipPkt)
                        } catch (_: SocketTimeoutException) {
                            continue
                        } catch (_: Exception) {
                            break
                        }
                    }
                }

                try {
                    for (data in sendChannel) {
                        if (!running || sock.isClosed) break
                        try {
                            val addr = resolvedTarget ?: resolveDestination().also { resolvedTarget = it }
                            if (addr != null && !sock.isClosed) {
                                sock.send(DatagramPacket(data, data.size, addr, key.dstPort))
                            }
                        } catch (_: Exception) {
                        }
                    }
                } finally {
                    receiveJob?.cancel()
                    try { sock.close() } catch (_: Exception) {}
                }
            }
        }

        fun send(data: ByteArray) {
            lastActiveMs = System.currentTimeMillis()
            sendChannel.trySend(data)
        }

        private fun resolveDestination(): InetAddress? {
            if (FakeIpPool.isFakeIp(key.dstIp)) {
                val domain = fakeIpPool.lookupDomain(key.dstIp) ?: return null
                val realIp = DoHResolver.resolve(domain) ?: return null
                return InetAddress.getByName(realIp)
            }
            return InetAddress.getByName(DnsPacketCodec.ipIntToString(key.dstIp))
        }

        fun close() {
            sendChannel.close()
            sendJob?.cancel()
            receiveJob?.cancel()
            try { socket?.close() } catch (_: Exception) {}
        }
    }
}
