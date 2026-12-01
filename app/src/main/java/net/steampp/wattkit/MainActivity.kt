package net.steampp.wattkit

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import android.util.SparseArray
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import net.steampp.wattkit.proxy.RuleManager
import net.steampp.wattkit.proxy.RuleSubscription
import net.steampp.wattkit.ui.UiIntents
import net.steampp.wattkit.ui.cupertino.AppAppearance
import net.steampp.wattkit.ui.cupertino.CupertinoColors
import net.steampp.wattkit.ui.cupertino.CupertinoTokens
import net.steampp.wattkit.ui.cupertino.LaneBottomSheet
import net.steampp.wattkit.ui.cupertino.LaneSheetAction
import net.steampp.wattkit.ui.screens.AccelerationScreen
import net.steampp.wattkit.ui.screens.AuthenticatorScreen
import net.steampp.wattkit.ui.screens.HomeScreen
import net.steampp.wattkit.ui.screens.OnboardingScreen
import net.steampp.wattkit.ui.screens.PreferencesScreen
import net.steampp.wattkit.ui.screens.SettingsScreen
import net.steampp.wattkit.vpn.WattVpnService

/** Full-screen layers rendered above the tab shell (instead of it). */
enum class MainOverlay { PREFERENCES }

class MainActivity : FragmentActivity() {
    companion object {
        const val EXTRA_INITIAL_TAB = "net.steampp.wattkit.extra.INITIAL_TAB"
        // Fixed, low request codes: the ActivityResultContracts launchers route through
        // FragmentActivity.startActivityForResult, whose registry request codes can exceed
        // 0xFFFF and make the framework throw "Can only use lower 16 bits for requestCode".
        // androidx.activity 1.9.1 allocates those codes as Random.nextInt(2147418112) + 65536,
        // so every result-taking launch (VPN consent, permissions, SAF documents) must use these.
        private const val RC_POST_NOTIFICATIONS = 4201
        private const val RC_VPN_CONSENT = 4202
        const val RC_CREATE_DOCUMENT = 4203
        const val RC_OPEN_DOCUMENT = 4204
        private const val STATE_TAB = "selected_tab"
        private const val STATE_PREFS = "show_preferences"
        private const val TAG = "MainActivity"
    }

    private var onNotificationPermissionResult: ((Boolean) -> Unit)? = null
    private var onVpnConsentResult: ((Boolean) -> Unit)? = null
    private val activityResultCallbacks = SparseArray<(Int, Intent?) -> Unit>()

    private val selectedTabState = mutableIntStateOf(0)
    private val overlayState = mutableStateOf<MainOverlay?>(null)

