package net.steampp.wattkit.ui.screens

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.channels.Channel
import net.steampp.wattkit.MainActivity
import net.steampp.wattkit.ui.cupertino.CupertinoColors

private const val VAULT_LOCK = "require_biometric_unlock"
private const val STRONG_OR_CREDENTIAL = BiometricManager.Authenticators.BIOMETRIC_STRONG or
    BiometricManager.Authenticators.DEVICE_CREDENTIAL
private const val WEAK = BiometricManager.Authenticators.BIOMETRIC_WEAK

@Composable
internal fun TokenVaultGate(content: @Composable (VaultDocuments, Boolean, Boolean, (Boolean) -> Unit) -> Unit) {
    val activity = LocalContext.current as? MainActivity ?: return
    val preferences = remember(activity) { activity.getSharedPreferences("wattkit_preferences", Context.MODE_PRIVATE) }
    val manager = remember(activity) { BiometricManager.from(activity) }
    val keyguard = remember(activity) { activity.getSystemService(KeyguardManager::class.java) }
    fun canAuthenticate(): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        manager.canAuthenticate(STRONG_OR_CREDENTIAL) == BiometricManager.BIOMETRIC_SUCCESS
    } else {
        keyguard?.isDeviceSecure == true || manager.canAuthenticate(WEAK) == BiometricManager.BIOMETRIC_SUCCESS
    }

    val documents = remember { VaultDocuments() }
    var requireUnlock by remember { mutableStateOf(preferences.getBoolean(VAULT_LOCK, false)) }
    var unlocked by remember { mutableStateOf(false) }
    var available by remember { mutableStateOf(canAuthenticate()) }
    var error by remember { mutableStateOf<String?>(null) }
    var request by remember { mutableStateOf<UnlockRequest?>(null) }
    var prompt by remember { mutableStateOf<BiometricPrompt?>(null) }

    DisposableEffect(activity, documents) {
        val window = activity.window
        val wasSecure = (window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        var active = true
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> available = canAuthenticate()
                Lifecycle.Event.ON_STOP -> {
                    unlocked = false
                    error = null
                }
                else -> Unit
            }
        }
        activity.lifecycle.addObserver(lifecycleObserver)
        val authPrompt = BiometricPrompt(activity, ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val completed = request ?: return
                    if (!active) return
                    request = null
                    if (completed == UnlockRequest.ENABLE) {
                        preferences.edit().putBoolean(VAULT_LOCK, true).apply()
                        requireUnlock = true
                    }
                    unlocked = true
                    error = null
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (!active || request == null) return
                    request = null
                    error = errString.toString()
                }
            }
        )
        prompt = authPrompt
        onDispose {
            active = false
            authPrompt.cancelAuthentication()
            activity.lifecycle.removeObserver(lifecycleObserver)
            documents.close()
            if (!wasSecure) window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    fun authenticate(purpose: UnlockRequest) {
        val authPrompt = prompt ?: return
        if (request != null) return
        available = canAuthenticate()
        if (!available) return
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(if (purpose == UnlockRequest.ENABLE) "启用令牌页锁" else "解锁令牌库")
            .setSubtitle("使用生物识别或设备锁屏凭据验证身份")
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> info.setAllowedAuthenticators(STRONG_OR_CREDENTIAL)
            keyguard?.isDeviceSecure == true -> info.setAllowedAuthenticators(WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
            else -> info.setAllowedAuthenticators(WEAK).setNegativeButtonText("取消")
        }
        request = purpose
        error = null
        try {
            authPrompt.authenticate(info.build())
        } catch (_: IllegalArgumentException) {
            request = null
            error = "系统身份验证无法启动，请检查设备的锁屏设置。"
        }
    }

    if (requireUnlock && !unlocked) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(Icons.Default.Fingerprint, contentDescription = null, tint = CupertinoColors.brandPrimary)
            Text("令牌库已锁定", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Text(
                if (available) "验证身份后查看验证码或继续文件操作。"
                else "请在系统设置中配置锁屏凭据，再返回这里验证身份。",
                color = CupertinoColors.secondaryLabel
            )
            error?.let { Text(it, color = CupertinoColors.systemRed) }
            if (available) {
                Button(onClick = { authenticate(UnlockRequest.UNLOCK) }, enabled = request == null) { Text("验证身份") }
            } else {
                OutlinedButton(onClick = {
                    try {
                        activity.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                    } catch (_: android.content.ActivityNotFoundException) {
                        error = "请从系统设置打开安全与锁屏选项。"
                    }
                }) { Text("打开安全设置") }
            }
        }
    } else {
        content(documents, requireUnlock, available && request == null) { enabled ->
            if (enabled) {
                authenticate(UnlockRequest.ENABLE)
            } else if (unlocked) {
                requireUnlock = false
                unlocked = false
                preferences.edit().putBoolean(VAULT_LOCK, false).apply()
            }
        }
        if (error != null) {
            AlertDialog(
                onDismissRequest = { error = null },
                title = { Text("身份验证未完成") },
                text = { Text(error.orEmpty()) },
                confirmButton = { TextButton(onClick = { error = null }) { Text("关闭") } }
            )
        }
    }
}

private enum class UnlockRequest { ENABLE, UNLOCK }

internal sealed interface VaultExport {
    data class Encrypted(val bytes: ByteArray) : VaultExport
    data class MaFile(val accountId: String) : VaultExport

    fun clear() {
        if (this is Encrypted) bytes.fill(0)
    }
}

internal sealed interface VaultDocumentResult {
    data class Import(val uris: List<Uri>) : VaultDocumentResult
    data class Export(val uri: Uri, val payload: VaultExport) : VaultDocumentResult

    fun clear() {
        if (this is Export) payload.clear()
    }
}

/** Holds system picker results while the vault relocks in the background. */
internal class VaultDocuments {
    val results = Channel<VaultDocumentResult>(Channel.UNLIMITED, onUndeliveredElement = { it.clear() })
    private var pendingExport: VaultExport? = null

    fun create(activity: MainActivity, intent: Intent, payload: VaultExport): Boolean {
        val launched = activity.launchForResult(intent, MainActivity.RC_CREATE_DOCUMENT) { code, data ->
            val export = pendingExport ?: return@launchForResult
            pendingExport = null
            val uri = data?.data
            if (code != Activity.RESULT_OK || uri == null) export.clear()
            else deliver(VaultDocumentResult.Export(uri, export))
        }
        if (launched) pendingExport = payload else payload.clear()
        return launched
    }

    fun open(activity: MainActivity, intent: Intent): Boolean =
        activity.launchForResult(intent, MainActivity.RC_OPEN_DOCUMENT) { code, data ->
            if (code != Activity.RESULT_OK || data == null) return@launchForResult
            val uris = buildSet {
                data.data?.let(::add)
                data.clipData?.let { clip ->
                    repeat(clip.itemCount) { index -> clip.getItemAt(index).uri?.let(::add) }
                }
            }
            if (uris.isNotEmpty()) deliver(VaultDocumentResult.Import(uris.toList()))
        }

    private fun deliver(result: VaultDocumentResult) {
        if (results.trySend(result).isFailure) result.clear()
    }

    fun close() {
        pendingExport?.clear()
        pendingExport = null
        results.cancel()
    }
}
