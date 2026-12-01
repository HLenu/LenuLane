package net.steampp.wattkit.vpn

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import net.steampp.wattkit.MainActivity

class LenuLaneTileService : TileService() {
    private val tag = "LenuLaneTileService"
    private var tileScope: CoroutineScope? = null

    override fun onTileAdded() {
        super.onTileAdded()
        updateTile()
    }

    override fun onStartListening() {
        super.onStartListening()
        tileScope?.cancel()
        tileScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { scope ->
            scope.launch { WattVpnService.isRunning.collect { updateTile() } }
            scope.launch { WattVpnService.serviceStatus.collect { updateTile() } }
            scope.launch { WattVpnService.isSystemManaged.collect { updateTile() } }
        }
        updateTile()
    }

    override fun onStopListening() {
        tileScope?.cancel()
        tileScope = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val status = WattVpnService.serviceStatus.value
        val transitioning = WattVpnService.isTransitioningStatus(status)
        if (transitioning) {
            updateTile()
            return
        }

        if (WattVpnService.isRunning.value) {
            if (WattVpnService.isSystemManaged.value) {
                try {
                    collapseTo(Intent(Settings.ACTION_VPN_SETTINGS))
                } catch (_: Exception) {
                    openMainActivity()
                }
            } else {
                try {
                    startService(
                        Intent(this, WattVpnService::class.java).apply {
                            action = WattVpnService.ACTION_STOP
                        }
                    )
                } catch (e: IllegalStateException) {
                    Log.w(tag, "Unable to dispatch ACTION_STOP from QS tile: ${e.message}")
                    openMainActivity()
                }
            }
            updateTile()
            return
        }

        if (VpnService.prepare(this) != null) {
            openMainActivity()
            return
        }

        try {
            ContextCompat.startForegroundService(
                this,
                Intent(this, WattVpnService::class.java).apply {
                    action = WattVpnService.ACTION_START
                    putExtra(WattVpnService.EXTRA_APP_REQUEST, true)
                }
            )
        } catch (e: Exception) {
            Log.w(tag, "Unable to start VPN foreground service from QS tile: ${e.message}")
            openMainActivity()
        }
        updateTile()
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        val status = WattVpnService.serviceStatus.value
        val running = WattVpnService.isRunning.value
        val managed = WattVpnService.isSystemManaged.value
        val transitioning = WattVpnService.isTransitioningStatus(status)
        val active = running || transitioning

        tile.state = if (active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "LenuLane"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                managed -> "系统接管"
                active -> status
                status == WattVpnService.STATUS_FAILED -> WattVpnService.STATUS_FAILED
                else -> "点击启动"
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            tile.contentDescription = when {
                managed -> "LenuLane VPN 由系统始终开启管理"
                active -> "LenuLane VPN 正在运行或切换状态中"
                else -> "LenuLane VPN 已停止，点击启动"
            }
        }
        tile.updateTile()
    }

    private fun openMainActivity() {
        collapseTo(
            Intent(this, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_INITIAL_TAB, 1)
            }
        )
    }

    @Suppress("DEPRECATION")
    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun collapseTo(intent: Intent) {
        val launchIntent = intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                2001,
                launchIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            startActivityAndCollapse(pendingIntent)
        } else {
            startActivityAndCollapse(launchIntent)
        }
    }
}