    fun requestNotificationPermissionThen(onResult: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            onResult(true)
            return
        }
        if (onNotificationPermissionResult != null) return
        onNotificationPermissionResult = onResult
        ActivityCompat.requestPermissions(
            this,
            arrayOf(Manifest.permission.POST_NOTIFICATIONS),
            RC_POST_NOTIFICATIONS
        )
    }

    fun requestVpnConsentThen(onResult: (Boolean) -> Unit) {
        if (onVpnConsentResult != null) return
        val prepareIntent = VpnService.prepare(this)
        if (prepareIntent == null) {
            onResult(true)
            return
        }
        onVpnConsentResult = onResult
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(prepareIntent, RC_VPN_CONSENT)
        } catch (e: Exception) {
            Log.w(TAG, "VPN consent activity could not be started: ${e.message}")
            onVpnConsentResult = null
            onResult(false)
        }
    }

    /**
     * Starts [intent] for a result under one of the fixed RC_* codes and returns false when
     * another launch already owns that code or the system has no handler for the intent.
     */
    fun launchForResult(intent: Intent, requestCode: Int, onResult: (Int, Intent?) -> Unit): Boolean {
        if (activityResultCallbacks.indexOfKey(requestCode) >= 0) {
            Log.w(TAG, "Ignoring launch for request code $requestCode: already in flight")
            return false
        }
        activityResultCallbacks.put(requestCode, onResult)
        return try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, requestCode)
            true
        } catch (e: Exception) {
            Log.w(TAG, "No handler for ${intent.action}: ${e.message}")
            activityResultCallbacks.remove(requestCode)
            false
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == RC_POST_NOTIFICATIONS) {
            val callback = onNotificationPermissionResult
            onNotificationPermissionResult = null
            callback?.invoke(grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == RC_VPN_CONSENT) {
            val callback = onVpnConsentResult
            onVpnConsentResult = null
            callback?.invoke(resultCode == Activity.RESULT_OK)
            return
        }
        val callback = activityResultCallbacks.get(requestCode)
        if (callback != null) {
            activityResultCallbacks.remove(requestCode)
            callback(resultCode, data)
        }
    }

    private fun Intent.readInitialTab(defaultTab: Int): Int {
        if (!hasExtra(EXTRA_INITIAL_TAB)) return defaultTab.coerceIn(0, 3)
        val stringVal = getStringExtra(EXTRA_INITIAL_TAB)?.toIntOrNull()
        val parsed = stringVal ?: getIntExtra(EXTRA_INITIAL_TAB, defaultTab)
        return parsed.coerceIn(0, 3)
    }

    /** Handles `lenulane://` links. Returns true when the intent was consumed as a deep link. */
    private fun handleDeepLink(intent: Intent?): Boolean {
        val data = intent?.data ?: return false
        if (!data.scheme.equals("lenulane", ignoreCase = true)) return false
        if (!data.host.equals("rules", ignoreCase = true)) {
            Toast.makeText(this, "不支持的 LenuLane 链接", Toast.LENGTH_SHORT).show()
            return true
        }
        val url = try {
            data.getQueryParameter("url")
        } catch (e: Exception) {
            null
        }
        if (url.isNullOrBlank()) {
            Toast.makeText(this, "链接里没有订阅地址", Toast.LENGTH_SHORT).show()
            return true
        }
        val error = RuleSubscription.validateUrl(url)
        if (error != null) {
            Toast.makeText(this, error, Toast.LENGTH_LONG).show()
            return true
        }
        UiIntents.requestSubscriptionReview(url)
        selectedTabState.intValue = 3
        overlayState.value = MainOverlay.PREFERENCES
        return true
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppAppearance.initialize(this)
        selectedTabState.intValue = savedInstanceState?.getInt(STATE_TAB) ?: intent.readInitialTab(0)
        if (savedInstanceState?.getBoolean(STATE_PREFS) == true) overlayState.value = MainOverlay.PREFERENCES
        if (savedInstanceState == null) handleDeepLink(intent)
        val systemDark = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val initialDark = AppAppearance.themeMode.value.resolve(systemDark)
        enableEdgeToEdge(
            statusBarStyle = if (initialDark) {
                SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            } else {
                SystemBarStyle.light(
                    android.graphics.Color.TRANSPARENT,
                    android.graphics.Color.TRANSPARENT
                )
            },
            navigationBarStyle = if (initialDark) {
                SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            } else {
                SystemBarStyle.light(
                    android.graphics.Color.TRANSPARENT,
                    android.graphics.Color.TRANSPARENT
                )
            }
        )
        setContent {
            WattKitCupertinoApp(selectedTabState, overlayState)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!handleDeepLink(intent)) {
            if (intent.hasExtra(EXTRA_INITIAL_TAB)) overlayState.value = null
            selectedTabState.intValue = intent.readInitialTab(selectedTabState.intValue)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, selectedTabState.intValue)
        outState.putBoolean(STATE_PREFS, overlayState.value == MainOverlay.PREFERENCES)
    }
}

