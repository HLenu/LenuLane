package net.steampp.wattkit.ui.screens

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.AltRoute
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.steampp.wattkit.MainActivity
import net.steampp.wattkit.proxy.*
import net.steampp.wattkit.ui.UiIntents
import net.steampp.wattkit.ui.cupertino.*
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dedicated application preferences screen (B7):
 * - Theme mode & onboarding replay
 * - Always-on VPN & battery optimization guides
 * - Online rule subscription with diff preview & rollback (C5)
 * - Config JSON export / import
 * - About & Technical Details dialog (A10)
 */
@Composable
fun PreferencesScreen(
    onBack: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onToggleVpn: () -> Unit,
    onOpenVpnSettings: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val themeMode by AppAppearance.themeMode.collectAsStateWithLifecycle()
    val subscriptionUrl by RuleSubscription.subscriptionUrl.collectAsStateWithLifecycle()
    val installedVersion by RuleSubscription.installedVersion.collectAsStateWithLifecycle()
    val installedName by RuleSubscription.installedName.collectAsStateWithLifecycle()
    val lastCheckMs by RuleSubscription.lastCheckMs.collectAsStateWithLifecycle()
    val canRollback by RuleSubscription.canRollback.collectAsStateWithLifecycle()
    val stagedRuleSet by RuleSubscription.staged.collectAsStateWithLifecycle()
    val pendingOpenSubscription by UiIntents.pendingOpenSubscription.collectAsStateWithLifecycle()
    val pendingCheckRequested by RuleSubscription.pendingCheckRequested.collectAsStateWithLifecycle()

    var showThemeDialog by remember { mutableStateOf(false) }
    var showSubscriptionUrlDialog by remember { mutableStateOf(false) }
    var showTechDetailsDialog by remember { mutableStateOf(false) }
    var isCheckingSubscription by remember { mutableStateOf(false) }
    var inlineNotice by remember { mutableStateOf<String?>(null) }
    var inlineNoticeIsError by remember { mutableStateOf(false) }

    val timeFormatter = remember { SimpleDateFormat("MM-dd HH:mm", Locale.US) }
    val ignoringBattery = remember(context) {
        val pm = context.getSystemService(PowerManager::class.java)
        pm?.isIgnoringBatteryOptimizations(context.packageName) == true
    }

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

    fun runSubscriptionCheck() {
        if (isCheckingSubscription) return
        if (RuleSubscription.subscriptionUrl.value.isNullOrBlank()) {
            showSubscriptionUrlDialog = true
            return
        }
        isCheckingSubscription = true
        coroutineScope.launch {
            val result = RuleSubscription.checkForUpdates()
            isCheckingSubscription = false
            when (result) {
                is RuleSetStageResult.Staged ->
                    showNotice("发现可用规则集 v${result.staged.ruleSet.version}，请确认差异后应用")
                is RuleSetStageResult.UpToDate ->
                    showNotice("当前规则已是最新版本 (v${result.installedVersion})")
                is RuleSetStageResult.Rejected ->
                    showNotice(result.reason, isError = true)
            }
        }
    }

    LaunchedEffect(pendingOpenSubscription, pendingCheckRequested) {
        if (pendingOpenSubscription) {
            UiIntents.consumeOpenSubscription()
        }
        if (pendingCheckRequested) {
            RuleSubscription.consumeImmediateCheck()
            runSubscriptionCheck()
        }
    }

    fun openBatteryOptimizationSettings() {
        val intents = listOf(
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        )
        for (intent in intents) {
            try {
                context.startActivity(intent)
                return
            } catch (_: Exception) {
            }
        }
        showNotice("请在系统设置 -> 电池 -> 应用耗电管理中允许后台运行", isError = true)
    }

    fun exportConfigFile() {
        val activity = context as? MainActivity
        if (activity == null) {
            showNotice("当前环境不支持文件导出", isError = true)
            return
        }
        val jsonBytes = RuleManager.exportConfigJson().toByteArray(Charsets.UTF_8)
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "LenuLane-config.json")
        }
        val launched = activity.launchForResult(intent, MainActivity.RC_CREATE_DOCUMENT) { resultCode, data ->
            val uri = if (resultCode == Activity.RESULT_OK) data?.data else null
            if (uri != null) {
                coroutineScope.launch {
                    val saved = try {
                        withContext(Dispatchers.IO) {
                            context.contentResolver.openOutputStream(uri, "w")?.use { out ->
                                out.write(jsonBytes)
                                out.flush()
                                true
                            } ?: false
                        }
                    } catch (e: Exception) {
                        Log.w("PreferencesScreen", "Config export failed: ${e.message}")
                        false
                    }
                    showNotice(
                        if (saved) "配置已导出（不含令牌密钥）" else "写入配置文件失败",
                        isError = !saved
                    )
                }
            }
        }
        if (!launched) {
            showNotice("无法打开系统文件保存器", isError = true)
        }
    }

    fun importConfigFile() {
        val activity = context as? MainActivity
        if (activity == null) {
            showNotice("当前环境不支持文件导入", isError = true)
            return
        }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        val launched = activity.launchForResult(intent, MainActivity.RC_OPEN_DOCUMENT) { resultCode, data ->
            val uri = if (resultCode == Activity.RESULT_OK) data?.data else null
            if (uri != null) {
                coroutineScope.launch {
                    val readResult = withContext(Dispatchers.IO) {
                        try {
                            context.contentResolver.openInputStream(uri)?.use { stream ->
                                readBoundedBytes(stream, 1024 * 1024)
                            } ?: BoundedReadResult.IoError
                        } catch (e: Exception) {
                            Log.w("PreferencesScreen", "Config import failed: ${e.message}")
                            BoundedReadResult.IoError
                        }
                    }
                    when (readResult) {
                        BoundedReadResult.IoError -> showNotice("无法读取所选配置文件", isError = true)
                        BoundedReadResult.TooLarge -> showNotice("配置文件超过 1 MiB，已拒绝导入", isError = true)
                        is BoundedReadResult.Success -> {
                            val text = String(readResult.bytes, Charsets.UTF_8)
                            val result = RuleManager.importConfigJson(text)
                            showNotice(result.message, isError = !result.success)
                        }
                    }
                }
            }
        }
        if (!launched) {
            showNotice("无法打开系统文件选择器", isError = true)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CupertinoColors.systemGroupedBackground)
            .navigationBarsPadding()
    ) {
        // Top navigation bar
        Row(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .align(Alignment.CenterHorizontally)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    tint = CupertinoColors.label
                )
            }
            Text(
                text = "设置",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = CupertinoColors.label
            )
        }

        LazyColumn(
            modifier = Modifier
                .widthIn(max = 640.dp)
                .fillMaxWidth()
                .weight(1f)
                .align(Alignment.CenterHorizontally)
                .padding(horizontal = 16.dp)
        ) {
            item {
                LaneInlineNotice(message = inlineNotice, isError = inlineNoticeIsError)
                Spacer(modifier = Modifier.height(6.dp))
            }

            // Section 1: Appearance & Onboarding
            item {
                CupertinoSection(
                    title = "外观与引导",
                    footer = "深色主题在夜间游戏时更柔和，默认跟随系统自动切换。"
                ) {
                    CupertinoCell(
                        title = "外观模式",
                        subtitle = "浅色、深色或跟随系统",
                        icon = Icons.Default.Palette,
                        iconBackgroundColor = CupertinoColors.systemPurple,
                        onClick = { showThemeDialog = true },
                        trailingContent = {
                            Text(
                                text = themeMode.displayName,
                                fontSize = 13.sp,
                                color = CupertinoColors.secondaryLabel
                            )
                        }
                    )
                    CupertinoCell(
                        title = "重新查看新手引导",
                        subtitle = "重新选择常用加速场景并了解双路径原理",
                        icon = Icons.Default.Explore,
                        iconBackgroundColor = CupertinoColors.brandSecondary,
                        showDivider = false,
                        onClick = {
                            AppAppearance.setOnboardingCompleted(context, false)
                            onBack()
                        },
                        trailingContent = {
                            Icon(
                                imageVector = Icons.Default.ChevronRight,
                                contentDescription = null,
                                tint = CupertinoColors.tertiaryLabel
                            )
                        }
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
            }

            // Section 2: System Keep-Alive & VPN Control
            item {
                CupertinoSection(
                    title = "后台保活与系统控制",
                    footer = "开启「始终开启 VPN」并允许后台运行，可防止重启或切后台后加速中断。"
                ) {
                    CupertinoCell(
                        title = "在系统设置中开启「始终开启 VPN」",
                        subtitle = "开机或进程重建后由 Android 自动拉起 LenuLane",
                        icon = Icons.Default.VpnLock,
                        iconBackgroundColor = CupertinoColors.brandPrimary,
                        onClick = onOpenVpnSettings,
                        trailingContent = {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                tint = CupertinoColors.tertiaryLabel,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    )
                    CupertinoCell(
                        title = "电池优化豁免",
                        subtitle = if (ignoringBattery) "已豁免 · 系统不会主动休眠加速服务" else "未豁免 · 建议在电池设置中允许无限制后台运行",
                        icon = Icons.Default.BatteryChargingFull,
                        iconBackgroundColor = if (ignoringBattery) CupertinoColors.systemGreen else CupertinoColors.systemOrange,
                        showDivider = false,
                        onClick = { openBatteryOptimizationSettings() },
                        trailingContent = {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                tint = CupertinoColors.tertiaryLabel,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
            }

            // Section 3: Online Rule Subscription (C5)
            item {
                val subSubtitle = when {
                    subscriptionUrl.isNullOrBlank() -> "未配置 · 可填入 HTTPS 规则集地址或打开 lenulane://rules 链接"
                    installedVersion > 0L -> {
                        val name = installedName.ifBlank { "已安装规则集" }
                        val checked = if (lastCheckMs > 0L) " · 上次检查 ${timeFormatter.format(Date(lastCheckMs))}" else ""
                        "$name v$installedVersion$checked"
                    }
                    else -> subscriptionUrl.orEmpty()
                }
                CupertinoSection(
                    title = "在线规则订阅",
                    footer = "通过本机防污染 DNS + 分片链路拉取规则集，每次更新均需你查看差异并确认后才生效，支持回滚。"
                ) {
                    CupertinoCell(
                        title = "订阅地址",
                        subtitle = subSubtitle,
                        icon = Icons.Default.CloudDownload,
                        iconBackgroundColor = CupertinoColors.systemTeal,
                        onClick = { showSubscriptionUrlDialog = true },
                        trailingContent = {
                            Text(
                                text = if (subscriptionUrl.isNullOrBlank()) "配置" else "编辑",
                                fontSize = 13.sp,
                                color = CupertinoColors.brandPrimary
                            )
                        }
                    )
                    CupertinoCell(
                        title = if (isCheckingSubscription) "正在检查规则更新…" else "检查规则更新",
                        subtitle = "下载并比对差异，不会静默覆盖自定义规则",
                        icon = Icons.Default.Sync,
                        iconBackgroundColor = CupertinoColors.brandPrimary,
                        showDivider = canRollback || !subscriptionUrl.isNullOrBlank(),
                        onClick = { runSubscriptionCheck() },
                        trailingContent = {
                            if (isCheckingSubscription) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    color = CupertinoColors.brandPrimary,
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Text("检查", fontSize = 13.sp, color = CupertinoColors.brandPrimary)
                            }
                        }
                    )
                    if (canRollback) {
                        CupertinoCell(
                            title = "回滚上一版订阅规则",
                            subtitle = "恢复上一次应用订阅前的规则状态",
                            icon = Icons.Default.Restore,
                            iconBackgroundColor = CupertinoColors.systemOrange,
                            showDivider = !subscriptionUrl.isNullOrBlank(),
                            onClick = {
                                val ok = RuleSubscription.rollback()
                                showNotice(if (ok) "已回滚到上一版规则" else "没有可回滚的规则版本", isError = !ok)
                            }
                        )
                    }
                    if (!subscriptionUrl.isNullOrBlank()) {
                        CupertinoCell(
                            title = "清除订阅地址与订阅规则",
                            subtitle = "保留全部内置规则和你的自定义规则",
                            icon = Icons.Default.DeleteSweep,
                            iconBackgroundColor = CupertinoColors.systemRed,
                            showDivider = false,
                            onClick = {
                                RuleSubscription.clearSubscription(removeRules = true)
                                showNotice("已清除订阅地址并恢复内置规则")
                            }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
            }

            // Section 4: Configuration Backup & Migration (B7)
            item {
                CupertinoSection(
                    title = "配置备份与迁移",
                    footer = "仅导出/导入加速规则、场景预设、分应用列表与引擎偏好；Steam 令牌密钥请前往「令牌」页单独加密备份。"
                ) {
                    CupertinoCell(
                        title = "导出配置 JSON 文件",
                        subtitle = "保存全部自定义规则、场景与偏好设置",
                        icon = Icons.Default.UploadFile,
                        iconBackgroundColor = CupertinoColors.systemBlue,
                        onClick = { exportConfigFile() }
                    )
                    CupertinoCell(
                        title = "导入配置 JSON 文件",
                        subtitle = "从备份文件恢复规则、场景与分应用配置",
                        icon = Icons.Default.FileOpen,
                        iconBackgroundColor = CupertinoColors.systemGreen,
                        showDivider = false,
                        onClick = { importConfigFile() }
                    )
                }
                Spacer(modifier = Modifier.height(14.dp))
            }

            // Section 5: About & Technical Details (A10)
            item {
                CupertinoSection(title = "关于 LenuLane") {
                    CupertinoCell(
                        title = "应用版本",
                        icon = Icons.Default.Info,
                        iconBackgroundColor = CupertinoColors.systemGray2,
                        trailingContent = {
                            Text(
                                text = "v1.4.2",
                                fontSize = 13.sp,
                                color = CupertinoColors.secondaryLabel
                            )
                        }
                    )
                    CupertinoCell(
                        title = "开源协议",
                        icon = Icons.Default.Gavel,
                        iconBackgroundColor = CupertinoColors.systemGray2,
                        trailingContent = {
                            Text(
                                text = "GNU GPL-3.0",
                                fontSize = 13.sp,
                                color = CupertinoColors.secondaryLabel
                            )
                        }
                    )
                    CupertinoCell(
                        title = "技术细节与双路径架构",
                        subtitle = "查看本地 TUN 引擎、Fake-IP、TLS 分片与密钥隔离说明",
                        icon = Icons.AutoMirrored.Filled.AltRoute,
                        iconBackgroundColor = CupertinoColors.brandSecondary,
                        showDivider = false,
                        onClick = { showTechDetailsDialog = true },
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

            item {
                Spacer(modifier = Modifier.height(36.dp))
            }
        }
    }

    // Theme Picker Dialog
    if (showThemeDialog) {
        AlertDialog(
            onDismissRequest = { showThemeDialog = false },
            containerColor = CupertinoColors.secondarySystemGroupedBackground,
            title = { Text("选择外观模式", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    ThemeMode.entries.forEach { mode ->
                        TextButton(
                            onClick = {
                                AppAppearance.setThemeMode(context, mode)
                                showThemeDialog = false
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    mode.displayName,
                                    color = if (themeMode == mode) CupertinoColors.brandPrimary else CupertinoColors.label
                                )
                                Spacer(modifier = Modifier.weight(1f))
                                if (themeMode == mode) {
                                    Icon(
                                        imageVector = Icons.Default.Check,
                                        contentDescription = "当前模式",
                                        tint = CupertinoColors.brandPrimary
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showThemeDialog = false }) {
                    Text("关闭", color = CupertinoColors.brandPrimary)
                }
            }
        )
    }

    // Subscription URL Editor Dialog
    if (showSubscriptionUrlDialog) {
        var urlText by remember(subscriptionUrl) { mutableStateOf(subscriptionUrl.orEmpty()) }
        var urlError by remember { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { showSubscriptionUrlDialog = false },
            containerColor = CupertinoColors.secondarySystemGroupedBackground,
            title = { Text("配置规则订阅地址", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(
                        text = "输入托管 LenuLane 规则集 JSON 的 HTTPS 地址，支持 lenulane_rules_v1 格式。",
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        color = CupertinoColors.secondaryLabel
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    LaneTextField(
                        value = urlText,
                        onValueChange = {
                            urlText = it
                            if (urlError != null) urlError = null
                        },
                        label = "HTTPS 订阅地址",
                        placeholder = "https://raw.githubusercontent.com/.../rules.json",
                        errorText = urlError,
                        singleLine = false,
                        minLines = 2,
                        maxLines = 4,
                        showPasteButton = true
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = urlText.trim()
                        if (trimmed.isEmpty()) {
                            RuleSubscription.setSubscriptionUrl(null)
                            showSubscriptionUrlDialog = false
                            showNotice("已清空订阅地址")
                            return@TextButton
                        }
                        val err = RuleSubscription.validateUrl(trimmed)
                        if (err != null) {
                            urlError = err
                        } else {
                            RuleSubscription.setSubscriptionUrl(trimmed)
                            showSubscriptionUrlDialog = false
                            runSubscriptionCheck()
                        }
                    }
                ) {
                    Text("保存并检查", color = CupertinoColors.brandPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSubscriptionUrlDialog = false }) {
                    Text("取消", color = CupertinoColors.secondaryLabel)
                }
            }
        )
    }

    // Staged Rule Subscription Diff Preview Sheet (C5)
    stagedRuleSet?.let { staged ->
        LaneBottomSheet(
            onDismiss = { RuleSubscription.discardStaged() },
            title = "规则集更新预览"
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (staged.trust == RuleSetTrust.SIGNED) {
                        CupertinoColors.systemGreen.copy(alpha = 0.12f)
                    } else {
                        CupertinoColors.systemOrange.copy(alpha = 0.12f)
                    },
                    border = BorderStroke(
                        0.5.dp,
                        if (staged.trust == RuleSetTrust.SIGNED) CupertinoColors.systemGreen else CupertinoColors.systemOrange
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = if (staged.trust == RuleSetTrust.SIGNED) {
                            "已通过 ECDSA 发布者签名校验"
                        } else {
                            "未配置发布者公钥：仅经由 HTTPS 严格证书传输校验，请确认来源可信后再应用。"
                        },
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = CupertinoColors.label,
                        modifier = Modifier.padding(12.dp)
                    )
                }

                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "${staged.ruleSet.name} · v${staged.fromVersion} -> v${staged.ruleSet.version}（共 ${staged.ruleSet.rules.size} 条规则）",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CupertinoColors.label
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "新增 ${staged.diff.added.size} 条 · 更新 ${staged.diff.updated.size} 条 · 移除 ${staged.diff.removed.size} 条",
                    fontSize = 12.sp,
                    color = CupertinoColors.secondaryLabel
                )

                if (staged.diff.added.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "新增：" + staged.diff.added.take(8).joinToString(", "),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = CupertinoColors.systemGreen
                    )
                }
                if (staged.diff.updated.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "更新：" + staged.diff.updated.take(8).joinToString(", "),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = CupertinoColors.brandPrimary
                    )
                }
                if (staged.diff.removed.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "移除：" + staged.diff.removed.take(8).joinToString(", "),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = CupertinoColors.systemRed
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))
                Button(
                    onClick = {
                        val ok = RuleSubscription.applyStaged()
                        showNotice(
                            if (ok) "已应用规则集 v${staged.ruleSet.version}（支持随时回滚）" else "应用规则集失败",
                            isError = !ok
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CupertinoColors.brandPrimary,
                        contentColor = CupertinoColors.onBrandPrimary
                    )
                ) {
                    Text("确认并应用更新", fontWeight = FontWeight.SemiBold)
                }
                TextButton(
                    onClick = { RuleSubscription.discardStaged() },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("取消", color = CupertinoColors.secondaryLabel)
                }
            }
        }
    }

    // Technical Details Dialog (A10 — moved off the main screen)
    if (showTechDetailsDialog) {
        AlertDialog(
            onDismissRequest = { showTechDetailsDialog = false },
            containerColor = CupertinoColors.secondarySystemGroupedBackground,
            title = { Text("技术细节与双路径架构", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    TechDetailItem(
                        title = "进程内 TUN 转发引擎",
                        detail = "纯 Kotlin 实现，无原生 .so 依赖；支持 RFC 7323 512KB TCP 滑窗、主动 RTO 重传与分应用分流。"
                    )
                    TechDetailItem(
                        title = "Fake-IP 与虚拟 DNS",
                        detail = "智能分流模式下仅接管 10.0.0.1 虚拟 DNS 与 198.18.0.0/15 Fake-IP 网段，常规流量物理网卡直连。"
                    )
                    TechDetailItem(
                        title = "自适应 TLS 分片与严格证书校验",
                        detail = "支持记录层分片与 TCP 载荷层分片，按规则自动记忆当前网络下的最佳分片方式；全程走 Android 系统 CA 链。"
                    )
                    TechDetailItem(
                        title = "Steam Guard 隔离存储",
                        detail = "遵循 RFC-6238，密钥由 Android Keystore AES-256-GCM 硬件隔离加密，.llbackup 备份采用 PBKDF2 + AES-GCM。"
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showTechDetailsDialog = false }) {
                    Text("关闭", color = CupertinoColors.brandPrimary, fontWeight = FontWeight.Bold)
                }
            }
        )
    }
}

@Composable
private fun TechDetailItem(title: String, detail: String) {
    Column {
        Text(
            text = title,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = CupertinoColors.label
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = detail,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            color = CupertinoColors.secondaryLabel
        )
    }
}
