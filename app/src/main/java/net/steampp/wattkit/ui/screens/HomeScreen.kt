package net.steampp.wattkit.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import net.steampp.wattkit.R
import net.steampp.wattkit.proxy.*
import net.steampp.wattkit.ui.UiIntents
import net.steampp.wattkit.ui.cupertino.CupertinoColors
import net.steampp.wattkit.ui.cupertino.CupertinoCell
import net.steampp.wattkit.ui.cupertino.CupertinoSection
import net.steampp.wattkit.ui.cupertino.LaneBottomSheet
import net.steampp.wattkit.ui.cupertino.LaneInlineNotice
import net.steampp.wattkit.ui.cupertino.LaneSheetAction
import net.steampp.wattkit.vpn.WattVpnService
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    isVpnRunning: Boolean,
    onToggleVpn: () -> Unit,
    onNavigateToTab: (Int) -> Unit,
    onOpenPreferences: () -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    val dnsPollutionAlerts by DnsPollutionRadar.alerts.collectAsStateWithLifecycle()
    val liveDownloadSpeed by WattVpnService.rxSpeed.collectAsStateWithLifecycle()
    val liveUploadSpeed by WattVpnService.txSpeed.collectAsStateWithLifecycle()
    val vpnStartTime by WattVpnService.startTime.collectAsStateWithLifecycle()
    val networkStatus by WattVpnService.networkStatus.collectAsStateWithLifecycle()
    val serviceStatus by WattVpnService.serviceStatus.collectAsStateWithLifecycle()
    val isSystemManaged by WattVpnService.isSystemManaged.collectAsStateWithLifecycle()
    val blocksNonVpnTraffic by WattVpnService.blocksNonVpnTraffic.collectAsStateWithLifecycle()
    val lastFailureReason by WattVpnService.lastFailureReason.collectAsStateWithLifecycle()
    val isTransitioning = WattVpnService.isTransitioningStatus(serviceStatus)
    val isFailed = !isVpnRunning && serviceStatus == WattVpnService.STATUS_FAILED

    val routingMode by RuleManager.routingMode.collectAsStateWithLifecycle()
    val dohProvider by RuleManager.dohProvider.collectAsStateWithLifecycle()
    val appSplitMode by RuleManager.appSplitMode.collectAsStateWithLifecycle()
    val selectedAppPackages by RuleManager.selectedAppPackages.collectAsStateWithLifecycle()
    val profiles by RuleManager.profiles.collectAsStateWithLifecycle()
    val activeProfileId by RuleManager.activeProfileId.collectAsStateWithLifecycle()
    val totalHits by TrafficTelemetry.totalHits.collectAsStateWithLifecycle()
    val recentConnections by TrafficTelemetry.recentConnections.collectAsStateWithLifecycle()
    val speedHistory by TrafficTelemetry.speedHistory.collectAsStateWithLifecycle()
    val dailyUsage by TrafficTelemetry.dailyUsage.collectAsStateWithLifecycle()
    val autoSwitchedModes by RuleHealth.autoSwitchedModes.collectAsStateWithLifecycle()

    var isBenchmarkingDoh by remember { mutableStateOf(false) }
    var inlineNotice by remember { mutableStateOf<String?>(null) }
    var inlineNoticeIsError by remember { mutableStateOf(false) }
    var selectedConnection by remember { mutableStateOf<ConnectionLogEntry?>(null) }

    fun showNotice(message: String, isError: Boolean = false) {
        inlineNotice = message
        inlineNoticeIsError = isError
    }

    LaunchedEffect(inlineNotice) {
        if (inlineNotice != null) {
            delay(3500L)
            inlineNotice = null
        }
    }

    val activeProfileName = remember(profiles, activeProfileId) {
        profiles.firstOrNull { it.id == activeProfileId }?.name
    }
    val acceleratedRecent = remember(recentConnections) {
        recentConnections.filter { it.strategyBadge != "直连" }
    }
    val directRecent = remember(recentConnections) {
        recentConnections.filter { it.strategyBadge == "直连" }
    }
    val acceleratedRecentBytes = remember(acceleratedRecent) {
        acceleratedRecent.sumOf { it.rxBytes + it.txBytes }
    }
    val directRecentBytes = remember(directRecent) {
        directRecent.sumOf { it.rxBytes + it.txBytes }
    }
    val enabledRuleCount by remember { derivedStateOf { RuleManager.allRules.count { it.isEnabled } } }
    val totalRuleCount by remember { derivedStateOf { RuleManager.allRules.size } }
    val appScopeLabel = remember(appSplitMode, selectedAppPackages.size) {
        when (appSplitMode) {
            AppSplitMode.ALL_APPS -> "日常应用直连"
            AppSplitMode.ONLY_SELECTED -> "白名单 ${selectedAppPackages.size} 应用"
            AppSplitMode.BYPASS_SELECTED -> "绕过 ${selectedAppPackages.size} 应用"
        }
    }
    val topTodayServices = remember(dailyUsage.ruleConnectionCounts, RuleManager.allRules.size) {
        val nameById = RuleManager.allRules.associate { it.id to it.name }
        dailyUsage.ruleConnectionCounts.entries
            .sortedByDescending { it.value }
            .take(3)
            .map { (id, count) -> (nameById[id] ?: id) to count }
    }

    LaunchedEffect(Unit) {
        while (true) {
            DnsPollutionRadar.pruneExpired()
            delay(60_000L)
        }
    }

    fun addDnsSuggestionRule(alert: DnsPollutionAlert) {
        val existing = RuleManager.snapshotRules().firstOrNull { rule ->
            rule.domains.singleOrNull()?.trim()?.trimEnd('.')?.equals(alert.host, ignoreCase = true) == true
        }
        val saved = if (RuleManager.findMatchingRule(alert.host) != null) {
            true
        } else if (existing != null) {
            RuleManager.setRuleEnabled(existing.id, true)
            true
        } else {
            RuleManager.addCustomRule(
                name = "雷达 · ${alert.host}",
                domainInput = alert.host,
                category = RuleCategory.TOOLS
            )
        }
        if (saved) {
            DnsPollutionRadar.markRuleAdded(alert.host)
            showNotice("已将 ${alert.host} 加入加速规则")
        } else {
            showNotice("规则创建失败，请检查域名", isError = true)
        }
    }

    var elapsedSeconds by remember { mutableLongStateOf(0L) }
    LaunchedEffect(isVpnRunning, vpnStartTime) {
        if (isVpnRunning && vpnStartTime > 0L) {
            while (true) {
                elapsedSeconds = (System.currentTimeMillis() - vpnStartTime) / 1000L
                delay(1000)
            }
        } else {
            elapsedSeconds = 0L
        }
    }

    val hours = elapsedSeconds / 3600
    val minutes = (elapsedSeconds % 3600) / 60
    val seconds = elapsedSeconds % 60
    val formattedDuration = if (isVpnRunning) {
        String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    } else {
        "--:--:--"
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(CupertinoColors.systemGroupedBackground)
            .padding(horizontal = 16.dp)
    ) {
        item {
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(0.5.dp, CupertinoColors.cardBorder),
                    modifier = Modifier.size(44.dp)
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_lenulane_logo),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "LenuLane",
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = CupertinoColors.label,
                        letterSpacing = (-0.5).sp
                    )
                    if (isVpnRunning) {
                        Text(
                            text = "${activeProfileName ?: "自定义规则"} · ${dohProvider.displayName.substringBefore(" ")}",
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = CupertinoColors.secondaryLabel
                        )
                    }
                }
                IconButton(onClick = onOpenPreferences) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = "打开设置",
                        tint = CupertinoColors.secondaryLabel
                    )
                }
            }
            LaneInlineNotice(message = inlineNotice, isError = inlineNoticeIsError)
            Spacer(modifier = Modifier.height(10.dp))
        }

        item {
            val title = when {
                isTransitioning -> serviceStatus
                isVpnRunning && isSystemManaged -> "系统正在管理 VPN"
                isVpnRunning -> "加速已开启"
                isFailed -> "隧道启动失败"
                else -> "网站加速已关闭"
            }
            val detail = when {
                isTransitioning -> null
                isVpnRunning -> networkStatus
                isFailed -> lastFailureReason.ifBlank { "请检查网络和 VPN 授权后重试。" }
                else -> "通过本地 VPN 加速已启用的规则。"
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.large,
                color = CupertinoColors.secondarySystemGroupedBackground,
                border = BorderStroke(1.dp, CupertinoColors.separator)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(title, style = MaterialTheme.typography.headlineSmall, color = CupertinoColors.label)
                    detail?.let {
                        Text(it, style = MaterialTheme.typography.bodyMedium,
                            color = if (isFailed) CupertinoColors.systemRed else CupertinoColors.secondaryLabel)
                    }
                    if (isVpnRunning && blocksNonVpnTraffic) {
                        Text("系统已阻止 VPN 之外的连接，被排除的应用可能无法联网。",
                            style = MaterialTheme.typography.bodyMedium, color = CupertinoColors.secondaryLabel)
                    }
                    if (isVpnRunning && autoSwitchedModes.isNotEmpty()) {
                        val first = autoSwitchedModes.entries.first()
                        val name = RuleManager.allRules.firstOrNull { it.id == first.key }?.name ?: first.key
                        Text("$name 已优先采用 ${first.value.badge}", color = CupertinoColors.secondaryLabel, fontSize = 12.sp)
                    }
                    Spacer(Modifier.height(4.dp))
                    Button(
                        onClick = onToggleVpn,
                        enabled = !isTransitioning,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = MaterialTheme.shapes.medium,
                        colors = if (isVpnRunning) ButtonDefaults.buttonColors(
                            containerColor = CupertinoColors.brandContainer,
                            contentColor = CupertinoColors.brandOnContainer
                        ) else ButtonDefaults.buttonColors()
                    ) {
                        Text(when {
                            isTransitioning -> "请稍候"
                            isVpnRunning && isSystemManaged -> "打开系统 VPN 设置"
                            isVpnRunning -> "停止加速"
                            isFailed -> "重试"
                            else -> "开启加速"
                        })
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }

        if (isVpnRunning) {
            item {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TelemetryStatColumn("运行时间", formattedDuration)
                    TelemetryStatColumn("本次命中", "$totalHits 次")
                    TelemetryStatColumn("下载", liveDownloadSpeed)
                    TelemetryStatColumn("上传", liveUploadSpeed)
                }
                Spacer(Modifier.height(16.dp))
                LaneFlowSummary(
                    acceleratedCount = acceleratedRecent.size,
                    directCount = directRecent.size,
                    acceleratedActive = acceleratedRecent.count { it.status == "ACTIVE" },
                    directActive = directRecent.count { it.status == "ACTIVE" },
                    acceleratedBytes = acceleratedRecentBytes,
                    directBytes = directRecentBytes,
                    totalRecent = recentConnections.size,
                    acceleratedLabel = activeProfileName ?: "$enabledRuleCount 组规则",
                    directLabel = if (routingMode == RoutingMode.SMART_SPLIT) appScopeLabel else "未命中规则流量",
                    speedHistory = speedHistory
                )
                Spacer(Modifier.height(16.dp))
            }
        }

        // Today's Usage Report Card (B9 / C10)
        if (dailyUsage.acceleratedBytes > 0L || dailyUsage.hits > 0L || dailyUsage.connections > 0L) {
            item {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = CupertinoColors.secondarySystemGroupedBackground,
                    border = BorderStroke(0.5.dp, CupertinoColors.cardBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "今日加速报告",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                color = CupertinoColors.label
                            )
                            Text(
                                text = dailyUsage.dayKey,
                                fontSize = 11.sp,
                                color = CupertinoColors.tertiaryLabel
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            TelemetryStatColumn("今日加速流量", formatLaneBytes(dailyUsage.acceleratedBytes))
                            TelemetryStatColumn("规则命中", "${dailyUsage.hits} 次")
                            TelemetryStatColumn("加速连接", "${dailyUsage.connections} 条")
                        }
                        if (topTodayServices.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = "常加速：" + topTodayServices.joinToString(" · ") { "${it.first} (${it.second})" },
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = CupertinoColors.secondaryLabel
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }

        if (dnsPollutionAlerts.isNotEmpty()) {
            item {
                CupertinoSection(title = "DNS 雷达", footer = "仅在本机对比已有 DNS 结果。") {
                    dnsPollutionAlerts.forEachIndexed { index, alert ->
                        if (index > 0) HorizontalDivider(color = CupertinoColors.separator)
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(alert.host, style = MaterialTheme.typography.titleMedium, color = CupertinoColors.label)
                            Text(alert.reason, style = MaterialTheme.typography.bodySmall, color = CupertinoColors.secondaryLabel)
                            Text(
                                "${alert.occurrences} 次 · ${alert.observedIps.joinToString()}",
                                style = MaterialTheme.typography.bodySmall,
                                color = CupertinoColors.tertiaryLabel
                            )
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = {
                                    NetworkDiagnostics.requestUrlDiagnosis(alert.host)
                                    onNavigateToTab(3)
                                }) { Text("运行诊断") }
                                TextButton(onClick = { addDnsSuggestionRule(alert) }) { Text("加入加速") }
                                TextButton(onClick = { DnsPollutionRadar.dismiss(alert.host) }) {
                                    Text("忽略", color = CupertinoColors.secondaryLabel)
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            CupertinoSection(title = "快捷操作", containerColor = CupertinoColors.systemGroupedBackground) {
                CupertinoCell(
                    title = if (isBenchmarkingDoh) "DNS 测速中…" else "DNS 测速优选",
                    subtitle = dohProvider.displayName.substringBefore(" "),
                    icon = Icons.Default.Speed,
                    onClick = if (isBenchmarkingDoh) null else ({
                        isBenchmarkingDoh = true
                        coroutineScope.launch {
                            try {
                                val fastest = DoHResolver.benchmarkAllProviders().entries
                                    .filter { it.value >= 0L }.minByOrNull { it.value }
                                if (fastest != null) {
                                    RuleManager.setDoHProvider(fastest.key)
                                    showNotice("已切换到 ${fastest.key.displayName} (${fastest.value} ms)")
                                } else {
                                    showNotice("DNS 测速均超时，请检查当前网络", isError = true)
                                }
                            } finally {
                                isBenchmarkingDoh = false
                            }
                        }
                    })
                )
                CupertinoCell(
                    title = "诊断网址",
                    icon = Icons.Default.Search,
                    onClick = {
                        UiIntents.requestDiagnosis("")
                        onNavigateToTab(3)
                    }
                )
                CupertinoCell(
                    title = "添加自定义规则",
                    subtitle = "已启用 $enabledRuleCount/$totalRuleCount 组规则",
                    icon = Icons.Default.AddCircleOutline,
                    onClick = {
                        UiIntents.requestAddRule()
                        onNavigateToTab(1)
                    }
                )
                CupertinoCell(
                    title = "复制当前令牌",
                    icon = Icons.Default.ContentCopy,
                    showDivider = false,
                    onClick = {
                        UiIntents.requestCopyToken()
                        onNavigateToTab(2)
                    }
                )
            }
            Spacer(Modifier.height(20.dp))
        }

        // Live Hit Activity Feed
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "最近命中动态",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = CupertinoColors.label
                )
                Text(
                    text = "全部日志 >",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = CupertinoColors.systemBlue,
                    modifier = Modifier.clickable { onNavigateToTab(3) }
                )
            }

            Surface(
                shape = RoundedCornerShape(16.dp),
                color = CupertinoColors.secondarySystemGroupedBackground,
                border = BorderStroke(0.5.dp, CupertinoColors.cardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (recentConnections.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = if (isVpnRunning) "等待加速网站访问进入..." else "开启加速后，这里会实时显示加速连接记录",
                            fontSize = 13.sp,
                            color = CupertinoColors.secondaryLabel
                        )
                    }
                } else {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        val preview = recentConnections.take(4)
                        preview.forEachIndexed { index, entry ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { selectedConnection = entry }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val dotColor = when (entry.status) {
                                    "ACTIVE" -> CupertinoColors.systemBlue
                                    "OK" -> CupertinoColors.systemGreen
                                    else -> CupertinoColors.systemRed
                                }
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(dotColor)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = entry.host,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        fontFamily = FontFamily.Monospace,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = CupertinoColors.label
                                    )
                                    Text(
                                        text = "${entry.ruleName} · ${entry.strategyBadge} -> ${entry.targetIp}",
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = CupertinoColors.secondaryLabel
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "${entry.latencyMs}ms",
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Medium,
                                    color = CupertinoColors.secondaryLabel
                                )
                            }
                            if (index < preview.size - 1) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 32.dp)
                                        .height(0.5.dp)
                                        .background(CupertinoColors.separator)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
        }
    }

    // Connection details sheet (D1)
    selectedConnection?.let { entry ->
        LaneBottomSheet(
            onDismiss = { selectedConnection = null },
            title = entry.host
        ) {
            LaneSheetAction(
                title = "命中规则与策略",
                subtitle = "${entry.ruleName} · ${entry.strategyBadge}",
                icon = Icons.Default.Bolt
            )
            LaneSheetAction(
                title = "目标地址与耗时",
                subtitle = "${entry.targetIp} · ${entry.latencyMs} ms · 状态 ${entry.status}",
                icon = Icons.Default.Dns
            )
            LaneSheetAction(
                title = "本次连接流量",
                subtitle = "下行 ${formatLaneBytes(entry.rxBytes)} · 上行 ${formatLaneBytes(entry.txBytes)}",
                icon = Icons.Default.SwapVert
            )
            Spacer(modifier = Modifier.height(6.dp))
            LaneSheetAction(
                title = "对此域名执行完整诊断",
                subtitle = "检测 DNS、TCP 与 TLS 握手详情",
                icon = Icons.Default.Search,
                onClick = {
                    val host = entry.host
                    selectedConnection = null
                    NetworkDiagnostics.requestUrlDiagnosis(host)
                    onNavigateToTab(3)
                }
            )
        }
    }
}

