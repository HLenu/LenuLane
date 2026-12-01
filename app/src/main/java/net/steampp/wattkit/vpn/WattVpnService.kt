package net.steampp.wattkit.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.TrafficStats
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.Process
import android.util.Log
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.steampp.wattkit.MainActivity
import net.steampp.wattkit.R
import net.steampp.wattkit.proxy.AppSplitMode
import net.steampp.wattkit.proxy.DoHResolver
import net.steampp.wattkit.proxy.LocalProxyServer
import net.steampp.wattkit.proxy.DailyUsageStore
import net.steampp.wattkit.proxy.RoutingMode
import net.steampp.wattkit.proxy.RuleHealth
import net.steampp.wattkit.proxy.RuleManager
import net.steampp.wattkit.proxy.TrafficTelemetry
import androidx.core.app.NotificationCompat
import java.net.Inet4Address
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

class WattVpnService : VpnService() {
    private val tag = "WattVpnService"
    private val lifecycleLock = Any()
    private val notificationLock = Any()
    private val networkStateLock = Any()

    private var vpnInterface: ParcelFileDescriptor? = null
    private var tunEngine: TunPacketEngine? = null
    private var proxyServer: LocalProxyServer? = null
    private var fakeIpPool: FakeIpPool? = null
    private var smartDnsEngine: SmartDnsEngine? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private val physicalNetworks = ConcurrentHashMap<Network, NetworkCapabilities>()
    @Volatile
    private var currentUnderlyingNetwork: Network? = null

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var trafficJob: Job? = null
    @Volatile private var startedBySystem = false
    @Volatile private var foregroundStarted = false
    @Volatile private var failureReason = ""
    private var lastNotificationUpdateMs = 0L
    private var lastNotificationSignature = ""

    companion object {
        const val ACTION_START = "net.steampp.wattkit.vpn.START"
        const val ACTION_STOP = "net.steampp.wattkit.vpn.STOP"
        const val ACTION_RESTART = "net.steampp.wattkit.vpn.RESTART"
        const val EXTRA_APP_REQUEST = "net.steampp.wattkit.vpn.extra.APP_REQUEST"

        const val STATUS_IDLE = "未启动"
        const val STATUS_STARTING = "正在启动"
        const val STATUS_ESTABLISHING = "正在建立隧道"
        const val STATUS_RUNNING = "运行中"
        const val STATUS_STOPPING = "正在停止"
        const val STATUS_FAILED = "启动失败"

        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "wattkit_vpn_channel"
        private const val STOP_REQUEST_CODE = 1002
        private const val RESTART_REQUEST_CODE = 1003
        private const val RUNNING_NOTIFICATION_MIN_INTERVAL_MS = 3000L

        private val _isRunning = MutableStateFlow(false)
        val isRunning = _isRunning.asStateFlow()

        private val _serviceStatus = MutableStateFlow(STATUS_IDLE)
        val serviceStatus = _serviceStatus.asStateFlow()

        private val _lastFailureReason = MutableStateFlow("")
        val lastFailureReason = _lastFailureReason.asStateFlow()

        private val _isSystemManaged = MutableStateFlow(false)
        val isSystemManaged = _isSystemManaged.asStateFlow()

        fun isTransitioningStatus(status: String): Boolean =
            status == STATUS_STARTING || status == STATUS_ESTABLISHING || status == STATUS_STOPPING

        private val _startTime = MutableStateFlow(0L)
        val startTime = _startTime.asStateFlow()

        private val _rxSpeed = MutableStateFlow("0.0 KB/s")
        val rxSpeed = _rxSpeed.asStateFlow()

        private val _txSpeed = MutableStateFlow("0.0 KB/s")
        val txSpeed = _txSpeed.asStateFlow()

        private val _networkStatus = MutableStateFlow("未启动")
        val networkStatus = _networkStatus.asStateFlow()

        private val _dnsCacheHits = MutableStateFlow(0L)
        val dnsCacheHits = _dnsCacheHits.asStateFlow()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val appRequested = intent?.getBooleanExtra(EXTRA_APP_REQUEST, false) == true
        return when (intent?.action) {
            ACTION_START -> {
                startedBySystem = !appRequested
                startVpn()
                if (_isRunning.value && _isSystemManaged.value) START_STICKY else START_NOT_STICKY
            }
            ACTION_STOP -> {
                startedBySystem = false
                stopVpn(stopService = true)
                START_NOT_STICKY
            }
            ACTION_RESTART -> {
                if (appRequested) {
                    startedBySystem = false
                }
                if (_isRunning.value) stopVpn(stopService = false)
                startVpn()
                if (_isRunning.value && _isSystemManaged.value) START_STICKY else START_NOT_STICKY
            }
            else -> {
                // Android starts an unmarked VpnService instance for Always-on VPN.
                // App-originated starts carry EXTRA_APP_REQUEST so they can be distinguished.
                startedBySystem = !appRequested
                if (startedBySystem) {
                    startVpn()
                    if (_isRunning.value) START_STICKY else START_NOT_STICKY
                } else {
                    Log.w(tag, "Ignoring unrecognized app-originated service action: ${intent?.action}")
                    START_NOT_STICKY
                }
            }
        }
    }

