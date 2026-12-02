package net.steampp.wattkit.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.steampp.wattkit.proxy.*
import net.steampp.wattkit.ui.UiIntents
import net.steampp.wattkit.ui.cupertino.*
import net.steampp.wattkit.vpn.WattVpnService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen(
    onOpenPreferences: () -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()
    var isPinging by remember { mutableStateOf(false) }
    var isGeneratingHosts by remember { mutableStateOf(false) }
    var generatedHostsText by remember { mutableStateOf<String?>(null) }
    var results by remember { mutableStateOf<List<DiagnosticResult>>(emptyList()) }
    var hostsResult by remember { mutableStateOf<HostsInspectionResult?>(null) }
    var urlInput by rememberSaveable { mutableStateOf("") }
    var urlInputError by remember { mutableStateOf<String?>(null) }
    var isUrlDiagnosing by remember { mutableStateOf(false) }
    var urlReport by remember { mutableStateOf<UrlDiagnosticReport?>(null) }
    var showApplyModeDialog by remember { mutableStateOf(false) }
    var inlineNotice by remember { mutableStateOf<String?>(null) }
    var inlineNoticeIsError by remember { mutableStateOf(false) }

    val recentConnections by TrafficTelemetry.recentConnections.collectAsStateWithLifecycle()
    val isVpnRunning by WattVpnService.isRunning.collectAsStateWithLifecycle()
    val requestedDiagnosticHost by NetworkDiagnostics.requestedDiagnosticHost.collectAsStateWithLifecycle()
    val pendingDiagnosisPrefill by UiIntents.pendingDiagnosisPrefill.collectAsStateWithLifecycle()
    val targets = remember { NetworkDiagnostics.defaultTargets }
    val timeFormatter = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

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

    LaunchedEffect(requestedDiagnosticHost) {
        requestedDiagnosticHost?.let { host ->
            urlInput = host
            urlReport = null
            urlInputError = null
            NetworkDiagnostics.consumeRequestedUrlDiagnosis(host)
        }
    }

    LaunchedEffect(pendingDiagnosisPrefill) {
        pendingDiagnosisPrefill?.let { prefill ->
            if (prefill.isNotBlank()) {
                urlInput = prefill
                urlReport = null
            }
            urlInputError = null
            UiIntents.consumeDiagnosis()
        }
    }

    fun requestPinnedShortcut(id: String, shortLabel: String, longLabel: String, tab: Int) {
        if (!androidx.core.content.pm.ShortcutManagerCompat.isRequestPinShortcutSupported(context)) {
            showNotice("当前桌面不支持固定快捷方式", isError = true)
            return
        }
        val shortcut = androidx.core.content.pm.ShortcutInfoCompat.Builder(context, id)
            .setShortLabel(shortLabel)
            .setLongLabel(longLabel)
            .setIcon(androidx.core.graphics.drawable.IconCompat.createWithResource(context, net.steampp.wattkit.R.drawable.ic_stat_lenulane))
            .setIntent(
                android.content.Intent(context, net.steampp.wattkit.MainActivity::class.java).apply {
                    action = android.content.Intent.ACTION_VIEW
                    putExtra(net.steampp.wattkit.MainActivity.EXTRA_INITIAL_TAB, tab)
                }
            )
            .build()
        val accepted = androidx.core.content.pm.ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
        showNotice(
            if (accepted) "已向桌面发送快捷方式请求" else "桌面未接受快捷方式请求",
            isError = !accepted
        )
    }

    fun runDiagnostics() {
        if (isPinging) return
        isPinging = true
        coroutineScope.launch {
            val list = NetworkDiagnostics.runFullPipelineProbe(targets)
            results = list
            isPinging = false
            val okCount = list.count { it.isSuccess }
            showNotice("探测完成：$okCount/${list.size} 个站点可正常连通")
        }
    }

    fun scanHosts() {
        coroutineScope.launch {
            val res = withContext(Dispatchers.IO) {
                NetworkDiagnostics.inspectSystemHosts()
            }
            hostsResult = res
            showNotice(res.summary)
        }
    }

    fun runUrlDiagnosis() {
        if (isUrlDiagnosing) return
        if (urlInput.isBlank()) {
            urlInputError = "请输入要诊断的网址或域名，例如 steamcommunity.com"
            return
        }
        urlInputError = null
        isUrlDiagnosing = true
        urlReport = null
        coroutineScope.launch {
            try {
                urlReport = NetworkDiagnostics.diagnoseUrl(urlInput)
            } catch (e: Exception) {
                showNotice("诊断失败：${e.message ?: e.javaClass.simpleName}", isError = true)
            } finally {
                isUrlDiagnosing = false
            }
        }
    }

    fun copyDiagnosticHelpReport(report: UrlDiagnosticReport) {
        val markdown = buildSanitizedDiagnosticReport(report)
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("LenuLane Diagnostic Report", markdown))
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        showNotice("已复制脱敏排障报告，可直接粘贴到 Issue 或求助群")
    }

    fun saveDiagnosticRule(applyRecommendedMode: Boolean) {
        val report = urlReport ?: return
        val strategy = report.recommendedStrategy ?: return
        val recommendedMode = report.recommendedTlsMode
        if (applyRecommendedMode && recommendedMode != null) {
            RuleManager.setTlsFragmentEnabled(true)
            RuleManager.setTlsDesyncMode(recommendedMode)
        }

        val snapshot = RuleManager.snapshotRules()
        val existingRule = snapshot.firstOrNull { rule ->
            rule.isCustom && rule.domains.any { it.equals(report.host, ignoreCase = true) }
        } ?: snapshot.firstOrNull { rule ->
            rule.domains.any { rawPattern ->
                val pattern = rawPattern.lowercase().trim().trimEnd('.').removePrefix("*.")
                pattern.isNotEmpty() && (
                    report.host.equals(pattern, ignoreCase = true) ||
                        report.host.endsWith(".$pattern", ignoreCase = true)
                )
            }
        }
        val saved = if (existingRule != null) {
            RuleManager.setRuleEnabled(existingRule.id, true)
            RuleManager.setRuleStrategy(existingRule.id, strategy)
            true
        } else {
            RuleManager.addCustomRule(
                name = "诊断 · ${report.host}",
                domainInput = report.host,
                category = RuleCategory.TOOLS,
                strategy = strategy
            )
        }
        if (saved) {
            DnsPollutionRadar.markRuleAdded(report.host)
        }
        showNotice(
            message = when {
                !saved -> "规则创建失败，请检查域名"
                existingRule != null -> "已启用并更新「${existingRule.name}」规则"
                else -> "已为 ${report.host} 创建加速规则"
            },
            isError = !saved
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(CupertinoColors.systemGroupedBackground)
            .padding(horizontal = 16.dp)
    ) {
        item {
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    CupertinoPageHeader(
                        title = "诊断与工具",
                        subtitle = "排查打不开的网站、查看实时连接与实用工具"
                    )
                }
                IconButton(onClick = onOpenPreferences) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = "应用设置",
                        tint = CupertinoColors.brandPrimary
                    )
                }
            }
            LaneInlineNotice(message = inlineNotice, isError = inlineNoticeIsError)
            Spacer(modifier = Modifier.height(6.dp))
        }

        // Quick entry to the dedicated Preferences page (B7)
        item {
            CupertinoSection(title = "应用设置与规则订阅") {
                CupertinoCell(
                    title = "偏好设置、规则订阅与备份",
                    subtitle = "主题外观、始终开启 VPN、电池优化、在线规则订阅与配置迁移",
                    icon = Icons.Default.Settings,
                    iconBackgroundColor = CupertinoColors.brandPrimary,
                    showDivider = false,
                    onClick = onOpenPreferences,
                    trailingContent = {
                        Icon(
                            imageVector = Icons.Default.ChevronRight,
                            contentDescription = null,
                            tint = CupertinoColors.tertiaryLabel
                        )
                    }
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Section 1: User-entered URL diagnostic wizard
        item {
            CupertinoSection(
                title = "打不开？自助诊断",
                footer = "依次测试 DNS 解析、TCP 连接与 HTTPS 握手，全程使用系统信任链严格校验证书。"
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    LaneTextField(
                        value = urlInput,
                        onValueChange = {
                            urlInput = it
                            urlReport = null
                            if (urlInputError != null) urlInputError = null
                        },
                        placeholder = "输入打不开的网址，例如 https://example.com",
                        errorText = urlInputError,
                        showPasteButton = true
                    )
                }
                CupertinoCell(
                    title = if (isUrlDiagnosing) "正在分段诊断…" else "开始诊断",
                    subtitle = "检测解析是否异常、端口是否连通，并给出最佳策略建议",
                    icon = Icons.Default.Search,
                    iconBackgroundColor = CupertinoColors.brandPrimary,
                    showDivider = urlReport != null,
                    onClick = { runUrlDiagnosis() },
                    trailingContent = {
                        if (isUrlDiagnosing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = CupertinoColors.brandPrimary,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text("诊断", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = CupertinoColors.brandPrimary)
                        }
                    }
                )
                urlReport?.let { report ->
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                        Text(
                            text = report.summary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = CupertinoColors.label
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = report.normalizedUrl,
                            fontSize = 11.sp,
                            color = CupertinoColors.secondaryLabel
                        )
                    }
                    report.stages.forEach { stage ->
                        val stageColor = when (stage.status) {
                            DiagnosticStageStatus.SUCCESS -> CupertinoColors.systemGreen
                            DiagnosticStageStatus.WARNING -> CupertinoColors.systemOrange
                            DiagnosticStageStatus.FAILURE -> CupertinoColors.systemRed
                            DiagnosticStageStatus.INFO -> CupertinoColors.systemGray3
                        }
                        val stageIcon = when (stage.status) {
                            DiagnosticStageStatus.SUCCESS -> Icons.Default.CheckCircle
                            DiagnosticStageStatus.WARNING -> Icons.Default.Warning
                            DiagnosticStageStatus.FAILURE -> Icons.Default.ErrorOutline
                            DiagnosticStageStatus.INFO -> Icons.Default.Info
                        }
                        CupertinoCell(
                            title = stage.title,
                            subtitle = stage.detail,
                            icon = stageIcon,
                            iconBackgroundColor = stageColor,
                            trailingContent = {
                                stage.latencyMs?.let {
                                    Text(
                                        text = "${it} ms",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = CupertinoColors.secondaryLabel
                                    )
                                }
                            }
                        )
                    }
                    if (report.recommendedStrategy != null) {
                        CupertinoCell(
                            title = "一键创建加速规则",
                            subtitle = "${report.host} · ${report.recommendedStrategy.badgeText}" +
                                (report.recommendedTlsMode?.let { " · ${it.badge}" } ?: ""),
                            icon = Icons.Default.AddCircle,
                            iconBackgroundColor = CupertinoColors.brandPrimary,
                            showDivider = true,
                            onClick = {
                                val mode = report.recommendedTlsMode
                                if (mode != null &&
                                    (!RuleManager.tlsFragmentEnabled.value || RuleManager.tlsDesyncMode.value != mode)
                                ) {
                                    showApplyModeDialog = true
                                } else {
                                    saveDiagnosticRule(applyRecommendedMode = false)
                                }
                            },
                            trailingContent = {
                                Text("添加", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = CupertinoColors.brandPrimary)
                            }
                        )
                    }
                    // D5: One-tap sanitized help report
                    CupertinoCell(
                        title = "复制脱敏排障报告",
                        subtitle = "生成包含机型、网络与各阶段结果的 Markdown，不含隐私密钥",
                        icon = Icons.Default.ContentCopy,
                        iconBackgroundColor = CupertinoColors.systemTeal,
                        showDivider = false,
                        onClick = { copyDiagnosticHelpReport(report) },
                        trailingContent = {
                            Text("复制", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = CupertinoColors.systemBlue)
                        }
                    )
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Section 2: Built-in Sites Connectivity Radar
        item {
            CupertinoSection(
                title = "常用站点连通性检测",
                footer = "真实访问 Steam、Pixiv、GitHub 等站点并验证服务器证书，拒绝假连通提示。"
            ) {
                targets.forEach { target ->
                    val res = results.find { it.target.id == target.id }
                    val subtitleText = if (res == null) {
                        target.url
                    } else if (res.isSuccess) {
                        "${res.dnsSource} -> ${res.resolvedIp} · ${res.tlsProtocol} (${res.certSubject})"
                    } else {
                        "${res.dnsSource} -> ${res.resolvedIp} · ${res.message}"
                    }

                    CupertinoCell(
                        title = target.name,
                        subtitle = subtitleText,
                        icon = Icons.Default.WifiTethering,
                        iconBackgroundColor = when {
                            res == null -> CupertinoColors.systemGray3
                            res.isSuccess -> CupertinoColors.systemGreen
                            else -> CupertinoColors.systemRed
                        },
                        showDivider = true,
                        onClick = {
                            urlInput = target.host
                            urlReport = null
                            showNotice("已将 ${target.host} 填入上方自助诊断框")
                        },
                        trailingContent = {
                            if (res == null) {
                                Text(
                                    text = "未探测",
                                    fontSize = 12.sp,
                                    color = CupertinoColors.tertiaryLabel
                                )
                            } else {
                                Column(horizontalAlignment = Alignment.End) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (res.isSuccess) CupertinoColors.systemGreen else CupertinoColors.systemRed
                                                )
                                        )
                                        Spacer(modifier = Modifier.width(5.dp))
                                        Text(
                                            text = "${res.latencyMs} ms",
                                            fontSize = 13.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (res.isSuccess) CupertinoColors.label else CupertinoColors.systemRed
                                        )
                                    }
                                    Text(
                                        text = if (res.httpCode > 0) "HTTP ${res.httpCode}" else "失败",
                                        fontSize = 10.sp,
                                        color = CupertinoColors.secondaryLabel
                                    )
                                }
                            }
                        }
                    )
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !isPinging) { runDiagnostics() }
                        .padding(vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    if (isPinging) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = CupertinoColors.systemBlue,
                                strokeWidth = 2.dp
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = "正在并发探测全部站点...",
                                fontSize = 14.sp,
                                color = CupertinoColors.systemBlue
                            )
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = null,
                                tint = CupertinoColors.systemBlue,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = "开始全站点探测",
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = CupertinoColors.systemBlue
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }

        // Section 3: Live Connection & Rule Hit Logs (tap any row to diagnose that domain)
        item {
            CupertinoSection(
                title = "实时连接日志 (最近 ${recentConnections.size} 条 · 点击域名可诊断)",
                footer = "仅保留在内存中用于排查问题，不会上传或持久化你的访问记录。"
            ) {
                if (recentConnections.isEmpty()) {
                    CupertinoCell(
                        title = "暂无连接记录",
                        subtitle = "开启加速并访问目标网站，或执行上方探测后显示",
                        icon = Icons.Default.Timeline,
                        iconBackgroundColor = CupertinoColors.systemGray3,
                        showDivider = true
                    )
                } else {
                    recentConnections.take(15).forEach { entry ->
                        val timeText = timeFormatter.format(Date(entry.timestampMs))
                        val totalBytes = entry.rxBytes + entry.txBytes
                        val byteLabel = if (totalBytes >= 1024L) {
                            String.format(Locale.US, "%.1fKB", totalBytes / 1024.0)
                        } else {
                            "${totalBytes}B"
                        }
                        CupertinoCell(
                            title = entry.host,
                            subtitle = "$timeText · ${entry.ruleName} [${entry.strategyBadge}] -> ${entry.targetIp}",
                            icon = Icons.Default.SwapVert,
                            iconBackgroundColor = when (entry.status) {
                                "ACTIVE" -> CupertinoColors.systemBlue
                                "OK" -> CupertinoColors.systemGreen
                                else -> CupertinoColors.systemRed
                            },
                            showDivider = true,
                            onClick = {
                                urlInput = entry.host
                                urlReport = null
                                showNotice("已填入 ${entry.host}，点击上方「开始诊断」即可排查")
                            },
                            trailingContent = {
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        text = "${entry.latencyMs}ms",
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.SemiBold,
                                        color = CupertinoColors.label
                                    )
                                    Text(
                                        text = "$byteLabel · ${entry.status}",
                                        fontSize = 10.sp,
                                        color = CupertinoColors.secondaryLabel
                                    )
                                }
                            }
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            TrafficTelemetry.reset()
                            RuleHealth.reset()
                            DoHResolver.clearCache()
                            showNotice("已清空连接日志、健康记录与 DNS 缓存")
                        }
                        .padding(vertical = 11.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "清空日志与 DNS 缓存",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = CupertinoColors.systemRed
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))
        }

        // Section 4: System Shortcuts
        item {
            CupertinoSection(
                title = "桌面快捷方式",
                footer = "固定到桌面后可一步直达加速、令牌或诊断；状态栏下拉磁贴可直接启停加速。"
            ) {
                CupertinoCell(
                    title = "固定「加速」到桌面",
                    subtitle = "点击直达加速规则与开关",
                    icon = Icons.Default.Bolt,
                    iconBackgroundColor = CupertinoColors.brandPrimary,
                    onClick = { requestPinnedShortcut("acceleration", "加速", "打开 LenuLane 加速控制", 1) }
                )
                CupertinoCell(
                    title = "固定「令牌」到桌面",
                    subtitle = "点击直达 Steam 令牌码墙",
                    icon = Icons.Default.Shield,
                    iconBackgroundColor = CupertinoColors.systemOrange,
                    onClick = { requestPinnedShortcut("authenticator", "令牌", "打开 Steam Guard 令牌", 2) }
                )
                CupertinoCell(
                    title = "固定「诊断」到桌面",
                    subtitle = "点击直达网址自助诊断",
                    icon = Icons.Default.Search,
                    iconBackgroundColor = CupertinoColors.systemTeal,
                    showDivider = false,
                    onClick = { requestPinnedShortcut("diagnostics", "诊断", "打开网络诊断工具", 3) }
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Section 5: Loopback proxy advertised by the README but otherwise undiscoverable
        item {
            CupertinoSection(
                title = "本地代理",
                footer = "开启加速后，浏览器、终端或 adb 可把代理指向该地址；未开启加速时端口不监听。"
            ) {
                CupertinoCell(
                    title = "SOCKS5 / HTTP CONNECT",
                    subtitle = "127.0.0.1:${LocalProxyServer.DEFAULT_PORT} · " +
                        if (isVpnRunning) "正在监听" else "需先开启加速",
                    icon = Icons.Default.Router,
                    iconBackgroundColor = CupertinoColors.systemIndigo,
                    showDivider = false,
                    onClick = {
                        val address = "127.0.0.1:${LocalProxyServer.DEFAULT_PORT}"
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("LenuLane Proxy", address))
                        showNotice(
                            if (isVpnRunning) "代理地址已复制：$address" else "地址已复制，开启加速后才会监听"
                        )
                    },
                    trailingContent = {
                        Text(
                            text = "复制",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = CupertinoColors.systemBlue
                        )
                    }
                )
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        // Section 6: Hosts Tools
        item {
            CupertinoSection(
                title = "Hosts 排查与生成",
                footer = hostsResult?.flaggedEntries?.takeIf { it.isNotEmpty() }
                    ?.joinToString("\n", prefix = "冲突明细:\n")
                    ?: "核查设备 Hosts 文件是否存在旧的静态映射冲突，或批量生成纯净解析列表。"
            ) {
                CupertinoCell(
                    title = "检查系统 Hosts 文件",
                    subtitle = hostsResult?.summary ?: "扫描 /system/etc/hosts 中的站点映射",
                    icon = Icons.Default.FindInPage,
                    iconBackgroundColor = if ((hostsResult?.flaggedEntries?.size ?: 0) > 0) {
                        CupertinoColors.systemOrange
                    } else {
                        CupertinoColors.systemTeal
                    },
                    showDivider = true,
                    onClick = { scanHosts() },
                    trailingContent = {
                        Text(
                            text = if (hostsResult == null) "扫描" else "重扫",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = CupertinoColors.systemBlue
                        )
                    }
                )
                CupertinoCell(
                    title = "生成加速 Hosts 文本",
                    subtitle = "通过防污染 DNS 解析已启用规则并复制到剪贴板",
                    icon = Icons.Default.Dns,
                    iconBackgroundColor = CupertinoColors.brandPrimary,
                    showDivider = false,
                    onClick = {
                        if (!isGeneratingHosts) {
                            isGeneratingHosts = true
                            coroutineScope.launch {
                                val text = NetworkDiagnostics.generateAcceleratedHosts()
                                isGeneratingHosts = false
                                generatedHostsText = text
                                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText("LenuLane Hosts", text))
                                showNotice("加速 Hosts 已生成并复制到剪贴板")
                            }
                        }
                    },
                    trailingContent = {
                        if (isGeneratingHosts) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                color = CupertinoColors.brandPrimary,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text(
                                text = "生成",
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                color = CupertinoColors.brandPrimary
                            )
                        }
                    }
                )
            }
        }

        item {
            Spacer(modifier = Modifier.height(20.dp))
        }
    }

    if (showApplyModeDialog) {
        val report = urlReport
        val recommendedMode = report?.recommendedTlsMode
        AlertDialog(
            onDismissRequest = { showApplyModeDialog = false },
            containerColor = CupertinoColors.secondarySystemGroupedBackground,
            title = { Text("应用诊断建议的全局分片模式？", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "诊断显示「${recommendedMode?.displayName ?: "推荐模式"}」可完成严格 TLS 握手。应用后会启用 TLS 分片并更新全局分片模式。",
                    color = CupertinoColors.secondaryLabel
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showApplyModeDialog = false
                        saveDiagnosticRule(applyRecommendedMode = true)
                    }
                ) {
                    Text("应用并创建规则", color = CupertinoColors.brandPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showApplyModeDialog = false }) {
                    Text("取消", color = CupertinoColors.secondaryLabel)
                }
            }
        )
    }

    generatedHostsText?.let { hostsText ->
        AlertDialog(
            onDismissRequest = { generatedHostsText = null },
            containerColor = CupertinoColors.secondarySystemGroupedBackground,
            title = {
                Text(
                    text = "加速 Hosts 映射 (已复制)",
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = CupertinoColors.label
                )
            },
            text = {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    Text(
                        text = hostsText,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = CupertinoColors.label
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { generatedHostsText = null }) {
                    Text("关闭", color = CupertinoColors.brandPrimary, fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}

internal fun buildSanitizedDiagnosticReport(report: UrlDiagnosticReport): String = buildString {
    appendLine("### LenuLane 诊断排障报告")
    appendLine("- 应用版本：v1.4.2")
    appendLine("- 设备系统：${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
    appendLine("- 当前配置：${RuleManager.routingMode.value.name} / DoH=${RuleManager.dohProvider.value.id} / 分片=${RuleManager.tlsFragmentEnabled.value} (${RuleManager.tlsDesyncMode.value.name})")
    appendLine("- VPN 状态：${WattVpnService.serviceStatus.value} / ${WattVpnService.networkStatus.value}")
    appendLine("- 目标主机：${report.host}:${report.port}")
    appendLine("- 诊断结论：${report.summary}")
    if (report.recommendedStrategy != null) {
        appendLine("- 推荐策略：${report.recommendedStrategy.name}" + (report.recommendedTlsMode?.let { " (${it.name})" } ?: ""))
    }
    appendLine()
    appendLine("#### 分阶段结果")
    for (stage in report.stages) {
        val ms = stage.latencyMs?.let { " (${it}ms)" } ?: ""
        appendLine("- [${stage.status.name}] ${stage.title}$ms: ${stage.detail}")
    }
}
