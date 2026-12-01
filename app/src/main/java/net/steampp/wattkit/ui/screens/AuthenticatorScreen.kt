package net.steampp.wattkit.ui.screens

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.util.Log
import android.view.WindowManager
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.steampp.wattkit.MainActivity
import net.steampp.wattkit.authenticator.AccountStorage
import net.steampp.wattkit.authenticator.PortableBackupCrypto
import net.steampp.wattkit.authenticator.SteamAccount
import net.steampp.wattkit.authenticator.SteamTotp
import net.steampp.wattkit.ui.UiIntents
import net.steampp.wattkit.ui.cupertino.*
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private enum class AuthViewMode(val label: String) {
    WALL("码墙"),
    FOCUS("专注")
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AuthenticatorScreen() {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val coroutineScope = rememberCoroutineScope()
    val storage = remember { AccountStorage.get(context) }
    val preferences = remember { context.getSharedPreferences("wattkit_preferences", Context.MODE_PRIVATE) }
    val biometricAuthenticators = remember(context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            BiometricManager.Authenticators.BIOMETRIC_WEAK
        }
    }
    val biometricAvailable = remember(context, biometricAuthenticators) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricManager.from(context).canAuthenticate(biometricAuthenticators) ==
                BiometricManager.BIOMETRIC_SUCCESS
        } else {
            val status = BiometricManager.from(context).canAuthenticate(biometricAuthenticators)
            val keyguardSecure = (context.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager)
                ?.isDeviceSecure == true
            status == BiometricManager.BIOMETRIC_SUCCESS || keyguardSecure
        }
    }
    val biometricActivity = context as? FragmentActivity
    var requireBiometricUnlock by remember {
        mutableStateOf(preferences.getBoolean("require_biometric_unlock", false))
    }
    var biometricUnlocked by remember { mutableStateOf(!requireBiometricUnlock) }
    var biometricAttempt by remember { mutableIntStateOf(0) }
    var biometricError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(requireBiometricUnlock, biometricActivity, biometricAttempt) {
        if (!requireBiometricUnlock) {
            biometricUnlocked = true
            biometricError = null
            return@LaunchedEffect
        }
        if (biometricUnlocked) return@LaunchedEffect

        val activity = biometricActivity
        if (!biometricAvailable || activity == null) {
            biometricError = "设备当前没有可用的生物识别或锁屏凭据"
            return@LaunchedEffect
        }

        val prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    biometricUnlocked = true
                    biometricError = null
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    biometricError = errString.toString()
                }

                override fun onAuthenticationFailed() {
                    biometricError = "未识别，请重试"
                }
            }
        )
        val promptBuilder = BiometricPrompt.PromptInfo.Builder()
            .setTitle("解锁 LenuLane 令牌")
            .setSubtitle("验证身份后查看 Steam Guard 验证码")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            promptBuilder.setAllowedAuthenticators(biometricAuthenticators)
        } else {
            @Suppress("DEPRECATION")
            promptBuilder.setDeviceCredentialAllowed(true)
        }
        try {
            prompt.authenticate(promptBuilder.build())
        } catch (e: Exception) {
            Log.w("AuthenticatorScreen", "BiometricPrompt failed: ${e.message}")
            biometricError = "无法拉起系统身份验证：${e.message ?: e.javaClass.simpleName}"
        }
    }

    DisposableEffect(context) {
        val window = (context as? Activity)?.window
        val alreadySecure = window?.let {
            (it.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        } ?: false
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose {
            if (!alreadySecure) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    var accounts by remember { mutableStateOf<List<SteamAccount>>(emptyList()) }
    var hasDecryptError by remember { mutableStateOf(false) }

    // Load encrypted Keystore vault off the main thread and clean up legacy dummy account if present
    LaunchedEffect(storage, requireBiometricUnlock, biometricUnlocked) {
        if (requireBiometricUnlock && !biometricUnlocked) return@LaunchedEffect
        val (loaded, decryptFailed) = withContext(Dispatchers.IO) {
            val initial = storage.getAccounts()
            val hasLegacyFake = initial.any {
                it.id == "demo_account" && it.sharedSecret == "gU1+wY9vGf5k5a1l2x3y4z5w6e7="
            }
            val finalList = if (hasLegacyFake && storage.removeAccount("demo_account")) {
                storage.getAccounts()
            } else {
                initial
            }
            finalList to storage.hasDecryptionError()
        }
        accounts = loaded
        hasDecryptError = decryptFailed
    }

    var selectedIndex by rememberSaveable { mutableIntStateOf(0) }
    var viewMode by rememberSaveable { mutableStateOf(AuthViewMode.WALL) }
    var accountSearch by rememberSaveable { mutableStateOf("") }
    var lastCopiedMap by remember { mutableStateOf<Map<String, Long>>(emptyMap()) }
    var inlineNotice by remember { mutableStateOf<String?>(null) }
    var inlineNoticeIsError by remember { mutableStateOf(false) }

    var actionSheetAccount by remember { mutableStateOf<SteamAccount?>(null) }
    var pendingRenameAccount by remember { mutableStateOf<SteamAccount?>(null) }
    var pendingDeleteAccount by remember { mutableStateOf<SteamAccount?>(null) }
    var showManualAddDialog by remember { mutableStateOf(false) }
    var showMaFileDialog by remember { mutableStateOf(false) }
    var showExportPasswordDialog by remember { mutableStateOf(false) }
    var showImportPasswordDialog by remember { mutableStateOf(false) }
    var exportPassphrase by remember { mutableStateOf("") }
    var confirmExportPassphrase by remember { mutableStateOf("") }
    var exportPassphraseError by remember { mutableStateOf<String?>(null) }
    var importPassphrase by remember { mutableStateOf("") }
    var importPasswordError by remember { mutableStateOf<String?>(null) }
    var isExportingBackup by remember { mutableStateOf(false) }
    var isImportingBackup by remember { mutableStateOf(false) }
    var pendingExportBytes by remember { mutableStateOf<ByteArray?>(null) }
    var pendingImportBytes by remember { mutableStateOf<ByteArray?>(null) }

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

    DisposableEffect(Unit) {
        onDispose {
            pendingExportBytes?.fill(0)
            pendingExportBytes = null
            pendingImportBytes?.fill(0)
            pendingImportBytes = null
        }
    }

    var remainingSeconds by remember { mutableIntStateOf(SteamTotp.getRemainingSeconds()) }
    var timeSlice by remember { mutableLongStateOf(SteamTotp.currentSyncedTimeSeconds() / 30L) }
    var progress by remember { mutableFloatStateOf(SteamTotp.getProgress()) }
    var timeSyncedFresh by remember { mutableStateOf(false) }
    var hasCalibratedCache by remember { mutableStateOf(SteamTotp.hasClockCalibration()) }
    var isSyncingTime by remember { mutableStateOf(false) }

    fun launchSafCreateDocument(fileName: String, mimeType: String, payload: ByteArray, successMsg: String) {
        val activity = context as? MainActivity
        if (activity == null) {
            payload.fill(0)
            showNotice("当前环境不支持文件导出", isError = true)
            return
        }
        pendingExportBytes?.fill(0)
        pendingExportBytes = payload
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mimeType
            putExtra(Intent.EXTRA_TITLE, fileName)
        }
        val launched = activity.launchForResult(intent, MainActivity.RC_CREATE_DOCUMENT) { resultCode, data ->
            val bytes = pendingExportBytes
            pendingExportBytes = null
            val uri = if (resultCode == Activity.RESULT_OK) data?.data else null
            if (uri != null && bytes != null) {
                coroutineScope.launch {
                    val saved = try {
                        withContext(Dispatchers.IO) {
                            val output = context.contentResolver.openOutputStream(uri, "w")
                            if (output == null) {
                                false
                            } else {
                                output.use {
                                    it.write(bytes)
                                    it.flush()
                                }
                                true
                            }
                        }
                    } catch (e: Exception) {
                        Log.w("AuthenticatorScreen", "Failed to write export document: ${e.message}")
                        false
                    } finally {
                        bytes.fill(0)
                    }
                    if (saved) {
                        showNotice(successMsg)
                    } else {
                        showNotice("无法写入文件，请检查存储权限或剩余空间", isError = true)
                    }
                }
            } else {
                bytes?.fill(0)
            }
        }
        if (!launched) {
            pendingExportBytes?.fill(0)
            pendingExportBytes = null
            showNotice("无法打开系统文件保存器", isError = true)
        }
    }

    fun launchSafOpenDocuments() {
        val activity = context as? MainActivity
        if (activity == null) {
            showNotice("当前环境不支持文件导入", isError = true)
            return
        }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        val launched = activity.launchForResult(intent, MainActivity.RC_OPEN_DOCUMENT) { resultCode, data ->
            if (resultCode != Activity.RESULT_OK || data == null) return@launchForResult
            val uris = buildList<Uri> {
                data.data?.let { add(it) }
                data.clipData?.let { clip ->
                    for (i in 0 until clip.itemCount) {
                        clip.getItemAt(i).uri?.let { add(it) }
                    }
                }
            }.distinct()
            if (uris.isEmpty()) return@launchForResult

            coroutineScope.launch {
                // Single .llbackup file prompts for passphrase; multiple/plain files import directly.
                if (uris.size == 1) {
                    val readResult = withContext(Dispatchers.IO) {
                        try {
                            context.contentResolver.openInputStream(uris.first())?.use { stream ->
                                readBoundedBytes(stream, MAX_BACKUP_FILE_BYTES)
                            } ?: BoundedReadResult.IoError
                        } catch (e: Exception) {
                            Log.w("AuthenticatorScreen", "Failed to read selected import file: ${e.message}")
                            BoundedReadResult.IoError
                        }
                    }
                    when (readResult) {
                        BoundedReadResult.IoError -> showNotice("无法读取所选文件", isError = true)
                        BoundedReadResult.TooLarge -> showNotice("文件超过 2 MiB，已拒绝导入", isError = true)
                        is BoundedReadResult.Success -> {
                            val bytes = readResult.bytes
                            if (PortableBackupCrypto.isBackupFile(bytes)) {
                                pendingImportBytes?.fill(0)
                                pendingImportBytes = bytes
                                importPassphrase = ""
                                importPasswordError = null
                                showImportPasswordDialog = true
                            } else {
                                val rawText = try {
                                    String(bytes, Charsets.UTF_8)
                                } finally {
                                    bytes.fill(0)
                                }
                                val imported = withContext(Dispatchers.IO) {
                                    storage.importFlexibleText(rawText)
                                }
                                hasDecryptError = storage.hasDecryptionError()
                                if (imported > 0) {
                                    accounts = withContext(Dispatchers.IO) { storage.getAccounts() }
                                    selectedIndex = (accounts.size - 1).coerceAtLeast(0)
                                    showNotice("已从文件导入 $imported 个令牌账号")
                                } else if (hasDecryptError) {
                                    showNotice("本地加密库异常，已拒绝导入以保护原数据", isError = true)
                                } else {
                                    showNotice("文件格式不受支持或没有有效账号", isError = true)
                                }
                            }
                        }
                    }
                } else {
                    var totalImported = 0
                    var skippedFiles = 0
                    withContext(Dispatchers.IO) {
                        for (uri in uris) {
                            val res = try {
                                context.contentResolver.openInputStream(uri)?.use { stream ->
                                    readBoundedBytes(stream, MAX_BACKUP_FILE_BYTES)
                                } ?: BoundedReadResult.IoError
                            } catch (e: Exception) {
                                Log.w("AuthenticatorScreen", "Multi-import read failed: ${e.message}")
                                BoundedReadResult.IoError
                            }
                            if (res is BoundedReadResult.Success) {
                                val bytes = res.bytes
                                if (PortableBackupCrypto.isBackupFile(bytes)) {
                                    bytes.fill(0)
                                    skippedFiles++
                                } else {
                                    val text = try {
                                        String(bytes, Charsets.UTF_8)
                                    } finally {
                                        bytes.fill(0)
                                    }
                                    val count = storage.importFlexibleText(text)
                                    if (count > 0) totalImported += count else skippedFiles++
                                }
                            } else {
                                skippedFiles++
                            }
                        }
                    }
                    hasDecryptError = storage.hasDecryptionError()
                    if (totalImported > 0) {
                        accounts = withContext(Dispatchers.IO) { storage.getAccounts() }
                        selectedIndex = (accounts.size - 1).coerceAtLeast(0)
                        val suffix = if (skippedFiles > 0) "（跳过 $skippedFiles 个无效/加密文件）" else ""
                        showNotice("已批量导入 $totalImported 个令牌账号$suffix")
                    } else if (hasDecryptError) {
                        showNotice("本地加密库异常，已拒绝导入以保护原数据", isError = true)
                    } else {
                        showNotice("未能从所选文件中识别出有效 .maFile 账号", isError = true)
                    }
                }
            }
        }
        if (!launched) {
            showNotice("无法打开系统文件选择器", isError = true)
        }
    }

    // Decoupled Valve clock sync: works cleanly regardless of VPN toggle state
    LaunchedEffect(Unit) {
        val synced = SteamTotp.syncServerTime()
        timeSyncedFresh = synced
        hasCalibratedCache = SteamTotp.hasClockCalibration()
        timeSlice = SteamTotp.currentSyncedTimeSeconds() / 30L
        remainingSeconds = SteamTotp.getRemainingSeconds()
        progress = SteamTotp.getProgress()
    }

    // 1-second ticker for TOTP countdown; codes recompute only when 30s timeSlice changes
    LaunchedEffect(Unit) {
        while (true) {
            val nowSlice = SteamTotp.currentSyncedTimeSeconds() / 30L
            if (nowSlice != timeSlice) {
                timeSlice = nowSlice
            }
            remainingSeconds = SteamTotp.getRemainingSeconds()
            progress = SteamTotp.getProgress()
            delay(1000)
        }
    }

    if (requireBiometricUnlock && !biometricUnlocked) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = Icons.Default.Fingerprint,
                contentDescription = null,
                tint = CupertinoColors.brandPrimary,
                modifier = Modifier.size(52.dp)
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text("令牌库已锁定", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = CupertinoColors.label)
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                biometricError ?: "请完成生物识别验证",
                color = CupertinoColors.secondaryLabel,
                fontSize = 13.sp
            )
            Spacer(modifier = Modifier.height(20.dp))
            if (biometricAvailable) {
                Button(onClick = { biometricAttempt++ }) {
                    Text("重新验证")
                }
            } else {
                Text(
                    "系统未检测到已录入的生物识别或锁屏凭据。为避免令牌被永久锁死，你可以关闭此项保护后继续访问。",
                    color = CupertinoColors.tertiaryLabel,
                    fontSize = 12.sp
                )
                Spacer(modifier = Modifier.height(14.dp))
                OutlinedButton(
                    onClick = {
                        requireBiometricUnlock = false
                        biometricUnlocked = true
                        biometricError = null
                        preferences.edit().putBoolean("require_biometric_unlock", false).apply()
                    }
                ) {
                    Text("关闭生物识别锁并进入")
                }
            }
        }
        return
    }

    fun copySensitiveText(label: String, value: String, successMessage: String) {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = ClipData.newPlainText(label, value)
        val clipboardToken = UUID.randomUUID().toString()
        clip.description.extras = PersistableBundle().apply {
            putString("net.steampp.wattkit.clipboard_token", clipboardToken)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        clipboard.setPrimaryClip(clip)
        val applicationContext = context.applicationContext
        Handler(Looper.getMainLooper()).postDelayed({
            val currentClip = clipboard.primaryClip
            val currentText = currentClip
                ?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)
                ?.coerceToText(applicationContext)
                ?.toString()
            val isSameClipboardItem = currentClip?.description?.extras
                ?.getString("net.steampp.wattkit.clipboard_token") == clipboardToken
            if (isSameClipboardItem && currentText == value) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    clipboard.clearPrimaryClip()
                } else {
                    clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
                }
            }
        }, 60_000L)
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        showNotice(successMessage)
    }

    fun copyAccountCode(account: SteamAccount, code: String) {
        if (code == "-----" || code == "ERROR") return
        lastCopiedMap = lastCopiedMap + (account.id to System.currentTimeMillis())
        copySensitiveText("Steam Guard Code", code, "已复制 ${account.accountName} 验证码（60s 后自动清空）")
    }

    val pendingCopyToken by UiIntents.pendingCopyToken.collectAsStateWithLifecycle()
    LaunchedEffect(pendingCopyToken, accounts, selectedIndex, timeSlice) {
        if (pendingCopyToken) {
            UiIntents.consumeCopyToken()
            val target = accounts.getOrNull(selectedIndex) ?: accounts.firstOrNull()
            if (target != null && target.sharedSecret.isNotBlank()) {
                val code = SteamTotp.generateSteamGuardCodeForSlice(target.sharedSecret, timeSlice)
                copyAccountCode(target, code)
            } else {
                showNotice("尚未添加令牌账号，请先导入 .maFile 或添加密钥", isError = true)
            }
        }
    }

    fun syncTime() {
        if (isSyncingTime) return
        isSyncingTime = true
        coroutineScope.launch {
            val success = SteamTotp.syncServerTime()
            timeSyncedFresh = success
            hasCalibratedCache = SteamTotp.hasClockCalibration()
            if (success) {
                timeSlice = SteamTotp.currentSyncedTimeSeconds() / 30L
                remainingSeconds = SteamTotp.getRemainingSeconds()
                progress = SteamTotp.getProgress()
            }
            isSyncingTime = false
            showNotice(
                message = if (success) "已校准 Valve 官方时钟（偏差 ${SteamTotp.serverTimeOffset}s）"
                else if (hasCalibratedCache) "网络超时，沿用已保存的校准时钟"
                else "时钟校准失败，当前使用本地时间",
                isError = !success && !hasCalibratedCache
            )
        }
    }

    val activeAccount = accounts.getOrNull(selectedIndex) ?: accounts.firstOrNull()
    val filteredAccounts = remember(accounts, accountSearch) {
        if (accountSearch.isBlank()) accounts
        else accounts.filter {
            it.accountName.contains(accountSearch, ignoreCase = true) ||
                it.steamId.contains(accountSearch, ignoreCase = true)
        }
    }

    val clockLabel = when {
        isSyncingTime -> "校准中..."
        timeSyncedFresh -> "Valve 时钟已同步"
        hasCalibratedCache -> "离线校准时钟"
        else -> "本地时钟"
    }
    val clockDotColor = when {
        timeSyncedFresh -> CupertinoColors.systemGreen
        hasCalibratedCache -> CupertinoColors.systemTeal
        else -> CupertinoColors.systemOrange
    }
    val showNextPreview = remainingSeconds <= 5
    val timeFormatter = remember { SimpleDateFormat("HH:mm", Locale.US) }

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
                verticalAlignment = Alignment.Bottom
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    CupertinoPageHeader(
                        title = "Steam 令牌",
                        subtitle = "独立运行 · 硬件加密存储，点按验证码一键复制"
                    )
                }
                if (accounts.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .padding(end = 4.dp, bottom = 10.dp)
                            .clip(CircleShape)
                            .background(CupertinoColors.tertiarySystemFill)
                            .padding(2.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        AuthViewMode.entries.forEach { mode ->
                            val selected = viewMode == mode
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(if (selected) CupertinoColors.brandPrimary else Color.Transparent)
                                    .clickable {
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        viewMode = mode
                                    }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Text(
                                    text = mode.label,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (selected) CupertinoColors.onBrandPrimary else CupertinoColors.secondaryLabel
                                )
                            }
                        }
                    }
                }
            }

            LaneInlineNotice(message = inlineNotice, isError = inlineNoticeIsError)
            Spacer(modifier = Modifier.height(8.dp))
        }

        if (hasDecryptError) {
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = CupertinoColors.systemRed.copy(alpha = 0.10f),
                    border = BorderStroke(0.5.dp, CupertinoColors.systemRed.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = CupertinoColors.systemRed,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "Keystore 密钥库解密失败，已保留原始加密数据并暂时锁定写入，防止覆盖已有令牌。",
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = CupertinoColors.systemRed
                        )
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
        }

        if (activeAccount == null) {
            // Honest empty state when no real account has been imported yet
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
                            .padding(22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            ClockStatusPill(
                                label = clockLabel,
                                dotColor = clockDotColor,
                                onClick = { syncTime() }
                            )
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Box(
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(CupertinoColors.systemTeal.copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Shield,
                                contentDescription = null,
                                tint = CupertinoColors.systemTeal,
                                modifier = Modifier.size(30.dp)
                            )
                        }

                        Spacer(modifier = Modifier.height(14.dp))

                        Text(
                            text = "尚未绑定 Steam 令牌账号",
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            color = CupertinoColors.label
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "支持多选导入 .maFile 文件、恢复 .llbackup 加密备份或手动输入共享密钥，密钥仅保存在本机硬件密钥库中。",
                            fontSize = 13.sp,
                            color = CupertinoColors.secondaryLabel,
                            lineHeight = 18.sp
                        )

                        Spacer(modifier = Modifier.height(18.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = CupertinoColors.brandPrimary,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 44.dp)
                                    .clickable { launchSafOpenDocuments() }
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(vertical = 11.dp, horizontal = 8.dp)
                                ) {
                                    Text(
                                        text = "从文件导入",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = CupertinoColors.onBrandPrimary
                                    )
                                }
                            }
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = CupertinoColors.brandContainer,
                                border = BorderStroke(1.dp, CupertinoColors.brandSecondary),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 44.dp)
                                    .clickable { showManualAddDialog = true }
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.padding(vertical = 11.dp, horizontal = 8.dp)
                                ) {
                                    Text(
                                        text = "手动添加密钥",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = CupertinoColors.brandOnContainer
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        Text(
                            text = "加载 RFC 标准测试令牌（仅用于功能验证）",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = CupertinoColors.systemBlue,
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable {
                                    val testAcc = SteamAccount(
                                        id = "rfc_test_vector",
                                        accountName = "RFC 测试令牌 (验证用)",
                                        sharedSecret = "CNcj+i4xMTIyMzM0NDU1Njc3ODg5OTAw"
                                    )
                                    coroutineScope.launch {
                                        val (saved, updated, decryptErr) = withContext(Dispatchers.IO) {
                                            val ok = storage.addAccount(testAcc)
                                            val err = storage.hasDecryptionError()
                                            val list = if (ok) storage.getAccounts() else emptyList()
                                            Triple(ok, list, err)
                                        }
                                        hasDecryptError = decryptErr
                                        if (saved) {
                                            accounts = updated
                                            selectedIndex = accounts.indexOfFirst { it.id == testAcc.id }.coerceAtLeast(0)
                                            showNotice("已加载测试令牌，长按或点右侧菜单可随时删除")
                                        } else {
                                            showNotice("加密库解密异常，已拒绝写入以保护原数据", isError = true)
                                        }
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))
            }
        } else {
            // Clock + countdown status bar shared by wall & focus modes
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ClockStatusPill(
                        label = clockLabel,
                        dotColor = clockDotColor,
                        onClick = { syncTime() }
                    )
                    Text(
                        text = if (remainingSeconds <= 5) "${remainingSeconds}s 后换码 · 已预生成下个码"
                        else "${remainingSeconds}s 后刷新 · 时差 ${SteamTotp.serverTimeOffset}s",
                        fontSize = 12.sp,
                        fontWeight = if (remainingSeconds <= 5) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (remainingSeconds <= 5) CupertinoColors.systemRed else CupertinoColors.secondaryLabel
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
            }

            if (viewMode == AuthViewMode.FOCUS) {
                // Classic single-account big code card (Focus Mode)
                item {
                    val currentCode = remember(activeAccount, timeSlice) {
                        SteamTotp.generateSteamGuardCodeForSlice(activeAccount.sharedSecret, timeSlice)
                    }
                    val nextCode = remember(activeAccount, timeSlice, showNextPreview) {
                        if (showNextPreview) {
                            SteamTotp.generateSteamGuardCodeForSlice(activeAccount.sharedSecret, timeSlice + 1L)
                        } else null
                    }
                    FocusAccountCard(
                        account = activeAccount,
                        currentCode = currentCode,
                        nextCode = nextCode,
                        remainingSeconds = remainingSeconds,
                        progress = progress,
                        onCopyCode = { copyAccountCode(activeAccount, currentCode) },
                        onCopyConfHash = {
                            val nowSec = SteamTotp.currentSyncedTimeSeconds()
                            val hash = SteamTotp.generateConfirmationHash(activeAccount.identitySecret, nowSec, "conf")
                            if (!hash.isNullOrBlank()) {
                                copySensitiveText("Steam Conf Hash", "$nowSec:$hash", "已复制交易确认 Hash")
                            }
                        },
                        onMore = { actionSheetAccount = activeAccount }
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }

            // Search bar when user has 3+ accounts
            if (accounts.size >= 3) {
                item {
                    CupertinoSearchField(
                        value = accountSearch,
                        onValueChange = { accountSearch = it },
                        placeholder = "搜索账号名称或 SteamID..."
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                }
            }

            // Multi-account Code Wall (always shown in WALL mode; compact switcher in FOCUS mode)
            item {
                val sectionTitle = if (viewMode == AuthViewMode.WALL) {
                    "令牌码墙 (${filteredAccounts.size}/${accounts.size}) · 点击即复制"
                } else {
                    "切换账号 (${accounts.size})"
                }
                CupertinoSection(title = sectionTitle) {
                    if (filteredAccounts.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("没有匹配的账号", fontSize = 13.sp, color = CupertinoColors.secondaryLabel)
                        }
                    } else {
                        filteredAccounts.forEachIndexed { visibleIdx, acc ->
                            val realIndex = accounts.indexOfFirst { it.id == acc.id }.coerceAtLeast(0)
                            val isSelected = realIndex == selectedIndex
                            val code = remember(acc.sharedSecret, timeSlice) {
                                SteamTotp.generateSteamGuardCodeForSlice(acc.sharedSecret, timeSlice)
                            }
                            val nextCode = remember(acc.sharedSecret, timeSlice, showNextPreview) {
                                if (showNextPreview) {
                                    SteamTotp.generateSteamGuardCodeForSlice(acc.sharedSecret, timeSlice + 1L)
                                } else null
                            }
                            val subtitleText = buildAccountSubtitle(
                                account = acc,
                                lastCopiedAtMs = lastCopiedMap[acc.id],
                                timeFormatter = timeFormatter
                            )

                            CodeWallAccountRow(
                                account = acc,
                                subtitle = subtitleText,
                                code = code,
                                nextCode = nextCode,
                                progress = progress,
                                remainingSeconds = remainingSeconds,
                                isSelected = viewMode == AuthViewMode.FOCUS && isSelected,
                                showDivider = visibleIdx < filteredAccounts.lastIndex,
                                onClick = {
                                    selectedIndex = realIndex
                                    if (viewMode == AuthViewMode.WALL) {
                                        copyAccountCode(acc, code)
                                    }
                                },
                                onLongClick = {
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    actionSheetAccount = acc
                                },
                                onMoreClick = { actionSheetAccount = acc }
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }

        // Section: Management & Import/Export
        item {
            CupertinoSection(
                title = "安全与备份",
                footer = "密钥经 Android Keystore AES-256-GCM 硬件隔离加密，剪贴板标记为敏感内容并在 60 秒后自动清空。"
            ) {
                CupertinoCell(
                    title = "进入令牌页时需要身份验证",
                    subtitle = if (biometricAvailable) "每次进入令牌页时验证生物识别或设备锁屏" else "此设备未设置可用的生物识别或锁屏凭据",
                    icon = Icons.Default.Fingerprint,
                    iconBackgroundColor = CupertinoColors.systemIndigo,
                    trailingContent = {
                        CupertinoSwitch(
                            checked = requireBiometricUnlock,
                            enabled = biometricAvailable || requireBiometricUnlock,
                            onCheckedChange = { enabled ->
                                if (enabled && !biometricAvailable) {
                                    showNotice("请先在系统设置中录入生物识别或锁屏密码", isError = true)
                                } else {
                                    requireBiometricUnlock = enabled
                                    biometricError = null
                                    preferences.edit().putBoolean("require_biometric_unlock", enabled).apply()
                                    showNotice(if (enabled) "已开启身份验证锁" else "已关闭身份验证锁")
                                }
                            }
                        )
                    }
                )
                CupertinoCell(
                    title = "从文件导入 .maFile / 加密备份",
                    subtitle = "支持一次多选 .maFile 文件，或恢复 .llbackup 加密备份",
                    icon = Icons.Default.FileOpen,
                    iconBackgroundColor = CupertinoColors.systemTeal,
                    onClick = { launchSafOpenDocuments() }
                )
                CupertinoCell(
                    title = "粘贴导入 otpauth:// / JSON",
                    subtitle = "支持多行 maFile JSON、otpauth://totp 链接或账号数组",
                    icon = Icons.Default.ContentPaste,
                    iconBackgroundColor = CupertinoColors.systemBlue,
                    onClick = { showMaFileDialog = true }
                )
                CupertinoCell(
                    title = "手动添加共享密钥",
                    subtitle = "输入账号名与 Base64 格式 shared_secret",
                    icon = Icons.Default.Key,
                    iconBackgroundColor = CupertinoColors.systemOrange,
                    onClick = { showManualAddDialog = true }
                )
                CupertinoCell(
                    title = "立即与 Valve 官方校时",
                    subtitle = "独立于加速开关同步服务器时间",
                    icon = Icons.Default.Sync,
                    iconBackgroundColor = CupertinoColors.systemGreen,
                    showDivider = accounts.isNotEmpty(),
                    onClick = { syncTime() }
                )
                if (accounts.isNotEmpty()) {
                    CupertinoCell(
                        title = "导出加密备份文件 (.llbackup)",
                        subtitle = "口令加密所有令牌，可安全迁移到新设备",
                        icon = Icons.Default.Download,
                        iconBackgroundColor = CupertinoColors.brandPrimary,
                        showDivider = false,
                        onClick = {
                            exportPassphrase = ""
                            confirmExportPassphrase = ""
                            exportPassphraseError = null
                            showExportPasswordDialog = true
                        }
                    )
                }
            }
        }

        item {
            Spacer(modifier = Modifier.height(120.dp))
        }
    }

    // Per-account action sheet (long press or more button)
    actionSheetAccount?.let { account ->
        val code = SteamTotp.generateSteamGuardCodeForSlice(account.sharedSecret, timeSlice)
        LaneBottomSheet(
            onDismiss = { actionSheetAccount = null },
            title = account.accountName
        ) {
            LaneSheetAction(
                title = "复制当前验证码 ($code)",
                subtitle = "标记为敏感剪贴板，60 秒后自动清除",
                icon = Icons.Default.ContentCopy,
                onClick = {
                    actionSheetAccount = null
                    copyAccountCode(account, code)
                }
            )
            if (viewMode == AuthViewMode.WALL) {
                LaneSheetAction(
                    title = "在专注模式中大字查看",
                    icon = Icons.Default.ZoomIn,
                    onClick = {
                        val idx = accounts.indexOfFirst { it.id == account.id }
                        if (idx >= 0) selectedIndex = idx
                        viewMode = AuthViewMode.FOCUS
                        actionSheetAccount = null
                    }
                )
            }
            if (account.identitySecret.isNotBlank()) {
                LaneSheetAction(
                    title = "生成交易/市场确认 Hash",
                    subtitle = "基于 identity_secret 生成 conf 签名",
                    icon = Icons.Default.VerifiedUser,
                    onClick = {
                        actionSheetAccount = null
                        val nowSec = SteamTotp.currentSyncedTimeSeconds()
                        val hash = SteamTotp.generateConfirmationHash(account.identitySecret, nowSec, "conf")
                        if (!hash.isNullOrBlank()) {
                            copySensitiveText("Steam Conf Hash", "$nowSec:$hash", "已复制 ${account.accountName} 交易确认 Hash")
                        }
                    }
                )
            }
            LaneSheetAction(
                title = "重命名账号",
                icon = Icons.Default.Edit,
                onClick = {
                    actionSheetAccount = null
                    pendingRenameAccount = account
                }
            )
            LaneSheetAction(
                title = "导出单个 .maFile 文件",
                subtitle = "以文件形式保存，请妥善保管导出文件",
                icon = Icons.Default.SaveAlt,
                onClick = {
                    actionSheetAccount = null
                    val safeName = account.accountName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "steam" }
                    val jsonBytes = storage.exportAccountMaFile(account).toByteArray(Charsets.UTF_8)
                    launchSafCreateDocument(
                        fileName = "$safeName.maFile",
                        mimeType = "application/json",
                        payload = jsonBytes,
                        successMsg = "已导出 ${account.accountName}.maFile"
                    )
                }
            )
            LaneSheetAction(
                title = "删除此账号",
                subtitle = "删除前请确保已有可用备份",
                icon = Icons.Default.DeleteOutline,
                isDestructive = true,
                onClick = {
                    actionSheetAccount = null
                    pendingDeleteAccount = account
                }
            )
        }
    }

    // Rename dialog
    pendingRenameAccount?.let { account ->
        var newName by remember(account.id) { mutableStateOf(account.accountName) }
        var renameError by remember(account.id) { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { pendingRenameAccount = null },
            containerColor = CupertinoColors.secondarySystemGroupedBackground,
            title = { Text("重命名账号", fontWeight = FontWeight.Bold) },
            text = {
                LaneTextField(
                    value = newName,
                    onValueChange = {
                        newName = it
                        if (renameError != null) renameError = null
                    },
                    label = "账号名称",
                    placeholder = "输入新名称",
                    errorText = renameError
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = newName.trim()
                        if (trimmed.isEmpty()) {
                            renameError = "名称不能为空"
                            return@TextButton
                        }
                        coroutineScope.launch {
                            val (ok, updated, decryptErr) = withContext(Dispatchers.IO) {
                                val res = storage.renameAccount(account.id, trimmed)
                                val err = storage.hasDecryptionError()
                                val list = if (res) storage.getAccounts() else emptyList()
                                Triple(res, list, err)
                            }
                            hasDecryptError = decryptErr
                            if (ok) {
                                accounts = updated
                                pendingRenameAccount = null
                                showNotice("已重命名为「$trimmed」")
                            } else if (decryptErr) {
                                pendingRenameAccount = null
                                showNotice("加密库解密异常，已拒绝修改", isError = true)
                            } else {
                                renameError = "存在同名账号，请换一个名称"
                            }
                        }
                    }
                ) {
                    Text("保存", color = CupertinoColors.brandPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRenameAccount = null }) {
                    Text("取消", color = CupertinoColors.secondaryLabel)
                }
            }
        )
    }

    // Confirm delete dialog
    pendingDeleteAccount?.let { account ->
        AlertDialog(
            onDismissRequest = { pendingDeleteAccount = null },
            containerColor = CupertinoColors.secondarySystemGroupedBackground,
            title = { Text("删除令牌账号？", fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    "确定删除「${account.accountName}」吗？删除后将无法再生成该账号的验证码。请先确认已有可用备份。",
                    color = CupertinoColors.secondaryLabel
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val removedIndex = accounts.indexOfFirst { it.id == account.id }
                        pendingDeleteAccount = null
                        coroutineScope.launch {
                            val (removed, updated, decryptErr) = withContext(Dispatchers.IO) {
                                val ok = storage.removeAccount(account.id)
                                val err = storage.hasDecryptionError()
                                val list = if (ok) storage.getAccounts() else emptyList()
                                Triple(ok, list, err)
                            }
                            hasDecryptError = decryptErr
                            if (removed) {
                                accounts = updated
                                selectedIndex = when {
                                    accounts.isEmpty() -> 0
                                    selectedIndex > removedIndex -> selectedIndex - 1
                                    selectedIndex == removedIndex -> removedIndex.coerceAtMost(accounts.lastIndex)
                                    else -> selectedIndex
                                }
                                showNotice("已删除账号 ${account.accountName}")
                            } else {
                                showNotice("加密库解密异常，已拒绝修改以保护原数据", isError = true)
                            }
                        }
                    }
                ) {
                    Text("删除", color = CupertinoColors.systemRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteAccount = null }) {
                    Text("取消", color = CupertinoColors.secondaryLabel)
                }
            }
        )
    }

    // Dialog 1: Manual Add Account (using LaneTextField with inline validation & secret masking)
    if (showManualAddDialog) {
        var inputName by remember { mutableStateOf("") }
        var inputSecret by remember { mutableStateOf("") }
        var nameError by remember { mutableStateOf<String?>(null) }
        var secretError by remember { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { showManualAddDialog = false },
            containerColor = CupertinoColors.secondarySystemGroupedBackground,
            title = {
                Text(
                    text = "添加 Steam 令牌",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = CupertinoColors.label
                )
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    LaneTextField(
                        value = inputName,
                        onValueChange = {
                            inputName = it
                            if (nameError != null) nameError = null
                        },
                        label = "账号名称",
                        placeholder = "例如: SteamPlayer",
                        errorText = nameError
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    LaneTextField(
                        value = inputSecret,
                        onValueChange = {
                            inputSecret = it
                            if (secretError != null) secretError = null
                        },
                        label = "Shared Secret (Base64)",
                        placeholder = "输入或粘贴 Base64 共享密钥",
                        errorText = secretError,
                        isSecret = true,
                        showPasteButton = true
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmedName = inputName.trim()
                        val trimmedSecret = inputSecret.trim()
                        var valid = true
                        if (trimmedName.isEmpty()) {
                            nameError = "请输入账号名称"
                            valid = false
                        }
                        if (!SteamTotp.isValidBase64Secret(trimmedSecret)) {
                            secretError = "不是有效的 Base64 共享密钥"
                            valid = false
                        }
                        if (!valid) return@TextButton

                        val newAcc = SteamAccount(
                            id = "steam_${UUID.randomUUID()}",
                            accountName = trimmedName,
                            sharedSecret = trimmedSecret
                        )
                        coroutineScope.launch {
                            val (saved, updated, decryptErr) = withContext(Dispatchers.IO) {
                                val ok = storage.addAccount(newAcc)
                                val err = storage.hasDecryptionError()
                                val list = if (ok) storage.getAccounts() else emptyList()
                                Triple(ok, list, err)
                            }
                            hasDecryptError = decryptErr
                            if (saved) {
                                accounts = updated
                                selectedIndex = accounts.indexOfFirst { it.id == newAcc.id }.coerceAtLeast(0)
                                showManualAddDialog = false
                                showNotice("已加密保存账号「$trimmedName」")
                            } else {
                                showManualAddDialog = false
                                showNotice("加密库解密异常，已拒绝写入以保护原数据", isError = true)
                            }
                        }
                    }
                ) {
                    Text("添加", color = CupertinoColors.brandPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showManualAddDialog = false }) {
                    Text("取消", color = CupertinoColors.secondaryLabel)
                }
            }
        )
    }

    // Dialog 2: Paste maFile JSON / otpauth URI / JSON Array Backup (multiline LaneTextField)
    if (showMaFileDialog) {
        var inputJson by remember { mutableStateOf("") }
        var pasteError by remember { mutableStateOf<String?>(null) }

        AlertDialog(
            onDismissRequest = { showMaFileDialog = false },
            containerColor = CupertinoColors.secondarySystemGroupedBackground,
            title = {
                Text(
                    text = "粘贴导入 .maFile / otpauth://",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = CupertinoColors.label
                )
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    LaneTextField(
                        value = inputJson,
                        onValueChange = {
                            inputJson = it
                            if (pasteError != null) pasteError = null
                        },
                        label = "支持 .maFile JSON、多行 otpauth:// 链接或备份数组",
                        placeholder = "{\"shared_secret\":\"...\"} 或 otpauth://totp/...",
                        errorText = pasteError,
                        singleLine = false,
                        minLines = 3,
                        maxLines = 6,
                        showPasteButton = true
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val rawInput = inputJson
                        if (rawInput.isBlank()) {
                            pasteError = "请粘贴内容后再导入"
                            return@TextButton
                        }
                        coroutineScope.launch {
                            val (imported, updated, decryptErr) = withContext(Dispatchers.IO) {
                                val count = storage.importFlexibleText(rawInput)
                                val err = storage.hasDecryptionError()
                                val list = if (count > 0) storage.getAccounts() else emptyList()
                                Triple(count, list, err)
                            }
                            hasDecryptError = decryptErr
                            if (imported > 0) {
                                accounts = updated
                                selectedIndex = (accounts.size - 1).coerceAtLeast(0)
                                showMaFileDialog = false
                                showNotice("已导入 $imported 个令牌账号")
                            } else if (hasDecryptError) {
                                showMaFileDialog = false
                                showNotice("加密库解密异常，已拒绝导入以保护原数据", isError = true)
                            } else {
                                pasteError = "格式解析失败或密钥无效，请检查内容"
                            }
                        }
                    }
                ) {
                    Text("导入", color = CupertinoColors.brandPrimary, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showMaFileDialog = false }) {
                    Text("取消", color = CupertinoColors.secondaryLabel)
                }
            }
        )
    }

    // Export encrypted backup passphrase dialog
    if (showExportPasswordDialog) {
        AlertDialog(
            onDismissRequest = {
                if (!isExportingBackup) {
                    showExportPasswordDialog = false
                    exportPassphrase = ""
                    confirmExportPassphrase = ""
                    exportPassphraseError = null
                }
            },
            containerColor = CupertinoColors.secondarySystemGroupedBackground,
            title = { Text("创建加密备份", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(
                        "设置至少 10 位备份口令。恢复备份时需要在另一台设备输入同一口令；LenuLane 不会保存或上传口令。",
                        color = CupertinoColors.secondaryLabel,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    LaneTextField(
                        value = exportPassphrase,
                        onValueChange = {
                            exportPassphrase = it
                            if (exportPassphraseError != null) exportPassphraseError = null
                        },
                        label = "备份口令（至少 10 位）",
                        placeholder = "输入加密口令",
                        isSecret = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    LaneTextField(
                        value = confirmExportPassphrase,
                        onValueChange = {
                            confirmExportPassphrase = it
                            if (exportPassphraseError != null) exportPassphraseError = null
                        },
                        label = "确认口令",
                        placeholder = "再次输入口令",
                        errorText = exportPassphraseError,
                        isSecret = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isExportingBackup,
                    onClick = {
                        when {
                            exportPassphrase.length < 10 -> exportPassphraseError = "备份口令至少需要 10 位"
                            exportPassphrase != confirmExportPassphrase -> exportPassphraseError = "两次输入的口令不一致"
                            else -> {
                                isExportingBackup = true
                                val password = exportPassphrase.toCharArray()
                                coroutineScope.launch {
                                    val backup = try {
                                        withContext(Dispatchers.IO) {
                                            storage.exportEncryptedBackup(password)
                                        }
                                    } finally {
                                        password.fill(0.toChar())
                                    }
                                    isExportingBackup = false
                                    exportPassphrase = ""
                                    confirmExportPassphrase = ""
                                    exportPassphraseError = null
                                    showExportPasswordDialog = false
                                    if (backup == null) {
                                        showNotice("令牌库不可读取或没有可导出的账号", isError = true)
                                    } else {
                                        launchSafCreateDocument(
                                            fileName = "LenuLane-backup.llbackup",
                                            mimeType = "application/octet-stream",
                                            payload = backup,
                                            successMsg = "加密备份已保存"
                                        )
                                    }
                                }
                            }
                        }
                    }
                ) {
                    Text(
                        if (isExportingBackup) "加密中…" else "生成文件",
                        color = CupertinoColors.brandPrimary,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isExportingBackup,
                    onClick = {
                        showExportPasswordDialog = false
                        exportPassphrase = ""
                        confirmExportPassphrase = ""
                        exportPassphraseError = null
                    }
                ) {
                    Text("取消", color = CupertinoColors.secondaryLabel)
                }
            }
        )
    }

    // Import encrypted backup passphrase dialog
    if (showImportPasswordDialog) {
        AlertDialog(
            onDismissRequest = {
                if (!isImportingBackup) {
                    showImportPasswordDialog = false
                    importPassphrase = ""
                    importPasswordError = null
                    pendingImportBytes?.fill(0)
                    pendingImportBytes = null
                }
            },
            containerColor = CupertinoColors.secondarySystemGroupedBackground,
            title = { Text("解锁加密备份", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(
                        "输入创建备份时设置的口令。导入会按账号名称合并，同名账号将被备份中的数据替换。",
                        color = CupertinoColors.secondaryLabel,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    LaneTextField(
                        value = importPassphrase,
                        onValueChange = {
                            importPassphrase = it
                            if (importPasswordError != null) importPasswordError = null
                        },
                        label = "备份口令",
                        placeholder = "输入解密口令",
                        errorText = importPasswordError,
                        isSecret = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isImportingBackup && importPassphrase.isNotEmpty(),
                    onClick = {
                        val bytes = pendingImportBytes
                        if (bytes != null) {
                            isImportingBackup = true
                            val password = importPassphrase.toCharArray()
                            coroutineScope.launch {
                                val imported = try {
                                    withContext(Dispatchers.IO) {
                                        storage.importEncryptedBackup(bytes, password)
                                    }
                                } finally {
                                    password.fill(0.toChar())
                                }
                                isImportingBackup = false
                                hasDecryptError = storage.hasDecryptionError()
                                if (imported > 0) {
                                    bytes.fill(0)
                                    pendingImportBytes = null
                                    importPassphrase = ""
                                    importPasswordError = null
                                    showImportPasswordDialog = false
                                    accounts = withContext(Dispatchers.IO) { storage.getAccounts() }
                                    selectedIndex = (accounts.size - 1).coerceAtLeast(0)
                                    showNotice("已恢复 $imported 个令牌账号")
                                } else if (hasDecryptError) {
                                    bytes.fill(0)
                                    pendingImportBytes = null
                                    importPassphrase = ""
                                    importPasswordError = null
                                    showImportPasswordDialog = false
                                    showNotice("本地令牌库解密异常，已拒绝写入以保护原数据", isError = true)
                                } else {
                                    importPassphrase = ""
                                    importPasswordError = "口令错误或备份文件已损坏，请重新输入"
                                }
                            }
                        }
                    }
                ) {
                    Text(
                        if (isImportingBackup) "解密中…" else "解密并导入",
                        color = CupertinoColors.brandPrimary,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isImportingBackup,
                    onClick = {
                        showImportPasswordDialog = false
                        importPassphrase = ""
                        importPasswordError = null
                        pendingImportBytes?.fill(0)
                        pendingImportBytes = null
                    }
                ) {
                    Text("取消", color = CupertinoColors.secondaryLabel)
                }
            }
        )
    }
}

@Composable
private fun ClockStatusPill(
    label: String,
    dotColor: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(CupertinoColors.secondarySystemGroupedBackground)
            .border(0.5.dp, CupertinoColors.cardBorder, CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = label,
                fontSize = 11.sp,
                maxLines = 1,
                color = CupertinoColors.secondaryLabel
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CodeWallAccountRow(
    account: SteamAccount,
    subtitle: String,
    code: String,
    nextCode: String?,
    progress: Float,
    remainingSeconds: Int,
    isSelected: Boolean,
    showDivider: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onMoreClick: () -> Unit
) {
    val ringColor = if (remainingSeconds <= 5) CupertinoColors.systemRed else CupertinoColors.brandPrimary
    val animatedSweep by animateFloatAsState(
        targetValue = (progress.coerceIn(0f, 1f)) * 360f,
        label = "wall_ring"
    )
    val trackColor = CupertinoColors.systemGray5

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isSelected) CupertinoColors.brandContainer.copy(alpha = 0.35f) else Color.Transparent)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Circular countdown ring
            Box(
                modifier = Modifier.size(34.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val strokeWidth = 3.dp.toPx()
                    val inset = strokeWidth / 2f
                    val arcSize = Size(size.width - strokeWidth, size.height - strokeWidth)
                    drawArc(
                        color = trackColor,
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = strokeWidth)
                    )
                    drawArc(
                        color = ringColor,
                        startAngle = -90f,
                        sweepAngle = animatedSweep,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = strokeWidth, cap = StrokeCap.Round)
                    )
                }
                Text(
                    text = "$remainingSeconds",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    color = ringColor
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = account.accountName,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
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

            Spacer(modifier = Modifier.width(10.dp))

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = code,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace,
                    letterSpacing = 2.sp,
                    color = CupertinoColors.label
                )
                if (nextCode != null) {
                    Text(
                        text = "下个 $nextCode",
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        color = CupertinoColors.tertiaryLabel
                    )
                }
            }

            IconButton(
                onClick = onMoreClick,
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = "更多操作",
                    tint = CupertinoColors.secondaryLabel,
                    modifier = Modifier.size(18.dp)
                )
            }
        }

        if (showDivider) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 60.dp)
                    .height(0.5.dp)
                    .background(CupertinoColors.separator)
            )
        }
    }
}

@Composable
private fun FocusAccountCard(
    account: SteamAccount,
    currentCode: String,
    nextCode: String?,
    remainingSeconds: Int,
    progress: Float,
    onCopyCode: () -> Unit,
    onCopyConfHash: () -> Unit,
    onMore: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = CupertinoColors.secondarySystemGroupedBackground,
        border = BorderStroke(0.5.dp, CupertinoColors.cardBorder),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onCopyCode)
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
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(CupertinoColors.brandContainer),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Person,
                            contentDescription = null,
                            tint = CupertinoColors.brandOnContainer,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = account.accountName,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = CupertinoColors.label
                    )
                }
                IconButton(onClick = onMore, modifier = Modifier.size(40.dp)) {
                    Icon(
                        imageVector = Icons.Default.MoreHoriz,
                        contentDescription = "账号菜单",
                        tint = CupertinoColors.secondaryLabel
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            Text(
                text = "STEAM GUARD 验证码",
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 1.2.sp,
                color = CupertinoColors.secondaryLabel,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = currentCode,
                fontSize = 46.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                letterSpacing = 8.sp,
                color = CupertinoColors.label,
                modifier = Modifier.align(Alignment.CenterHorizontally)
            )

            if (nextCode != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "即将切换为 $nextCode",
                    fontSize = 12.sp,
                    fontFamily = FontFamily.Monospace,
                    color = CupertinoColors.tertiaryLabel,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                )
            }

            Spacer(modifier = Modifier.height(18.dp))

            val animatedProgress by animateFloatAsState(
                targetValue = progress,
                label = "totp_progress"
            )
            val progressColor = if (remainingSeconds <= 5) CupertinoColors.systemRed else CupertinoColors.brandPrimary

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(CupertinoColors.systemGray5)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fraction = animatedProgress.coerceIn(0f, 1f))
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(progressColor)
                )
            }

            Spacer(modifier = Modifier.height(18.dp))

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = CupertinoColors.brandContainer,
                border = BorderStroke(1.dp, CupertinoColors.brandSecondary),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(onClick = onCopyCode)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.ContentCopy,
                        contentDescription = null,
                        tint = CupertinoColors.brandOnContainer,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "点击复制验证码",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = CupertinoColors.brandOnContainer
                    )
                }
            }

            if (account.identitySecret.isNotBlank()) {
                Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = CupertinoColors.systemGroupedBackground,
                    border = BorderStroke(0.5.dp, CupertinoColors.cardBorder),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onCopyConfHash)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "交易 / 市场确认 Hash",
                            fontSize = 12.sp,
                            color = CupertinoColors.secondaryLabel
                        )
                        Text(
                            text = "生成并复制",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = CupertinoColors.brandPrimary
                        )
                    }
                }
            }
        }
    }
}

