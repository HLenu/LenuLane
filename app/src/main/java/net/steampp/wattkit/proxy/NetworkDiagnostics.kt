package net.steampp.wattkit.proxy

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import net.steampp.wattkit.vpn.DnsPacketCodec
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.net.Socket
import java.net.SocketAddress
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

data class DiagnosticTarget(
    val id: String,
    val name: String,
    val url: String,
    val host: String,
    val method: String = "GET"
)

data class DiagnosticResult(
    val target: DiagnosticTarget,
    val resolvedIp: String,
    val dnsSource: String,
    val tlsProtocol: String,
    val certSubject: String,
    val latencyMs: Long,
    val httpCode: Int,
    val isSuccess: Boolean,
    val message: String
)

data class HostsInspectionResult(
    val path: String,
    val totalLines: Int,
    val activeEntries: Int,
    val flaggedEntries: List<String>,
    val readable: Boolean,
    val summary: String
)

enum class DiagnosticStageStatus {
    SUCCESS, WARNING, FAILURE, INFO
}

data class UrlDiagnosticStage(
    val id: String,
    val title: String,
    val status: DiagnosticStageStatus,
    val detail: String,
    val latencyMs: Long? = null
)

data class UrlDiagnosticReport(
    val normalizedUrl: String,
    val host: String,
    val port: Int,
    val stages: List<UrlDiagnosticStage>,
    val summary: String,
    val recommendedStrategy: AccelerationStrategy?,
    val recommendedTlsMode: TlsDesyncMode?,
    val httpCode: Int = 0
)

/**
 * Shared strict-TLS HTTP executor + real full-pipeline diagnostics & system hosts scanner.
 * Executes real HTTPS requests routed through DoHResolver + TlsFragmenter WITHOUT any
 * HostnameVerifier or TrustManager bypasses.
 */
object NetworkDiagnostics {
    private const val MAX_RESPONSE_BODY_BYTES = 1024L * 1024L
    private val _requestedDiagnosticHost = MutableStateFlow<String?>(null)
    val requestedDiagnosticHost = _requestedDiagnosticHost.asStateFlow()

    fun requestUrlDiagnosis(hostname: String) {
        val host = hostname.lowercase().trim().trimEnd('.')
        if (host.isNotBlank()) _requestedDiagnosticHost.value = host
    }

    fun consumeRequestedUrlDiagnosis(hostname: String) {
        if (_requestedDiagnosticHost.value == hostname) {
            _requestedDiagnosticHost.value = null
        }
    }

