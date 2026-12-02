package net.steampp.wattkit.ui.screens

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.steampp.wattkit.proxy.*
import net.steampp.wattkit.ui.UiIntents
import net.steampp.wattkit.ui.cupertino.*
import net.steampp.wattkit.vpn.WattVpnService
import java.util.Locale

private data class InstalledAppEntry(
    val packageName: String,
    val label: String,
    val isSystemApp: Boolean,
    val isRecommended: Boolean,
    val icon: ImageBitmap?
)

private val RECOMMENDED_PACKAGE_PREFIXES = listOf(
    "com.valvesoftware.android.steam",
    "jp.pxv.android",
    "com.discord",
    "com.github.android",
    "tv.twitch.android",
    "com.spotify.music",
    "com.epicgames.",
    "com.ea.",
    "com.ubisoft.",
    "com.microsoft.skydrive"
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AccelerationScreen(
    isVpnRunning: Boolean,
    onToggleVpn: () -> Unit,
    onRestartVpn: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()
    val rules = RuleManager.allRules
    val profiles by RuleManager.profiles.collectAsStateWithLifecycle()
    val activeProfileId by RuleManager.activeProfileId.collectAsStateWithLifecycle()
    val routingMode by RuleManager.routingMode.collectAsStateWithLifecycle()
    val dohProvider by RuleManager.dohProvider.collectAsStateWithLifecycle()
    val tlsFragmentEnabled by RuleManager.tlsFragmentEnabled.collectAsStateWithLifecycle()
    val tlsDesyncMode by RuleManager.tlsDesyncMode.collectAsStateWithLifecycle()
    val appSplitMode by RuleManager.appSplitMode.collectAsStateWithLifecycle()
    val selectedAppPackages by RuleManager.selectedAppPackages.collectAsStateWithLifecycle()
    val upstreamProxy by RuleManager.upstreamProxy.collectAsStateWithLifecycle()
    val ruleStats by TrafficTelemetry.ruleStats.collectAsStateWithLifecycle()
    val healthSnapshots by RuleHealth.snapshots.collectAsStateWithLifecycle()
    val autoSwitchedModes by RuleHealth.autoSwitchedModes.collectAsStateWithLifecycle()
    val serviceStatus by WattVpnService.serviceStatus.collectAsStateWithLifecycle()
    val isSystemManaged by WattVpnService.isSystemManaged.collectAsStateWithLifecycle()
    val lastFailureReason by WattVpnService.lastFailureReason.collectAsStateWithLifecycle()
    val isTransitioning = WattVpnService.isTransitioningStatus(serviceStatus)

    var selectedCategory by rememberSaveable { mutableStateOf(RuleCategory.ALL) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    // Progressive disclosure (B5): advanced engine controls are collapsed by default.
    var showEngineSettings by rememberSaveable { mutableStateOf(false) }
    var detailRuleId by remember { mutableStateOf<String?>(null) }
    var editingRule by remember { mutableStateOf<AccelerationRule?>(null) }
    var pendingDeleteRule by remember { mutableStateOf<AccelerationRule?>(null) }
    var pendingDeleteProfile by remember { mutableStateOf<AccelerationProfile?>(null) }
    var showSaveProfileDialog by remember { mutableStateOf(false) }
    var showUpstreamDialog by remember { mutableStateOf(false) }
    var showAppSplitDialog by remember { mutableStateOf(false) }
    var showAddRuleDialog by remember { mutableStateOf(false) }
    var isBenchmarkingDoh by remember { mutableStateOf(false) }
    var dohLatencies by remember { mutableStateOf<Map<DoHProvider, Long>>(emptyMap()) }
    var inlineNotice by remember { mutableStateOf<String?>(null) }
    var inlineNoticeIsError by remember { mutableStateOf(false) }

    fun showNotice(message: String, isError: Boolean = false) {
        inlineNotice = message
        inlineNoticeIsError = isError
    }

    LaunchedEffect(inlineNotice) {
        if (inlineNotice != null) {
            delay(3200L)
            inlineNotice = null
        }
    }

    val pendingAddRule by UiIntents.pendingAddRule.collectAsStateWithLifecycle()
    LaunchedEffect(pendingAddRule) {
        if (pendingAddRule) {
            UiIntents.consumeAddRule()
            showAddRuleDialog = true
        }
    }

    // Sort rules: enabled first, then by recent hit/connection activity, preserving relative order.
    val filteredRules by remember(selectedCategory, searchQuery, ruleStats) {
        derivedStateOf {
            rules
                .withIndex()
                .filter { (_, rule) ->
                    val matchCategory = selectedCategory == RuleCategory.ALL || rule.category == selectedCategory
                    val matchSearch = searchQuery.isBlank() ||
                        rule.name.contains(searchQuery, ignoreCase = true) ||
                        rule.description.contains(searchQuery, ignoreCase = true) ||
                        rule.domains.any { it.contains(searchQuery, ignoreCase = true) }
                    matchCategory && matchSearch
                }
                .sortedWith(
                    compareByDescending<IndexedValue<AccelerationRule>> { it.value.isEnabled }
                        .thenByDescending {
                            val s = ruleStats[it.value.id]
                            (s?.dnsHits ?: 0L).coerceAtLeast(s?.totalConnections ?: 0L)
                        }
                        .thenBy { it.index }
                )
                .map { it.value }
        }
    }

    val engineSummary = remember(routingMode, dohProvider, tlsFragmentEnabled, tlsDesyncMode, appSplitMode, selectedAppPackages.size, upstreamProxy) {
        buildList {
            add(if (routingMode == RoutingMode.SMART_SPLIT) "智能分流" else "全局接管")
            add(dohProvider.displayName.substringBefore(" "))
            add(if (tlsFragmentEnabled) tlsDesyncMode.badge else "未分片")
            when (appSplitMode) {
                AppSplitMode.ALL_APPS -> Unit
                AppSplitMode.ONLY_SELECTED -> add("白名单 ${selectedAppPackages.size} 应用")
                AppSplitMode.BYPASS_SELECTED -> add("绕过 ${selectedAppPackages.size} 应用")
            }
            if (upstreamProxy.enabled) add("上游代理")
        }.joinToString(" · ")
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(CupertinoColors.systemGroupedBackground)
            .padding(horizontal = 16.dp)
    ) {
        item {
            Spacer(modifier = Modifier.height(12.dp))
            CupertinoPageHeader(
                title = "网络加速",
                subtitle = "按场景一键切换规则，只加速你选中的站点"
            )
            LaneInlineNotice(message = inlineNotice, isError = inlineNoticeIsError)
            Spacer(modifier = Modifier.height(6.dp))
        }

        // Section 1: Master Switch + Active Scene
        item {
            CupertinoSection(
                title = "加速开关",
                footer = routingMode.subtitle
            ) {
                CupertinoCell(
                    title = "LenuLane 加速服务",
                    subtitle = when {
                        isVpnRunning && isSystemManaged -> "系统始终开启接管中 · ${routingMode.displayName.substringBefore(" ")}"
                        isVpnRunning -> "运行中 · ${rules.count { it.isEnabled }} 组规则生效"
                        isTransitioning -> "$serviceStatus…"
                        serviceStatus == WattVpnService.STATUS_FAILED ->
                            "启动失败${if (lastFailureReason.isNotBlank()) " · $lastFailureReason" else ""}"
                        else -> "已待命 · 开启后仅接管下方已启用站点"
                    },
                    icon = Icons.Default.Bolt,
                    iconBackgroundColor = when {
                        isVpnRunning || isTransitioning -> CupertinoColors.brandPrimary
                        serviceStatus == WattVpnService.STATUS_FAILED -> CupertinoColors.systemRed
                        else -> CupertinoColors.systemGray3
                    },
                    showDivider = false,
                    trailingContent = {
                        CupertinoSwitch(
                            checked = isVpnRunning,
                            enabled = !isTransitioning,
                            onCheckedChange = { onToggleVpn() }
                        )
                    }
                )
            }
            Spacer(modifier = Modifier.height(14.dp))
        }

        // Section 2: Scene Profiles (C3)
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "场景预设",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = CupertinoColors.secondaryLabel
                )
                Text(
                    text = "+ 保存当前为场景",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CupertinoColors.brandPrimary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { showSaveProfileDialog = true }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                profiles.forEach { profile ->
                    val isSelected = activeProfileId == profile.id
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(
                                if (isSelected) CupertinoColors.brandPrimary else CupertinoColors.secondarySystemGroupedBackground
                            )
                            .combinedClickable(
                                onClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    val prevRouting = routingMode
                                    val prevAppSplit = appSplitMode
                                    val prevPkgs = selectedAppPackages
                                    if (RuleManager.applyProfile(profile.id)) {
                                        val tunChanged = prevRouting != profile.routingMode ||
                                            (!profile.isBuiltIn && (prevAppSplit != profile.appSplitMode || prevPkgs != profile.selectedPackages))
                                        if (isVpnRunning && tunChanged) {
                                            if (!isSystemManaged) onRestartVpn()
                                            showNotice(if (isSystemManaged) "已保存「${profile.name}」，路由设置在系统重新连接后生效" else "已切换到「${profile.name}」，正在重建隧道")
                                        } else {
                                            showNotice("已切换到「${profile.name}」场景")
                                        }
                                    }
                                },
                                onLongClick = {
                                    if (!profile.isBuiltIn) {
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        pendingDeleteProfile = profile
                                    }
                                }
                            )
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = profile.name,
                            fontSize = 13.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isSelected) CupertinoColors.onBrandPrimary else CupertinoColors.label
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
        }

        // Section 3: Advanced Engine Configuration (Collapsed by default — B5)
        item {
            CupertinoSection(title = "高级引擎配置") {
                CupertinoCell(
                    title = "路由、DNS、分片与分应用",
                    subtitle = engineSummary,
                    icon = Icons.Default.Tune,
                    iconBackgroundColor = CupertinoColors.systemIndigo,
                    showDivider = showEngineSettings,
                    onClick = { showEngineSettings = !showEngineSettings },
                    trailingContent = {
                        Icon(
                            imageVector = if (showEngineSettings) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                            contentDescription = if (showEngineSettings) "收起高级配置" else "展开高级配置",
                            tint = CupertinoColors.secondaryLabel
                        )
                    }
                )

                AnimatedVisibility(visible = showEngineSettings) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        // Routing Mode
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                        ) {
                            Text(
                                text = "VPN 路由模式",
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = CupertinoColors.label
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                RoutingMode.entries.forEach { mode ->
                                    CupertinoFilterPill(
                                        text = mode.displayName,
                                        isSelected = routingMode == mode,
                                        onClick = {
                                            if (routingMode != mode) {
                                                RuleManager.setRoutingMode(mode)
                                                if (isVpnRunning) {
                                                    if (!isSystemManaged) onRestartVpn()
                                                    showNotice(if (isSystemManaged) "路由模式已保存，系统重新连接后生效" else "已保存路由模式，正在重建隧道")
                                                } else {
                                                    showNotice("已切换为 ${mode.displayName}")
                                                }
                                            }
                                        }
                                    )
                                }
                            }
                        }

                        HorizontalSectionDivider()

                        // DoH Node Selector + One-tap Speed Benchmark
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "防污染 DNS (DoH)",
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = CupertinoColors.label
                                )
                                Text(
                                    text = if (isBenchmarkingDoh) "测速中..." else "一键测速优选",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = CupertinoColors.brandPrimary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable(enabled = !isBenchmarkingDoh) {
                                            isBenchmarkingDoh = true
                                            coroutineScope.launch {
                                                val scores = DoHResolver.benchmarkAllProviders()
                                                dohLatencies = scores
                                                isBenchmarkingDoh = false
                                                val fastest = scores.entries
                                                    .filter { it.value >= 0L }
                                                    .minByOrNull { it.value }
                                                if (fastest != null) {
                                                    RuleManager.setDoHProvider(fastest.key)
                                                    showNotice("已选最快节点：${fastest.key.displayName} (${fastest.value}ms)")
                                                } else {
                                                    showNotice("DNS 测速均超时，请检查网络连接", isError = true)
                                                }
                                            }
                                        }
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                DoHProvider.entries.forEach { provider ->
                                    val rtt = dohLatencies[provider]
                                    val labelText = when {
                                        rtt == null -> provider.displayName
                                        rtt < 0L -> "${provider.displayName.substringBefore(" ")} (超时)"
                                        else -> "${provider.displayName.substringBefore(" ")} ${rtt}ms"
                                    }
                                    CupertinoFilterPill(
                                        text = labelText,
                                        isSelected = dohProvider == provider,
                                        onClick = {
                                            RuleManager.setDoHProvider(provider)
                                            showNotice("DNS 节点已切换为 ${provider.displayName}")
                                        }
                                    )
                                }
                            }
                        }

                        HorizontalSectionDivider()

                        CupertinoCell(
                            title = "TLS 抗阻断分片",
                            subtitle = if (tlsFragmentEnabled) {
                                "当前：${tlsDesyncMode.displayName}"
                            } else {
                                "已关闭 · 握手整包直连"
                            },
                            icon = Icons.AutoMirrored.Filled.CallSplit,
                            iconBackgroundColor = CupertinoColors.systemIndigo,
                            showDivider = !tlsFragmentEnabled,
                            trailingContent = {
                                CupertinoSwitch(
                                    checked = tlsFragmentEnabled,
                                    onCheckedChange = { RuleManager.setTlsFragmentEnabled(it) }
                                )
                            }
                        )

                        if (tlsFragmentEnabled) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 58.dp, end = 16.dp, bottom = 10.dp)
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                TlsDesyncMode.entries.forEach { mode ->
                                    CupertinoFilterPill(
                                        text = mode.displayName,
                                        isSelected = tlsDesyncMode == mode,
                                        onClick = { RuleManager.setTlsDesyncMode(mode) }
                                    )
                                }
                            }
                            HorizontalSectionDivider()
                        }

                        CupertinoCell(
                            title = "分应用分流",
                            subtitle = when (appSplitMode) {
                                AppSplitMode.ALL_APPS -> "全部应用 · 所有应用命中规则时均走加速"
                                AppSplitMode.ONLY_SELECTED -> "白名单 · 仅加速已选 ${selectedAppPackages.size} 个应用"
                                AppSplitMode.BYPASS_SELECTED -> "黑名单 · 已选 ${selectedAppPackages.size} 个应用直连绕过"
                            },
                            icon = Icons.Default.Apps,
                            iconBackgroundColor = if (appSplitMode == AppSplitMode.ALL_APPS) CupertinoColors.brandSecondary else CupertinoColors.brandPrimary,
                            showDivider = true,
                            onClick = { showAppSplitDialog = true },
                            trailingContent = {
                                Icon(
                                    imageVector = Icons.Default.ChevronRight,
                                    contentDescription = null,
                                    tint = CupertinoColors.tertiaryLabel
                                )
                            }
                        )

                        CupertinoCell(
                            title = "自定义上游代理",
                            subtitle = if (upstreamProxy.enabled) {
                                val proto = if (upstreamProxy.isSocks5) "SOCKS5" else "HTTP"
                                "已启用 $proto · ${upstreamProxy.host}:${upstreamProxy.port}"
                            } else {
                                "未启用 · 可级联本机或局域网 SOCKS5 / HTTP 代理"
                            },
                            icon = Icons.Default.Route,
                            iconBackgroundColor = if (upstreamProxy.enabled) CupertinoColors.systemTeal else CupertinoColors.systemGray3,
                            showDivider = false,
                            onClick = { showUpstreamDialog = true },
                            trailingContent = {
                                Icon(
                                    imageVector = Icons.Default.ChevronRight,
                                    contentDescription = null,
                                    tint = CupertinoColors.tertiaryLabel
                                )
                            }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
        }

        // Section 4: Search & Category Pills
        item {
            CupertinoSearchField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = "搜索站点或域名 (如 steam, pixiv, github)..."
            )

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                RuleCategory.entries.forEach { category ->
                    CupertinoFilterPill(
                        text = category.displayName,
                        isSelected = selectedCategory == category,
                        onClick = { selectedCategory = category }
                    )
                }
            }

            Spacer(modifier = Modifier.height(14.dp))
        }

        // Section 5: Rules List Header + Add Custom Rule Button
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 8.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "加速规则 (${rules.count { it.isEnabled }}/${rules.size} 启用 · 显示 ${filteredRules.size})".uppercase(),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = CupertinoColors.secondaryLabel,
                    letterSpacing = 0.4.sp
                )
                Text(
                    text = "+ 添加规则",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CupertinoColors.brandPrimary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { showAddRuleDialog = true }
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }

        item {
            CupertinoSection {
                if (filteredRules.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "未找到匹配的加速规则",
                            color = CupertinoColors.secondaryLabel,
                            fontSize = 14.sp
                        )
                    }
                } else {
                    filteredRules.forEachIndexed { index, rule ->
                        val (icon, iconBg) = getRuleIconAndColor(rule.category)
                        val stats = ruleStats[rule.id]
                        val health = healthSnapshots[rule.id]
                        val learnedMode = autoSwitchedModes[rule.id]
                        val hitCount = (stats?.dnsHits ?: 0L).coerceAtLeast(stats?.totalConnections ?: 0L)

                        val compactSubtitle = buildString {
                            if (rule.isCustom) append("自定义 · ")
                            else if (rule.isSubscribed) append("订阅 · ")
                            append(rule.strategy.badgeText)
                            if (learnedMode != null) {
                                append(" · 自动优选 ${learnedMode.badge}")
                            }
                            if (hitCount > 0) {
                                append(" · 命中 $hitCount")
                            }
                            if (health != null && health.ewmaLatencyMs > 0.0) {
                                append(" · ${health.ewmaLatencyMs.toInt()}ms")
                            }
                        }

                        RuleListRow(
                            rule = rule,
                            subtitle = compactSubtitle,
                            icon = icon,
                            iconBg = iconBg,
                            healthLevel = health?.level ?: RuleHealthLevel.UNKNOWN,
                            showDivider = index < filteredRules.lastIndex,
                            onRowClick = { detailRuleId = rule.id },
                            onToggle = { checked -> RuleManager.setRuleEnabled(rule.id, checked) }
                        )
                    }
                }
            }
        }

        item {
            Spacer(modifier = Modifier.height(20.dp))
        }
    }

    // Rule Detail Bottom Sheet (B5 + C8)
    val detailRule = detailRuleId?.let { id -> rules.firstOrNull { it.id == id } }
    if (detailRule != null) {
        val stats = ruleStats[detailRule.id]
        val health = healthSnapshots[detailRule.id]
        val learnedMode = autoSwitchedModes[detailRule.id]

        LaneBottomSheet(
            onDismiss = { detailRuleId = null },
            title = detailRule.name
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = detailRule.description,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = CupertinoColors.secondaryLabel
                )
                Spacer(modifier = Modifier.height(12.dp))

                // Health & telemetry summary card
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = CupertinoColors.systemGroupedBackground,
                    border = BorderStroke(0.5.dp, CupertinoColors.cardBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val dotColor = healthDotColor(health?.level ?: RuleHealthLevel.UNKNOWN)
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(dotColor)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = when (health?.level ?: RuleHealthLevel.UNKNOWN) {
                                        RuleHealthLevel.GOOD -> "链路健康"
                                        RuleHealthLevel.DEGRADED -> "链路略有波动"
                                        RuleHealthLevel.FAILING -> "近期连接异常"
                                        RuleHealthLevel.UNKNOWN -> "尚无连接记录"
                                    },
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = CupertinoColors.label
                                )
                            }
                            if (health?.successRate != null) {
                                Text(
                                    text = "成功率 ${(health.successRate!! * 100).toInt()}% · ${health.ewmaLatencyMs.toInt()}ms",
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = CupertinoColors.secondaryLabel
                                )
                            }
                        }

                        if (learnedMode != null) {
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = "当前网络已自动为该规则优先采用「${learnedMode.displayName}」",
                                fontSize = 12.sp,
                                color = CupertinoColors.brandPrimary
                            )
                        }
                        if (health != null && health.lastError.isNotBlank() && health.consecutiveFailures > 0) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "最近错误：${health.lastError}",
                                fontSize = 11.sp,
                                color = CupertinoColors.systemRed,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "命中 / 连接：${stats?.dnsHits ?: 0} / ${stats?.totalConnections ?: 0}",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = CupertinoColors.secondaryLabel
                            )
                            Text(
                                text = "流量：${formatBytes((stats?.rxBytes ?: 0L) + (stats?.txBytes ?: 0L))}",
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = CupertinoColors.secondaryLabel
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "加速策略",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CupertinoColors.label
                )
                Spacer(modifier = Modifier.height(8.dp))
                val availableStrategies = AccelerationStrategy.entries.filter { strat ->
                    strat != AccelerationStrategy.REVERSE_PROXY_MIRROR || detailRule.mirrorHost != null
                }
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    availableStrategies.forEach { strat ->
                        CupertinoFilterPill(
                            text = strat.badgeText,
                            isSelected = detailRule.strategy == strat,
                            onClick = {
                                RuleManager.setRuleStrategy(detailRule.id, strat)
                                showNotice("${detailRule.name} 已切换为 ${strat.badgeText}")
                            }
                        )
                    }
                }

                if (detailRule.mirrorHost != null) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "可选镜像主机：${detailRule.mirrorHost}:${detailRule.targetPort}",
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = CupertinoColors.systemTeal
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "覆盖域名 (${detailRule.domains.size})",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CupertinoColors.label
                )
                Spacer(modifier = Modifier.height(6.dp))
                detailRule.domains.forEach { domain ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(vertical = 2.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(5.dp)
                                .clip(CircleShape)
                                .background(CupertinoColors.brandSecondary)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = domain,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace,
                            color = CupertinoColors.label
                        )
                    }
                }

                if (detailRule.isCustom) {
                    Spacer(modifier = Modifier.height(14.dp))
                    LaneSheetAction(
                        title = "编辑此规则",
                        subtitle = "修改名称、域名列表或加速策略",
                        icon = Icons.Default.Edit,
                        onClick = {
                            val target = detailRule
                            detailRuleId = null
                            editingRule = target
                        }
                    )
                    LaneSheetAction(
                        title = "删除此自定义规则",
                        icon = Icons.Default.DeleteOutline,
                        isDestructive = true,
                        onClick = {
                            val target = detailRule
                            detailRuleId = null
                            pendingDeleteRule = target
                        }
                    )
                }
            }
        }
    }

    // Confirm delete custom rule (B5)
    pendingDeleteRule?.let { rule ->
        AlertDialog(
            onDismissRequest = { pendingDeleteRule = null },
            containerColor = CupertinoColors.secondarySystemGroupedBackground,
            title = { Text("删除自定义规则？", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "确定删除「${rule.name}」吗？删除后该规则覆盖的 ${rule.domains.size} 个域名将不再走加速。",
                    color = CupertinoColors.secondaryLabel
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        RuleManager.removeCustomRule(rule.id)
                        pendingDeleteRule = null
                        showNotice("已删除规则「${rule.name}」")
                    }
                ) {
                    Text("删除", color = CupertinoColors.systemRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteRule = null }) {
                    Text("取消", color = CupertinoColors.secondaryLabel)
                }
            }
        )
    }

    // Confirm delete custom profile
    pendingDeleteProfile?.let { profile ->
        AlertDialog(
            onDismissRequest = { pendingDeleteProfile = null },
            containerColor = CupertinoColors.secondarySystemGroupedBackground,
            title = { Text("删除自定义场景？", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "确定删除场景「${profile.name}」吗？当前已启用的规则不会被改动。",
                    color = CupertinoColors.secondaryLabel
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        RuleManager.deleteCustomProfile(profile.id)
                        pendingDeleteProfile = null
                        showNotice("已删除场景「${profile.name}」")
                    }
                ) {
                    Text("删除", color = CupertinoColors.systemRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteProfile = null }) {
                    Text("取消", color = CupertinoColors.secondaryLabel)
                }
            }
        )
    }

    // Save current config as custom profile dialog
    if (showSaveProfileDialog) {
        var profileName by remember { mutableStateOf("") }
        var profileError by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showSaveProfileDialog = false },
            containerColor = CupertinoColors.secondarySystemGroupedBackground,
            title = { Text("保存为自定义场景", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(
                        "将当前已启用的 ${rules.count { it.isEnabled }} 条规则、路由模式和分应用设置保存为一键切换的场景。",
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = CupertinoColors.secondaryLabel
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    LaneTextField(
                        value = profileName,
                        onValueChange = {
                            profileName = it
                            if (profileError != null) profileError = null
                        },
                        label = "场景名称",
                        placeholder = "例如：我的夜间游戏",
                        errorText = profileError
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val saved = RuleManager.saveCustomProfile(profileName)
                        if (saved != null) {
                            showSaveProfileDialog = false
                            showNotice("已保存场景「${saved.name}」（长按可删除）")
                        } else {
                            profileError = "请输入场景名称"
                        }
                    }
                ) {
                    Text("保存", color = CupertinoColors.brandPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveProfileDialog = false }) {
                    Text("取消", color = CupertinoColors.secondaryLabel)
                }
            }
        )
    }

    // Upstream proxy dialog (LaneTextField + Number keyboard)
    if (showUpstreamDialog) {
        var enabled by remember { mutableStateOf(upstreamProxy.enabled) }
        var host by remember { mutableStateOf(upstreamProxy.host) }
        var portText by remember { mutableStateOf(upstreamProxy.port.toString()) }
        var isSocks5 by remember { mutableStateOf(upstreamProxy.isSocks5) }
        var portError by remember { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { showUpstreamDialog = false },
            containerColor = CupertinoColors.secondarySystemGroupedBackground,
            title = {
                Text(
                    text = "自定义上游代理",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = CupertinoColors.label
                )
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(text = "启用上游代理", fontSize = 14.sp, color = CupertinoColors.label)
                        CupertinoSwitch(checked = enabled, onCheckedChange = { enabled = it })
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CupertinoFilterPill(
                            text = "SOCKS5",
                            isSelected = isSocks5,
                            onClick = { isSocks5 = true }
                        )
                        CupertinoFilterPill(
                            text = "HTTP CONNECT",
                            isSelected = !isSocks5,
                            onClick = { isSocks5 = false }
                        )
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    LaneTextField(
                        value = host,
                        onValueChange = { host = it },
                        label = "代理主机 IP / 域名",
                        placeholder = "127.0.0.1 或局域网 IP"
                    )

                    Spacer(modifier = Modifier.height(10.dp))
                    LaneTextField(
                        value = portText,
                        onValueChange = {
                            portText = it.filter { ch -> ch.isDigit() }
                            if (portError != null) portError = null
                        },
                        label = "端口 (1–65535)",
                        placeholder = "7890",
                        errorText = portError,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val port = portText.toIntOrNull()
                        if (port == null || port !in 1..65535) {
                            portError = "请输入 1 到 65535 之间的有效端口号"
                            return@TextButton
                        }
                        RuleManager.setUpstreamProxy(
                            UpstreamProxyConfig(
                                enabled = enabled,
                                host = host.trim().ifEmpty { "127.0.0.1" },
                                port = port,
                                isSocks5 = isSocks5
                            )
                        )
                        showUpstreamDialog = false
                        showNotice("上游代理配置已保存")
                    }
                ) {
                    Text("保存", color = CupertinoColors.brandPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showUpstreamDialog = false }) {
                    Text("取消", color = CupertinoColors.secondaryLabel)
                }
            }
        )
    }

    // Full-screen Per-App Split Picker (B6)
    if (showAppSplitDialog) {
        FullScreenAppSplitPicker(
            initialMode = appSplitMode,
            initialSelected = selectedAppPackages,
            onDismiss = { showAppSplitDialog = false },
            onApply = { mode, selected ->
                RuleManager.setAppSplitConfig(mode, selected)
                showAppSplitDialog = false
                if (isVpnRunning) {
                    if (!isSystemManaged) onRestartVpn()
                    showNotice(if (isSystemManaged) "分应用策略已保存，系统重新连接后生效" else "已保存分应用策略，正在重建隧道")
                } else {
                    showNotice("已保存分应用策略")
                }
            }
        )
    }

    // Add or Edit Custom Rule dialog
    val activeRuleForForm = editingRule
    if (showAddRuleDialog || activeRuleForForm != null) {
        CustomRuleFormDialog(
            editingRule = activeRuleForForm,
            onDismiss = {
                showAddRuleDialog = false
                editingRule = null
            },
            onSaved = { msg ->
                showAddRuleDialog = false
                editingRule = null
                showNotice(msg)
            }
        )
    }
}

