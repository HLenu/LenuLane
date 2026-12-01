package net.steampp.wattkit.ui.cupertino

import android.content.Context
import android.provider.Settings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ThemeMode(val storageValue: String, val displayName: String) {
    SYSTEM("system", "跟随系统"),
    LIGHT("light", "浅色"),
    DARK("dark", "深色");

    fun resolve(systemDark: Boolean): Boolean = when (this) {
        SYSTEM -> systemDark
        LIGHT -> false
        DARK -> true
    }

    companion object {
        fun fromStorage(value: String?): ThemeMode =
            values().firstOrNull { it.storageValue == value } ?: SYSTEM
    }
}

object AppAppearance {
    private const val PREFS_NAME = "wattkit_preferences"
    private const val KEY_THEME_MODE = "theme_mode"
    private const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
    private const val KEY_VPN_CONSENT_EXPLAINED = "vpn_consent_explained"

    private val _themeMode = MutableStateFlow(ThemeMode.SYSTEM)
    val themeMode = _themeMode.asStateFlow()

    private val _onboardingCompleted = MutableStateFlow(true)
    val onboardingCompleted = _onboardingCompleted.asStateFlow()

    private val _vpnConsentExplained = MutableStateFlow(false)
    val vpnConsentExplained = _vpnConsentExplained.asStateFlow()

    /** True when the system animation scale is off ("remove animations"); infinite loops should render statically. */
    private val _reduceMotion = MutableStateFlow(false)
    val reduceMotion = _reduceMotion.asStateFlow()

    fun initialize(context: Context) {
        val appContext = context.applicationContext
        val sp = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val stored = sp.getString(KEY_THEME_MODE, ThemeMode.SYSTEM.storageValue)
        _themeMode.value = ThemeMode.fromStorage(stored)
        // Installs that were updated in place never saw the onboarding flag: treat them as
        // returning users so an upgrade does not push a first-run wizard at them.
        if (!sp.contains(KEY_ONBOARDING_COMPLETED)) {
            sp.edit().putBoolean(KEY_ONBOARDING_COMPLETED, wasUpdatedInPlace(appContext)).apply()
        }
        _onboardingCompleted.value = sp.getBoolean(KEY_ONBOARDING_COMPLETED, true)
        _vpnConsentExplained.value = sp.getBoolean(KEY_VPN_CONSENT_EXPLAINED, false)
        _reduceMotion.value = readReduceMotion(appContext)
    }

    private fun wasUpdatedInPlace(appContext: Context): Boolean = try {
        @Suppress("DEPRECATION")
        val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        info.lastUpdateTime > info.firstInstallTime
    } catch (e: Exception) {
        // Unknown install history: do not gate the user behind a wizard.
        true
    }

    private fun readReduceMotion(appContext: Context): Boolean = try {
        Settings.Global.getFloat(
            appContext.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        ) == 0f
    } catch (e: Exception) {
        false
    }

    fun setThemeMode(context: Context, mode: ThemeMode) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME_MODE, mode.storageValue)
            .apply()
        _themeMode.value = mode
    }

    fun setOnboardingCompleted(context: Context, completed: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ONBOARDING_COMPLETED, completed)
            .apply()
        _onboardingCompleted.value = completed
    }

    fun setVpnConsentExplained(context: Context, explained: Boolean) {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_VPN_CONSENT_EXPLAINED, explained)
            .apply()
        _vpnConsentExplained.value = explained
    }
}
