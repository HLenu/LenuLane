package net.steampp.wattkit.vpn

import kotlinx.coroutines.channels.Channel
import java.io.IOException
import java.util.TreeMap

internal data class TunTcpKey(val srcIp: Int, val srcPort: Int, val dstIp: Int, val dstPort: Int) {
    fun reply(
        seq: Long,
        ack: Long,
        flags: Int,
        window: Int = 0,
        options: ByteArray? = null,
        payload: ByteArray? = null,
        offset: Int = 0,
        length: Int = payload?.size ?: 0
    ): ByteArray = PacketChecksum.buildIpv4TcpPacket(
        srcIp = dstIp, srcPort = dstPort, dstIp = srcIp, dstPort = srcPort,
        seqNum = seq, ackNum = ack, tcpFlags = flags, windowSize = window,
        options = options, payload = payload, payloadOffset = offset, payloadLen = length
    )

    fun reset(seq: Long, ack: Long, flags: Int, payloadLength: Int): ByteArray {
        if (flags and PacketChecksum.TCP_ACK != 0) return reply(ack, 0, PacketChecksum.TCP_RST)
        val end = seq + payloadLength + sequenceSpace(flags)
        return reply(0, end, PacketChecksum.TCP_RST or PacketChecksum.TCP_ACK)
    }
}

private fun sequenceSpace(flags: Int): Int =
    Integer.bitCount(flags and (PacketChecksum.TCP_SYN or PacketChecksum.TCP_FIN))

// The live receive and send windows are much smaller than half the 32-bit sequence space.
private fun unwrap(wireSeq: Long, reference: Long): Long =
    reference + (wireSeq.toInt() - reference.toInt())

/** What a TIME_WAIT entry does with an arriving segment. */
internal sealed interface TimeWaitOutcome {
    /** Answer the peer (a retransmitted FIN, for example) and keep the entry. */
    data class Reply(val packet: ByteArray) : TimeWaitOutcome
    /** A pure duplicate inside the window: drop it without a response. */
    data object Ignore : TimeWaitOutcome
    /** The peer reused the 4-tuple for a new connection; evict the entry and admit the SYN. */
    data object Reopen : TimeWaitOutcome
}

internal class TunTcpTimeWait(
    private val key: TunTcpKey,
    private val sendNext: Long,
    private val receiveNext: Long,
    now: Long
) {
    var expiresAt = now + TIME_WAIT_MS
        private set

    fun onSegment(seq: Long, flags: Int, length: Int, now: Long): TimeWaitOutcome {
        if (flags and PacketChecksum.TCP_RST != 0) return TimeWaitOutcome.Ignore
        // A fresh SYN cannot belong to the closed connection, so holding the 4-tuple for another
        // 240 s would block the client's next connect on a reused ephemeral port.
        if (flags and PacketChecksum.TCP_SYN != 0 &&
            flags and (PacketChecksum.TCP_ACK or PacketChecksum.TCP_FIN or PacketChecksum.TCP_RST) == 0
        ) {
            return TimeWaitOutcome.Reopen
        }
        val start = unwrap(seq, receiveNext)
        if (length == 0 && sequenceSpace(flags) == 0 && start == receiveNext) return TimeWaitOutcome.Ignore
        if (flags and PacketChecksum.TCP_FIN != 0 &&
            start + length + sequenceSpace(flags) == receiveNext
        ) {
            expiresAt = now + TIME_WAIT_MS
        }
        return TimeWaitOutcome.Reply(key.reply(sendNext, receiveNext, PacketChecksum.TCP_ACK))
    }

    companion object {
        private const val TIME_WAIT_MS = 240_000L
    }
}