@Composable
fun WattKitCupertinoApp(
    selectedTabState: MutableIntState,
    overlayState: MutableState<MainOverlay?>
) {
    val context = LocalContext.current
    var selectedTab by selectedTabState
    var overlay by overlayState
    val themeMode by AppAppearance.themeMode.collectAsStateWithLifecycle()
    val onboardingCompleted by AppAppearance.onboardingCompleted.collectAsStateWithLifecycle()
    val vpnConsentExplained by AppAppearance.vpnConsentExplained.collectAsStateWithLifecycle()
    val isDark = themeMode.resolve(isSystemInDarkTheme())
    val isVpnRunning by WattVpnService.isRunning.collectAsStateWithLifecycle()
    val vpnServiceStatus by WattVpnService.serviceStatus.collectAsStateWithLifecycle()
    val isSystemManaged by WattVpnService.isSystemManaged.collectAsStateWithLifecycle()
    val tabStateHolder = rememberSaveableStateHolder()

    var showVpnConsentSheet by remember { mutableStateOf(false) }

    BackHandler(enabled = overlay != null || selectedTab != 0) {
        if (overlay != null) {
            overlay = null
        } else {
            selectedTab = 0
        }
    }

    fun openSystemVpnSettings() {
        try {
            context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS))
        } catch (e: Exception) {
            Log.w("MainActivity", "VPN settings unavailable: ${e.message}")
            Toast.makeText(context, "请在系统设置 -> 网络与互联网 -> VPN 中管理始终开启状态", Toast.LENGTH_LONG).show()
        }
    }

    fun startVpnService() {
        val intent = Intent(context, WattVpnService::class.java).apply {
            action = WattVpnService.ACTION_START
            putExtra(WattVpnService.EXTRA_APP_REQUEST, true)
        }
        try {
            ContextCompat.startForegroundService(context, intent)
        } catch (e: IllegalStateException) {
            Log.w("MainActivity", "VPN service start rejected", e)
            Toast.makeText(context, "无法启动加速，请返回应用后重试", Toast.LENGTH_SHORT).show()
        } catch (e: SecurityException) {
            Log.w("MainActivity", "VPN service start denied", e)
            Toast.makeText(context, "系统未允许启动 VPN，请检查系统 VPN 设置", Toast.LENGTH_SHORT).show()
        }
    }

    fun beginVpnStart() {
        val activity = context as? MainActivity
        if (activity != null) {
            activity.requestVpnConsentThen { granted ->
                if (granted) {
                    startVpnService()
                } else {
                    Toast.makeText(context, "VPN 授权已取消，加速未能启动", Toast.LENGTH_SHORT).show()
                }
            }
        } else if (VpnService.prepare(context) == null) {
            startVpnService()
        }
    }

    fun toggleVpn() {
        if (WattVpnService.isTransitioningStatus(vpnServiceStatus)) {
            return
        }
        if (isVpnRunning && isSystemManaged) {
            Toast.makeText(context, "VPN 由系统始终开启管理，已打开系统 VPN 设置", Toast.LENGTH_LONG).show()
            openSystemVpnSettings()
        } else if (isVpnRunning) {
            val intent = Intent(context, WattVpnService::class.java).apply {
                action = WattVpnService.ACTION_STOP
            }
            try {
                context.startService(intent)
            } catch (e: IllegalStateException) {
                Log.w("MainActivity", "Stop request rejected: ${e.message}")
                Toast.makeText(context, "无法发送停止请求，请稍后重试", Toast.LENGTH_SHORT).show()
            }
        } else if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            val activity = context as? MainActivity
            if (activity != null) {
                activity.requestNotificationPermissionThen { granted ->
                    if (!granted) {
                        Toast.makeText(
                            context,
                            "通知权限未开启，VPN 仍可运行，但通知可能不会显示在通知栏",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                    if (vpnConsentExplained) beginVpnStart() else showVpnConsentSheet = true
                }
            } else if (vpnConsentExplained) {
                beginVpnStart()
            } else {
                showVpnConsentSheet = true
            }
        } else if (vpnConsentExplained) {
            beginVpnStart()
        } else {
            showVpnConsentSheet = true
        }
    }

    fun restartVpn() {
        if (WattVpnService.isTransitioningStatus(vpnServiceStatus)) {
            return
        }
        if (isVpnRunning && isSystemManaged) {
            Toast.makeText(context, "VPN 由系统始终开启管理，请在系统 VPN 设置中调整", Toast.LENGTH_LONG).show()
            openSystemVpnSettings()
        } else if (isVpnRunning) {
            val intent = Intent(context, WattVpnService::class.java).apply {
                action = WattVpnService.ACTION_RESTART
                putExtra(WattVpnService.EXTRA_APP_REQUEST, true)
            }
            try {
                context.startService(intent)
            } catch (e: IllegalStateException) {
                Log.w("MainActivity", "Restart request rejected: ${e.message}")
                Toast.makeText(context, "无法重建隧道，请稍后重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    SideEffect {
        (context as? Activity)?.window?.let { window ->
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.isAppearanceLightStatusBars = !isDark
            controller.isAppearanceLightNavigationBars = !isDark
        }
    }

    CupertinoColors.Theme(isDark) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(CupertinoColors.systemGroupedBackground)
                .statusBarsPadding()
        ) {
            if (!onboardingCompleted) {
                OnboardingScreen(
                    onFinished = { profileId ->
                        if (profileId != null) {
                            RuleManager.applyProfile(profileId)
                        }
                        AppAppearance.setVpnConsentExplained(context, true)
                        AppAppearance.setOnboardingCompleted(context, true)
                    }
                )
                return@Box
            }

            when (overlay) {
                MainOverlay.PREFERENCES -> {
                    PreferencesScreen(
                        onBack = { overlay = null },
                        onToggleVpn = { toggleVpn() },
                        onOpenVpnSettings = { openSystemVpnSettings() }
                    )
                    return@Box
                }
                null -> Unit
            }

            Column(Modifier.fillMaxSize().navigationBarsPadding()) {
                Box(
                    Modifier.weight(1f).widthIn(max = 640.dp).fillMaxWidth().align(Alignment.CenterHorizontally)
                ) {
                    tabStateHolder.SaveableStateProvider(key = selectedTab) {
                        when (selectedTab) {
                            0 -> HomeScreen(
                                isVpnRunning = isVpnRunning,
                                onToggleVpn = { toggleVpn() },
                                onNavigateToTab = { selectedTab = it },
                                onOpenPreferences = { overlay = MainOverlay.PREFERENCES }
                            )
                            1 -> AccelerationScreen(
                                isVpnRunning = isVpnRunning,
                                onToggleVpn = { toggleVpn() },
                                onRestartVpn = { restartVpn() }
                            )
                            2 -> AuthenticatorScreen()
                            3 -> SettingsScreen(onOpenPreferences = { overlay = MainOverlay.PREFERENCES })
                        }
                    }
                }
                HorizontalDivider(color = CupertinoColors.separator)
                PrimaryNavigation(
                    selectedTab = selectedTab,
                    onSelect = { selectedTab = it },
                    modifier = Modifier.widthIn(max = 640.dp).align(Alignment.CenterHorizontally)
                )
            }
        }

        if (showVpnConsentSheet) {
            LaneBottomSheet(
                onDismiss = { showVpnConsentSheet = false },
                title = "开启前，先说明一件事"
            ) {
                Text(
                    text = "Android 需要你授权本地 VPN。LenuLane 按当前路由模式转发流量，并对匹配规则的网站应用加速策略。",
                    fontSize = 14.sp,
                    lineHeight = 21.sp,
                    color = CupertinoColors.secondaryLabel
                )
                Spacer(modifier = Modifier.height(CupertinoTokens.Spacing.medium))
                LaneSheetAction(
                    title = "在设备上处理分流",
                    subtitle = "需要解析的域名会发送给 DNS 服务。LenuLane 不上传浏览记录。",
                    icon = Icons.Default.Lock
                )
                LaneSheetAction(
                    title = "随时可以关闭",
                    subtitle = "通知栏或快捷磁贴一键停止，立即恢复原始网络",
                    icon = Icons.Default.PowerSettingsNew
                )
                Spacer(modifier = Modifier.height(CupertinoTokens.Spacing.medium))
                Button(
                    onClick = {
                        showVpnConsentSheet = false
                        AppAppearance.setVpnConsentExplained(context, true)
                        beginVpnStart()
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CupertinoColors.brandPrimary,
                        contentColor = CupertinoColors.onBrandPrimary
                    )
                ) {
                    Text("继续，去授权", fontWeight = FontWeight.SemiBold)
                }
                TextButton(
                    onClick = { showVpnConsentSheet = false },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("暂不开启", color = CupertinoColors.secondaryLabel)
                }
            }
        }
    }
}

@Composable
private fun PrimaryNavigation(selectedTab: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val tabs = listOf(
        Triple("概览", Icons.Filled.Home, Icons.Outlined.Home),
        Triple("加速", Icons.Filled.Bolt, Icons.Outlined.Bolt),
        Triple("令牌", Icons.Filled.Shield, Icons.Outlined.Shield),
        Triple("工具", Icons.Filled.Widgets, Icons.Outlined.Widgets)
    )
    NavigationBar(
        modifier = modifier,
        containerColor = CupertinoColors.systemGroupedBackground,
        tonalElevation = 0.dp,
        windowInsets = WindowInsets(0, 0, 0, 0)
    ) {
        tabs.forEachIndexed { index, (title, selectedIcon, icon) ->
            val selected = selectedTab == index
            NavigationBarItem(
                selected = selected,
                onClick = { onSelect(index) },
                icon = { Icon(if (selected) selectedIcon else icon, contentDescription = null) },
                label = { Text(title) },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = CupertinoColors.brandPrimary,
                    selectedTextColor = CupertinoColors.brandPrimary,
                    unselectedIconColor = CupertinoColors.secondaryLabel,
                    unselectedTextColor = CupertinoColors.secondaryLabel,
                    indicatorColor = androidx.compose.ui.graphics.Color.Transparent
                )
            )
        }
    }
}