@Composable
private fun RuleListRow(
    rule: AccelerationRule,
    subtitle: String,
    icon: ImageVector,
    iconBg: Color,
    healthLevel: RuleHealthLevel,
    showDivider: Boolean,
    onRowClick: () -> Unit,
    onToggle: (Boolean) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onRowClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = CupertinoTokens.Spacing.large, vertical = CupertinoTokens.Spacing.cellVertical),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(CupertinoTokens.Size.iconContainer)
                    .clip(RoundedCornerShape(CupertinoTokens.Radius.small))
                    .background(iconBg),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = CupertinoColors.foregroundFor(iconBg),
                    modifier = Modifier.size(18.dp)
                )
            }
            Spacer(modifier = Modifier.width(CupertinoTokens.Spacing.iconGap))

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = rule.name,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = CupertinoColors.label,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (healthLevel != RuleHealthLevel.UNKNOWN) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(healthDotColor(healthLevel))
                        )
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = CupertinoColors.secondaryLabel
                )
            }

            Spacer(modifier = Modifier.width(CupertinoTokens.Spacing.accessoryGap))
            CupertinoSwitch(
                checked = rule.isEnabled,
                onCheckedChange = onToggle
            )
        }

        if (showDivider) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = CupertinoTokens.Spacing.dividerWithIcon)
                    .height(0.5.dp)
                    .background(CupertinoColors.separator)
            )
        }
    }
}

