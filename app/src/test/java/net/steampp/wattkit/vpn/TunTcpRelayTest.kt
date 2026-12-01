package net.steampp.wattkit.vpn

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import net.steampp.wattkit.proxy.ProxyConnectionDispatcher
import net.steampp.wattkit.vpn.PacketChecksum.TCP_ACK
import net.steampp.wattkit.vpn.PacketChecksum.TCP_FIN
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue

class TunTcpRelayTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun idleUpstreamReadsDoNotStarveUploadsAcross80LoopbackRelays() = runBlocking {
        val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
        val loopbackIp = checkNotNull(loopback.hostAddress)
        val flowCount = 80
        val reads = Dispatchers.IO.limitedParallelism(flowCount)
        val writes = Dispatchers.IO.limitedParallelism(flowCount)
        val initial = "start".toByteArray()
        val upload = "upload".toByteArray()
        val response = "response".toByteArray()
        val accepted = mutableListOf<Socket>()

        ServerSocket(0, flowCount, loopback).use { listener ->
            listener.soTimeout = 5_000
            try {
                withTimeout(15_000) {
                    val flows = List(flowCount) { index ->
                        val packets = ConcurrentLinkedQueue<ByteArray>()
                        val session = TunTcpSession(
                            TunTcpKey(0x0a000002, 51_000 + index, 0x7f000001, listener.localPort),
                            100, 200, 65_535, null, TunTcpSession.MSS,
                            clock = { 0L },
                            emit = { packets.add(it) },
                            onEstablished = { true },
                            onClosed = { _, _ -> }
                        )
                        session.start()
                        session.receive(initial, 0, initial.size, 101, 201, TCP_ACK, 65_535)
                        session to packets
                    }
                    val relays = flows.map { (session, _) ->
                        async {
                            ProxyConnectionDispatcher.relayTunConnection(
                                session, null, loopbackIp, listener.localPort,
                                vpnProtect = { true }, socketReads = reads, socketWrites = writes
                            )
                        }
                    }
                    withContext(Dispatchers.IO) {
                        repeat(flowCount) {
                            val socket = listener.accept()
                            accepted.add(socket)
                            socket.soTimeout = 5_000
                            assertArrayEquals(initial, socket.getInputStream().readNBytes(initial.size))
                        }
                    }
                    flows.forEach { (session, _) ->
                        session.receive(upload, 0, upload.size, 101L + initial.size, 201,
                            TCP_ACK or TCP_FIN, 65_535)
                    }
                    withContext(Dispatchers.IO) {
                        accepted.forEach { socket ->
                            assertArrayEquals(upload, socket.getInputStream().readNBytes(upload.size))
                            assertEquals(-1, socket.getInputStream().read())
                            socket.getOutputStream().write(response)
                            socket.shutdownOutput()
                        }
                    }
                    assertTrue(relays.awaitAll().all { it })
                    flows.forEach { (session, packets) ->
                        val downstream = packets.single { it[33].toInt() and PacketChecksum.TCP_PSH != 0 }
                        assertArrayEquals(response, downstream.copyOfRange(40, downstream.size))
                        assertTrue(packets.any { it[33].toInt() and TCP_FIN != 0 })
                        session.close()
                    }
                }
            } finally {
                accepted.forEach { it.close() }
            }
        }
    }
}