@Composable
private fun LaneFlowSummary(
    acceleratedCount: Int,
    directCount: Int,
    acceleratedActive: Int,
    directActive: Int,
    acceleratedBytes: Long,
    directBytes: Long,
    totalRecent: Int,
    acceleratedLabel: String,
    directLabel: String,
    speedHistory: List<SpeedSample>
) {
    Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("连接概览", style = MaterialTheme.typography.titleSmall, color = CupertinoColors.label)
            Text(
                "最近 ${totalRecent.coerceAtMost(60)} 条连接",
                fontSize = 10.sp,
                color = CupertinoColors.secondaryLabel
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        LaneFlowTrack(
            label = "加速轨",
            detail = acceleratedLabel,
            recentCount = acceleratedCount,
            activeCount = acceleratedActive,
            totalRecent = totalRecent,
            recentBytes = acceleratedBytes,
            color = CupertinoColors.brandPrimary
        )
        Spacer(modifier = Modifier.height(10.dp))
        LaneFlowTrack(
            label = "直连轨",
            detail = directLabel,
            recentCount = directCount,
            activeCount = directActive,
            totalRecent = totalRecent,
            recentBytes = directBytes,
            color = CupertinoColors.systemTeal
        )

        // 60s throughput sparkline (B9)
        if (speedHistory.size >= 2) {
            Spacer(modifier = Modifier.height(10.dp))
            ThroughputSparkline(
                samples = speedHistory,
                rxColor = CupertinoColors.brandPrimary,
                txColor = CupertinoColors.systemTeal
            )
        }
    }
}