    private val sharedBaseClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .build()
    }

    val defaultTargets = listOf(
        DiagnosticTarget("steam_community", "Steam 社区主页", "https://steamcommunity.com/", "steamcommunity.com"),
        DiagnosticTarget("steam_store", "Steam 商店主页", "https://store.steampowered.com/", "store.steampowered.com"),
        DiagnosticTarget("steam_api", "Steam 官方校时 API", "https://api.steampowered.com/ITwoFactorService/QueryTime/v0001/", "api.steampowered.com", "POST"),
        DiagnosticTarget("pixiv_img", "Pixiv 插画节点", "https://i.pximg.net/", "i.pximg.net"),
        DiagnosticTarget("github_api", "GitHub REST API", "https://api.github.com/", "api.github.com"),
        DiagnosticTarget("discord", "Discord 主站", "https://discord.com/", "discord.com")
    )

    data class HttpCallOutcome(
        val resolvedIp: String,
        val dnsSource: String,
        val httpCode: Int,
        val bodyText: String,
        val tlsProtocol: String,
        val certSubject: String,
        val latencyMs: Long,
        val error: String? = null
    )

    /**
     * Executes an HTTPS request through an ephemeral local loopback bridge that sends
     * the outbound ClientHello over DoHResolver IP + TlsFragmenter, while OkHttp performs
     * standard system CA & SAN/CN hostname verification.
     */
    fun executeWithPipeline(
        url: String,
        host: String,
        port: Int = 443,
        postBody: RequestBody? = null,
        readBody: Boolean = false,
        timeoutMs: Long = 6000L,
        fragmentEnabled: Boolean = RuleManager.tlsFragmentEnabled.value,
        desyncMode: TlsDesyncMode = RuleManager.tlsDesyncMode.value
    ): HttpCallOutcome {
        val start = System.currentTimeMillis()
        val candidates = DoHResolver.resolveCandidates(host)
        if (candidates.isEmpty()) {
            return HttpCallOutcome(
                resolvedIp = "-",
                dnsSource = "解析失败",
                httpCode = 0,
                bodyText = "",
                tlsProtocol = "-",
                certSubject = "-",
                latencyMs = System.currentTimeMillis() - start,
                error = "DoH 无法解析域名"
            )
        }

        val attempts = candidates.take(2)
        var lastOutcome: HttpCallOutcome? = null
        for (idx in attempts.indices) {
            val cand = attempts[idx]
            val outcome = executeSingleAttempt(
                url = url,
                host = host,
                resolvedIp = cand.ip,
                dnsSource = cand.source,
                port = port,
                postBody = postBody,
                readBody = readBody,
                timeoutMs = timeoutMs,
                startMs = start,
                fragmentEnabled = fragmentEnabled,
                desyncMode = desyncMode
            )
            if (outcome.error == null && outcome.httpCode > 0) {
                return outcome
            }
            lastOutcome = outcome
            if (attempts.size > 1) {
                DoHResolver.markIpFailed(host, cand.ip)
            }
        }
        return lastOutcome!!
    }

    private fun executeSingleAttempt(
        url: String,
        host: String,
        resolvedIp: String,
        dnsSource: String,
        port: Int,
        postBody: RequestBody?,
        readBody: Boolean,
        timeoutMs: Long,
        startMs: Long,
        fragmentEnabled: Boolean,
        desyncMode: TlsDesyncMode
    ): HttpCallOutcome {
        var serverSocket: ServerSocket? = null
        var bridgeThread: Thread? = null
        val useFragment = fragmentEnabled

        try {
            serverSocket = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1")).apply {
                soTimeout = timeoutMs.toInt()
            }
            val bridgePort = serverSocket.localPort

            bridgeThread = Thread({
                var clientSock: Socket? = null
                var remoteSock: Socket? = null
                try {
                    clientSock = serverSocket.accept()
                    clientSock.soTimeout = timeoutMs.toInt()
                    clientSock.tcpNoDelay = true

                    val cIn = clientSock.getInputStream()
                    val cOut = clientSock.getOutputStream()

                    val initial = ProxyConnectionDispatcher.readInitialPacket(cIn)
                    if (initial != null && initial.second > 0) {
                        remoteSock = Socket().apply {
                            try { bind(null) } catch (_: Exception) {}
                            DoHResolver.protectTcpSocket(this)
                            tcpNoDelay = true
                            soTimeout = timeoutMs.toInt()
                            connect(InetSocketAddress(resolvedIp, port), timeoutMs.toInt())
                        }
                        val rIn = remoteSock.getInputStream()
                        val rOut = remoteSock.getOutputStream()

                        TlsFragmenter.writeFragmented(rOut, initial.first, initial.second, useFragment, desyncMode)

                        val upThread = Thread {
                            try {
                                copyStream(cIn, rOut)
                                remoteSock.shutdownOutput()
                            } catch (_: Exception) {}
                        }
                        upThread.start()
                        copyStream(rIn, cOut)
                        try { clientSock.shutdownOutput() } catch (_: Exception) {}
                        upThread.join(1000)
                    }
                } catch (_: Exception) {
                } finally {
                    try { remoteSock?.close() } catch (_: Exception) {}
                    try { clientSock?.close() } catch (_: Exception) {}
                }
            }, "LenuLane-DiagBridge-$host").apply { start() }

            // Real kernel Socket redirected at TCP connect() to our fragmenting bridge,
            // preserving full Conscrypt / OkHttp strict certificate verification!
            val bridgeFactory = object : SocketFactory() {
                override fun createSocket(): Socket = RedirectConnectSocket("127.0.0.1", bridgePort)
                override fun createSocket(h: String, p: Int): Socket =
                    RedirectConnectSocket("127.0.0.1", bridgePort).also {
                        it.connect(InetSocketAddress(h, p))
                    }
                override fun createSocket(h: String, p: Int, lh: InetAddress, lp: Int): Socket =
                    RedirectConnectSocket("127.0.0.1", bridgePort).also {
                        it.bind(InetSocketAddress(lh, lp))
                        it.connect(InetSocketAddress(h, p))
                    }
                override fun createSocket(h: InetAddress, p: Int): Socket =
                    RedirectConnectSocket("127.0.0.1", bridgePort).also {
                        it.connect(InetSocketAddress(h, p))
                    }
                override fun createSocket(a: InetAddress, p: Int, la: InetAddress, lp: Int): Socket =
                    RedirectConnectSocket("127.0.0.1", bridgePort).also {
                        it.bind(InetSocketAddress(la, lp))
                        it.connect(InetSocketAddress(a, p))
                    }
            }

            val client = sharedBaseClient.newBuilder()
                .socketFactory(bridgeFactory)
                .dns(object : okhttp3.Dns {
                    override fun lookup(hostname: String): List<InetAddress> =
                        listOf(InetAddress.getByName("127.0.0.1"))
                })
                .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .build()

            val reqBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", "LenuLane/1.4.2")
                .header("Connection", "close")
            if (postBody != null) {
                reqBuilder.post(postBody)
            } else {
                reqBuilder.get()
            }

            client.newCall(reqBuilder.build()).execute().use { resp ->
                val latency = System.currentTimeMillis() - startMs
                val handshake = resp.handshake
                val tlsVersion = handshake?.tlsVersion?.javaName ?: "TLS"
                val x509 = handshake?.peerCertificates?.firstOrNull() as? X509Certificate
                val cn = extractCn(x509?.subjectX500Principal?.name)
                val body = if (readBody && resp.isSuccessful) {
                    resp.body?.let {
                        if (it.contentLength() > MAX_RESPONSE_BODY_BYTES || it.source().request(MAX_RESPONSE_BODY_BYTES + 1)) {
                            throw IOException("响应文件超过 1 MiB")
                        }
                        it.string()
                    }.orEmpty()
                } else ""
                return HttpCallOutcome(
                    resolvedIp = resolvedIp,
                    dnsSource = dnsSource,
                    httpCode = resp.code,
                    bodyText = body,
                    tlsProtocol = tlsVersion,
                    certSubject = cn,
                    latencyMs = latency
                )
            }
        } catch (e: Exception) {
            return HttpCallOutcome(
                resolvedIp = resolvedIp,
                dnsSource = dnsSource,
                httpCode = 0,
                bodyText = "",
                tlsProtocol = "-",
                certSubject = "-",
                latencyMs = System.currentTimeMillis() - startMs,
                error = "${e.javaClass.simpleName}: ${e.message ?: "failed"}"
            )
        } finally {
            try { serverSocket?.close() } catch (_: Exception) {}
            try { bridgeThread?.join(300) } catch (_: Exception) {}
        }
    }


    /**
     * Diagnoses one user-supplied URL through the active DoH resolver and the same
     * strict system-CA TLS bridge used by the built-in radar. DNS answer differences
     * are evidence only; CDN and geo-DNS differences are not treated as proof of poisoning.
     */
    suspend fun diagnoseUrl(rawInput: String): UrlDiagnosticReport = withContext(Dispatchers.IO) {
        val input = rawInput.trim()
        val candidate = if (input.contains("://")) input else "https://$input"
        val uri = try {
            URI(candidate)
        } catch (_: Exception) {
            null
        }
        val scheme = uri?.scheme?.lowercase()
        val host = uri?.host?.lowercase()?.trimEnd('.').orEmpty()
        val port = when {
            uri == null -> 0
            uri.port != -1 -> uri.port
            scheme == "https" -> 443
            scheme == "http" -> 80
            else -> 0
        }

        fun invalidReport(message: String) = UrlDiagnosticReport(
            normalizedUrl = candidate,
            host = host,
            port = port,
            stages = listOf(
                UrlDiagnosticStage(
                    id = "input",
                    title = "网址检查",
                    status = DiagnosticStageStatus.FAILURE,
                    detail = message
                )
            ),
            summary = message,
            recommendedStrategy = null,
            recommendedTlsMode = null
        )

        if (input.isEmpty()) return@withContext invalidReport("请输入网址或域名")
        if (uri == null || host.isBlank()) return@withContext invalidReport("网址格式无效，请输入完整域名")
        if (scheme !in setOf("https", "http")) return@withContext invalidReport("目前仅支持 HTTP / HTTPS 网址")
        if (uri.rawUserInfo != null) return@withContext invalidReport("网址不能包含用户名或密码")
        if (host.contains(':')) return@withContext invalidReport("暂不支持 IPv6 字面地址，请输入域名或 IPv4 地址")
        if (port !in 1..65535) return@withContext invalidReport("端口无效")

        val isIpv4Literal = DnsPacketCodec.ipStringToInt(host) != null
        val normalizedUrl = uri.toASCIIString()
        val stages = mutableListOf<UrlDiagnosticStage>()

        val systemDnsStart = System.currentTimeMillis()
        val systemDnsIps = try {
            InetAddress.getAllByName(host)
                .mapNotNull { it.hostAddress?.substringBefore('%') }
                .distinct()
        } catch (_: Exception) {
            emptyList()
        }
        val systemDnsLatency = System.currentTimeMillis() - systemDnsStart

        val dohStart = System.currentTimeMillis()
        val dohResults = if (isIpv4Literal) {
            listOf(ResolvedDnsResult(host, "字面 IPv4", 0))
        } else {
            DoHResolver.resolveCandidates(host)
        }
        val dohLatency = System.currentTimeMillis() - dohStart
        val dohIps = dohResults.map { it.ip }.toSet()
        val systemIpv4 = systemDnsIps.filter { DnsPacketCodec.ipStringToInt(it) != null }
        val suspiciousIps = systemIpv4.filter {
            !isVpnFakeIp(it) && DoHResolver.isPoisonedOrBogon(it)
        }
        val hasFakeIp = systemIpv4.any(::isVpnFakeIp)
        val dnsMismatch = systemIpv4.isNotEmpty() &&
            !hasFakeIp &&
            systemIpv4.none { it in dohIps }

        val dnsStatus = when {
            dohResults.isEmpty() -> DiagnosticStageStatus.FAILURE
            suspiciousIps.isNotEmpty() -> DiagnosticStageStatus.WARNING
            systemDnsIps.isEmpty() -> DiagnosticStageStatus.WARNING
            systemIpv4.isEmpty() -> DiagnosticStageStatus.WARNING
            dnsMismatch -> DiagnosticStageStatus.WARNING
            else -> DiagnosticStageStatus.SUCCESS
        }
        val dnsDetail = when {
            dohResults.isEmpty() ->
                "当前 DoH 节点没有返回可用 IPv4 地址；系统 DNS：${systemDnsIps.take(3).joinToString().ifBlank { "无结果" }}"
            suspiciousIps.isNotEmpty() ->
                "系统 DNS 返回疑似异常/保留地址 ${suspiciousIps.take(3).joinToString()}；DoH：${dohIps.take(3).joinToString()}。这是风险信号，不单独构成污染结论。"
            systemDnsIps.isEmpty() ->
                "系统 DNS 未返回地址，DoH ${dohResults.first().source} 解析成功：${dohIps.take(3).joinToString()}"
            systemIpv4.isEmpty() ->
                "系统 DNS 未返回 IPv4 A 记录（可能仅返回 IPv6）；当前 DoH IPv4 解析成功：${dohIps.take(3).joinToString()}"
            hasFakeIp ->
                "系统 DNS 包含 198.18/15 保留测试网段（若当前启用 LenuLane Fake-IP，这是预期结果）；DoH：${dohIps.take(3).joinToString()}"
            dnsMismatch ->
                "系统 DNS：${systemIpv4.take(3).joinToString()}；DoH：${dohIps.take(3).joinToString()}。CDN/地理调度也会造成差异，不能单凭差异判定污染。"
            else ->
                "系统 DNS 与 DoH 结果有交集；DoH 来源：${dohResults.first().source}，地址：${dohIps.take(3).joinToString()}"
        }
        stages += UrlDiagnosticStage(
            id = "dns",
            title = "DNS 解析",
            status = dnsStatus,
            detail = dnsDetail,
            latencyMs = systemDnsLatency + dohLatency
        )

        if (dohResults.isEmpty()) {
            stages += UrlDiagnosticStage(
                id = "tcp",
                title = "TCP 连通性",
                status = DiagnosticStageStatus.INFO,
                detail = "没有可用 DoH 地址，跳过 TCP 探测"
            )
            stages += UrlDiagnosticStage(
                id = "tls",
                title = if (scheme == "https") "TLS / HTTP" else "HTTP",
                status = DiagnosticStageStatus.INFO,
                detail = "DNS 阶段未取得可用地址，跳过后续探测"
            )
            return@withContext UrlDiagnosticReport(
                normalizedUrl, host, port, stages,
                "DNS 阶段未取得可用地址，暂时无法继续验证 TCP 与 TLS。",
                null, null
            )
        }

        val tcpResults = dohResults.take(2).map { candidateIp ->
            val started = System.currentTimeMillis()
            val connected = probeTcp(candidateIp.ip, port, 2500)
            Triple(candidateIp.ip, connected, System.currentTimeMillis() - started)
        }
        val tcpSuccesses = tcpResults.filter { it.second }
        stages += UrlDiagnosticStage(
            id = "tcp",
            title = "TCP 连通性",
            status = if (tcpSuccesses.isNotEmpty()) DiagnosticStageStatus.SUCCESS else DiagnosticStageStatus.FAILURE,
            detail = if (tcpSuccesses.isNotEmpty()) {
                "可连接 ${tcpSuccesses.size}/${tcpResults.size} 个 DoH 候选地址：${tcpSuccesses.joinToString { it.first }}"
            } else {
                "候选地址均无法连接端口 $port：${tcpResults.joinToString { it.first }}"
            },
            latencyMs = tcpResults.minOfOrNull { it.third }
        )

        val isHttps = scheme == "https"
        if (tcpSuccesses.isEmpty()) {
            stages += UrlDiagnosticStage(
                id = "tls",
                title = if (isHttps) "TLS / HTTP" else "HTTP",
                status = DiagnosticStageStatus.INFO,
                detail = "候选地址 TCP 端口 $port 均不可达，跳过后续 TLS/HTTP 握手尝试"
            )
            return@withContext UrlDiagnosticReport(
                normalizedUrl = normalizedUrl,
                host = host,
                port = port,
                stages = stages,
                summary = "DoH 返回的候选地址无法建立 TCP $port 连接，请检查当前网络连通性、防火墙或切换 DoH 节点后重试。",
                recommendedStrategy = null,
                recommendedTlsMode = null
            )
        }

        val probes = if (isHttps) {
            listOf(
                Triple("TLS 直连（无分片）", false, TlsDesyncMode.ADAPTIVE),
                Triple("TLS 记录层分片", true, TlsDesyncMode.TLS_RECORD_SPLIT),
                Triple("TCP 载荷层分片", true, TlsDesyncMode.TCP_SEGMENT_SPLIT)
            )
        } else {
            listOf(Triple("HTTP 直连", false, RuleManager.tlsDesyncMode.value))
        }

        var recommendedStrategy: AccelerationStrategy? = null
        var recommendedTlsMode: TlsDesyncMode? = null
        var successfulHttpCode = 0
        for ((label, fragment, mode) in probes) {
            val outcome = executeWithPipeline(
                url = normalizedUrl,
                host = host,
                port = port,
                readBody = false,
                timeoutMs = 5000L,
                fragmentEnabled = fragment,
                desyncMode = mode
            )
            val reached = outcome.error == null && outcome.httpCode > 0
            stages += UrlDiagnosticStage(
                id = "probe_${stages.size}",
                title = label,
                status = if (reached) DiagnosticStageStatus.SUCCESS else DiagnosticStageStatus.FAILURE,
                detail = if (reached) {
                    if (isHttps) {
                        "HTTP ${outcome.httpCode} · ${outcome.tlsProtocol} · 证书：${outcome.certSubject}"
                    } else {
                        "HTTP ${outcome.httpCode}"
                    }
                } else {
                    outcome.error ?: "未收到 HTTP 响应"
                },
                latencyMs = outcome.latencyMs
            )
            if (reached) {
                successfulHttpCode = outcome.httpCode
                if (port == 443 && isHttps && !isIpv4Literal) {
                    recommendedStrategy = if (fragment) {
                        AccelerationStrategy.DOH_TLS_FRAGMENT
                    } else {
                        AccelerationStrategy.CLEAN_DNS_DIRECT
                    }
                    recommendedTlsMode = if (fragment) mode else null
                }
                break
            }
        }

        val summary = when {
            successfulHttpCode == 0 ->
                "未能完成严格 TLS/HTTP 探测。请结合 DNS 与 TCP 阶段定位问题；当前结果不足以单独断言 DNS 污染。"
            isIpv4Literal ->
                "目标 IPv4 地址已完成连通性探测，但域名分流规则仅适用于域名，不能为纯 IP 创建加速规则。"
            !isHttps ->
                "HTTP 目标可达，但没有验证 TLS；不能据此推荐 HTTPS 加速规则。"
            port != 443 ->
                "目标已完成 HTTP${if (isHttps) "S" else ""} 探测，但当前自定义规则仅支持 443 端口，不能直接生成对应规则。"
            recommendedStrategy == AccelerationStrategy.CLEAN_DNS_DIRECT ->
                "目标可通过 DoH + TCP 直连并完成严格证书校验，无需 TLS 分片。"
            recommendedTlsMode == TlsDesyncMode.TLS_RECORD_SPLIT ->
                "TLS 直连未成功，记录层分片完成严格证书校验。可以创建 DoH + TLS 分片规则。"
            recommendedTlsMode == TlsDesyncMode.TCP_SEGMENT_SPLIT ->
                "直连与记录层分片未成功，TCP 载荷分段完成严格证书校验。可以创建规则并应用 TCP 分片模式。"
            else ->
                "目标已完成链路探测。"
        }

        UrlDiagnosticReport(
            normalizedUrl = normalizedUrl,
            host = host,
            port = port,
            stages = stages,
            summary = summary,
            recommendedStrategy = recommendedStrategy,
            recommendedTlsMode = recommendedTlsMode,
            httpCode = successfulHttpCode
        )
    }

    private fun isVpnFakeIp(ip: String): Boolean {
        val value = DnsPacketCodec.ipStringToInt(ip) ?: return false
        val first = (value ushr 24) and 0xFF
        val second = (value ushr 16) and 0xFF
        return first == 198 && second in 18..19
    }

    private fun probeTcp(ip: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                try { socket.bind(null) } catch (_: Exception) {}
                DoHResolver.protectTcpSocket(socket)
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(ip, port), timeoutMs)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    suspend fun runFullPipelineProbe(
        targets: List<DiagnosticTarget> = defaultTargets
    ): List<DiagnosticResult> = withContext(Dispatchers.IO) {
        targets.map { target ->
            async {
                val postBody = if (target.method == "POST") {
                    okhttp3.FormBody.Builder().add("steamid", "0").build()
                } else {
                    null
                }
                val outcome = executeWithPipeline(
                    url = target.url,
                    host = target.host,
                    postBody = postBody,
                    readBody = false
                )
                // Any HTTP status (including 3xx/403 CDN or 404 API root) proves DNS + TCP + strict TLS 1.3 succeeded
                val reachable = outcome.httpCode > 0 && outcome.error == null
                DiagnosticResult(
                    target = target,
                    resolvedIp = outcome.resolvedIp,
                    dnsSource = outcome.dnsSource,
                    tlsProtocol = outcome.tlsProtocol,
                    certSubject = outcome.certSubject,
                    latencyMs = outcome.latencyMs,
                    httpCode = outcome.httpCode,
                    isSuccess = reachable,
                    message = if (reachable) {
                        "HTTP ${outcome.httpCode} · ${outcome.tlsProtocol}"
                    } else {
                        outcome.error ?: "HTTP ${outcome.httpCode}"
                    }
                )
            }
        }.awaitAll()
    }

    fun inspectSystemHosts(): HostsInspectionResult {
        val candidates = listOf("/system/etc/hosts", "/etc/hosts")
        val file = candidates.map { File(it) }.firstOrNull { it.exists() && it.canRead() }
            ?: return HostsInspectionResult(
                path = "/system/etc/hosts",
                totalLines = 0,
                activeEntries = 0,
                flaggedEntries = emptyList(),
                readable = false,
                summary = "系统限制读取 Hosts 文件，免根证书方案不依赖写入 Hosts"
            )

        val watchedKeywords = listOf(
            "steam", "pixiv", "pximg", "github", "discord", "epicgames", "riotgames", "recaptcha"
        )
        return try {
            val lines = file.readLines()
            var active = 0
            val flagged = mutableListOf<String>()
            for (raw in lines) {
                val clean = raw.substringBefore('#').trim()
                if (clean.isEmpty()) continue
                val tokens = clean.split(Regex("\\s+"))
                if (tokens.size < 2) continue
                val ip = tokens[0]
                val hosts = tokens.drop(1)
                active++
                for (h in hosts) {
                    val lower = h.lowercase()
                    if (lower != "localhost" && lower != "ip6-localhost" &&
                        watchedKeywords.any { lower.contains(it) }
                    ) {
                        flagged += "$ip -> $h"
                    }
                }
            }
            val summary = if (flagged.isEmpty()) {
                "已扫描 ${lines.size} 行（$active 条有效映射），未发现 Steam/Pixiv/GitHub Hosts 劫持"
            } else {
                "发现 ${flagged.size} 条潜在冲突映射，建议由系统/Root 模块清理以免干扰分流"
            }
            HostsInspectionResult(
                path = file.absolutePath,
                totalLines = lines.size,
                activeEntries = active,
                flaggedEntries = flagged,
                readable = true,
                summary = summary
            )
        } catch (e: Exception) {
            HostsInspectionResult(
                path = file.absolutePath,
                totalLines = 0,
                activeEntries = 0,
                flaggedEntries = emptyList(),
                readable = false,
                summary = "读取 Hosts 失败: ${e.message}"
            )
        }
    }

    /**
     * Resolves enabled acceleration rule primary domains via active anti-pollution DoH
     * and formats an exportable Hosts mapping block.
     */
    suspend fun generateAcceleratedHosts(): String = withContext(Dispatchers.IO) {
        val enabledDomains = RuleManager.snapshotRules()
            .filter { it.isEnabled }
            .flatMap { it.domains }
            .map { it.trim().lowercase().trimEnd('.') }
            .filter { it.isNotEmpty() && !it.startsWith("*.") }
            .distinct()
            .take(36)

        val entries = coroutineScope {
            enabledDomains.map { domain ->
                async {
                    val res = DoHResolver.resolveWithSource(domain)
                    domain to res?.ip
                }
            }.awaitAll()
        }

        val sb = StringBuilder()
        sb.append("# LenuLane v1.4.2 Accelerated Hosts (DoH: ")
            .append(DoHResolver.activeProvider.displayName)
            .append(")\n")
        var resolvedCount = 0
        for ((domain, ip) in entries) {
            if (!ip.isNullOrBlank()) {
                sb.append(String.format("%-16s %s\n", ip, domain))
                resolvedCount++
            }
        }
        if (resolvedCount == 0) {
            sb.append("# 暂无可用 DoH 解析结果，请检查物理网络连接。\n")
        }
        sb.toString()
    }

    private fun extractCn(dn: String?): String {
        if (dn.isNullOrBlank()) return "已验证"
        val match = Regex("CN=([^,]+)").find(dn)
        return match?.groupValues?.getOrNull(1)?.trim() ?: dn.take(32)
    }

    private fun copyStream(inp: java.io.InputStream, out: java.io.OutputStream) {
        val buf = ByteArray(8192)
        while (true) {
            val n = try { inp.read(buf) } catch (_: IOException) { -1 }
            if (n < 0) break
            if (n == 0) continue
            out.write(buf, 0, n)
            out.flush()
        }
    }

    private class RedirectConnectSocket(
        private val targetHost: String,
        private val targetPort: Int
    ) : Socket() {
        override fun connect(endpoint: SocketAddress?) {
            super.connect(InetSocketAddress(targetHost, targetPort))
        }

        override fun connect(endpoint: SocketAddress?, timeout: Int) {
            super.connect(InetSocketAddress(targetHost, targetPort), timeout)
        }
    }
}