/** TCP state for one TUN flow. The caller uses a non-blocking packet sink. */
internal class TunTcpSession(
    private val key: TunTcpKey,
    private val initialClientSeq: Long,
    private val initialServerSeq: Long,
    initialRawWindow: Int,
    private val clientShift: Int?,
    private val sendMss: Int,
    private val clock: () -> Long,
    private val emit: (ByteArray) -> Unit,
    private val onEstablished: (TunTcpSession) -> Boolean,
    private val onClosed: (TunTcpSession, TunTcpTimeWait?) -> Unit
) {
    companion object {
        const val MSS = 1360
        private const val BUFFER_BYTES = 512 * 1024
        private const val SERVER_SHIFT = 7
        private const val MAX_SEND_SEGMENTS = 384
        private const val MAX_REORDERED_SEGMENTS = 128
        private const val INITIAL_RTO_MS = 1_000L
        private const val MAX_RTO_MS = 60_000L
        private const val MAX_RETRANSMITS = 5
        private const val HALF_OPEN_TIMEOUT_MS = 15_000L
        private const val CLOSING_IDLE_MS = 15_000L
        private const val IDLE_TIMEOUT_MS = 120_000L
        private const val IO_CHUNK_BYTES = 16 * 1024
    }

    private enum class State { SYN_RECEIVED, ESTABLISHED, CLOSE_WAIT, FIN_WAIT, CLOSING, CLOSED }

    private class SentSegment(
        var start: Long,
        val data: ByteArray,
        val flags: Int,
        val sentAt: Long,
        var retransmitted: Boolean = false,
        var offset: Int = 0
    ) {
        val end: Long get() = start + data.size - offset + sequenceSpace(flags)
    }

    private val lock = Any()
    private val createdAt = clock()
    private var lastActivity = createdAt
    private var state = State.SYN_RECEIVED
    private var receiveNext = initialClientSeq + 1
    private var receiveRightEdge = receiveNext + 65535
    private var advertisedRightEdge = receiveRightEdge
    private var sendNext = initialServerSeq + 1
    private var sendUna = initialServerSeq
    private var sendWindow = initialRawWindow
    private var windowSeq = initialClientSeq
    private var windowAck = initialServerSeq
    private var duplicateAcks = 0
    private var retransmitDeadline = createdAt + INITIAL_RTO_MS
    private var srtt = 0L
    private var rttvar = 0L
    private var rto = INITIAL_RTO_MS
    private var retransmits = 0
    private var persistDeadline = 0L
    private var persistInterval = 0L
    private var persistProbeSent = false
    private var waitingToSend = false
    private var finRequested = false
    private var relayComplete = false
    private var clientClosedFirst = false
    private var pendingFin: Long? = null
    private var readBuffer = ByteArray(0)
    private var readOffset = 0
    private var readSize = 0
    private val reordered = TreeMap<Long, ByteArray>()
    private val unacked = ArrayDeque<SentSegment>()
    private val readable = Channel<Unit>(Channel.CONFLATED)
    private val writable = Channel<Unit>(Channel.CONFLATED)

    fun start() = synchronized(lock) {
        if (state == State.SYN_RECEIVED) sendSynAck()
    }

    private fun sendSynAck() {
        val options = if (clientShift == null) {
            PacketChecksum.SYN_ACK_MSS_ONLY_OPTION
        } else {
            PacketChecksum.SYN_ACK_MSS_WS_OPTION
        }
        emit(key.reply(initialServerSeq, initialClientSeq + 1,
            PacketChecksum.TCP_SYN or PacketChecksum.TCP_ACK, 65535, options))
    }

    fun receive(
        packet: ByteArray, offset: Int, length: Int,
        wireSeq: Long, wireAck: Long, flags: Int, rawWindow: Int
    ) = synchronized(lock) {
        if (state == State.CLOSED) return
        val now = clock()
        val seq = unwrap(wireSeq, receiveNext)
        val ack = unwrap(wireAck, sendUna)
        val hasAck = flags and PacketChecksum.TCP_ACK != 0
        val hasSyn = flags and PacketChecksum.TCP_SYN != 0
        val hasFin = flags and PacketChecksum.TCP_FIN != 0
        val hasReset = flags and PacketChecksum.TCP_RST != 0
        val segmentLength = length + sequenceSpace(flags)

        if (state == State.SYN_RECEIVED && hasSyn && !hasAck && !hasReset && !hasFin &&
            seq == initialClientSeq
        ) {
            sendSynAck()
            retransmitDeadline = now + rto
            return
        }
        if (!acceptable(seq, segmentLength)) {
            if (!hasReset) sendAck()
            return
        }
        if (hasReset) {
            if (seq == receiveNext) closeLocked() else if (state != State.SYN_RECEIVED) sendAck()
            return
        }
        if (hasSyn) {
            sendAck()
            return
        }
        if (!hasAck) return
        if (state == State.SYN_RECEIVED) {
            if (ack != sendNext) {
                emit(key.reset(seq, ack, flags, length))
                return
            }
            sendUna = ack
            rto = if (rto == INITIAL_RTO_MS) INITIAL_RTO_MS else 3_000L
            state = State.ESTABLISHED
            if (!onEstablished(this)) {
                if (state != State.CLOSED) abortLocked()
                return
            }
            if (state == State.CLOSED) return
        } else if (ack > sendNext) {
            sendAck()
            return
        }

        val scaledWindow = rawWindow shl (clientShift ?: 0)
        val oldWindow = sendWindow
        var recoverFromPersist = false
        if (ack >= sendUna && (seq > windowSeq || (seq == windowSeq && ack >= windowAck))) {
            sendWindow = scaledWindow
            if (oldWindow == 0 && sendWindow > 0) {
                recoverFromPersist = persistProbeSent
                retransmitDeadline = now + rto
                persistDeadline = 0
                persistProbeSent = false
            }
            windowSeq = seq
            windowAck = ack
            if (oldWindow != sendWindow) writable.trySend(Unit)
        }
        lastActivity = now

        if (ack > sendUna) {
            acknowledge(ack, now)
        } else if (segmentLength == 0 && ack == sendUna && scaledWindow == oldWindow &&
            oldWindow == sendWindow &&
            sendWindow > 0 && unacked.isNotEmpty()
        ) {
            duplicateAcks++
            if (duplicateAcks == 3) retransmit(unacked.first(), now)
        } else {
            duplicateAcks = 0
        }

        if (recoverFromPersist && unacked.isNotEmpty()) retransmit(unacked.first(), now)

        if (segmentLength > 0) {
            if (state != State.CLOSE_WAIT && state != State.CLOSING) {
                val finSeq = seq + length
                if (hasFin && finSeq in receiveNext until receiveRightEdge &&
                    finSeq < (pendingFin ?: Long.MAX_VALUE)
                ) {
                    pendingFin = finSeq
                }
                bufferReceive(packet, offset, length, seq)
                if (pendingFin == receiveNext) receiveFin()
            }
            sendAck()
        }
        sendPendingFin(now)
        maybeFinish(now)
    }

    private fun acceptable(seq: Long, length: Int): Boolean {
        if (receiveNext == receiveRightEdge) return length == 0 && seq == receiveNext
        if (length == 0) return seq in receiveNext until receiveRightEdge
        return seq < receiveRightEdge && seq + length > receiveNext
    }

    private fun bufferReceive(packet: ByteArray, offset: Int, length: Int, seq: Long) {
        var start = maxOf(seq, receiveNext)
        val end = minOf(seq + length, receiveRightEdge, pendingFin ?: Long.MAX_VALUE)
        if (start >= end) return
        if (start == receiveNext && reordered.isEmpty()) {
            append(packet, offset + (start - seq).toInt(), (end - start).toInt())
            return
        }

        // Store only the unseen bytes of overlapping segments, keeping the original bytes.
        val previous = reordered.floorEntry(start)
        if (previous != null) start = maxOf(start, previous.key + previous.value.size)
        while (start < end) {
            val following = reordered.ceilingEntry(start)
            val gapEnd = minOf(end, following?.key ?: end)
            if (start < gapEnd) {
                val packetStart = offset + (start - seq).toInt()
                val count = (gapEnd - start).toInt()
                if (start == receiveNext) {
                    append(packet, packetStart, count)
                    drainReordered()
                } else if (reordered.size < MAX_REORDERED_SEGMENTS) {
                    reordered[start] = packet.copyOfRange(packetStart, packetStart + count)
                } else {
                    break
                }
            }
            start = if (following == null) end else maxOf(receiveNext, following.key + following.value.size)
        }
    }

    private fun drainReordered() {
        while (reordered.isNotEmpty() && reordered.firstKey() == receiveNext) {
            val chunk = reordered.pollFirstEntry()!!.value
            val count = minOf(chunk.size.toLong(), (pendingFin ?: Long.MAX_VALUE) - receiveNext).toInt()
            if (count == 0) break
            append(chunk, 0, count)
        }
    }

    private fun append(packet: ByteArray, offset: Int, length: Int) {
        if (readSize + length > readBuffer.size) {
            val capacity = maxOf(IO_CHUNK_BYTES, readBuffer.size * 2, readSize + length).coerceAtMost(BUFFER_BYTES)
            val grown = ByteArray(capacity)
            copyReadBytes(grown, 0, readSize)
            readBuffer = grown
            readOffset = 0
        }
        val pos = (readOffset + readSize) % readBuffer.size
        val first = minOf(length, readBuffer.size - pos)
        packet.copyInto(readBuffer, pos, offset, offset + first)
        packet.copyInto(readBuffer, 0, offset + first, offset + length)
        readSize += length
        receiveNext += length
        readable.trySend(Unit)
    }

    private fun copyReadBytes(destination: ByteArray, offset: Int, length: Int) {
        val first = minOf(length, readBuffer.size - readOffset)
        readBuffer.copyInto(destination, offset, readOffset, readOffset + first)
        readBuffer.copyInto(destination, offset + first, 0, length - first)
    }

    private fun receiveFin() {
        receiveNext++
        receiveRightEdge = receiveNext
        pendingFin = null
        reordered.clear()
        clientClosedFirst = state == State.ESTABLISHED
        state = if (clientClosedFirst) State.CLOSE_WAIT else State.CLOSING
        readable.trySend(Unit)
    }

    fun available(): Int = synchronized(lock) { readSize }

    suspend fun read(destination: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (true) {
            synchronized(lock) {
                if (readSize > 0) {
                    val count = minOf(readSize, length)
                    copyReadBytes(destination, offset, count)
                    readOffset = (readOffset + count) % readBuffer.size
                    readSize -= count
                    if (readSize == 0 && readBuffer.size > IO_CHUNK_BYTES) {
                        readBuffer = ByteArray(0)
                        readOffset = 0
                    }
                    val growth = receiveNext + receiveCapacity() - advertisedRightEdge
                    val wasClosed = advertisedRightEdge <= receiveNext
                    if ((state == State.ESTABLISHED || state == State.FIN_WAIT) &&
                        (growth >= IO_CHUNK_BYTES || (wasClosed && growth >= MSS))
                    ) {
                        sendAck()
                    }
                    return count
                }
                if (state == State.CLOSED || state == State.CLOSE_WAIT || state == State.CLOSING) return -1
            }
            if (readable.receiveCatching().isClosed) return -1
        }
    }

    private fun receiveCapacity(): Int =
        if (clientShift == null) minOf(BUFFER_BYTES - readSize, 65535) else BUFFER_BYTES - readSize

    private fun advertisedWindow(): Int {
        val shift = if (clientShift == null) 0 else SERVER_SHIFT
        val window = if (state == State.SYN_RECEIVED) {
            // Only segments carrying SYN use the unscaled field.
            65535 ushr shift
        } else if (state == State.CLOSE_WAIT || state == State.CLOSING) {
            0
        } else {
            receiveCapacity() ushr shift
        }
        advertisedRightEdge = receiveNext + (window shl shift)
        // RFC 7323 §2.4: honor the previous edge if scaling rounded down.
        receiveRightEdge = maxOf(receiveRightEdge, advertisedRightEdge)
        return window
    }

    private fun sendAck() = emit(key.reply(sendNext, receiveNext, PacketChecksum.TCP_ACK, advertisedWindow()))

    suspend fun write(source: ByteArray, offset: Int, length: Int) {
        var position = offset
        val end = offset + length
        while (position < end) {
            val count = synchronized(lock) {
                if (state == State.CLOSED || finRequested) throw IOException("TUN TCP stream closed")
                val now = clock()
                val usable = sendAllowance()
                val size = when {
                    usable > 0 -> minOf(usable, sendMss, end - position)
                    sendWindow == 0 && unacked.isEmpty() && persistDeadline != 0L &&
                        now >= persistDeadline -> 1
                    else -> 0
                }
                waitingToSend = size == 0
                if (size > 0) {
                    sendNew(source.copyOfRange(position, position + size), PacketChecksum.TCP_PSH, now)
                    if (sendWindow == 0) {
                        unacked.last().retransmitted = true
                        persistProbeSent = true
                        advancePersist(now)
                    }
                } else if (sendWindow == 0 && persistDeadline == 0L) {
                    startPersist(now)
                }
                size
            }
            if (count > 0) position += count
            else if (writable.receiveCatching().isClosed) throw IOException("TUN TCP stream closed")
        }
    }

    private fun sendAllowance(): Int {
        if (unacked.size >= MAX_SEND_SEGMENTS) return 0
        return (minOf(sendWindow, BUFFER_BYTES) - (sendNext - sendUna).toInt()).coerceAtLeast(0)
    }

    fun finishDownstream() = synchronized(lock) {
        if (state == State.CLOSED || finRequested) return
        finRequested = true
        sendPendingFin(clock())
    }

    fun relayFinished() = synchronized(lock) {
        if (state == State.CLOSED) return
        relayComplete = true
        finishDownstream()
        maybeFinish(clock())
    }

    private fun hasPendingFin(): Boolean =
        finRequested && (state == State.ESTABLISHED || state == State.CLOSE_WAIT)

    private fun sendPendingFin(now: Long) {
        if (!hasPendingFin()) return
        if (sendAllowance() > 0) {
            state = if (state == State.CLOSE_WAIT) State.CLOSING else State.FIN_WAIT
            sendNew(ByteArray(0), PacketChecksum.TCP_FIN, now)
        } else if (sendWindow == 0 && persistDeadline == 0L) {
            startPersist(now)
        }
    }

    private fun sendNew(data: ByteArray, flags: Int, now: Long) {
        val segment = SentSegment(sendNext, data, flags, now)
        if (unacked.isEmpty()) retransmitDeadline = now + rto
        unacked.addLast(segment)
        sendNext = segment.end
        lastActivity = now
        emitSegment(segment)
    }

    private fun emitSegment(segment: SentSegment, limit: Int = Int.MAX_VALUE) {
        val length = segment.data.size - segment.offset
        emit(key.reply(segment.start, receiveNext, PacketChecksum.TCP_ACK or segment.flags,
            advertisedWindow(), payload = segment.data, offset = segment.offset,
            length = minOf(length, limit)))
    }

    private fun retransmit(segment: SentSegment, now: Long) {
        // The first retransmission may cross a retracted window (RFC 7323 §2.4).
        val limit = if (segment.retransmitted) sendWindow else Int.MAX_VALUE
        segment.retransmitted = true
        emitSegment(segment, limit = limit)
        retransmitDeadline = now + rto
    }

    private fun acknowledge(ack: Long, now: Long) {
        var sample: Long? = null
        var ambiguous = false
        while (unacked.isNotEmpty() && unacked.first().start < ack) {
            val head = unacked.first()
            if (head.retransmitted) ambiguous = true
            else if (sample == null) sample = (now - head.sentAt).coerceAtLeast(1)
            if (ack < head.end) {
                head.offset += (ack - head.start).toInt()
                head.start = ack
                break
            }
            unacked.removeFirst()
        }
        if (!ambiguous && sample != null) updateRto(sample)
        sendUna = ack
        duplicateAcks = 0
        retransmits = 0
        retransmitDeadline = now + rto
        writable.trySend(Unit)
    }

    private fun updateRto(sample: Long) {
        if (srtt == 0L) {
            srtt = sample
            rttvar = sample / 2
        } else {
            rttvar = (3 * rttvar + kotlin.math.abs(srtt - sample)) / 4
            srtt = (7 * srtt + sample) / 8
        }
        rto = (srtt + maxOf(250L, 4 * rttvar)).coerceIn(INITIAL_RTO_MS, MAX_RTO_MS)
    }

    private fun startPersist(now: Long) {
        persistInterval = rto
        persistDeadline = now + persistInterval
    }

    private fun advancePersist(now: Long) {
        persistInterval = (2 * persistInterval).coerceAtMost(MAX_RTO_MS)
        persistDeadline = now + persistInterval
    }

    fun tick(now: Long) = synchronized(lock) {
        if (state == State.CLOSED) return
        if (state == State.SYN_RECEIVED) {
            if (now - createdAt >= HALF_OPEN_TIMEOUT_MS) {
                closeLocked()
            } else if (now >= retransmitDeadline) {
                sendSynAck()
                rto *= 2
                retransmitDeadline = now + rto
            }
            return
        }
        // A peer which continues answering zero-window probes may keep its window closed.
        val closing = state != State.ESTABLISHED && sendWindow != 0
        if (now - lastActivity >= if (closing) CLOSING_IDLE_MS else IDLE_TIMEOUT_MS) {
            abortLocked()
            return
        }
        if (sendWindow == 0 && (unacked.isNotEmpty() || waitingToSend || hasPendingFin())) {
            if (persistDeadline == 0L) startPersist(now)
            if (now < persistDeadline) return
            val head = unacked.firstOrNull()
            if (head != null) {
                head.retransmitted = true
                persistProbeSent = true
                emitSegment(head, limit = 1)
                advancePersist(now)
            } else if (waitingToSend) {
                writable.trySend(Unit)
            } else if (hasPendingFin()) {
                // Only a FIN is pending. Elicit a window update without advancing SND.NXT.
                emit(key.reply(sendNext - 1, receiveNext, PacketChecksum.TCP_ACK, advertisedWindow()))
                advancePersist(now)
            }
            return
        }
        if (unacked.isNotEmpty() && now >= retransmitDeadline) {
            if (retransmits >= MAX_RETRANSMITS) {
                abortLocked()
            } else {
                retransmits++
                rto = (2 * rto).coerceAtMost(MAX_RTO_MS)
                retransmit(unacked.first(), now)
            }
        }
    }

    private fun maybeFinish(now: Long) {
        if (state != State.CLOSING || sendUna != sendNext || !relayComplete) return
        val wait = if (clientClosedFirst) null else TunTcpTimeWait(key, sendNext, receiveNext, now)
        closeLocked(wait)
    }

    fun abort() = synchronized(lock) {
        if (state != State.CLOSED) abortLocked()
    }

    private fun abortLocked() {
        emit(key.reply(sendNext, receiveNext, PacketChecksum.TCP_RST or PacketChecksum.TCP_ACK))
        closeLocked()
    }

    fun close() = synchronized(lock) { closeLocked() }

    private fun closeLocked(timeWait: TunTcpTimeWait? = null) {
        if (state == State.CLOSED) return
        state = State.CLOSED
        reordered.clear()
        unacked.clear()
        readBuffer = ByteArray(0)
        readSize = 0
        readable.close()
        writable.close()
        onClosed(this, timeWait)
    }
}
