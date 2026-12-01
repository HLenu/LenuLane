package net.steampp.wattkit.vpn

import android.content.Context
import android.content.SharedPreferences
import net.steampp.wattkit.proxy.UsagePersistence

/**
 * SharedPreferences-backed storage for daily usage totals, one entry per calendar day.
 * Keys are `usage_<yyyy-MM-dd>` so pruning only ever touches this feature's entries.
 */
class PrefsUsagePersistence(context: Context) : UsagePersistence {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(dayKey: String): String? = prefs.getString("$KEY_PREFIX$dayKey", null)

    override fun save(dayKey: String, json: String) {
        prefs.edit().putString("$KEY_PREFIX$dayKey", json).apply()
    }

    override fun pruneKeepingNewest(keepDays: Int) {
        val dayKeys = prefs.all.keys.filter { it.startsWith(KEY_PREFIX) }.sortedDescending()
        if (dayKeys.size <= keepDays) return
        val editor = prefs.edit()
        for (stale in dayKeys.drop(keepDays)) {
            editor.remove(stale)
        }
        editor.apply()
    }

    private companion object {
        const val PREFS_NAME = "wattkit_usage"
        const val KEY_PREFIX = "usage_"
    }
}