    private fun startVpn() {
        synchronized(lifecycleLock) {
            if (_isRunning.value) return
            val mode = RuleManager.routingMode.value
            failureReason = ""
            _lastFailureReason.value = ""
            _isSystemManaged.value = startedBySystem ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && isAlwaysOn())
            _serviceStatus.value = STATUS_STARTING
            Log.i(tag, "Starting WattKit VPN Service (mode=$mode, systemManaged=${_isSystemManaged.value})...")

            try {
                createNotificationChannel()
                synchronized(notificationLock) {
                    val notification = createNotification()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                    } else {
                        startForeground(NOTIFICATION_ID, notification)
                    }
                    foregroundStarted = true
                    lastNotificationUpdateMs = System.currentTimeMillis()
                    lastNotificationSignature = ""
                }

                // Bind DoH resolver protection callbacks so HTTPS DoH queries bypass tun0
                DoHResolver.setVpnProtectCallbacks(
                    tcpProtect = { sock -> protect(sock) },
                    udpProtect = { sock -> protect(sock) }
                )

                // 1. Initialize in-process Fake-IP pool & Smart DNS engine
                val pool = FakeIpPool().also { fakeIpPool = it }
                val dnsEngine = SmartDnsEngine(
                    fakeIpPool = pool,
                    protectUdp = { sock -> protect(sock) }
                ).also { smartDnsEngine = it }

                // 2. Seed physical DNS servers and underlying network BEFORE establishing TUN
                seedInitialPhysicalNetwork(dnsEngine)
                registerPhysicalNetworkCallback(dnsEngine)

                // 3. Configure and establish TUN interface (10.0.0.1 virtual DNS)
                _serviceStatus.value = STATUS_ESTABLISHING
                updateNotification(force = true)
                vpnInterface = configureAndEstablishTun(mode)
                if (vpnInterface == null) {
                    throw IllegalStateException("系统未授权或无法建立 VPN 隧道")
                }

                // 4. Start in-process pure-Kotlin TUN packet engine
                tunEngine = TunPacketEngine(
                    vpnInterface = vpnInterface!!,
                    smartDnsEngine = dnsEngine,
                    fakeIpPool = pool,
                    protectTcp = { sock -> protect(sock) },
                    protectUdp = { sock -> protect(sock) }
                ).apply { start() }

                // 5. Start local SOCKS5/HTTP CONNECT listener for auxiliary/manual tools
                proxyServer = LocalProxyServer(port = 28282, vpnService = this).apply {
                    start()
                }

                _startTime.value = System.currentTimeMillis()
                _isRunning.value = true
                _serviceStatus.value = STATUS_RUNNING
                TrafficTelemetry.clearSpeedHistory()
                TrafficTelemetry.attachUsageStore(DailyUsageStore(PrefsUsagePersistence(this)))
                startTrafficMonitor()
                updateNotification(force = true)
                Log.i(tag, "WattKit VPN started cleanly with in-process TunPacketEngine ($mode)")
            } catch (e: Exception) {
                Log.e(tag, "Failed to start VPN", e)
                stopVpn(stopService = false)
                val reason = e.message?.take(120).orEmpty().ifBlank { e.javaClass.simpleName }
                failureReason = reason
                _lastFailureReason.value = reason
                _isSystemManaged.value = false
                _serviceStatus.value = STATUS_FAILED
                synchronized(notificationLock) {
                    if (foregroundStarted) {
                        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                        manager.notify(NOTIFICATION_ID, createNotification())
                        stopForeground(STOP_FOREGROUND_DETACH)
                        foregroundStarted = false
                        lastNotificationSignature = ""
                    }
                }
                stopSelf()
            }
        }
    }

    private fun configureAndEstablishTun(mode: RoutingMode): ParcelFileDescriptor? {
        val builder = Builder()
            .setSession("LenuLane")
            .addAddress("10.0.0.2", 24)
            .addDnsServer("10.0.0.1")
            .setMtu(1500)

        when (mode) {
            RoutingMode.SMART_SPLIT -> {
                // Only intercept virtual DNS (10.0.0.1/32) and Fake-IP subnet (198.18.0.0/15).
                // Unmatched domains receive real public IPs and bypass tun0 over physical Wi-Fi/5G.
                builder.addRoute("10.0.0.1", 32)
                builder.addRoute("198.18.0.0", 15)
            }
            RoutingMode.GLOBAL_TUN -> {
                builder.addRoute("0.0.0.0", 0)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        // Per-App Split Tunneling (rethink-app / Intra pattern)
        val splitMode = RuleManager.appSplitMode.value
        val selectedPkgs = RuleManager.selectedAppPackages.value.filter { it != packageName }
        when (splitMode) {
            AppSplitMode.ONLY_SELECTED -> {
                var addedCount = 0
                for (pkg in selectedPkgs) {
                    try {
                        builder.addAllowedApplication(pkg)
                        addedCount++
                    } catch (_: Exception) {}
                }
                if (addedCount == 0) {
                    try {
                        builder.addDisallowedApplication(packageName)
                    } catch (_: Exception) {}
                }
            }
            AppSplitMode.BYPASS_SELECTED -> {
                try {
                    builder.addDisallowedApplication(packageName)
                } catch (_: Exception) {}
                for (pkg in selectedPkgs) {
                    try {
                        builder.addDisallowedApplication(pkg)
                    } catch (_: Exception) {}
                }
            }
            AppSplitMode.ALL_APPS -> {
                try {
                    builder.addDisallowedApplication(packageName)
                } catch (_: Exception) {}
            }
        }

        return builder.establish()
    }

    private fun seedInitialPhysicalNetwork(dnsEngine: SmartDnsEngine) {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        @Suppress("DEPRECATION")
        val networks = cm.allNetworks
        var preferred: Network? = null
        val collectedDns = mutableListOf<String>()

        for (net in networks) {
            val caps = cm.getNetworkCapabilities(net) ?: continue
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue
            if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue
            physicalNetworks[net] = caps
            if (preferred == null || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                preferred = net
            }
            cm.getLinkProperties(net)?.let { lp ->
                collectedDns.addAll(extractIpv4Dns(lp))
            }
        }

        if (collectedDns.isNotEmpty()) {
            dnsEngine.updateUpstreamServers(collectedDns)
        }
        currentUnderlyingNetwork = preferred
        if (preferred != null) {
            setUnderlyingNetworks(arrayOf(preferred))
            _networkStatus.value = formatNetworkLabel(physicalNetworks[preferred])
        } else {
            _networkStatus.value = "物理网络就绪"
        }
    }

    private fun registerPhysicalNetworkCallback(dnsEngine: SmartDnsEngine) {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        unregisterNetworkCallbackLocked()

        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = cm.getNetworkCapabilities(network) ?: return
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return
                physicalNetworks[network] = caps
                applyPhysicalNetworkChange(cm, dnsEngine)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return
                physicalNetworks[network] = networkCapabilities
                applyPhysicalNetworkChange(cm, dnsEngine)
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                val caps = cm.getNetworkCapabilities(network) ?: return
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return
                val active = currentUnderlyingNetwork
                if (active == null || active == network) {
                    dnsEngine.updateUpstreamServers(extractIpv4Dns(linkProperties))
                }
            }

            override fun onLost(network: Network) {
                synchronized(networkStateLock) {
                    physicalNetworks.remove(network)
                    if (physicalNetworks.isEmpty()) {
                        currentUnderlyingNetwork = null
                        _networkStatus.value = "等待物理网络恢复..."
                        setUnderlyingNetworks(null)
                        return
                    }
                }
                applyPhysicalNetworkChange(cm, dnsEngine)
            }
        }

        networkCallback = cb
        try {
            cm.registerNetworkCallback(request, cb)
        } catch (e: Exception) {
            Log.w(tag, "Failed to register physical network callback: ${e.message}")
        }
    }

    private fun applyPhysicalNetworkChange(cm: ConnectivityManager, dnsEngine: SmartDnsEngine) {
        synchronized(networkStateLock) {
            val activeEntry = physicalNetworks.entries.firstOrNull {
                it.value.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            } ?: physicalNetworks.entries.firstOrNull()

            if (activeEntry != null) {
                val net = activeEntry.key
                val networkChanged = net != currentUnderlyingNetwork
                if (networkChanged) {
                    currentUnderlyingNetwork = net
                    setUnderlyingNetworks(arrayOf(net))
                    DoHResolver.clearCache()
                    dnsEngine.clearCache()
                    // Learned split modes and failure streaks belong to the previous network.
                    RuleHealth.onNetworkChanged()
                }
                cm.getLinkProperties(net)?.let { lp ->
                    dnsEngine.updateUpstreamServers(extractIpv4Dns(lp))
                }
                _networkStatus.value = formatNetworkLabel(activeEntry.value)
            }
        }
    }

    private fun unregisterNetworkCallbackLocked() {
        val cb = networkCallback ?: return
        networkCallback = null
        try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            cm.unregisterNetworkCallback(cb)
        } catch (_: Exception) {}
        physicalNetworks.clear()
        currentUnderlyingNetwork = null
    }

    private fun extractIpv4Dns(lp: LinkProperties): List<String> =
        lp.dnsServers.filterIsInstance<Inet4Address>()
            .mapNotNull { it.hostAddress }
            .filter { it != "10.0.0.1" && !it.startsWith("127.") }

    private fun formatNetworkLabel(caps: NetworkCapabilities?): String {
        if (caps == null) return "物理网络已连接"
        return when {
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi 物理网络正常"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "蜂窝数据网络正常"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "以太网连接正常"
            else -> "物理网络已连接"
        }
    }

    private fun stopVpn(stopService: Boolean, preserveFailureState: Boolean = false) {
        synchronized(lifecycleLock) {
            val keepFailed = preserveFailureState &&
                !_isRunning.value &&
                _serviceStatus.value == STATUS_FAILED

            Log.i(tag, "Stopping WattKit VPN Service...")
            if (!keepFailed) {
                _serviceStatus.value = STATUS_STOPPING
                updateNotification(force = true)
            }

            _isRunning.value = false
            trafficJob?.cancel()
            trafficJob = null
            TrafficTelemetry.flushDailyUsage()
            TrafficTelemetry.clearSpeedHistory()
            _startTime.value = 0L
            _rxSpeed.value = "0.0 KB/s"
            _txSpeed.value = "0.0 KB/s"
            _networkStatus.value = STATUS_IDLE
            _dnsCacheHits.value = 0L

            unregisterNetworkCallbackLocked()
            DoHResolver.setVpnProtectCallbacks(null, null)

            try { tunEngine?.stop() } catch (_: Exception) {}
            tunEngine = null

            try { proxyServer?.stop() } catch (_: Exception) {}
            proxyServer = null

            fakeIpPool?.clear()
            fakeIpPool = null
            smartDnsEngine = null

            try { vpnInterface?.close() } catch (_: Exception) {}
            vpnInterface = null

            if (!keepFailed) {
                _serviceStatus.value = STATUS_IDLE
                failureReason = ""
                _lastFailureReason.value = ""
            }
            if (stopService) {
                synchronized(notificationLock) {
                    if (foregroundStarted) {
                        foregroundStarted = false
                        lastNotificationSignature = ""
                        stopForeground(STOP_FOREGROUND_REMOVE)
                    }
                }
                _isSystemManaged.value = false
                stopSelf()
            } else if (preserveFailureState) {
                synchronized(notificationLock) {
                    if (foregroundStarted) {
                        foregroundStarted = false
                        lastNotificationSignature = ""
                        stopForeground(STOP_FOREGROUND_REMOVE)
                    }
                }
                _isSystemManaged.value = false
            }
        }
    }

    override fun onDestroy() {
        stopVpn(stopService = false, preserveFailureState = true)
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onRevoke() {
        Log.w(tag, "VPN permission revoked by system, shutting down")
        stopVpn(stopService = true)
    }

    private fun startTrafficMonitor() {
        trafficJob?.cancel()
        val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager
        trafficJob = serviceScope.launch {
            val myUid = Process.myUid()
            var prevUidRx = TrafficStats.getUidRxBytes(myUid).coerceAtLeast(0L)
            var prevUidTx = TrafficStats.getUidTxBytes(myUid).coerceAtLeast(0L)
            var prevProxyRx = LocalProxyServer.totalRxBytes.get()
            var prevProxyTx = LocalProxyServer.totalTxBytes.get()

            while (_isRunning.value) {
                val interactive = powerManager?.isInteractive ?: true
                val intervalMs = if (interactive) 1000L else 5000L
                delay(intervalMs)
                if (!_isRunning.value) break
                val currUidRx = TrafficStats.getUidRxBytes(myUid).coerceAtLeast(0L)
                val currUidTx = TrafficStats.getUidTxBytes(myUid).coerceAtLeast(0L)
                val currProxyRx = LocalProxyServer.totalRxBytes.get()
                val currProxyTx = LocalProxyServer.totalTxBytes.get()

                val deltaUidRx = if (currUidRx >= prevUidRx) currUidRx - prevUidRx else 0L
                val deltaUidTx = if (currUidTx >= prevUidTx) currUidTx - prevUidTx else 0L
                val deltaProxyRx = if (currProxyRx >= prevProxyRx) currProxyRx - prevProxyRx else 0L
                val deltaProxyTx = if (currProxyTx >= prevProxyTx) currProxyTx - prevProxyTx else 0L

                val seconds = intervalMs / 1000.0
                val deltaRx = (maxOf(deltaUidRx, deltaProxyRx) / seconds).toLong()
                val deltaTx = (maxOf(deltaUidTx, deltaProxyTx) / seconds).toLong()

                _rxSpeed.value = formatSpeed(deltaRx)
                _txSpeed.value = formatSpeed(deltaTx)
                TrafficTelemetry.recordSpeedSample(deltaRx, deltaTx)
                TrafficTelemetry.flushDailyUsage()
                _dnsCacheHits.value = smartDnsEngine?.cacheHits?.get() ?: 0L
                updateNotification(force = false)

                prevUidRx = currUidRx
                prevUidTx = currUidTx
                prevProxyRx = currProxyRx
                prevProxyTx = currProxyTx
            }
        }
    }

    private fun formatSpeed(bytesPerSec: Long): String {
        return when {
            bytesPerSec < 1024 -> "$bytesPerSec B/s"
            bytesPerSec < 1024 * 1024 -> String.format(Locale.US, "%.1f KB/s", bytesPerSec / 1024.0)
            bytesPerSec < 1024 * 1024 * 1024 -> String.format(Locale.US, "%.1f MB/s", bytesPerSec / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.1f GB/s", bytesPerSec / (1024.0 * 1024.0 * 1024.0))
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.vpn_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.vpn_channel_desc)
                setShowBadge(false)
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun notificationContentFor(status: String, mode: RoutingMode): String = when (status) {
        STATUS_STARTING -> "正在初始化本地分流引擎…"
        STATUS_ESTABLISHING -> "正在建立本地 VPN 隧道…"
        STATUS_RUNNING -> "${mode.displayName} · ↓ ${_rxSpeed.value} ↑ ${_txSpeed.value} · 命中 ${TrafficTelemetry.totalHits.value}"
        STATUS_STOPPING -> "正在释放隧道和网络资源…"
        STATUS_FAILED -> failureReason.ifBlank { "VPN 启动失败，请打开应用查看详情" }
        else -> "服务未运行"
    }

    private fun createNotification(): Notification {
        val status = _serviceStatus.value
        val mode = RuleManager.routingMode.value
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val content = notificationContentFor(status, mode)

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("LenuLane · $status")
            .setContentText(content)
            .setSubText(if (_isSystemManaged.value) "由系统始终开启 VPN 管理" else "本地双路径加速")
            .setSmallIcon(R.drawable.ic_stat_lenulane)
            .setContentIntent(openIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setOngoing(status != STATUS_FAILED)
            .setAutoCancel(status == STATUS_FAILED)

        // Android controls Always-on VPN lifecycle; do not offer manual disconnect/restart actions
        // for a service instance started by the system.
        if (!_isSystemManaged.value && status != STATUS_FAILED && status != STATUS_STOPPING) {
            if (status == STATUS_RUNNING) {
                val restartIntent = PendingIntent.getService(
                    this,
                    RESTART_REQUEST_CODE,
                    Intent(this, WattVpnService::class.java).apply {
                        action = ACTION_RESTART
                        putExtra(EXTRA_APP_REQUEST, true)
                    },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                builder.addAction(R.drawable.ic_stat_lenulane, "重建隧道", restartIntent)
            }
            val stopIntent = PendingIntent.getService(
                this,
                STOP_REQUEST_CODE,
                Intent(this, WattVpnService::class.java).apply { action = ACTION_STOP },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            builder.addAction(R.drawable.ic_stat_lenulane, "停止", stopIntent)
        }
        if (status == STATUS_FAILED) builder.setTimeoutAfter(15_000L)
        return builder.build()
    }

    private fun updateNotification(force: Boolean = false) {
        synchronized(notificationLock) {
            if (!foregroundStarted) return
            val status = _serviceStatus.value
            val mode = RuleManager.routingMode.value
            val content = notificationContentFor(status, mode)
            val signature = "$status|${_isSystemManaged.value}|$content"
            val now = System.currentTimeMillis()
            if (!force && status == STATUS_RUNNING) {
                if (signature == lastNotificationSignature) return
                if (now - lastNotificationUpdateMs < RUNNING_NOTIFICATION_MIN_INTERVAL_MS) return
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.notify(NOTIFICATION_ID, createNotification())
            lastNotificationUpdateMs = now
            lastNotificationSignature = signature
        }
    }
}