private fun buildAccountSubtitle(
    account: SteamAccount,
    lastCopiedAtMs: Long?,
    timeFormatter: SimpleDateFormat
): String {
    val parts = mutableListOf<String>()
    if (account.steamId.isNotBlank()) {
        val id = account.steamId
        val masked = if (id.length > 8) "${id.take(4)}…${id.takeLast(4)}" else id
        parts += "SteamID $masked"
    }
    if (account.identitySecret.isNotBlank()) {
        parts += "支持交易确认"
    }
    if (lastCopiedAtMs != null) {
        parts += "已复制 ${timeFormatter.format(Date(lastCopiedAtMs))}"
    }
    return if (parts.isEmpty()) "Steam Guard · 点击复制" else parts.joinToString(" · ")
}

private const val MAX_BACKUP_FILE_BYTES = 2 * 1024 * 1024

internal sealed interface BoundedReadResult {
    data class Success(val bytes: ByteArray) : BoundedReadResult
    object TooLarge : BoundedReadResult
    object IoError : BoundedReadResult
}

internal fun readBoundedBytes(input: InputStream, maxBytes: Int): BoundedReadResult {
    val buffer = ByteArray(8192)
    val output = ByteArrayOutputStream()
    var total = 0
    while (true) {
        val read = input.read(buffer)
        if (read <= 0) break
        total += read
        if (total > maxBytes) {
            buffer.fill(0)
            return BoundedReadResult.TooLarge
        }
        output.write(buffer, 0, read)
    }
    buffer.fill(0)
    return BoundedReadResult.Success(output.toByteArray())
}
