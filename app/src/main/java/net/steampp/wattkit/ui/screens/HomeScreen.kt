package net.steampp.wattkit.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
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
import net.steampp.wattkit.ui.cupertino.AppAppearance
import net.steampp.wattkit.ui.cupertino.CupertinoColors
import net.steampp.wattkit.ui.cupertino.LaneBottomSheet
import net.steampp.wattkit.ui.cupertino.LaneInlineNotice
import net.steampp.wattkit.ui.cupertino.LaneSheetAction
import net.steampp.wattkit.vpn.WattVpnService
import java.util.Locale

@Composable
fun HomeScreen(
    isVpnRunning: Boolean,
    onToggleVpn: () -> Unit,
    onNavigateToTab: (Int) -> Unit,
    onOpenPreferences: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()
    val dnsPollutionAlerts by DnsPollutionRadar.alerts.collectAsStateWithLifecycle()
    val liveDownloadSpeed by WattVpnService.rxSpeed.collectAsStateWithLifecycle()
    val liveUploadSpeed by WattVpnService.txSpeed.collectAsStateWithLifecycle()
    val vpnStartTime by WattVpnService.startTime.collectAsStateWithLifecycle()
    val networkStatus by WattVpnService.networkStatus.collectAsStateWithLifecycle()
    val serviceStatus by WattVpnService.serviceStatus.collectAsStateWithLifecycle()
    val isSystemManaged by WattVpnService.isSystemManaged.collectAsStateWithLifecycle()
    val lastFailureReason by WattVpnService.lastFailureReason.collectAsStateWithLifecycle()
    val reduceMotion by AppAppearance.reduceMotion.collectAsStateWithLifecycle()
    val isTransitioning = WattVpnService.isTransitioningStatus(serviceStatus)
    val isFailed = !isVpnRunning && serviceStatus == WattVpnService.STATUS_FAILED

    val routingMode by RuleManager.routingMode.collectAsStateWithLifecycle()
    val dohProvider by RuleManager.dohProvider.collectAsStateWithLifecycle()
    val appSplitMode by RuleManager.appSplitMode.collectAsStateWithLifecycle()
    val selectedAppPackages by RuleManager.selectedAppPackages.collectAsStateWithLifecycle()
    val profiles by RuleManager.profiles.collectAsStateWithLifecycle()
    val activeProfileId by RuleManager.activeProfileId.collectAsStateWithLifecycle()
    val totalHits by TrafficTelemetry.totalHits.collectAsStateWithLifecycle()
    val activeConns by TrafficTelemetry.activeConnectionCount.collectAsStateWithLifecycle()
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
            rule.domains.any { rawPattern ->
                val pattern = rawPattern.lowercase().trim().trimEnd('.').removePrefix("*.")
                pattern.isNotEmpty() && (
                    alert.host.equals(pattern, ignoreCase = true) ||
                        alert.host.endsWith(".$pattern", ignoreCase = true)
                )
            }
        }
        val saved = if (existing != null) {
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
                        contentDescription = "LenuLane",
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
                    Text(
                        text = if (isVpnRunning) {
                            "${activeProfileName ?: "自定义规则"} · ${dohProvider.displayName.substringBefore(" ")}"
                        } else {
                            "免 Root 轻量加速与 Steam 令牌"
                        },
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = CupertinoColors.secondaryLabel
                    )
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

        // Master Service Card
        item {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = CupertinoColors.secondarySystemGroupedBackground,
                border = BorderStroke(0.5.dp, CupertinoColors.cardBorder),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(
                                    when {
                                        isVpnRunning || isTransitioning -> CupertinoColors.brandContainer
                                        isFailed -> CupertinoColors.systemRed.copy(alpha = 0.14f)
                                        else -> CupertinoColors.systemGroupedBackground
                                    }
                                )
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(
                                        when {
                                            isVpnRunning || isTransitioning -> CupertinoColors.brandPrimary
                                            isFailed -> CupertinoColors.systemRed
                                            else -> CupertinoColors.systemGray
                                        }
                                    )
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = when {
                                    isVpnRunning && isSystemManaged -> "系统始终开启 · 运行中"
                                    isVpnRunning -> "加速运行中"
                                    isTransitioning -> serviceStatus
                                    isFailed -> "启动失败"
                                    else -> "待命中"
                                },
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = when {
                                    isVpnRunning || isTransitioning -> CupertinoColors.brandOnContainer
                                    isFailed -> CupertinoColors.systemRed
                                    else -> CupertinoColors.secondaryLabel
                                }
                            )
                        }

                        if (isVpnRunning) {
                            Text(
                                text = networkStatus,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Medium,
                                color = CupertinoColors.brandPrimary
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    Text(
                        text = when {
                            isVpnRunning && isSystemManaged -> "系统始终开启管理中"
                            isVpnRunning -> "双路径加速已开启"
                            isTransitioning -> "$serviceStatus…"
                            isFailed -> "隧道启动失败"
                            else -> "一键开启网站加速"
                        },
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = CupertinoColors.label
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    Text(
                        text = when {
                            isVpnRunning ->
                                "已启用 $enabledRuleCount/$totalRuleCount 组规则 · 活跃连接 $activeConns · 其他应用不受影响"
                            isFailed && lastFailureReason.isNotBlank() ->
                                lastFailureReason
                            isTransitioning ->
                                "正在切换本地加速隧道，请稍候…"
                            else ->
                                "Steam 社区、Pixiv、GitHub 打不开时一键开启，微信和日常国内网站始终直连不受影响。"
                        },
                        fontSize = 13.sp,
                        color = if (isFailed) CupertinoColors.systemRed else CupertinoColors.secondaryLabel,
                        lineHeight = 19.sp
                    )

                    if (autoSwitchedModes.isNotEmpty() && isVpnRunning) {
                        Spacer(modifier = Modifier.height(8.dp))
                        val firstEntry = autoSwitchedModes.entries.first()
                        val ruleName = RuleManager.allRules.firstOrNull { it.id == firstEntry.key }?.name ?: firstEntry.key
                        Text(
                            text = "已为 $ruleName 自动优先采用 ${firstEntry.value.badge}",
                            fontSize = 11.sp,
                            color = CupertinoColors.brandPrimary
                        )
                    }

                    Spacer(modifier = Modifier.height(14.dp))

                    // Lane Flow + 60s Sparkline
                    LaneFlowCard(
                        isVpnRunning = isVpnRunning,
                        reduceMotion = reduceMotion,
                        acceleratedCount = acceleratedRecent.size,
                        directCount = directRecent.size,
                        acceleratedActive = acceleratedRecent.count { it.status == "ACTIVE" },
                        directActive = directRecent.count { it.status == "ACTIVE" },
                        acceleratedBytes = acceleratedRecentBytes,
                        directBytes = directRecentBytes,
                        totalRecent = recentConnections.size,
                        acceleratedLabel = "${activeProfileName ?: "$enabledRuleCount 组规则"} · ${dohProvider.displayName.substringBefore(" ")}",
                        directLabel = if (routingMode == RoutingMode.SMART_SPLIT) appScopeLabel else "未命中规则流量",
                        speedHistory = speedHistory
                    )

                    Spacer(modifier = Modifier.height(14.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        TelemetryStatColumn("运行时间", formattedDuration)
                        TelemetryStatColumn("本次命中", "$totalHits 次")
                        TelemetryStatColumn("下载", if (isVpnRunning) liveDownloadSpeed else "0 B/s")
                        TelemetryStatColumn("上传", if (isVpnRunning) liveUploadSpeed else "0 B/s")
                    }

                    Spacer(modifier = Modifier.height(18.dp))

                    val interactionSource = remember { MutableInteractionSource() }
                    val isPressed by interactionSource.collectIsPressedAsState()
                    val buttonScale by animateFloatAsState(
                        targetValue = if (isPressed) 0.96f else 1.0f,
                        animationSpec = spring(dampingRatio = 0.8f, stiffness = 400f),
                        label = "btn_scale"
                    )

                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = if (isVpnRunning || isTransitioning) CupertinoColors.brandContainer else CupertinoColors.brandPrimary,
                        border = if (isVpnRunning || isTransitioning) BorderStroke(1.dp, CupertinoColors.brandSecondary) else null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp)
                            .scale(buttonScale)
                            .clickable(
                                interactionSource = interactionSource,
                                indication = null,
                                enabled = !isTransitioning,
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    onToggleVpn()
                                }
                            )
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 13.dp, horizontal = 16.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (isVpnRunning && isSystemManaged) Icons.Default.Settings else Icons.Default.PowerSettingsNew,
                                contentDescription = null,
                                tint = if (isVpnRunning || isTransitioning) CupertinoColors.brandOnContainer else CupertinoColors.onBrandPrimary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = when {
                                    isTransitioning -> "$serviceStatus…"
                                    isVpnRunning && isSystemManaged -> "在系统设置中管理 VPN"
                                    isVpnRunning -> "停止加速"
                                    isFailed -> "重试开启加速"
                                    else -> "开启加速"
                                },
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (isVpnRunning || isTransitioning) CupertinoColors.brandOnContainer else CupertinoColors.onBrandPrimary
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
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

        // Passive DNS pollution radar suggestions
        if (dnsPollutionAlerts.isNotEmpty()) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    dnsPollutionAlerts.forEach { alert ->
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = CupertinoColors.secondarySystemGroupedBackground,
                            border = BorderStroke(0.5.dp, CupertinoColors.cardBorder),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.Warning,
                                        contentDescription = null,
                                        tint = CupertinoColors.systemOrange,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(7.dp))
                                    Text(
                                        text = "检测到疑似 DNS 异常",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = CupertinoColors.label
                                    )
                                }
                                Spacer(modifier = Modifier.height(7.dp))
                                Text(
                                    text = alert.host,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = CupertinoColors.label
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = alert.reason,
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    color = CupertinoColors.secondaryLabel
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = "上游返回：${alert.observedIps.joinToString()} · 已观察 ${alert.occurrences} 次（仅本地检测，不上传域名）",
                                    fontSize = 10.sp,
                                    lineHeight = 14.sp,
                                    color = CupertinoColors.tertiaryLabel
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    TextButton(onClick = { DnsPollutionRadar.dismiss(alert.host) }) {
                                        Text("忽略", color = CupertinoColors.secondaryLabel)
                                    }
                                    TextButton(
                                        onClick = {
                                            NetworkDiagnostics.requestUrlDiagnosis(alert.host)
                                            onNavigateToTab(3)
                                        }
                                    ) {
                                        Text("诊断", color = CupertinoColors.systemBlue)
                                    }
                                    TextButton(onClick = { addDnsSuggestionRule(alert) }) {
                                        Text("加入加速", color = CupertinoColors.brandPrimary, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }

        // Section: Actionable Shortcuts (A9 — 4 distinct one-step actions)
        item {
            Text(
                text = "快捷操作",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = CupertinoColors.label,
                modifier = Modifier.padding(start = 4.dp, bottom = 10.dp)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ShortcutCard(
                    title = if (isBenchmarkingDoh) "测速中..." else "DNS 测速优选",
                    subtitle = "当前 ${dohProvider.displayName.substringBefore(" ")}",
                    icon = Icons.Default.Speed,
                    iconBgColor = CupertinoColors.brandPrimary,
                    iconTint = CupertinoColors.onBrandPrimary,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        if (!isBenchmarkingDoh) {
                            isBenchmarkingDoh = true
                            coroutineScope.launch {
                                val scores = DoHResolver.benchmarkAllProviders()
                                isBenchmarkingDoh = false
                                val fastest = scores.entries.filter { it.value >= 0L }.minByOrNull { it.value }
                                if (fastest != null) {
                                    RuleManager.setDoHProvider(fastest.key)
                                    showNotice("已优选 ${fastest.key.displayName} (${fastest.value}ms)")
                                } else {
                                    showNotice("DNS 测速均超时，请检查当前网络", isError = true)
                                }
                            }
                        }
                    }
                )

                ShortcutCard(
                    title = "打不开？诊断一下",
                    subtitle = "检测任意网址并生成规则",
                    icon = Icons.Default.Search,
                    iconBgColor = CupertinoColors.systemTeal,
                    iconTint = CupertinoColors.onBrandSecondary,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        UiIntents.requestDiagnosis("")
                        onNavigateToTab(3)
                    }
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                ShortcutCard(
                    title = "添加自定义规则",
                    subtitle = "已启用 $enabledRuleCount/$totalRuleCount 组规则",
                    icon = Icons.Default.AddCircleOutline,
                    iconBgColor = CupertinoColors.brandSecondary,
                    iconTint = CupertinoColors.onBrandSecondary,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        UiIntents.requestAddRule()
                        onNavigateToTab(1)
                    }
                )

                ShortcutCard(
                    title = "复制当前令牌",
                    subtitle = "直达 Steam 令牌一键复制",
                    icon = Icons.Default.ContentCopy,
                    iconBgColor = CupertinoColors.systemOrange,
                    iconTint = Color.White,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        UiIntents.requestCopyToken()
                        onNavigateToTab(2)
                    }
                )
            }

            Spacer(modifier = Modifier.height(20.dp))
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

            Spacer(modifier = Modifier.height(120.dp))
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
private fun LaneFlowCard(
    isVpnRunning: Boolean,
    reduceMotion: Boolean,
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
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = CupertinoColors.systemGroupedBackground,
        border = BorderStroke(0.5.dp, CupertinoColors.cardBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "LANE FLOW",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp,
                    color = CupertinoColors.secondaryLabel
                )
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
                isVpnRunning = isVpnRunning,
                reduceMotion = reduceMotion,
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
                isVpnRunning = isVpnRunning,
                reduceMotion = reduceMotion,
                color = CupertinoColors.brandSecondary
            )

            // 60s throughput sparkline (B9)
            if (isVpnRunning && speedHistory.size >= 2) {
                Spacer(modifier = Modifier.height(10.dp))
                ThroughputSparkline(
                    samples = speedHistory,
                    rxColor = CupertinoColors.brandPrimary,
                    txColor = CupertinoColors.brandSecondary
                )
            }
        }
    }
}

