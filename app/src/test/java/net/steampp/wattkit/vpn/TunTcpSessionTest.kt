package net.steampp.wattkit.vpn

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import net.steampp.wattkit.vpn.PacketChecksum.TCP_ACK
import net.steampp.wattkit.vpn.PacketChecksum.TCP_FIN
import net.steampp.wattkit.vpn.PacketChecksum.TCP_RST
import net.steampp.wattkit.vpn.PacketChecksum.TCP_SYN
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TunTcpSessionTest {
    private class Peer(
        val clientIsn: Long = 100,
        val serverIsn: Long = 2_000,
        shift: Int? = null,
        synWindow: Int = 65_535,
        mss: Int = TunTcpSession.MSS
    ) {
        var now = 0L
        var starts = 0
        var closes = 0
        var timeWait: TunTcpTimeWait? = null
        val key = TunTcpKey(0x0a000002, 51_000, 0x0a000003, 443)
        val packets = mutableListOf<ByteArray>()
        val session = TunTcpSession(
            key, clientIsn, serverIsn, synWindow, shift, mss, { now },
            emit = { packets.add(it) },
            onEstablished = { starts++; true },
            onClosed = { _, waiting -> closes++; timeWait = waiting }
        )

        fun inbound(
            seq: Long = clientIsn + 1,
            ack: Long = serverIsn + 1,
            window: Int = 65_535,
            flags: Int = TCP_ACK,
            data: ByteArray = byteArrayOf()
        ) = session.receive(data, 0, data.size, seq and MASK, ack and MASK, flags, window)

        fun establish(window: Int = 65_535) {
            session.start()
            inbound(window = window)
            assertEquals(1, starts)
            packets.clear()
        }

        fun tick(time: Long) {
            now = time
            session.tick(time)
        }
    }

    @Test fun handshakeRetransmitsAndReclaimsWithoutStartingRelay() {
        val peer = Peer(clientIsn = MASK, shift = 7, synWindow = 0)
        peer.session.start()
        val synAck = peer.packets.single()
        assertEquals(TCP_SYN or TCP_ACK, synAck.flags)
        assertEquals(0, synAck.ack)
        assertEquals(65_535, synAck.window)
        assertEquals(7, PacketChecksum.parseTcpWindowScale(synAck, 20, 28))

        peer.tick(999)
        assertEquals(1, peer.packets.size)
        peer.tick(1_000)
        assertEquals(synAck.seq, peer.packets.last().seq)
        assertEquals(synAck.ack, peer.packets.last().ack)
        assertEquals(2, peer.packets.size)
        peer.tick(2_999)
        assertEquals(2, peer.packets.size)
        peer.tick(3_000)
        assertEquals(3, peer.packets.size)

        // Incomplete handshake must never allocate an upstream relay.
        peer.inbound(flags = TCP_ACK, ack = peer.serverIsn, data = byteArrayOf(1))
        assertEquals(0, peer.session.available())
        assertEquals(0, peer.starts)
        peer.tick(15_000)
        peer.tick(30_000)
        assertEquals(0, peer.starts)
        assertEquals(1, peer.closes)
    }

    @Test fun retransmittedSynKeepsOriginalHandshakeAndEstablishedAckCarriesScaledWindow() = runBlocking {
        val peer = Peer(shift = 3)
        peer.session.start()
        peer.inbound(seq = peer.clientIsn, flags = TCP_SYN, ack = 0, window = 1)
        assertEquals(peer.packets.first().seq, peer.packets.last().seq)
        peer.inbound(window = 1)

        peer.session.write(ByteArray(8), 0, 8)
        val data = peer.packets.last()
        assertEquals(8, data.payload.size)
        assertEquals(4096, data.window)
        assertEquals(peer.serverIsn + 1, data.seq)

        val more = async(start = CoroutineStart.UNDISPATCHED) {
            peer.session.write(byteArrayOf(42), 0, 1)
        }
        assertFalse(more.isCompleted)
        peer.inbound(ack = peer.serverIsn + 9, window = 1)
        more.await()
        assertArrayEquals(byteArrayOf(42), peer.packets.last().payload)
    }

    @Test fun sendRespectsRemainingWindowAndNegotiatedMss() = runBlocking {
        val peer = Peer(mss = 4)
        peer.establish(window = 6)
        val write = async(start = CoroutineStart.UNDISPATCHED) {
            val bytes = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9)
            peer.session.write(bytes, 0, bytes.size)
        }
        assertEquals(listOf(4, 2), peer.packets.map { it.payload.size })
        assertFalse(write.isCompleted)
        peer.inbound(ack = peer.serverIsn + 3, window = 6)
        assertEquals(Unit, withTimeout(1_000) {
            peer.inbound(ack = peer.serverIsn + 5, window = 6)
            write.await()
        })
        assertEquals(listOf(4, 2, 3), peer.packets.map { it.payload.size })
        assertArrayEquals(byteArrayOf(7, 8, 9), peer.packets.last().payload)
    }

    @Test fun reorderedWindowAdvertisementCannotOverrideNewerSequence() = runBlocking {
        val peer = Peer()
        peer.establish(window = 0)
        val write = async(start = CoroutineStart.UNDISPATCHED) {
            peer.session.write(byteArrayOf(1, 2, 3), 0, 3)
        }

        peer.inbound(seq = peer.clientIsn + 2, window = 0)
        peer.inbound(seq = peer.clientIsn + 1, window = 100)
        assertTrue(peer.packets.isEmpty())
        assertFalse(write.isCompleted)
        peer.inbound(seq = peer.clientIsn + 2, window = 3)
        withTimeout(1_000) { write.await() }
        assertEquals(3, peer.packets.single().payload.size)
    }

    @Test fun partialAckAcrossWrapRestartsTimerAndRetransmitsOnlyUnackedBytes() = runBlocking {
        val peer = Peer(serverIsn = MASK - 2)
        peer.establish()
        val data = byteArrayOf(1, 2, 3, 4, 5, 6)
        peer.session.write(data, 0, data.size)
        assertEquals(MASK - 1, peer.packets.single().seq)
        peer.now = 200
        peer.inbound(ack = 1)
        peer.inbound(ack = 1, data = byteArrayOf(7, 8))

        peer.tick(1_199)
        assertEquals(2, peer.packets.size)
        peer.tick(1_200)
        val retry = peer.packets.last()
        assertEquals(1, retry.seq)
        assertEquals(peer.clientIsn + 3, retry.ack)
        assertArrayEquals(byteArrayOf(4, 5, 6), retry.payload)

        peer.tick(3_199)
        assertEquals(3, peer.packets.size)
        peer.tick(3_200)
        assertEquals(4, peer.packets.size)
        peer.inbound(ack = 4, seq = peer.clientIsn + 3)
        peer.tick(10_000)
        assertEquals(4, peer.packets.size)
    }

    @Test fun onlyDuplicateAcksWithUnchangedWindowTriggerFastRetransmit() = runBlocking {
        val peer = Peer()
        peer.establish(window = 20)
        peer.session.write(byteArrayOf(1, 2, 3), 0, 3)
        peer.inbound(window = 21)
        repeat(2) { peer.inbound(window = 21) }
        assertEquals(1, peer.packets.size)
        peer.inbound(window = 21)
        assertEquals(2, peer.packets.size)
        assertArrayEquals(peer.packets.first().payload, peer.packets.last().payload)
    }

    @Test fun overlappingOutOfOrderDataAndFinReassembleAcrossWrap() = runBlocking {
        val peer = Peer(clientIsn = MASK - 2)
        peer.establish()
        peer.inbound(seq = 1, data = byteArrayOf(4, 5))
        peer.inbound(seq = 0, flags = TCP_ACK or TCP_FIN, data = byteArrayOf(3, 99, 99, 6))
        assertEquals(MASK - 1, peer.packets.last().ack)
        assertEquals(0, peer.session.available())

        peer.inbound(seq = MASK - 1, data = byteArrayOf(1, 2, 99, 99))
        assertEquals(5, peer.packets.last().ack)
        val result = ByteArray(6)
        assertEquals(6, peer.session.read(result, 0, result.size))
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6), result)
        assertEquals(-1, peer.session.read(result, 0, 1))
    }

    @Test fun receiveBufferClipsToAdvertisedEdgeAndReopensAfterDraining() = runBlocking {
        val peer = Peer(shift = 0)
        peer.establish()
        val capacity = 512 * 1024
        var delivered = 0
        while (delivered < capacity - 8) {
            val count = minOf(TunTcpSession.MSS, capacity - 8 - delivered)
            peer.inbound(seq = peer.clientIsn + 1 + delivered, data = ByteArray(count) { 1 })
            delivered += count
        }
        peer.inbound(seq = peer.clientIsn + 1 + delivered, data = ByteArray(100) { 2 })
        assertEquals(peer.clientIsn + 1 + capacity, peer.packets.last().ack)
        assertEquals(capacity, peer.session.available())
        assertEquals(0, peer.packets.last().window)

        val read = ByteArray(16 * 1024)
        assertEquals(read.size, peer.session.read(read, 0, read.size))
        assertTrue(read.all { it == 1.toByte() })
        assertEquals(128, peer.packets.last().window)
        assertEquals(peer.clientIsn + 1 + capacity, peer.packets.last().ack)
    }

    @Test fun zeroWindowProbeSendsOneByteAndRecoversOnWindowUpdate() = runBlocking {
        val peer = Peer()
        peer.establish(window = 0)
        val write = async(start = CoroutineStart.UNDISPATCHED) {
            peer.session.write(byteArrayOf(1, 2, 3), 0, 3)
        }
        peer.tick(999)
        assertTrue(peer.packets.isEmpty())
        peer.tick(1_000)
        kotlinx.coroutines.yield()
        assertArrayEquals(byteArrayOf(1), peer.packets.single().payload)
        assertFalse(write.isCompleted)

        peer.tick(3_000)
        assertEquals(peer.packets.first().seq, peer.packets.last().seq)
        assertArrayEquals(byteArrayOf(1), peer.packets.last().payload)
        peer.inbound(window = 3)
        withTimeout(1_000) { write.await() }
        assertEquals(listOf(1, 1, 1, 2), peer.packets.map { it.payload.size })
        assertArrayEquals(byteArrayOf(2, 3), peer.packets.last().payload)
    }

    @Test fun finWaitsForWindowAndSurvivesRelayExitUntilBothHalvesClose() {
        val peer = Peer()
        peer.establish(window = 0)
        peer.session.relayFinished()
        assertTrue(peer.packets.isEmpty())
        peer.inbound(window = 1)
        val fin = peer.packets.single()
        assertEquals(TCP_FIN or TCP_ACK, fin.flags)
        peer.tick(1_000)
        assertEquals(fin.seq, peer.packets.last().seq)
        assertEquals(fin.flags, peer.packets.last().flags)
        assertEquals(0, peer.closes)

        peer.inbound(ack = peer.serverIsn + 2, flags = TCP_ACK or TCP_FIN)
        assertEquals(peer.clientIsn + 2, peer.packets.last().ack)
        assertEquals(1, peer.closes)
        val wait = requireNotNull(peer.timeWait)
        assertEquals(TimeWaitOutcome.Ignore, wait.onSegment(peer.clientIsn + 2, TCP_ACK, 0, 3_000))
        val oldExpiry = wait.expiresAt
        val repeatedFinAck = wait.onSegment(peer.clientIsn + 1, TCP_ACK or TCP_FIN, 0, 4_000)
        assertEquals(peer.clientIsn + 2, (repeatedFinAck as TimeWaitOutcome.Reply).packet.ack)
        assertTrue(wait.expiresAt > oldExpiry)
    }

    @Test fun synReusingTimeWaitTupleReopensInsteadOfStallingForFourMinutes() {
        val peer = Peer()
        peer.establish(window = 0)
        peer.session.relayFinished()
        peer.inbound(window = 1)
        peer.inbound(ack = peer.serverIsn + 2, flags = TCP_ACK or TCP_FIN)
        assertEquals(1, peer.closes)
        val wait = requireNotNull(peer.timeWait)

        // A brand-new connection reusing the ephemeral port must not be answered with a stale ACK.
        assertEquals(TimeWaitOutcome.Reopen, wait.onSegment(peer.clientIsn + 9, TCP_SYN, 0, 1_000))
    }

    @Test fun clientFinDoesNotDiscardQueuedUploadWhenLaterServerFinIsAcknowledged() = runBlocking {
        val peer = Peer()
        peer.establish()
        peer.inbound(flags = TCP_ACK or TCP_FIN, data = byteArrayOf(11, 12))
        peer.session.finishDownstream()
        peer.inbound(seq = peer.clientIsn + 4, ack = peer.serverIsn + 2)
        assertEquals(0, peer.closes)
        val received = ByteArray(2)
        assertEquals(2, peer.session.read(received, 0, received.size))
        assertArrayEquals(byteArrayOf(11, 12), received)
        assertEquals(-1, peer.session.read(received, 0, received.size))
        peer.session.relayFinished()
        assertEquals(1, peer.closes)
        assertNull(peer.timeWait)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun suspendedReadsAndWritesAcross128FlowsResumeOnTwoWorkers() = runBlocking {
        withTimeout(5_000) {
            val peers = List(128) { Peer().apply { establish(window = 0) } }
            val workers = Dispatchers.Default.limitedParallelism(2)
            val reads = peers.map { peer ->
                async(workers, start = CoroutineStart.UNDISPATCHED) {
                    val data = ByteArray(1)
                    assertEquals(1, peer.session.read(data, 0, 1))
                    assertArrayEquals(byteArrayOf(42), data)
                }
            }
            val writes = peers.map { peer ->
                async(workers, start = CoroutineStart.UNDISPATCHED) {
                    peer.session.write(byteArrayOf(99), 0, 1)
                }
            }
            assertTrue(reads.none { it.isCompleted })
            assertTrue(writes.none { it.isCompleted })
            peers.forEach { it.inbound(window = 1, data = byteArrayOf(42)) }
            reads.awaitAll()
            writes.awaitAll()
            peers.forEach {
                assertArrayEquals(byteArrayOf(99), it.packets.last().payload)
                it.session.close()
            }
        }
    }

    @Test fun closedConnectionResetUsesAckOrSegmentLengthAsRequired() {
        val key = Peer().key
        val withAck = key.reset(7, 9, TCP_ACK, 1)
        assertEquals(TCP_RST, withAck.flags)
        assertEquals(9, withAck.seq)
        assertEquals(0, withAck.ack)
        val withoutAck = key.reset(MASK, 0, TCP_FIN, 2)
        assertEquals(TCP_RST or TCP_ACK, withoutAck.flags)
        assertEquals(0, withoutAck.seq)
        assertEquals(2, withoutAck.ack)
    }

    @Test fun tcpMssUsesPeerOptionAndIpv4Default() {
        val key = Peer().key
        val syn = key.reply(1, 0, TCP_SYN, options = byteArrayOf(2, 4, 2, 0))
        assertEquals(512, PacketChecksum.parseTcpMss(syn, 20, 24))
        assertEquals(536, PacketChecksum.parseTcpMss(key.reply(1, 0, TCP_SYN), 20, 20))
    }

    companion object {
        private const val MASK = 0xffff_ffffL
        private val ByteArray.seq: Long get() = PacketChecksum.readUInt32(this, 24)
        private val ByteArray.ack: Long get() = PacketChecksum.readUInt32(this, 28)
        private val ByteArray.flags: Int get() = this[33].toInt() and 0xff
        private val ByteArray.window: Int get() = PacketChecksum.readUInt16(this, 34)
        private val ByteArray.payload: ByteArray
            get() = copyOfRange(20 + ((this[32].toInt() ushr 4) and 0xf) * 4, size)
    }
}