@Composable
private fun ThroughputSparkline(
    samples: List<SpeedSample>,
    rxColor: Color,
    txColor: Color
) {
    val peakBps = remember(samples) { samples.maxOf { maxOf(it.rxBps, it.txBps) } }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "近 60 秒实时速率",
                fontSize = 10.sp,
                color = CupertinoColors.secondaryLabel
            )
            Text(
                text = "峰值 ${formatLaneBytes(peakBps)}/s",
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                color = CupertinoColors.tertiaryLabel
            )
        }
        Spacer(modifier = Modifier.height(4.dp))
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(38.dp)
        ) {
            val count = samples.size
            if (count < 2) return@Canvas
            val w = size.width
            val h = size.height
            val endMs = samples.last().timestampMs
            val yScale = peakBps.coerceAtLeast(1L).toFloat()

            val rxPath = Path()
            val rxFillPath = Path()
            val txPath = Path()

            samples.forEachIndexed { idx, sample ->
                val ageFraction = ((endMs - sample.timestampMs) / 60_000f).coerceIn(0f, 1f)
                val x = (1f - ageFraction) * w
                val rxY = h - (sample.rxBps / yScale) * (h - 4f) - 2f
                val txY = h - (sample.txBps / yScale) * (h - 4f) - 2f
                if (idx == 0) {
                    rxPath.moveTo(x, rxY)
                    rxFillPath.moveTo(x, h)
                    rxFillPath.lineTo(x, rxY)
                    txPath.moveTo(x, txY)
                } else {
                    rxPath.lineTo(x, rxY)
                    rxFillPath.lineTo(x, rxY)
                    txPath.lineTo(x, txY)
                }
                if (idx == count - 1) {
                    rxFillPath.lineTo(x, h)
                    rxFillPath.close()
                }
            }

            drawPath(
                path = rxFillPath,
                brush = Brush.verticalGradient(
                    colors = listOf(rxColor.copy(alpha = 0.22f), Color.Transparent),
                    startY = 0f,
                    endY = h
                )
            )
            drawPath(
                path = txPath,
                color = txColor.copy(alpha = 0.65f),
                style = Stroke(width = 1.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
            drawPath(
                path = rxPath,
                color = rxColor,
                style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
            )
            // Subtle baseline
            drawLine(
                color = txColor.copy(alpha = 0.20f),
                start = Offset(0f, h),
                end = Offset(w, h),
                strokeWidth = 1f
            )
        }
    }
}