@Composable
private fun CustomRuleFormDialog(
    editingRule: AccelerationRule?,
    onDismiss: () -> Unit,
    onSaved: (String) -> Unit
) {
    var ruleName by remember(editingRule?.id) { mutableStateOf(editingRule?.name.orEmpty()) }
    var domainText by remember(editingRule?.id) {
        mutableStateOf(editingRule?.domains?.joinToString(", ").orEmpty())
    }
    var chosenCategory by remember(editingRule?.id) {
        mutableStateOf(editingRule?.category ?: RuleCategory.TOOLS)
    }
    var chosenStrategy by remember(editingRule?.id) {
        mutableStateOf(editingRule?.strategy ?: AccelerationStrategy.DOH_TLS_FRAGMENT)
    }
    var nameError by remember { mutableStateOf<String?>(null) }
    var domainError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CupertinoColors.secondarySystemGroupedBackground,
        title = {
            Text(
                text = if (editingRule == null) "添加自定义加速规则" else "编辑自定义规则",
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = CupertinoColors.label
            )
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                LaneTextField(
                    value = ruleName,
                    onValueChange = {
                        ruleName = it
                        if (nameError != null) nameError = null
                    },
                    label = "规则名称",
                    placeholder = "例如：HuggingFace",
                    errorText = nameError
                )

                Spacer(modifier = Modifier.height(10.dp))
                LaneTextField(
                    value = domainText,
                    onValueChange = {
                        domainText = it
                        if (domainError != null) domainError = null
                    },
                    label = "匹配域名（多个用逗号、空格或换行分隔）",
                    placeholder = "例如：huggingface.co, *.hf.co",
                    errorText = domainError,
                    singleLine = false,
                    minLines = 2,
                    maxLines = 4,
                    showPasteButton = true
                )

                Spacer(modifier = Modifier.height(10.dp))
                Text(text = "分类与加速策略", fontSize = 12.sp, color = CupertinoColors.secondaryLabel)
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    RuleCategory.entries.filter { it != RuleCategory.ALL }.forEach { cat ->
                        CupertinoFilterPill(
                            text = cat.displayName,
                            isSelected = chosenCategory == cat,
                            onClick = { chosenCategory = cat }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AccelerationStrategy.entries
                        .filter { it != AccelerationStrategy.REVERSE_PROXY_MIRROR }
                        .forEach { strat ->
                            CupertinoFilterPill(
                                text = strat.badgeText,
                                isSelected = chosenStrategy == strat,
                                onClick = { chosenStrategy = strat }
                            )
                        }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val trimmedName = ruleName.trim()
                    val parsedDomains = RuleManager.parseDomainInput(domainText)
                    var valid = true
                    if (trimmedName.isEmpty()) {
                        nameError = "请输入规则名称"
                        valid = false
                    }
                    if (parsedDomains.isEmpty()) {
                        domainError = "请填写至少一个有效域名（例如 example.com）"
                        valid = false
                    }
                    if (!valid) return@TextButton

                    val ok = if (editingRule == null) {
                        RuleManager.addCustomRule(
                            name = trimmedName,
                            domainInput = domainText,
                            category = chosenCategory,
                            strategy = chosenStrategy
                        )
                    } else {
                        RuleManager.updateCustomRule(
                            id = editingRule.id,
                            name = trimmedName,
                            domainInput = domainText,
                            category = chosenCategory,
                            strategy = chosenStrategy
                        )
                    }
                    if (ok) {
                        onSaved(if (editingRule == null) "已添加规则「$trimmedName」" else "已更新规则「$trimmedName」")
                    } else {
                        domainError = "保存失败，请检查域名格式"
                    }
                }
            ) {
                Text("保存", color = CupertinoColors.brandPrimary, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = CupertinoColors.secondaryLabel)
            }
        }
    )
}