@Composable
private fun ThroughputSparkline(
    samples: List<SpeedSample>,
    rxColor: Color,
    txColor: Color
) {
    val peakBps = remember(samples) {
        samples.maxOfOrNull { maxOf(it.rxBps, it.txBps) }?.coerceAtLeast(1024L) ?: 1024L
    }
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
            val stepX = w / (count - 1).toFloat()

            val rxPath = Path()
            val rxFillPath = Path()
            val txPath = Path()

            samples.forEachIndexed { idx, sample ->
                val x = idx * stepX
                val rxY = h - (sample.rxBps.toFloat() / peakBps.toFloat()).coerceIn(0f, 1f) * (h - 4f) - 2f
                val txY = h - (sample.txBps.toFloat() / peakBps.toFloat()).coerceIn(0f, 1f) * (h - 4f) - 2f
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
    isVpnRunning: Boolean,
    reduceMotion: Boolean,
    color: Color
) {
    val targetFraction = if (totalRecent > 0) {
        (recentCount.toFloat() / totalRecent.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val fraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = spring(dampingRatio = 0.9f, stiffness = 260f),
        label = "lane_fraction"
    )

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
                color = color
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(10.dp)
                .clip(CircleShape)
                .background(CupertinoColors.secondarySystemGroupedBackground)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(fraction)
                    .clip(CircleShape)
                    .background(color.copy(alpha = 0.24f))
            )
            if (isVpnRunning && activeCount > 0 && !reduceMotion) {
                val transition = rememberInfiniteTransition(label = "lane_live_flow")
                val phase by transition.animateFloat(
                    initialValue = 0f,
                    targetValue = 1f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(durationMillis = 1800, easing = LinearEasing)
                    ),
                    label = "lane_live_phase"
                )
                val dotCount = activeCount.coerceAtMost(3)
                repeat(dotCount) { index ->
                    val position = (phase + index.toFloat() / dotCount.toFloat()) % 1f
                    Box(
                        modifier = Modifier
                            .offset(x = (maxWidth - 6.dp) * position)
                            .size(6.dp)
                            .align(Alignment.CenterStart)
                            .background(color, CircleShape)
                    )
                }
            }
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

@Composable
fun ShortcutCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    iconBgColor: Color,
    modifier: Modifier = Modifier,
    iconTint: Color = Color.White,
    onClick: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.95f else 1.0f,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 500f),
        label = "shortcut_press"
    )

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = CupertinoColors.secondarySystemGroupedBackground,
        border = BorderStroke(0.5.dp, CupertinoColors.cardBorder),
        modifier = modifier
            .heightIn(min = 104.dp)
            .scale(scale)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                }
            )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(iconBgColor),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = iconTint,
                    modifier = Modifier.size(18.dp)
                )
            }

            Spacer(modifier = Modifier.height(14.dp))

            Column {
                Text(
                    text = title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = CupertinoColors.label
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = CupertinoColors.secondaryLabel
                )
            }
        }
    }
}
