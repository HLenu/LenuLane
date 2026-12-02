package net.steampp.wattkit.proxy

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import net.steampp.wattkit.vpn.DnsPacketCodec
import net.steampp.wattkit.vpn.FakeIpPool
import net.steampp.wattkit.vpn.TunTcpSession
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Shared TCP relay engine used by both the in-process TUN engine (TunPacketEngine)
 * and the local SOCKS5/HTTP proxy listener (LocalProxyServer).
 */
object ProxyConnectionDispatcher {
    private const val TAG = "ProxyDispatcher"
    internal const val HAPPY_EYEBALLS_STAGGER_MS = 200L

    private data class CandidateAttemptResult(
        val socket: Socket,
        val ip: String,
        val preReadDownBuf: ByteArray?,
        val preReadDownLen: Int,
        val initialWrittenUpstream: Boolean,
        val desyncMode: TlsDesyncMode
    )

    /**
     * Lightweight Happy Eyeballs race: starts [primary] immediately and launches [secondary]
     * after [staggerMs] (or immediately if [primary] fails early). Returns the first successful
     * result, cancels the slower branch, and invokes [onDiscard] on any extra winning result.
     */
    internal suspend fun <T> raceStaggeredPair(
        staggerMs: Long = HAPPY_EYEBALLS_STAGGER_MS,
        primary: suspend CoroutineScope.() -> T,
        secondary: suspend CoroutineScope.() -> T,
        onDiscard: (T) -> Unit = {}
    ): Result<T> = coroutineScope {
        val resultChannel = Channel<Result<T>>(
            capacity = 2,
            onUndeliveredElement = { undelivered ->
                undelivered.getOrNull()?.let(onDiscard)
            }
        )
        val primaryFailed = CompletableDeferred<Unit>()

        val firstJob = launch(Dispatchers.IO) {
            val res = try {
                Result.success(primary())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                primaryFailed.complete(Unit)
                Result.failure(e)
            }
            if (!resultChannel.trySend(res).isSuccess) {
                res.getOrNull()?.let(onDiscard)
            }
        }

        val secondJob = launch(Dispatchers.IO) {
            withTimeoutOrNull(staggerMs) {
                primaryFailed.await()
            }
            val res = try {
                Result.success(secondary())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            if (!resultChannel.trySend(res).isSuccess) {
                res.getOrNull()?.let(onDiscard)
            }
        }

        fun drainExtraWinners() {
            while (true) {
                val extra = resultChannel.tryReceive().getOrNull() ?: break
                extra.getOrNull()?.let(onDiscard)
            }
        }

        var firstFailure: Throwable? = null
        try {
            repeat(2) {
                val res = resultChannel.receive()
                if (res.isSuccess) {
                    // Close before cancelling/draining so late trySend calls trigger onDiscard directly.
                    resultChannel.close()
                    firstJob.cancel()
                    secondJob.cancel()
                    drainExtraWinners()
                    return@coroutineScope res
                } else if (firstFailure == null) {
                    firstFailure = res.exceptionOrNull()
                }
            }
            Result.failure(firstFailure ?: IOException("Both Happy Eyeballs attempts failed"))
        } finally {
            resultChannel.close()
            firstJob.cancel()
            secondJob.cancel()
            drainExtraWinners()
        }
    }

    suspend fun relayConnection(
        clientIn: InputStream,
        clientOut: OutputStream,
        initialHost: String?,
        fallbackIp: String?,
        targetPort: Int,
        vpnProtect: ((Socket) -> Boolean)?,
        onDownstreamEof: (() -> Unit)? = null
    ): Boolean = relay(
        clientRead = clientIn::read,
        clientAvailable = clientIn::available,
        clientWrite = { bytes, offset, length ->
            clientOut.write(bytes, offset, length)
            clientOut.flush()
        },
        initialHost = initialHost,
        fallbackIp = fallbackIp,
        targetPort = targetPort,
        vpnProtect = vpnProtect,
        onDownstreamEof = onDownstreamEof
    )

    internal suspend fun relayTunConnection(
        client: TunTcpSession,
        initialHost: String?,
        fallbackIp: String,
        targetPort: Int,
        vpnProtect: (Socket) -> Boolean,
        socketReads: CoroutineDispatcher,
        socketWrites: CoroutineDispatcher
    ): Boolean = relay(
        clientRead = client::read,
        clientAvailable = client::available,
        clientWrite = client::write,
        initialHost = initialHost,
        fallbackIp = fallbackIp,
        targetPort = targetPort,
        vpnProtect = vpnProtect,
        onDownstreamEof = client::finishDownstream,
        socketReads = socketReads,
        socketWrites = socketWrites
    )

    private suspend fun relay(
        clientRead: suspend (ByteArray, Int, Int) -> Int,
        clientAvailable: () -> Int,
        clientWrite: suspend (ByteArray, Int, Int) -> Unit,
        initialHost: String?,
        fallbackIp: String?,
        targetPort: Int,
        vpnProtect: ((Socket) -> Boolean)?,
        onDownstreamEof: (() -> Unit)?,
        socketReads: CoroutineDispatcher? = null,
        socketWrites: CoroutineDispatcher? = null
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanInitialHost = initialHost?.takeIf { it.isNotBlank() && DnsPacketCodec.ipStringToInt(it) == null }

        // Only sniff/buffer the first packet on TLS port 443 (or when no hostname is known yet).
        // Non-443 server-speaks-first protocols (e.g. SSH/SMTP/CM) connect immediately without blocking.
        var initialBuffer: ByteArray? = null
        var bytesRead = 0
        var sniffedSni: String? = null
        if (targetPort == 443 || cleanInitialHost == null) {
            val initial = try {
                readInitialPacket({ b, off, len -> clientRead(b, off, len) }, clientAvailable)
            } catch (_: IOException) {
                return@withContext false
            }
            if (initial == null || initial.second <= 0) {
                return@withContext false
            }
            initialBuffer = initial.first
            bytesRead = initial.second
            if (targetPort == 443) {
                sniffedSni = SniSniffer.sniffSni(initialBuffer, bytesRead)
            }
        }

        val isTlsClientHello = sniffedSni != null ||
            (initialBuffer != null && bytesRead >= 6 &&
                (initialBuffer[0].toInt() and 0xFF) == 0x16 &&
                (initialBuffer[5].toInt() and 0xFF) == 1)

        // Priority for logical domain: TLS SNI > Fake-IP/SOCKS/HTTP hostname > fallback IP
        val effectiveDomain = sniffedSni ?: cleanInitialHost
        val matchedRule = effectiveDomain?.let { RuleManager.findMatchingRule(it) }

        val activeSocketRef = AtomicReference<Socket?>(null)
        val cancelWatcher = launch(Dispatchers.Unconfined) {
            try {
                awaitCancellation()
            } finally {
                try { activeSocketRef.getAndSet(null)?.close() } catch (_: Exception) {}
            }
        }
        var targetSocket: Socket? = null
        var entryId = -1L
        var success = false
        var appliedStrategy: AccelerationStrategy? = null
        var appliedDesyncMode: TlsDesyncMode? = null
        var appliedRuleId: String? = null
        var failureReason: String? = null
        val rxCounter = AtomicLong(0L)
        val startMs = System.currentTimeMillis()

        fun newProtectedSocket(trackAsActive: Boolean = true): Socket = Socket().also { s ->
            try { s.bind(null) } catch (_: Exception) {}
            vpnProtect?.invoke(s)
            s.tcpNoDelay = true
            s.soTimeout = 30000
            if (trackAsActive) {
                activeSocketRef.set(s)
            }
        }

        try {
            var resolvedIp = ""
            var useTlsFragment = false
            var preReadDownBuf: ByteArray? = null
            var preReadDownLen = 0
            var initialWrittenUpstream = false

            if (matchedRule != null) {
                val hostDomain = effectiveDomain
                var strategy = matchedRule.strategy
                val upstreamCfg = RuleManager.upstreamProxy.value
                if (strategy == AccelerationStrategy.UPSTREAM_PROXY && !upstreamCfg.enabled) {
                    strategy = AccelerationStrategy.DOH_TLS_FRAGMENT
                }

                when (strategy) {
                    AccelerationStrategy.DOH_TLS_FRAGMENT -> {
                        val candidates = DoHResolver.resolveCandidates(hostDomain).map { it.ip }.ifEmpty {
                            listOfNotNull(usableDirectIp(fallbackIp))
                        }
                        if (candidates.isEmpty()) throw IOException("DoH resolve failed for $hostDomain")

                        useTlsFragment = isTlsClientHello && RuleManager.tlsFragmentEnabled.value
                        val configuredDesyncMode = RuleManager.tlsDesyncMode.value
                        // ADAPTIVE keeps trying both split modes; learned health only decides which goes first.
                        val learnedMode = if (configuredDesyncMode == TlsDesyncMode.ADAPTIVE) {
                            RuleHealth.learnedDesyncMode(matchedRule.id)
                        } else {
                            null
                        }
                        val attempts = candidates.take(3)

                        suspend fun attemptCandidate(
                            attemptScope: CoroutineScope,
                            idx: Int,
                            candIp: String
                        ): CandidateAttemptResult {
                            val attemptSock = newProtectedSocket(trackAsActive = false)
                            val ownershipTaken = AtomicBoolean(false)
                            val cancelledByRace = AtomicBoolean(false)
                            val attemptCancelWatcher = attemptScope.launch(Dispatchers.Unconfined) {
                                try {
                                    awaitCancellation()
                                } finally {
                                    if (ownershipTaken.compareAndSet(false, true)) {
                                        cancelledByRace.set(true)
                                        try { attemptSock.close() } catch (_: Exception) {}
                                    }
                                }
                            }
                            if (!attemptScope.isActive) {
                                if (ownershipTaken.compareAndSet(false, true)) {
                                    try { attemptSock.close() } catch (_: Exception) {}
                                }
                                attemptCancelWatcher.cancel()
                                throw CancellationException("Attempt cancelled before connect")
                            }
                            val desyncModeForAttempt = when (configuredDesyncMode) {
                                TlsDesyncMode.ADAPTIVE ->
                                    RuleHealth.adaptiveModeForAttempt(learnedMode, idx)
                                else -> configuredDesyncMode
                            }
                            var written = false
                            var probeDownBuf: ByteArray? = null
                            var probeDownLen = 0
                            try {
                                val t0 = System.currentTimeMillis()
                                attemptSock.connect(InetSocketAddress(candIp, targetPort), 2500)
                                // Only transmit & probe during the race for idempotent TLS ClientHello desync;
                                // non-TLS payloads are written once after a single winning socket is chosen.
                                if (useTlsFragment && initialBuffer != null && bytesRead > 0) {
                                    attemptSock.soTimeout = 4000
                                    val tOut = attemptSock.getOutputStream()
                                    TlsFragmenter.writeFragmented(
                                        output = tOut,
                                        data = initialBuffer,
                                        length = bytesRead,
                                        enableFragment = true,
                                        mode = desyncModeForAttempt
                                    )
                                    written = true
                                    // Verify ServerHello arrives cleanly; if DPI resets/closes candidate #1, fail over & adapt mode.
                                    val probeBuf = ByteArray(16384)
                                    val n = attemptSock.getInputStream().read(probeBuf)
                                    if (n <= 0) {
                                        throw IOException("Immediate TLS handshake EOF from $candIp")
                                    }
                                    attemptSock.soTimeout = 30000
                                    probeDownBuf = probeBuf
                                    probeDownLen = n
                                }
                                if (!ownershipTaken.compareAndSet(false, true)) {
                                    throw CancellationException("Attempt cancelled during handoff")
                                }
                                attemptCancelWatcher.cancel()
                                val rttMs = System.currentTimeMillis() - t0
                                DoHResolver.recordIpSuccess(hostDomain, candIp, rttMs)
                                return CandidateAttemptResult(
                                    socket = attemptSock,
                                    ip = candIp,
                                    preReadDownBuf = probeDownBuf,
                                    preReadDownLen = probeDownLen,
                                    initialWrittenUpstream = written,
                                    desyncMode = desyncModeForAttempt
                                )
                            } catch (e: CancellationException) {
                                if (ownershipTaken.compareAndSet(false, true)) {
                                    try { attemptSock.close() } catch (_: Exception) {}
                                }
                                attemptCancelWatcher.cancel()
                                throw e
                            } catch (e: Exception) {
                                if (ownershipTaken.compareAndSet(false, true)) {
                                    try { attemptSock.close() } catch (_: Exception) {}
                                }
                                attemptCancelWatcher.cancel()
                                if (!cancelledByRace.get() && attemptScope.isActive && attempts.size > 1) {
                                    DoHResolver.markIpFailed(hostDomain, candIp)
                                }
                                throw e
                            }
                        }

                        var winner: CandidateAttemptResult? = null
                        var lastErr: Throwable? = null

                        if (attempts.size >= 2) {
                            val raced = raceStaggeredPair(
                                staggerMs = HAPPY_EYEBALLS_STAGGER_MS,
                                primary = { attemptCandidate(this, 0, attempts[0]) },
                                secondary = { attemptCandidate(this, 1, attempts[1]) },
                                onDiscard = { discarded ->
                                    try { discarded.socket.close() } catch (_: Exception) {}
                                }
                            )
                            winner = raced.getOrNull()
                            lastErr = raced.exceptionOrNull()

                            if (winner == null && attempts.size >= 3) {
                                try {
                                    winner = attemptCandidate(this, 2, attempts[2])
                                } catch (e: Exception) {
                                    lastErr = e
                                }
                            }
                        } else {
                            try {
                                winner = attemptCandidate(this, 0, attempts[0])
                            } catch (e: Exception) {
                                lastErr = e
                            }
                        }

                        val connected = winner
                            ?: throw (lastErr as? Exception ?: IOException("All candidates failed for $hostDomain", lastErr))
                        activeSocketRef.set(connected.socket)
                        if (!isActive) {
                            try { activeSocketRef.getAndSet(null)?.close() } catch (_: Exception) {}
                            throw CancellationException("Relay cancelled after connect")
                        }
                        targetSocket = connected.socket
                        resolvedIp = connected.ip
                        preReadDownBuf = connected.preReadDownBuf
                        preReadDownLen = connected.preReadDownLen
                        initialWrittenUpstream = connected.initialWrittenUpstream
                        appliedDesyncMode = connected.desyncMode
                    }

                    AccelerationStrategy.CLEAN_DNS_DIRECT -> {
                        val destIp = DoHResolver.resolveWithSource(hostDomain)?.ip
                            ?: usableDirectIp(fallbackIp)
                            ?: throw IOException("DoH resolve failed for $hostDomain")
                        resolvedIp = destIp
                        targetSocket = newProtectedSocket().apply {
                            connect(InetSocketAddress(destIp, targetPort), 8000)
                        }
                    }

                    AccelerationStrategy.REVERSE_PROXY_MIRROR -> {
                        val mirrorHost = matchedRule.mirrorHost ?: hostDomain
                        val destPort = matchedRule.targetPort
                        val destIp = DoHResolver.resolveWithSource(mirrorHost)?.ip ?: mirrorHost
                        resolvedIp = destIp
                        targetSocket = newProtectedSocket().apply {
                            connect(InetSocketAddress(destIp, destPort), 8000)
                        }
                    }

                    AccelerationStrategy.UPSTREAM_PROXY -> {
                        resolvedIp = "${upstreamCfg.host}:${upstreamCfg.port}"
                        targetSocket = newProtectedSocket().apply {
                            connectViaUpstreamProxy(
                                socket = this,
                                proxyHost = upstreamCfg.host,
                                proxyPort = upstreamCfg.port,
                                isSocks5 = upstreamCfg.isSocks5,
                                destHost = hostDomain,
                                destPort = targetPort
                            )
                        }
                    }
                }
                appliedStrategy = strategy
                appliedRuleId = matchedRule.id
                if (!useTlsFragment) appliedDesyncMode = null

                val connectLatency = System.currentTimeMillis() - startMs
                entryId = TrafficTelemetry.onConnectionStarted(
                    ruleId = matchedRule.id,
                    ruleName = matchedRule.name,
                    strategyBadge = strategy.badgeText,
                    host = hostDomain,
                    targetIp = resolvedIp,
                    latencyMs = connectLatency
                )
            } else {
                // Direct pass-through (unmatched domain or non-rule traffic in GLOBAL_TUN/SOCKS5)
                val destIp = usableDirectIp(fallbackIp)
                    ?: effectiveDomain?.let { DoHResolver.resolve(it) }
                    ?: throw IOException("No valid destination for ${effectiveDomain ?: fallbackIp}")
                resolvedIp = destIp
                targetSocket = newProtectedSocket().apply {
                    connect(InetSocketAddress(destIp, targetPort), 8000)
                }
                val connectLatency = System.currentTimeMillis() - startMs
                entryId = TrafficTelemetry.onConnectionStarted(
                    ruleId = null,
                    ruleName = "直连透传",
                    strategyBadge = "直连",
                    host = effectiveDomain ?: destIp,
                    targetIp = resolvedIp,
                    latencyMs = connectLatency
                )
            }

            val sock = targetSocket
            val targetIn = sock.getInputStream()
            val targetOut = sock.getOutputStream()

            if (initialWrittenUpstream && bytesRead > 0) {
                LocalProxyServer.totalTxBytes.addAndGet(bytesRead.toLong())
                if (entryId > 0L) {
                    TrafficTelemetry.onConnectionBytes(entryId, matchedRule?.id, 0L, bytesRead.toLong())
                }
            } else if (initialBuffer != null && bytesRead > 0) {
                TlsFragmenter.writeFragmented(
                    output = targetOut,
                    data = initialBuffer,
                    length = bytesRead,
                    enableFragment = useTlsFragment
                )
                LocalProxyServer.totalTxBytes.addAndGet(bytesRead.toLong())
                if (entryId > 0L) {
                    TrafficTelemetry.onConnectionBytes(entryId, matchedRule?.id, 0L, bytesRead.toLong())
                }
            }

            if (preReadDownBuf != null && preReadDownLen > 0) {
                clientWrite(preReadDownBuf, 0, preReadDownLen)
                rxCounter.addAndGet(preReadDownLen.toLong())
                LocalProxyServer.totalRxBytes.addAndGet(preReadDownLen.toLong())
                if (entryId > 0L) {
                    TrafficTelemetry.onConnectionBytes(entryId, matchedRule?.id, preReadDownLen.toLong(), 0L)
                }
            }

            // TUN idle policy is owned by its TCP state machine. Cancellation closes the socket.
            val closeOnPumpError: (() -> Unit)? = if (socketReads == null) null else sock::close
            if (socketReads != null) sock.soTimeout = 0
            coroutineScope {
                val up = launch(socketWrites ?: EmptyCoroutineContext) {
                    pipe(clientRead, { bytes, length ->
                        targetOut.write(bytes, 0, length)
                        targetOut.flush()
                    }, isRx = false, entryId = entryId, ruleId = matchedRule?.id,
                        onError = closeOnPumpError)
                    try { sock.shutdownOutput() } catch (_: Exception) {}
                }
                val down = launch(socketReads ?: EmptyCoroutineContext) {
                    pipe(targetIn::read, { bytes, length ->
                        clientWrite(bytes, 0, length)
                    }, isRx = true, entryId = entryId, ruleId = matchedRule?.id, rxCounter = rxCounter,
                        onError = closeOnPumpError)
                    try { onDownstreamEof?.invoke() } catch (_: Exception) {}
                }
                if (socketReads == null) {
                    down.join()
                    withTimeoutOrNull(1500) { up.join() }
                    if (up.isActive) up.cancel()
                }
            }

            success = true
            return@withContext true
        } catch (e: CancellationException) {
            // Clients (e.g. Chromium keep-alive pool) frequently tear down completed connections via TCP RST.
            // Treat as success if real server payload was already relayed.
            success = rxCounter.get() > 0L
            return@withContext success
        } catch (e: Exception) {
            Log.d(TAG, "Relay error for ${effectiveDomain ?: fallbackIp}:$targetPort -> ${e.message}")
            failureReason = "${e.javaClass.simpleName}: ${e.message ?: ""}".trim()
            if (entryId == -1L) {
                val errLatency = System.currentTimeMillis() - startMs
                entryId = TrafficTelemetry.onConnectionStarted(
                    ruleId = matchedRule?.id,
                    ruleName = matchedRule?.name ?: "直连透传",
                    strategyBadge = matchedRule?.strategy?.badgeText ?: "直连",
                    host = effectiveDomain ?: fallbackIp ?: "unknown",
                    targetIp = e.javaClass.simpleName,
                    latencyMs = errLatency
                )
            }
            return@withContext false
        } finally {
            cancelWatcher.cancel()
            try { targetSocket?.close() } catch (_: Exception) {}
            try { activeSocketRef.getAndSet(null)?.close() } catch (_: Exception) {}
            if (entryId > 0L) {
                TrafficTelemetry.onConnectionFinished(
                    entryId = entryId,
                    ruleId = matchedRule?.id,
                    success = success,
                    latencyMs = null
                )
            }
            val healthRuleId = appliedRuleId
            val healthStrategy = appliedStrategy
            if (healthRuleId != null && healthStrategy != null) {
                RuleHealth.recordOutcome(
                    ruleId = healthRuleId,
                    strategy = healthStrategy,
                    desyncMode = appliedDesyncMode,
                    success = success,
                    latencyMs = System.currentTimeMillis() - startMs,
                    error = failureReason
                )
            }
        }
    }

    private fun usableDirectIp(candidate: String?): String? {
        if (candidate.isNullOrBlank()) return null
        val ipInt = DnsPacketCodec.ipStringToInt(candidate) ?: return null
        return if (FakeIpPool.isFakeIp(ipInt)) null else candidate
    }

    private fun connectViaUpstreamProxy(
        socket: Socket,
        proxyHost: String,
        proxyPort: Int,
        isSocks5: Boolean,
        destHost: String,
        destPort: Int
    ) {
        socket.connect(InetSocketAddress(proxyHost, proxyPort), 8000)
        val out = socket.getOutputStream()
        val inp = socket.getInputStream()

        if (isSocks5) {
            out.write(byteArrayOf(5, 1, 0))
            out.flush()
            val methodReply = ByteArray(2)
            readFully(inp, methodReply)
            if (methodReply[0] != 5.toByte() || methodReply[1] != 0.toByte()) {
                throw IOException("Upstream SOCKS5 auth rejected")
            }

            val hostBytes = destHost.toByteArray(Charsets.US_ASCII)
            if (hostBytes.size > 255) throw IOException("Host too long for SOCKS5")
            val req = ByteArray(4 + 1 + hostBytes.size + 2)
            req[0] = 5; req[1] = 1; req[2] = 0; req[3] = 3 // CONNECT, DOMAIN
            req[4] = hostBytes.size.toByte()
            System.arraycopy(hostBytes, 0, req, 5, hostBytes.size)
            req[5 + hostBytes.size] = (destPort shr 8).toByte()
            req[6 + hostBytes.size] = (destPort and 0xFF).toByte()
            out.write(req)
            out.flush()

            val hdr = ByteArray(4)
            readFully(inp, hdr)
            if (hdr[1] != 0.toByte()) {
                throw IOException("Upstream SOCKS5 CONNECT failed: rep=${hdr[1].toInt() and 0xFF}")
            }
            val skipLen = when (hdr[3].toInt() and 0xFF) {
                1 -> 4 + 2
                3 -> {
                    val domainLen = inp.read()
                    if (domainLen < 0) throw EOFException()
                    domainLen + 2
                }
                4 -> 16 + 2
                else -> throw IOException("Invalid SOCKS5 ATYP")
            }
            val discard = ByteArray(skipLen)
            readFully(inp, discard)
        } else {
            val connectLine = "CONNECT $destHost:$destPort HTTP/1.1\r\nHost: $destHost:$destPort\r\nProxy-Connection: keep-alive\r\n\r\n"
            out.write(connectLine.toByteArray(Charsets.US_ASCII))
            out.flush()
            val responseHeader = readHttpHeaders(inp)
            if (!responseHeader.contains(" 200 ")) {
                throw IOException("Upstream HTTP CONNECT rejected: ${responseHeader.lineSequence().firstOrNull()}")
            }
        }
    }

    private fun readHttpHeaders(input: InputStream): String {
        val buf = ByteArray(2048)
        var len = 0
        while (len < buf.size) {
            val b = input.read()
            if (b < 0) break
            buf[len++] = b.toByte()
            if (len >= 4 &&
                buf[len - 4] == '\r'.code.toByte() &&
                buf[len - 3] == '\n'.code.toByte() &&
                buf[len - 2] == '\r'.code.toByte() &&
                buf[len - 1] == '\n'.code.toByte()
            ) {
                break
            }
        }
        return String(buf, 0, len, Charsets.US_ASCII)
    }

    fun readInitialPacket(input: InputStream, cap: Int = 5 + 16384 + 2048): Pair<ByteArray, Int>? =
        readInitialPacket(input::read, input::available, cap)

    private inline fun readInitialPacket(
        read: (ByteArray, Int, Int) -> Int,
        available: () -> Int,
        cap: Int = 5 + 16384 + 2048
    ): Pair<ByteArray, Int>? {
        var buffer = ByteArray(4096)
        var bytesRead = 0

        while (bytesRead < 5) {
            val n = read(buffer, bytesRead, 5 - bytesRead)
            if (n < 0) return if (bytesRead > 0) Pair(buffer, bytesRead) else null
            bytesRead += n
        }

        val isTlsRecord = (buffer[0].toInt() and 0xFF) == 0x16 &&
            (buffer[1].toInt() and 0xFF) == 3
        val target = if (isTlsRecord) {
            val recordLen = ((buffer[3].toInt() and 0xFF) shl 8) or (buffer[4].toInt() and 0xFF)
            (5 + recordLen).coerceAtMost(cap)
        } else {
            5
        }

        if (target > buffer.size) buffer = buffer.copyOf(target)

        while (bytesRead < target) {
            val n = read(buffer, bytesRead, target - bytesRead)
            if (n < 0) break
            bytesRead += n
        }

        if (!isTlsRecord) {
            while (available() > 0 && bytesRead < buffer.size) {
                val n = read(buffer, bytesRead, buffer.size - bytesRead)
                if (n < 0) break
                bytesRead += n
            }
        }

        return Pair(buffer, bytesRead)
    }

    private suspend fun pipe(
        read: suspend (ByteArray, Int, Int) -> Int,
        write: suspend (ByteArray, Int) -> Unit,
        isRx: Boolean,
        entryId: Long,
        ruleId: String?,
        rxCounter: AtomicLong? = null,
        onError: (() -> Unit)? = null
    ) {
        val buffer = ByteArray(16384)
        var pendingBytes = 0L
        var lastFlushMs = System.currentTimeMillis()

        fun flushTelemetry() {
            if (pendingBytes <= 0L) return
            val delta = pendingBytes
            pendingBytes = 0L
            if (isRx) {
                LocalProxyServer.totalRxBytes.addAndGet(delta)
                if (entryId > 0L) TrafficTelemetry.onConnectionBytes(entryId, ruleId, delta, 0L)
            } else {
                LocalProxyServer.totalTxBytes.addAndGet(delta)
                if (entryId > 0L) TrafficTelemetry.onConnectionBytes(entryId, ruleId, 0L, delta)
            }
        }

        try {
            var n: Int
            while (read(buffer, 0, buffer.size).also { n = it } != -1) {
                if (n == 0) continue
                write(buffer, n)
                val delta = n.toLong()
                if (isRx) {
                    rxCounter?.addAndGet(delta)
                }
                pendingBytes += delta
                val now = System.currentTimeMillis()
                if (now - lastFlushMs >= 250L) {
                    lastFlushMs = now
                    flushTelemetry()
                }
            }
        } catch (e: Exception) {
            if (onError != null) {
                try { onError() } catch (_: IOException) {}
                throw e
            }
        } finally {
            flushTelemetry()
        }
    }

    fun readFully(input: InputStream, b: ByteArray) {
        var offset = 0
        while (offset < b.size) {
            val count = input.read(b, offset, b.size - offset)
            if (count < 0) throw EOFException()
            offset += count
        }
    }
}