@Composable
private fun LaneFlowTrack(
    label: String,
    detail: String,
    recentCount: Int,
    activeCount: Int,
    totalRecent: Int,
    recentBytes: Long,
    color: Color
) {
    val fraction = if (totalRecent > 0) {
        (recentCount.toFloat() / totalRecent.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(color)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(label, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = CupertinoColors.label)
                Spacer(modifier = Modifier.width(7.dp))
                Text(
                    detail,
                    fontSize = 10.sp,
                    color = CupertinoColors.secondaryLabel,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                "$recentCount",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                color = CupertinoColors.label
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(CupertinoColors.tertiarySystemFill)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(fraction)
                    .clip(RoundedCornerShape(2.dp))
                    .background(color)
            )

        }
        Spacer(modifier = Modifier.height(5.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                "$activeCount 活跃 · 最近 $recentCount 条",
                fontSize = 10.sp,
                color = CupertinoColors.secondaryLabel
            )
            Text(
                formatLaneBytes(recentBytes),
                fontSize = 10.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
                color = CupertinoColors.secondaryLabel
            )
        }
    }
            }
private fun formatLaneBytes(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
}

@Composable
private fun TelemetryStatColumn(label: String, value: String) {
    Column {
        Text(
            text = label,
            fontSize = 11.sp,
            maxLines = 1,
            color = CupertinoColors.secondaryLabel
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = value,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = CupertinoColors.label
        )
    }
}
