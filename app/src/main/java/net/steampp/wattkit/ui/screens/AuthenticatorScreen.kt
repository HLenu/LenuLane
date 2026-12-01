package net.steampp.wattkit.ui.screens

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import java.io.ByteArrayOutputStream
import java.io.InputStream
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.steampp.wattkit.authenticator.AccountStorage
import net.steampp.wattkit.authenticator.PortableBackupCrypto
import net.steampp.wattkit.authenticator.SteamAccount
import net.steampp.wattkit.authenticator.SteamTotp
import net.steampp.wattkit.ui.cupertino.*
import java.util.UUID

@Composable
fun AuthenticatorScreen() {
    val context = LocalContext.current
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
    var selectedIndex by remember { mutableIntStateOf(0) }
    var showManualAddDialog by remember { mutableStateOf(false) }
    var showMaFileDialog by remember { mutableStateOf(false) }
    var pendingDeleteAccount by remember { mutableStateOf<SteamAccount?>(null) }
    var showExportPasswordDialog by remember { mutableStateOf(false) }
    var showImportPasswordDialog by remember { mutableStateOf(false) }
    var exportPassphrase by remember { mutableStateOf("") }
    var confirmExportPassphrase by remember { mutableStateOf("") }
    var importPassphrase by remember { mutableStateOf("") }
    var importPasswordError by remember { mutableStateOf<String?>(null) }
    var isExportingBackup by remember { mutableStateOf(false) }
    var isImportingBackup by remember { mutableStateOf(false) }
    var pendingExportBytes by remember { mutableStateOf<ByteArray?>(null) }
    var pendingImportBytes by remember { mutableStateOf<ByteArray?>(null) }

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

    val exportDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/octet-stream")
    ) { uri ->
        val bytes = pendingExportBytes
        pendingExportBytes = null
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
                    Log.w("AuthenticatorScreen", "Failed to write encrypted backup: ${e.message}")
                    false
                } finally {
                    bytes.fill(0)
                }
                Toast.makeText(
                    context,
                    if (saved) "加密备份已保存" else "无法写入备份文件，请检查存储权限或剩余空间",
                    Toast.LENGTH_LONG
                ).show()
            }
        } else {
            bytes?.fill(0)
        }
    }

    val importDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            coroutineScope.launch {
                val readResult = withContext(Dispatchers.IO) {
                    try {
                        context.contentResolver.openInputStream(uri)?.use { stream ->
                            readBoundedBytes(stream, MAX_BACKUP_FILE_BYTES)
                        } ?: BoundedReadResult.IoError
                    } catch (e: Exception) {
                        Log.w("AuthenticatorScreen", "Failed to read selected import file: ${e.message}")
                        BoundedReadResult.IoError
                    }
                }
                when (readResult) {
                    BoundedReadResult.IoError -> {
                        Toast.makeText(context, "无法读取所选文件", Toast.LENGTH_LONG).show()
                    }
                    BoundedReadResult.TooLarge -> {
                        Toast.makeText(context, "文件超过 2 MiB，已拒绝导入", Toast.LENGTH_LONG).show()
                    }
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
                                Toast.makeText(context, "已从文件导入 $imported 个令牌账号", Toast.LENGTH_SHORT).show()
                            } else if (hasDecryptError) {
                                Toast.makeText(context, "本地加密库异常，已拒绝导入以保护原数据", Toast.LENGTH_LONG).show()
                            } else {
                                Toast.makeText(context, "文件格式不受支持或没有有效账号", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            }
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

    // 1-second ticker for TOTP countdown; code itself recomputes only when 30s timeSlice changes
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

    val activeAccount = accounts.getOrNull(selectedIndex) ?: accounts.firstOrNull()
    val currentCode = remember(activeAccount, timeSlice) {
        if (activeAccount != null && activeAccount.sharedSecret.isNotBlank()) {
            SteamTotp.generateSteamGuardCode(activeAccount.sharedSecret)
        } else {
            "-----"
        }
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
        Toast.makeText(context, successMessage, Toast.LENGTH_SHORT).show()
    }

    fun copyToClipboard(code: String) {
        if (code == "-----" || code == "ERROR") return
        copySensitiveText("Steam Guard Code", code, "已复制验证码")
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
            Toast.makeText(
                context,
                if (success) "已校准 Valve 官方时钟（偏差 ${SteamTotp.serverTimeOffset}s）"
                else if (hasCalibratedCache) "网络超时，沿用已持久化校准时钟"
                else "时钟校准失败，当前使用本地时间",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    val clockLabel = when {
        isSyncingTime -> "校准中..."
        timeSyncedFresh -> "Valve 官方时钟"
        hasCalibratedCache -> "已校准时钟（离线）"
        else -> "本地时钟"
    }
    val clockDotColor = when {
        timeSyncedFresh -> CupertinoColors.systemGreen
        hasCalibratedCache -> CupertinoColors.systemTeal
        else -> CupertinoColors.systemOrange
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
                title = "Steam 令牌",
                subtitle = "独立运行 · Keystore 硬件加密隔离与 Valve 时钟同步"
            )
            Spacer(modifier = Modifier.height(6.dp))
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
                    shadowElevation = 2.dp,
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
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(CupertinoColors.systemGroupedBackground)
                                    .border(0.5.dp, CupertinoColors.cardBorder, CircleShape)
                                    .clickable { syncTime() }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(clockDotColor)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = clockLabel,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        color = CupertinoColors.secondaryLabel
                                    )
                                }
                            }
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
                            text = "可导入 .maFile 配置文件或手动输入 shared_secret 私钥，密钥仅保存在本机 Keystore 中。",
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
                                    .height(44.dp)
                                    .clickable { showMaFileDialog = true }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        text = "导入 .maFile",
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
                                    .height(44.dp)
                                    .clickable { showManualAddDialog = true }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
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
                                    val saved = storage.addAccount(testAcc)
                                    hasDecryptError = storage.hasDecryptionError()
                                    if (saved) {
                                        accounts = storage.getAccounts()
                                        selectedIndex = accounts.indexOfFirst { it.id == testAcc.id }.coerceAtLeast(0)
                                        Toast.makeText(context, "已加载测试向量令牌，可随时删除", Toast.LENGTH_SHORT).show()
                                    } else {
                                        Toast.makeText(context, "加密库解密异常，已拒绝写入以保护原数据", Toast.LENGTH_LONG).show()
                                    }
                                }
                                .padding(horizontal = 10.dp, vertical = 6.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))
            }
        } else {
            // Section 1: Pure White TOTP Card
            item {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = CupertinoColors.secondarySystemGroupedBackground,
                    border = BorderStroke(0.5.dp, CupertinoColors.cardBorder),
                    shadowElevation = 2.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { copyToClipboard(currentCode) }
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
                                        .background(CupertinoColors.systemBlue.copy(alpha = 0.12f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Person,
                                        contentDescription = null,
                                        tint = CupertinoColors.systemBlue,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = activeAccount.accountName,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    color = CupertinoColors.label
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(CupertinoColors.systemGroupedBackground)
                                    .border(0.5.dp, CupertinoColors.cardBorder, CircleShape)
                                    .clickable { syncTime() }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .clip(CircleShape)
                                            .background(clockDotColor)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = clockLabel,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        color = CupertinoColors.secondaryLabel
                                    )
                                }
                            }
                        }

                        Spacer(modifier = Modifier.height(24.dp))

                        Text(
                            text = "STEAM GUARD 动态验证码",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = 1.2.sp,
                            color = CupertinoColors.secondaryLabel,
                            modifier = Modifier.align(Alignment.CenterHorizontally)
                        )

                        Spacer(modifier = Modifier.height(10.dp))

                        Text(
                            text = currentCode,
                            fontSize = 48.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace,
                            letterSpacing = 8.sp,
                            color = CupertinoColors.label,
                            modifier = Modifier.align(Alignment.CenterHorizontally)
                        )

                        Spacer(modifier = Modifier.height(22.dp))

                        val animatedProgress by animateFloatAsState(
                            targetValue = progress,
                            label = "totp_progress"
                        )
                        val progressColor = if (remainingSeconds <= 5) CupertinoColors.systemRed else CupertinoColors.brandPrimary

                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "30s 动态刷新 · 时差 ${SteamTotp.serverTimeOffset}s",
                                    fontSize = 12.sp,
                                    color = CupertinoColors.secondaryLabel
                                )
                                Text(
                                    text = "${remainingSeconds} 秒后更换",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = progressColor
                                )
                            }

                            Spacer(modifier = Modifier.height(6.dp))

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
                        }

                        Spacer(modifier = Modifier.height(20.dp))

                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color = CupertinoColors.brandContainer,
                            border = BorderStroke(1.dp, CupertinoColors.brandSecondary),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .clickable { copyToClipboard(currentCode) }
                        ) {
                            Row(
                                modifier = Modifier.fillMaxSize(),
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
                                    text = "点击复制动态验证码",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = CupertinoColors.brandOnContainer
                                )
                            }
                        }

                        if (activeAccount.identitySecret.isNotBlank()) {
                            Spacer(modifier = Modifier.height(10.dp))
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = CupertinoColors.secondarySystemGroupedBackground,
                                border = BorderStroke(0.5.dp, CupertinoColors.cardBorder),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val nowSec = SteamTotp.currentSyncedTimeSeconds()
                                        val hash = SteamTotp.generateConfirmationHash(
                                            activeAccount.identitySecret,
                                            nowSec,
                                            "conf"
                                        )
                                        if (!hash.isNullOrBlank()) {
                                            copySensitiveText("Steam Conf Hash", "$nowSec:$hash", "已复制交易确认 Hash")
                                        }
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "交易/市场确认 Hash (conf)",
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

                Spacer(modifier = Modifier.height(20.dp))
            }
        }

        // Section 2: Account List & Deletion
        if (accounts.isNotEmpty()) {
            item {
                CupertinoSection(
                    title = "已保存账号 (${accounts.size})"
                ) {
                    accounts.forEachIndexed { index, acc ->
                        val isSelected = index == selectedIndex
                        CupertinoCell(
                            title = acc.accountName,
                            subtitle = "ID: ${acc.id}",
                            icon = Icons.Default.AccountCircle,
                            iconBackgroundColor = if (isSelected) CupertinoColors.brandPrimary else CupertinoColors.systemGray3,
                            showDivider = index < accounts.size - 1,
                            trailingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Default.Check,
                                            contentDescription = "当前选中",
                                            tint = CupertinoColors.brandPrimary,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    IconButton(
                                        onClick = { pendingDeleteAccount = acc },
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.DeleteOutline,
                                            contentDescription = "删除账号",
                                            tint = CupertinoColors.systemRed.copy(alpha = 0.85f),
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            },
                            onClick = { selectedIndex = index }
                        )
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }

        // Section 3: Actions & Setup
        item {
            CupertinoSection(
                title = "管理与导入",
                footer = "LenuLane 令牌遵循 Steam Guard RFC-6238 规范，经 Android Keystore AES-256-GCM 加密落盘，且时钟校准独立于加速开关运行。"
            ) {
                CupertinoCell(
                    title = "进入令牌页时需要身份验证",
                    subtitle = if (biometricAvailable) "每次重新进入令牌页时验证生物识别或设备锁屏" else "此设备未设置可用的生物识别或锁屏凭据",
                    icon = Icons.Default.Fingerprint,
                    iconBackgroundColor = CupertinoColors.systemIndigo,
                    trailingContent = {
                        Switch(
                            checked = requireBiometricUnlock,
                            onCheckedChange = { enabled ->
                                if (enabled && !biometricAvailable) {
                                    Toast.makeText(context, "请先在系统设置中录入生物识别或锁屏密码", Toast.LENGTH_LONG).show()
                                } else {
                                    requireBiometricUnlock = enabled
                                    biometricError = null
                                    preferences.edit().putBoolean("require_biometric_unlock", enabled).apply()
                                    if (enabled) {
                                        Toast.makeText(context, "已开启，下次进入令牌页时需要验证身份", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            enabled = biometricAvailable || requireBiometricUnlock
                        )
                    }
                )
                CupertinoCell(
                    title = "从文件导入 .maFile / 加密备份",
                    subtitle = "选择 Steam maFile 或 LenuLane .llbackup 文件",
                    icon = Icons.Default.FileOpen,
                    iconBackgroundColor = CupertinoColors.systemTeal,
                    onClick = { importDocumentLauncher.launch(arrayOf("*/*")) }
                )
                CupertinoCell(
                    title = "粘贴导入 otpauth:// / JSON",
                    subtitle = "支持单个 maFile JSON、otpauth://totp 链接或旧版 JSON 数组",
                    icon = Icons.Default.ContentPaste,
                    iconBackgroundColor = CupertinoColors.systemBlue,
                    onClick = { showMaFileDialog = true }
                )
                CupertinoCell(
                    title = "手动添加共享密钥 (Shared Secret)",
                    subtitle = "填入并校验 Base64 格式共享私钥",
                    icon = Icons.Default.Key,
                    iconBackgroundColor = CupertinoColors.systemOrange,
                    onClick = { showManualAddDialog = true }
                )
                CupertinoCell(
                    title = "立即与 Valve 官方校时",
                    subtitle = "通过 DoH 独立同步服务器时间并持久化偏差",
                    icon = Icons.Default.Sync,
                    iconBackgroundColor = CupertinoColors.systemGreen,
                    showDivider = accounts.isNotEmpty(),
                    onClick = { syncTime() }
                )
                if (accounts.isNotEmpty()) {
                    CupertinoCell(
                        title = "导出加密备份文件",
                        subtitle = "口令加密 .llbackup，可跨设备恢复",
                        icon = Icons.Default.Download,
                        iconBackgroundColor = CupertinoColors.brandPrimary,
                        showDivider = false,
                        onClick = { showExportPasswordDialog = true }
                    )
                }
            }
        }

        item {
            Spacer(modifier = Modifier.height(120.dp))
        }
    }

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
                                Toast.makeText(context, "已删除账号 ${account.accountName}", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "加密库解密异常，已拒绝修改以保护原数据", Toast.LENGTH_LONG).show()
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

    // Dialog 1: Manual Add Account
    if (showManualAddDialog) {
        var inputName by remember { mutableStateOf("") }
        var inputSecret by remember { mutableStateOf("") }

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
                    Text(text = "账号名称", fontSize = 12.sp, color = CupertinoColors.secondaryLabel)
                    Spacer(modifier = Modifier.height(4.dp))
                    CupertinoSearchField(
                        value = inputName,
                        onValueChange = { inputName = it },
                        placeholder = "例如: SteamPlayer",
                        showSearchIcon = false
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    Text(text = "Shared Secret (Base64)", fontSize = 12.sp, color = CupertinoColors.secondaryLabel)
                    Spacer(modifier = Modifier.height(4.dp))
                    CupertinoSearchField(
                        value = inputSecret,
                        onValueChange = { inputSecret = it },
                        placeholder = "输入 Base64 共享密钥",
                        showSearchIcon = false
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (inputName.isBlank()) {
                            Toast.makeText(context, "请输入账号名称", Toast.LENGTH_SHORT).show()
                        } else if (!SteamTotp.isValidBase64Secret(inputSecret)) {
                            Toast.makeText(context, "Shared Secret 不是有效的 Base64 私钥", Toast.LENGTH_LONG).show()
                        } else {
                            val newAcc = SteamAccount(
                                id = "steam_${UUID.randomUUID()}",
                                accountName = inputName.trim(),
                                sharedSecret = inputSecret.trim()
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
                                    Toast.makeText(context, "已加密保存令牌账号", Toast.LENGTH_SHORT).show()
                                } else {
                                    Toast.makeText(context, "加密库解密异常，已拒绝写入以保护原数据", Toast.LENGTH_LONG).show()
                                }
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

    // Dialog 2: Paste maFile JSON / otpauth URI / JSON Array Backup
    if (showMaFileDialog) {
        var inputJson by remember { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = { showMaFileDialog = false },
            containerColor = CupertinoColors.secondarySystemGroupedBackground,
            title = {
                Text(
                    text = "导入 .maFile / otpauth://",
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = CupertinoColors.label
                )
            },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "请粘贴 .maFile JSON、otpauth://totp/... 链接或备份 JSON 数组:",
                        fontSize = 12.sp,
                        color = CupertinoColors.secondaryLabel
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    CupertinoSearchField(
                        value = inputJson,
                        onValueChange = { inputJson = it },
                        placeholder = "{\"shared_secret\":\"...\"} 或 otpauth://totp/...",
                        showSearchIcon = false
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val rawInput = inputJson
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
                                Toast.makeText(context, "已成功导入 $imported 个令牌账号", Toast.LENGTH_SHORT).show()
                            } else if (hasDecryptError) {
                                Toast.makeText(context, "加密库解密异常，已拒绝导入以保护原数据", Toast.LENGTH_LONG).show()
                            } else {
                                Toast.makeText(context, "格式解析失败或 secret 无效", Toast.LENGTH_LONG).show()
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

    if (showExportPasswordDialog) {
        AlertDialog(
            onDismissRequest = {
                showExportPasswordDialog = false
                exportPassphrase = ""
                confirmExportPassphrase = ""
            },
            containerColor = CupertinoColors.secondarySystemGroupedBackground,
            title = { Text("创建加密备份", fontWeight = FontWeight.Bold) },
            text = {
                Column {
                    Text(
                        "设置至少 10 位备份口令。恢复备份时需要在另一台设备输入同一口令；LenuLane 不会保存或上传口令。",
                        color = CupertinoColors.secondaryLabel,
                        fontSize = 13.sp
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = exportPassphrase,
                        onValueChange = { exportPassphrase = it },
                        label = { Text("备份口令") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedTextField(
                        value = confirmExportPassphrase,
                        onValueChange = { confirmExportPassphrase = it },
                        label = { Text("再次输入口令") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isExportingBackup,
                    onClick = {
                        when {
                            exportPassphrase.length < 10 ->
                                Toast.makeText(context, "备份口令至少需要 10 位", Toast.LENGTH_SHORT).show()
                            exportPassphrase != confirmExportPassphrase ->
                                Toast.makeText(context, "两次输入的口令不一致", Toast.LENGTH_SHORT).show()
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
                                    showExportPasswordDialog = false
                                    if (backup == null) {
                                        Toast.makeText(context, "令牌库不可读取或没有可导出的账号", Toast.LENGTH_LONG).show()
                                    } else {
                                        pendingExportBytes?.fill(0)
                                        pendingExportBytes = backup
                                        exportDocumentLauncher.launch("LenuLane-backup.llbackup")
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
                    onClick = {
                        showExportPasswordDialog = false
                        exportPassphrase = ""
                        confirmExportPassphrase = ""
                    }
                ) {
                    Text("取消", color = CupertinoColors.secondaryLabel)
                }
            }
        )
    }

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
                        fontSize = 13.sp
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = importPassphrase,
                        onValueChange = {
                            importPassphrase = it
                            if (importPasswordError != null) importPasswordError = null
                        },
                        label = { Text("备份口令") },
                        singleLine = true,
                        isError = importPasswordError != null,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                    )
                    if (importPasswordError != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = importPasswordError!!,
                            color = CupertinoColors.systemRed,
                            fontSize = 12.sp
                        )
                    }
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
                                    Toast.makeText(context, "已恢复 $imported 个令牌账号", Toast.LENGTH_SHORT).show()
                                } else if (hasDecryptError) {
                                    bytes.fill(0)
                                    pendingImportBytes = null
                                    importPassphrase = ""
                                    importPasswordError = null
                                    showImportPasswordDialog = false
                                    Toast.makeText(context, "本地令牌库解密异常，已拒绝写入以保护原数据", Toast.LENGTH_LONG).show()
                                } else {
                                    importPassphrase = ""
                                    importPasswordError = "口令错误或备份文件已损坏，请重新输入口令"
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