@Composable
private fun FullScreenAppSplitPicker(
    initialMode: AppSplitMode,
    initialSelected: Set<String>,
    onDismiss: () -> Unit,
    onApply: (AppSplitMode, Set<String>) -> Unit
) {
    val context = LocalContext.current
    var mode by remember { mutableStateOf(initialMode) }
    var selectedSet by remember { mutableStateOf(initialSelected) }
    var appFilter by remember { mutableStateOf("") }
    var showSystemApps by remember { mutableStateOf(false) }
    var installedApps by remember { mutableStateOf<List<InstalledAppEntry>>(emptyList()) }
    var isLoadingApps by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        installedApps = withContext(Dispatchers.IO) {
            val pm = context.packageManager
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            pm.queryIntentActivities(launcherIntent, 0)
                .mapNotNull { ri ->
                    val appInfo = ri.activityInfo?.applicationInfo ?: return@mapNotNull null
                    val pkg = appInfo.packageName
                    if (pkg == context.packageName) return@mapNotNull null
                    val label = try {
                        ri.loadLabel(pm).toString().ifBlank { pkg }
                    } catch (_: Exception) {
                        pkg
                    }
                    val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
                        (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                    val isRecommended = RECOMMENDED_PACKAGE_PREFIXES.any { pkg.startsWith(it, ignoreCase = true) }
                    val bitmap = try {
                        drawableToImageBitmap(ri.loadIcon(pm))
                    } catch (_: Exception) {
                        null
                    }
                    InstalledAppEntry(
                        packageName = pkg,
                        label = label,
                        isSystemApp = isSystem,
                        isRecommended = isRecommended,
                        icon = bitmap
                    )
                }
                .distinctBy { it.packageName }
                .sortedWith(
                    compareByDescending<InstalledAppEntry> { it.packageName in initialSelected }
                        .thenByDescending { it.isRecommended }
                        .thenBy { it.label.lowercase(Locale.US) }
                )
        }
        isLoadingApps = false
    }

    val visibleApps = remember(installedApps, appFilter, showSystemApps, selectedSet) {
        installedApps
            .filter { entry ->
                (showSystemApps || !entry.isSystemApp || entry.packageName in selectedSet) &&
                    (appFilter.isBlank() ||
                        entry.label.contains(appFilter, ignoreCase = true) ||
                        entry.packageName.contains(appFilter, ignoreCase = true))
            }
    }
    val recommendedApps = remember(visibleApps) { visibleApps.filter { it.isRecommended } }
    val otherApps = remember(visibleApps) { visibleApps.filterNot { it.isRecommended } }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = CupertinoColors.systemGroupedBackground
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
            ) {
                // Top Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回",
                            tint = CupertinoColors.label
                        )
                    }
                    Text(
                        text = "分应用分流",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = CupertinoColors.label,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(
                        onClick = { onApply(mode, selectedSet) },
                        enabled = mode != AppSplitMode.ONLY_SELECTED || installedApps.any { it.packageName in selectedSet }
                    ) {
                        Text(
                            text = if (mode == AppSplitMode.ALL_APPS) "保存" else "应用 (${selectedSet.size})",
                            color = CupertinoColors.brandPrimary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // Mode selector
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AppSplitMode.entries.forEach { m ->
                        CupertinoFilterPill(
                            text = m.displayName,
                            isSelected = mode == m,
                            onClick = { mode = m }
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                if (mode == AppSplitMode.ALL_APPS) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = CupertinoColors.secondarySystemGroupedBackground,
                        border = BorderStroke(0.5.dp, CupertinoColors.cardBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                    ) {
                        Text(
                            text = "当前为「全部应用」模式：所有应用访问加速规则内的网站时都会自动走加速轨，访问微信、支付宝和国内网站仍走直连轨。",
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            color = CupertinoColors.secondaryLabel,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                } else {
                    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                        CupertinoSearchField(
                            value = appFilter,
                            onValueChange = { appFilter = it },
                            placeholder = "搜索应用名称或包名..."
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("显示系统应用", fontSize = 12.sp, color = CupertinoColors.secondaryLabel)
                                Spacer(modifier = Modifier.width(8.dp))
                                CupertinoSwitch(
                                    checked = showSystemApps,
                                    onCheckedChange = { showSystemApps = it }
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = {
                                    selectedSet = selectedSet + visibleApps.map { it.packageName }
                                }) {
                                    Text("全选", fontSize = 12.sp, color = CupertinoColors.brandPrimary)
                                }
                                TextButton(onClick = {
                                    val visiblePkgs = visibleApps.map { it.packageName }.toSet()
                                    val keptOutside = selectedSet - visiblePkgs
                                    val inverted = visiblePkgs - selectedSet
                                    selectedSet = keptOutside + inverted
                                }) {
                                    Text("反选", fontSize = 12.sp, color = CupertinoColors.brandPrimary)
                                }
                                if (selectedSet.isNotEmpty()) {
                                    TextButton(onClick = { selectedSet = emptySet() }) {
                                        Text("清空", fontSize = 12.sp, color = CupertinoColors.systemRed)
                                    }
                                }
                            }
                        }
                    }

                    if (isLoadingApps) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(color = CupertinoColors.brandPrimary)
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            if (recommendedApps.isNotEmpty()) {
                                item(key = "header_recommended") {
                                    Text(
                                        text = "推荐应用（已检测到的游戏/插画/开发客户端）",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = CupertinoColors.brandPrimary,
                                        modifier = Modifier.padding(vertical = 6.dp, horizontal = 4.dp)
                                    )
                                }
                                items(recommendedApps, key = { "rec_${it.packageName}" }) { app ->
                                    AppPickerRow(
                                        app = app,
                                        checked = app.packageName in selectedSet,
                                        onToggle = { chk ->
                                            selectedSet = if (chk) selectedSet + app.packageName else selectedSet - app.packageName
                                        }
                                    )
                                }
                            }
                            if (otherApps.isNotEmpty()) {
                                item(key = "header_others") {
                                    Text(
                                        text = "全部应用 (${otherApps.size})",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = CupertinoColors.secondaryLabel,
                                        modifier = Modifier.padding(top = 12.dp, bottom = 6.dp, start = 4.dp)
                                    )
                                }
                                items(otherApps, key = { it.packageName }) { app ->
                                    AppPickerRow(
                                        app = app,
                                        checked = app.packageName in selectedSet,
                                        onToggle = { chk ->
                                            selectedSet = if (chk) selectedSet + app.packageName else selectedSet - app.packageName
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AppPickerRow(
    app: InstalledAppEntry,
    checked: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = CupertinoColors.secondarySystemGroupedBackground,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clickable { onToggle(!checked) }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (app.icon != null) {
                Image(
                    bitmap = app.icon,
                    contentDescription = null,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(8.dp))
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(CupertinoColors.tertiarySystemFill),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Android,
                        contentDescription = null,
                        tint = CupertinoColors.secondaryLabel,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = app.label,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = CupertinoColors.label
                )
                Text(
                    text = app.packageName,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    fontFamily = FontFamily.Monospace,
                    color = CupertinoColors.tertiaryLabel
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Checkbox(
                checked = checked,
                onCheckedChange = onToggle,
                colors = CheckboxDefaults.colors(checkedColor = CupertinoColors.brandPrimary)
            )
        }
    }
}

@Composable
private fun HorizontalSectionDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp)
            .height(0.5.dp)
            .background(CupertinoColors.separator)
    )
}

private fun drawableToImageBitmap(drawable: Drawable): ImageBitmap? {
    // The picker keeps one bitmap per installed app, so render every icon into a fixed small
    // canvas instead of retaining each launcher's full-size bitmap (often 300px+ per app).
    val size = 108
    return try {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        bitmap.asImageBitmap()
    } catch (_: Exception) {
        null
    }
}

@Composable
private fun healthDotColor(level: RuleHealthLevel): Color = when (level) {
    RuleHealthLevel.GOOD -> CupertinoColors.systemGreen
    RuleHealthLevel.DEGRADED -> CupertinoColors.systemOrange
    RuleHealthLevel.FAILING -> CupertinoColors.systemRed
    RuleHealthLevel.UNKNOWN -> CupertinoColors.systemGray4
}

private fun formatBytes(bytes: Long): String = when {
    bytes < 1024L -> "${bytes}B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1fKB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.2fMB", bytes / (1024.0 * 1024.0))
}

@Composable
private fun getRuleIconAndColor(category: RuleCategory): Pair<ImageVector, Color> {
    return when (category) {
        RuleCategory.STEAM -> Pair(Icons.Default.SportsEsports, CupertinoColors.brandPrimary)
        RuleCategory.PIXIV -> Pair(Icons.Default.Brush, CupertinoColors.systemPurple)
        RuleCategory.GAMING -> Pair(Icons.Default.Gamepad, CupertinoColors.systemTeal)
        RuleCategory.MODS -> Pair(Icons.Default.Extension, CupertinoColors.brandSecondary)
        RuleCategory.DEV -> Pair(Icons.Default.Code, CupertinoColors.systemGreen)
        RuleCategory.COMMUNITY -> Pair(Icons.Default.Forum, CupertinoColors.systemIndigo)
        RuleCategory.TOOLS -> Pair(Icons.Default.Build, CupertinoColors.systemTeal)
        RuleCategory.ALL -> Pair(Icons.Default.Language, CupertinoColors.brandPrimary)
    }
}
