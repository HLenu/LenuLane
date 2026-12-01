package net.steampp.wattkit.proxy

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

enum class RuleCategory(val displayName: String) {
    ALL("全部"),
    STEAM("Steam 宇宙"),
    PIXIV("Pixiv 二次元"),
    GAMING("游戏平台"),
    MODS("Mod 社区"),
    DEV("开发开源"),
    COMMUNITY("社交直播"),
    TOOLS("系统服务")
}

enum class AccelerationStrategy(val displayName: String, val badgeText: String) {
    DOH_TLS_FRAGMENT("DoH 净网 + TLS SNI 分片直连", "TLS 分片"),
    REVERSE_PROXY_MIRROR("反向代理镜像节点", "镜像节点"),
    CLEAN_DNS_DIRECT("DoH 纯净 DNS 直连", "DoH 直连"),
    UPSTREAM_PROXY("自定义上游代理转发", "上游代理");

    companion object {
        fun fromName(name: String?): AccelerationStrategy? =
            entries.firstOrNull { it.name == name }
    }
}

enum class RoutingMode(val displayName: String, val subtitle: String) {
    SMART_SPLIT("智能规则分流 (Fake-IP)", "仅接管加速域名，国内与日常应用 100% 物理直连不断网"),
    GLOBAL_TUN("全局 TUN 接管", "接管设备全部 IPv4 TCP/UDP 流量并按规则分流");

    companion object {
        fun fromName(name: String?): RoutingMode =
            entries.firstOrNull { it.name == name } ?: SMART_SPLIT
    }
}

enum class AppSplitMode(val displayName: String, val badge: String) {
    ALL_APPS("全部应用", "全局"),
    ONLY_SELECTED("仅加速选中应用", "白名单"),
    BYPASS_SELECTED("绕过选中应用", "黑名单");

    companion object {
        fun fromName(name: String?): AppSplitMode =
            entries.firstOrNull { it.name == name } ?: ALL_APPS
    }
}

data class UpstreamProxyConfig(
    val enabled: Boolean = false,
    val host: String = "127.0.0.1",
    val port: Int = 7890,
    val isSocks5: Boolean = true
)

data class AccelerationRule(
    val id: String,
    val name: String,
    val description: String,
    val category: RuleCategory,
    val domains: List<String>,
    val strategy: AccelerationStrategy = AccelerationStrategy.DOH_TLS_FRAGMENT,
    val mirrorHost: String? = null,
    val targetPort: Int = 443,
    val isEnabled: Boolean = true,
    val isCustom: Boolean = false,
    val isSubscribed: Boolean = false
)

data class AccelerationProfile(
    val id: String,
    val name: String,
    val description: String,
    val enabledCategories: Set<RuleCategory>? = null,
    val enabledRuleIds: Set<String>? = null,
    val routingMode: RoutingMode = RoutingMode.SMART_SPLIT,
    val appSplitMode: AppSplitMode = AppSplitMode.ALL_APPS,
    val selectedPackages: Set<String> = emptySet(),
    val isBuiltIn: Boolean = false
)

data class ConfigImportResult(
    val success: Boolean,
    val message: String,
    val importedCustomRules: Int = 0,
    val importedProfiles: Int = 0
)

object RuleManager {
    private const val TAG = "RuleManager"
    private const val PREFS_NAME = "wattkit_rules"
    private const val KEY_DISABLED = "disabled_rule_ids"
    private const val KEY_STRATEGIES = "rule_strategies_json"
    private const val KEY_CUSTOM_RULES_JSON = "custom_rules_json"
    private const val KEY_SUBSCRIBED_RULES_JSON = "subscribed_rules_json"
    private const val KEY_CUSTOM_PROFILES_JSON = "custom_profiles_json"
    private const val KEY_ACTIVE_PROFILE_ID = "active_profile_id"
    private const val KEY_ROUTING_MODE = "routing_mode"
    private const val KEY_DOH_PROVIDER = "doh_provider"
    private const val KEY_TLS_FRAGMENT = "tls_fragment_enabled"
    private const val KEY_TLS_DESYNC_MODE = "tls_desync_mode"
    private const val KEY_APP_SPLIT_MODE = "app_split_mode"
    private const val KEY_APP_SPLIT_PACKAGES = "app_split_packages"
    private const val KEY_UPSTREAM_ENABLED = "upstream_enabled"
    private const val KEY_UPSTREAM_HOST = "upstream_host"
    private const val KEY_UPSTREAM_PORT = "upstream_port"
    private const val KEY_UPSTREAM_SOCKS5 = "upstream_socks5"

    val builtInProfiles = listOf(
        AccelerationProfile(
            id = "profile_all",
            name = "全部常用",
            description = "启用全部内置规则，日常网站依然直连",
            enabledCategories = null,
            enabledRuleIds = null,
            routingMode = RoutingMode.SMART_SPLIT,
            isBuiltIn = true
        ),
        AccelerationProfile(
            id = "profile_steam",
            name = "Steam 游戏",
            description = "聚焦 Steam 社区/商店、游戏平台与 Mod 社区",
            enabledCategories = setOf(RuleCategory.STEAM, RuleCategory.GAMING, RuleCategory.MODS),
            enabledRuleIds = setOf("google_recaptcha"),
            routingMode = RoutingMode.SMART_SPLIT,
            isBuiltIn = true
        ),
        AccelerationProfile(
            id = "profile_pixiv",
            name = "二次元插画",
            description = "聚焦 Pixiv 主站、pximg 原图、FANBOX 与 BOOTH",
            enabledCategories = setOf(RuleCategory.PIXIV),
            enabledRuleIds = setOf("google_recaptcha"),
            routingMode = RoutingMode.SMART_SPLIT,
            isBuiltIn = true
        ),
        AccelerationProfile(
            id = "profile_dev",
            name = "开发开源",
            description = "聚焦 GitHub、GitLab 与常用系统工具服务",
            enabledCategories = setOf(RuleCategory.DEV, RuleCategory.TOOLS),
            enabledRuleIds = null,
            routingMode = RoutingMode.SMART_SPLIT,
            isBuiltIn = true
        )
    )

    private val lock = Any()
    private var prefs: SharedPreferences? = null

    private val _profiles = MutableStateFlow<List<AccelerationProfile>>(builtInProfiles)
    val profiles = _profiles.asStateFlow()

    private val _activeProfileId = MutableStateFlow<String?>("profile_all")
    val activeProfileId = _activeProfileId.asStateFlow()

    private val _routingMode = MutableStateFlow(RoutingMode.SMART_SPLIT)
    val routingMode = _routingMode.asStateFlow()

    private val _dohProvider = MutableStateFlow(DoHProvider.DNSPOD)
    val dohProvider = _dohProvider.asStateFlow()

    private val _tlsFragmentEnabled = MutableStateFlow(true)
    val tlsFragmentEnabled = _tlsFragmentEnabled.asStateFlow()

    private val _tlsDesyncMode = MutableStateFlow(TlsDesyncMode.ADAPTIVE)
    val tlsDesyncMode = _tlsDesyncMode.asStateFlow()

    private val _appSplitMode = MutableStateFlow(AppSplitMode.ALL_APPS)
    val appSplitMode = _appSplitMode.asStateFlow()

    private val _selectedAppPackages = MutableStateFlow<Set<String>>(emptySet())
    val selectedAppPackages = _selectedAppPackages.asStateFlow()

    private val _upstreamProxy = MutableStateFlow(UpstreamProxyConfig())
    val upstreamProxy = _upstreamProxy.asStateFlow()

    // NOTE: domain patterns must be bare hostnames (optionally "*.example.com").
    // Every rule uses verified DoH anti-pollution + RFC TLS record fragmentation by default,
    // avoiding broken third-party certificates while remaining switchable per rule.
    val defaultRules = listOf(
        // ==================== 1. Steam 宇宙 ====================
        AccelerationRule(
            id = "steam_community",
            name = "Steam 社区与个人资料",
            description = "加速 steamcommunity.com 社区主页、讨论区、个人资料、好友列表与库存",
            category = RuleCategory.STEAM,
            domains = listOf("steamcommunity.com", "www.steamcommunity.com"),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT,
            mirrorHost = "steamcommunity.rmbgame.net"
        ),
        AccelerationRule(
            id = "steam_static",
            name = "Steam 图片与多媒体资源",
            description = "加速头像、游戏宣传截图、徽章、好友动态与创意工坊预览图加载",
            category = RuleCategory.STEAM,
            domains = listOf(
                "community.steamstatic.com",
                "avatars.steamstatic.com",
                "avatars.akamai.steamstatic.com",
                "community.akamai.steamstatic.com",
                "steamcdn-a.akamaihd.net",
                "steamuserimages-a.akamaihd.net",
                "clan.cloudflare.steamstatic.com",
                "shared.cloudflare.steamstatic.com"
            ),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT,
            mirrorHost = "steamstatic.rmbgame.net"
        ),
        AccelerationRule(
            id = "steam_store",
            name = "Steam 商店与登录服务",
            description = "加速 store.steampowered.com 商店推荐页、购物车、特惠专区与 Steam Guard 登录",
            category = RuleCategory.STEAM,
            domains = listOf(
                "store.steampowered.com",
                "api.steampowered.com",
                "help.steampowered.com",
                "login.steampowered.com",
                "checkout.steampowered.com"
            ),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT,
            mirrorHost = "steamstore.rmbgame.net"
        ),
        AccelerationRule(
            id = "steam_workshop",
            name = "Steam 创意工坊与广播",
            description = "加速游戏创意工坊资源、游戏服务器状态与 Steam 游戏直播流",
            category = RuleCategory.STEAM,
            domains = listOf(
                "steamserver.net",
                "steambroadcast.akamaized.net"
            ),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT,
            mirrorHost = "steamcommunity.rmbgame.net"
        ),

        // ==================== 2. Pixiv 二次元插画 ====================
        AccelerationRule(
            id = "pixiv_web",
            name = "Pixiv 网页与榜单主站",
            description = "加速 pixiv.net 网页浏览、每日插画排行榜、触屏版主站及登录认证",
            category = RuleCategory.PIXIV,
            domains = listOf(
                "pixiv.net",
                "www.pixiv.net",
                "touch.pixiv.net",
                "accounts.pixiv.net",
                "source.pixiv.net",
                "comic.pixiv.net"
            ),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT,
            mirrorHost = "pixiv.re"
        ),
        AccelerationRule(
            id = "pixiv_images",
            name = "Pixiv 高清插画原图 (pximg)",
            description = "加速 i.pximg.net 高清无损原画、漫画多图与动图包分镜加载，告别裂图",
            category = RuleCategory.PIXIV,
            domains = listOf(
                "i.pximg.net",
                "s.pximg.net",
                "source.pximg.net"
            ),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT,
            mirrorHost = "i.pixiv.re"
        ),
        AccelerationRule(
            id = "pixiv_fanbox",
            name = "Pixiv FANBOX & BOOTH",
            description = "加速 fanbox.cc 创作者赞助主站与 booth.pm 同人作品商店",
            category = RuleCategory.PIXIV,
            domains = listOf(
                "fanbox.cc",
                "www.fanbox.cc",
                "booth.pm"
            ),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT,
            mirrorHost = "pixiv.re"
        ),

        // ==================== 3. 游戏平台 ====================
        AccelerationRule(
            id = "epic_games",
            name = "Epic Games 游戏商城",
            description = "加速 Epic Games 客户端商店展示、周免喜加一领取与虚幻引擎资产库",
            category = RuleCategory.GAMING,
            domains = listOf(
                "epicgames.com",
                "store.epicgames.com",
                "launcher.epicgames.com",
                "accounts.epicgames.com",
                "tracking.epicgames.com",
                "unrealengine.com"
            ),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT
        ),
        AccelerationRule(
            id = "ea_origin",
            name = "EA / Origin 客户端",
            description = "加速 EA App、Origin 商城、战地与 Apex 英雄在线联机信令服务",
            category = RuleCategory.GAMING,
            domains = listOf(
                "ea.com",
                "origin.com",
                "api1.origin.com",
                "api2.origin.com",
                "signin.ea.com",
                "accounts.ea.com"
            ),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT
        ),
        AccelerationRule(
            id = "ubisoft_connect",
            name = "Ubisoft Connect 育碧云服务",
            description = "加速 Ubisoft Connect 育碧商城、彩六联机、Uplay 云存档同步",
            category = RuleCategory.GAMING,
            domains = listOf(
                "ubisoft.com",
                "uplay.com",
                "connect.ubisoft.com",
                "ubisoftconnect.com"
            ),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT
        ),
        AccelerationRule(
            id = "rockstar_games",
            name = "Rockstar Games (R星)",
            description = "加速 R星启动器 (Rockstar Games Launcher) 登录与 GTA 在线模式连接",
            category = RuleCategory.GAMING,
            domains = listOf(
                "rockstargames.com",
                "socialclub.rockstargames.com",
                "prod.telemetry.ros.rockstargames.com"
            ),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT
        ),
        AccelerationRule(
            id = "riot_games",
            name = "Riot Games 拳头游戏",
            description = "加速英雄联盟、无畏契约 (VALORANT) Riot Client 登录与更新检测",
            category = RuleCategory.GAMING,
            domains = listOf(
                "riotgames.com",
                "auth.riotgames.com",
                "clientconfig.rpg.riotgames.com"
            ),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT
        ),
        AccelerationRule(
            id = "gog_galaxy",
            name = "GOG Galaxy 平台",
            description = "加速 GOG 游戏商城与 GOG Galaxy 跨平台成就同步",
            category = RuleCategory.GAMING,
            domains = listOf(
                "gog.com",
                "api.gog.com",
                "auth.gog.com"
            ),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT
        ),

        // ==================== 4. Mod 社区 ====================
        AccelerationRule(
            id = "nexus_mods",
            name = "Nexus Mods (N网)",
            description = "加速 nexusmods.com 全球顶级游戏 Mod 网站页面与 Mod 文件下载通道",
            category = RuleCategory.MODS,
            domains = listOf(
                "nexusmods.com",
                "www.nexusmods.com",
                "images.nexusmods.com",
                "files.nexusmods.com"
            ),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT
        ),
        AccelerationRule(
            id = "curseforge",
            name = "CurseForge Mod 社区",
            description = "加速 Minecraft 我的世界、魔兽世界等 Mod/整合包一键下载与 API",
            category = RuleCategory.MODS,
            domains = listOf(
                "curseforge.com",
                "api.curseforge.com",
                "media.forgecdn.net"
            ),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT
        ),

        // ==================== 5. 开发开源 ====================
        AccelerationRule(
            id = "github",
            name = "GitHub 网页与代码下载",
            description = "加速 github.com 仓库浏览、Git Clone、API 及 Releases 发布包下载",
            category = RuleCategory.DEV,
            domains = listOf(
                "github.com",
                "api.github.com",
                "raw.githubusercontent.com",
                "codeload.github.com",
                "github.githubassets.com",
                "objects.githubusercontent.com"
            ),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT
        ),
        AccelerationRule(
            id = "gitlab",
            name = "GitLab 开发者协作",
            description = "加速 gitlab.com 官方代码托管平台与 CI/CD 界面访问",
            category = RuleCategory.DEV,
            domains = listOf(
                "gitlab.com",
                "about.gitlab.com"
            ),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT
        ),

        // ==================== 6. 社交直播 ====================
        AccelerationRule(
            id = "discord",
            name = "Discord 游戏语音与社区",
            description = "加速 Discord 频道连接、Gateway 网关信令与静态多媒体资源",
            category = RuleCategory.COMMUNITY,
            domains = listOf(
                "discord.com",
                "discord.gg",
                "gateway.discord.gg",
                "cdn.discordapp.com",
                "status.discord.com"
            ),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT
        ),
        AccelerationRule(
            id = "twitch",
            name = "Twitch 游戏直播平台",
            description = "加速 Twitch 赛事直播流分发、主播频道与互动弹幕",
            category = RuleCategory.COMMUNITY,
            domains = listOf(
                "twitch.tv",
                "api.twitch.tv",
                "passport.twitch.tv",
                "usher.ttvnw.net"
            ),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT
        ),
        AccelerationRule(
            id = "spotify",
            name = "Spotify 音乐播放器",
            description = "优化 Spotify 客户端登录连接与音乐专辑封面多媒体加载",
            category = RuleCategory.COMMUNITY,
            domains = listOf(
                "spotify.com",
                "api.spotify.com",
                "i.scdn.co",
                "audio-ak-spotify-com.akamaized.net"
            ),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT
        ),

        // ==================== 7. 系统服务 ====================
        AccelerationRule(
            id = "google_recaptcha",
            name = "Google reCAPTCHA 验证码",
            description = "使用 DoH + TLS 分片或镜像节点加速 reCAPTCHA 验证码加载（仅匹配 recaptcha 域名）",
            category = RuleCategory.TOOLS,
            domains = listOf(
                "recaptcha.net",
                "www.recaptcha.net"
            ),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT,
            mirrorHost = "www.gstatic.cn"
        ),
        AccelerationRule(
            id = "onedrive",
            name = "Microsoft OneDrive 网盘",
            description = "优化微软 OneDrive 个人云盘同步连接与照片原图下载速度",
            category = RuleCategory.TOOLS,
            domains = listOf(
                "onedrive.live.com",
                "api.onedrive.com",
                "skyapi.onedrive.live.com"
            ),
            strategy = AccelerationStrategy.DOH_TLS_FRAGMENT
        )
    )

    private data class IndexedRule(val priority: Int, val rule: AccelerationRule)

    val allRules = androidx.compose.runtime.mutableStateListOf<AccelerationRule>().apply {
        addAll(defaultRules)
    }

    // Immutable, lock-free domain suffix index rebuilt only on rule mutations.
    @Volatile
    private var domainSuffixIndex: Map<String, IndexedRule> = buildDomainIndex(defaultRules)

    private fun buildDomainIndex(rules: List<AccelerationRule>): Map<String, IndexedRule> {
        val map = HashMap<String, IndexedRule>(128)
        for (i in rules.indices) {
            val rule = rules[i]
            if (!rule.isEnabled) continue
            for (pattern in rule.domains) {
                val norm = pattern.lowercase().trim().trimEnd('.').removePrefix("*.")
                if (norm.isNotEmpty() && !map.containsKey(norm)) {
                    map[norm] = IndexedRule(i, rule)
                }
            }
        }
        return map
    }

    private fun rebuildDomainIndexLocked() {
        domainSuffixIndex = buildDomainIndex(allRules)
    }

    /**
     * Load persisted rule and engine configurations. Must be called once from Application.onCreate().
     */
    fun initialize(context: Context) {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = sp
        RuleSubscription.initialize(context)
        val disabled = sp.getStringSet(KEY_DISABLED, emptySet()) ?: emptySet()
        val strategyMap = parseStrategyMap(sp.getString(KEY_STRATEGIES, null))
        val savedCustomRules = parseRulesJson(sp.getString(KEY_CUSTOM_RULES_JSON, null), isCustom = true, isSubscribed = false)
        val savedSubscribedRules = parseRulesJson(sp.getString(KEY_SUBSCRIBED_RULES_JSON, null), isCustom = false, isSubscribed = true)
        val savedCustomProfiles = parseCustomProfiles(sp.getString(KEY_CUSTOM_PROFILES_JSON, null))

        synchronized(lock) {
            rebuildAllRulesLocked(
                customRules = savedCustomRules,
                subscribedRules = savedSubscribedRules,
                disabledIds = disabled,
                strategyMap = strategyMap
            )
            _profiles.value = builtInProfiles + savedCustomProfiles
            val savedProfileId = sp.getString(KEY_ACTIVE_PROFILE_ID, null)
            _activeProfileId.value = savedProfileId?.takeIf { id -> _profiles.value.any { it.id == id } }
                ?: if (disabled.isEmpty()) "profile_all" else null
        }

        _routingMode.value = RoutingMode.fromName(sp.getString(KEY_ROUTING_MODE, null))
        val provider = DoHProvider.fromId(sp.getString(KEY_DOH_PROVIDER, null))
        _dohProvider.value = provider
        DoHResolver.activeProvider = provider
        _tlsFragmentEnabled.value = sp.getBoolean(KEY_TLS_FRAGMENT, true)
        _tlsDesyncMode.value = TlsDesyncMode.fromName(sp.getString(KEY_TLS_DESYNC_MODE, null))
        _appSplitMode.value = AppSplitMode.fromName(sp.getString(KEY_APP_SPLIT_MODE, null))
        _selectedAppPackages.value = (sp.getStringSet(KEY_APP_SPLIT_PACKAGES, emptySet()) ?: emptySet()).toSet()
        _upstreamProxy.value = UpstreamProxyConfig(
            enabled = sp.getBoolean(KEY_UPSTREAM_ENABLED, false),
            host = sp.getString(KEY_UPSTREAM_HOST, "127.0.0.1") ?: "127.0.0.1",
            port = sp.getInt(KEY_UPSTREAM_PORT, 7890),
            isSocks5 = sp.getBoolean(KEY_UPSTREAM_SOCKS5, true)
        )

        Log.i(
            TAG,
            "Initialized: ${allRules.count { it.isEnabled }}/${allRules.size} rules enabled, mode=${_routingMode.value}, doh=${provider.id}, appSplit=${_appSplitMode.value}"
        )
    }

    private fun rebuildAllRulesLocked(
        customRules: List<AccelerationRule>,
        subscribedRules: List<AccelerationRule>,
        disabledIds: Set<String>,
        strategyMap: Map<String, AccelerationStrategy>
    ) {
        val subscribedById = subscribedRules.associateBy { it.id }
        val mergedBuiltIns = defaultRules.map { base ->
            val override = subscribedById[base.id]
            if (override != null) {
                override.copy(isCustom = false, isSubscribed = true)
            } else {
                base
            }
        }
        val builtInIds = defaultRules.map { it.id }.toSet()
        val extraSubscribed = subscribedRules
            .filter { it.id !in builtInIds }
            .map { it.copy(isCustom = false, isSubscribed = true) }

        allRules.clear()
        allRules.addAll(customRules.map { it.copy(isCustom = true, isSubscribed = false) })
        allRules.addAll(extraSubscribed)
        allRules.addAll(mergedBuiltIns)

        for (i in allRules.indices) {
            val r = allRules[i]
            val enabled = r.id !in disabledIds
            val customStrat = strategyMap[r.id]
            val resolvedStrat = if (customStrat != null) {
                if (customStrat == AccelerationStrategy.REVERSE_PROXY_MIRROR && r.mirrorHost == null) {
                    AccelerationStrategy.DOH_TLS_FRAGMENT
                } else {
                    customStrat
                }
            } else {
                r.strategy
            }
            allRules[i] = r.copy(isEnabled = enabled, strategy = resolvedStrat)
        }
        rebuildDomainIndexLocked()
    }

    fun addCustomRule(
        name: String,
        domainInput: String,
        category: RuleCategory = RuleCategory.TOOLS,
        strategy: AccelerationStrategy = AccelerationStrategy.DOH_TLS_FRAGMENT
    ): Boolean {
        val cleanName = name.trim()
        val domains = parseDomainInput(domainInput)
        if (cleanName.isEmpty() || domains.isEmpty()) return false

        val safeStrategy = if (strategy == AccelerationStrategy.REVERSE_PROXY_MIRROR) {
            AccelerationStrategy.DOH_TLS_FRAGMENT
        } else {
            strategy
        }
        val customRule = AccelerationRule(
            id = "custom_${System.currentTimeMillis()}",
            name = cleanName,
            description = "用户自定义规则 · ${domains.joinToString(", ")}",
            category = category,
            domains = domains,
            strategy = safeStrategy,
            isEnabled = true,
            isCustom = true
        )
        synchronized(lock) {
            allRules.add(0, customRule)
            rebuildDomainIndexLocked()
            refreshActiveProfileLocked()
        }
        persistCustomRules()
        return true
    }

    fun updateCustomRule(
        id: String,
        name: String,
        domainInput: String,
        category: RuleCategory,
        strategy: AccelerationStrategy
    ): Boolean {
        val cleanName = name.trim()
        val domains = parseDomainInput(domainInput)
        if (cleanName.isEmpty() || domains.isEmpty()) return false

        var updated = false
        synchronized(lock) {
            val idx = allRules.indexOfFirst { it.id == id && it.isCustom }
            if (idx != -1) {
                val cur = allRules[idx]
                val safeStrategy = if (strategy == AccelerationStrategy.REVERSE_PROXY_MIRROR && cur.mirrorHost == null) {
                    AccelerationStrategy.DOH_TLS_FRAGMENT
                } else {
                    strategy
                }
                allRules[idx] = cur.copy(
                    name = cleanName,
                    description = "用户自定义规则 · ${domains.joinToString(", ")}",
                    category = category,
                    domains = domains,
                    strategy = safeStrategy
                )
                rebuildDomainIndexLocked()
                updated = true
            }
        }
        if (updated) {
            persistCustomRules()
            persistStrategies()
        }
        return updated
    }

    fun parseDomainInput(domainInput: String): List<String> = domainInput
        .split(',', ';', '\n', ' ')
        .map { it.trim().lowercase().trimEnd('.') }
        .filter { it.isNotEmpty() && it.contains('.') }
        .distinct()

    fun removeCustomRule(id: String) {
        synchronized(lock) {
            allRules.removeAll { it.id == id && it.isCustom }
            rebuildDomainIndexLocked()
            refreshActiveProfileLocked()
        }
        persistCustomRules()
        persistDisabledIds()
    }

    /**
     * Replaces the rules that came from a subscription. Rules whose id collides with a
     * user-defined custom rule are dropped so remote content can never shadow local edits.
     */
    fun replaceSubscribedRules(subscribedRules: List<AccelerationRule>): Int {
        var applied = 0
        synchronized(lock) {
            val currentCustom = allRules.filter { it.isCustom }
            val customIds = currentCustom.map { it.id }.toSet()
            val accepted = subscribedRules.filterNot { it.id in customIds }
                .distinctBy { it.id }
                .map { it.copy(isCustom = false, isSubscribed = true) }
            val disabled = allRules.filter { !it.isEnabled }.map { it.id }.toSet()
            val strategies = allRules.associate { it.id to it.strategy }
            rebuildAllRulesLocked(
                customRules = currentCustom,
                subscribedRules = accepted,
                disabledIds = disabled,
                strategyMap = strategies
            )
            applied = accepted.size
            persistSubscribedRules(accepted)
        }
        persistDisabledIds()
        return applied
    }

    fun getSubscribedRules(): List<AccelerationRule> = synchronized(lock) {
        allRules.filter { it.isSubscribed }
    }

    internal fun serializeRules(rules: List<AccelerationRule>): String = serializeRulesJson(rules)

    internal fun parseSubscribedRules(raw: String): List<AccelerationRule> =
        parseRulesJson(raw, isCustom = false, isSubscribed = true)

    fun applyProfile(profileId: String): Boolean {
        val profile = _profiles.value.firstOrNull { it.id == profileId } ?: return false
        synchronized(lock) {
            for (i in allRules.indices) {
                allRules[i] = allRules[i].copy(isEnabled = profileEnables(profile, allRules[i]))
            }
            rebuildDomainIndexLocked()
            _activeProfileId.value = profile.id
        }
        setRoutingMode(profile.routingMode)
        if (!profile.isBuiltIn) {
            setAppSplitConfig(profile.appSplitMode, profile.selectedPackages)
        }
        persistDisabledIds()
        prefs?.edit()?.putString(KEY_ACTIVE_PROFILE_ID, profile.id)?.apply()
        return true
    }

    private fun profileEnables(profile: AccelerationProfile, rule: AccelerationRule): Boolean =
        (profile.enabledCategories == null && profile.enabledRuleIds == null) ||
            profile.enabledCategories?.contains(rule.category) == true ||
            profile.enabledRuleIds?.contains(rule.id) == true

    /**
     * Drops the active profile marker once the live enabled set no longer matches it,
     * so the UI never claims a profile is active after manual rule edits. Call with [lock] held.
     */
    private fun refreshActiveProfileLocked() {
        val current = _activeProfileId.value ?: return
        val profile = _profiles.value.firstOrNull { it.id == current }
        if (profile == null) {
            _activeProfileId.value = null
            prefs?.edit()?.remove(KEY_ACTIVE_PROFILE_ID)?.apply()
            return
        }
        val expected = allRules.filter { profileEnables(profile, it) }.map { it.id }.toSet()
        val actual = allRules.filter { it.isEnabled }.map { it.id }.toSet()
        if (expected != actual) {
            _activeProfileId.value = null
            prefs?.edit()?.remove(KEY_ACTIVE_PROFILE_ID)?.apply()
        }
    }

    fun saveCustomProfile(name: String, description: String = ""): AccelerationProfile? {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return null
        val enabledIds = synchronized(lock) {
            allRules.filter { it.isEnabled }.map { it.id }.toSet()
        }
        val profile = AccelerationProfile(
            id = "profile_custom_${System.currentTimeMillis()}",
            name = cleanName,
            description = description.trim().ifEmpty {
                "启用 ${enabledIds.size} 条规则 · ${_routingMode.value.displayName.substringBefore(" ")}"
            },
            enabledCategories = null,
            enabledRuleIds = enabledIds,
            routingMode = _routingMode.value,
            appSplitMode = _appSplitMode.value,
            selectedPackages = _selectedAppPackages.value,
            isBuiltIn = false
        )
        val updated = _profiles.value + profile
        _profiles.value = updated
        _activeProfileId.value = profile.id
        persistCustomProfiles(updated.filter { !it.isBuiltIn })
        prefs?.edit()?.putString(KEY_ACTIVE_PROFILE_ID, profile.id)?.apply()
        return profile
    }

    fun deleteCustomProfile(profileId: String): Boolean {
        val target = _profiles.value.firstOrNull { it.id == profileId && !it.isBuiltIn } ?: return false
        val updated = _profiles.value.filterNot { it.id == target.id }
        _profiles.value = updated
        if (_activeProfileId.value == target.id) {
            _activeProfileId.value = null
            prefs?.edit()?.remove(KEY_ACTIVE_PROFILE_ID)?.apply()
        }
        persistCustomProfiles(updated.filter { !it.isBuiltIn })
        return true
    }

    fun exportConfigJson(): String {
        val root = JSONObject()
        root.put("format", "lenulane_config_v1")
        root.put("exportedAt", System.currentTimeMillis())
        root.put("routingMode", _routingMode.value.name)
        root.put("dohProvider", _dohProvider.value.id)
        root.put("tlsFragmentEnabled", _tlsFragmentEnabled.value)
        root.put("tlsDesyncMode", _tlsDesyncMode.value.name)
        root.put("appSplitMode", _appSplitMode.value.name)
        root.put("selectedAppPackages", JSONArray(_selectedAppPackages.value.toList()))
        val upstream = _upstreamProxy.value
        root.put("upstreamProxy", JSONObject().apply {
            put("enabled", upstream.enabled)
            put("host", upstream.host)
            put("port", upstream.port)
            put("isSocks5", upstream.isSocks5)
        })
        synchronized(lock) {
            root.put("disabledRuleIds", JSONArray(allRules.filter { !it.isEnabled }.map { it.id }))
            val stratObj = JSONObject()
            for (r in allRules) {
                stratObj.put(r.id, r.strategy.name)
            }
            root.put("ruleStrategies", stratObj)
            root.put("customRules", JSONArray(serializeRulesJson(allRules.filter { it.isCustom })))
            root.put("customProfiles", JSONArray(serializeProfilesJson(_profiles.value.filter { !it.isBuiltIn })))
        }
        return root.toString(2)
    }

    fun importConfigJson(raw: String): ConfigImportResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return ConfigImportResult(false, "配置内容为空")
        }
        return try {
            val root = JSONObject(trimmed)
            val format = root.optString("format")
            if (format.isNotEmpty() && !format.startsWith("lenulane_config")) {
                return ConfigImportResult(false, "不支持的配置格式：$format")
            }

            root.optString("routingMode").takeIf { it.isNotBlank() }?.let {
                setRoutingMode(RoutingMode.fromName(it))
            }
            root.optString("dohProvider").takeIf { it.isNotBlank() }?.let {
                setDoHProvider(DoHProvider.fromId(it))
            }
            if (root.has("tlsFragmentEnabled")) {
                setTlsFragmentEnabled(root.optBoolean("tlsFragmentEnabled", true))
            }
            root.optString("tlsDesyncMode").takeIf { it.isNotBlank() }?.let {
                setTlsDesyncMode(TlsDesyncMode.fromName(it))
            }
            val splitMode = AppSplitMode.fromName(root.optString("appSplitMode").takeIf { it.isNotBlank() })
            val pkgs = mutableSetOf<String>()
            root.optJSONArray("selectedAppPackages")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val pkg = arr.optString(i).trim()
                    if (pkg.isNotEmpty()) pkgs += pkg
                }
            }
            if (root.has("appSplitMode") || root.has("selectedAppPackages")) {
                setAppSplitConfig(splitMode, pkgs)
            }
            root.optJSONObject("upstreamProxy")?.let { up ->
                setUpstreamProxy(
                    UpstreamProxyConfig(
                        enabled = up.optBoolean("enabled", false),
                        host = up.optString("host", "127.0.0.1"),
                        port = up.optInt("port", 7890),
                        isSocks5 = up.optBoolean("isSocks5", true)
                    )
                )
            }

            val importedCustomRules = root.optJSONArray("customRules")?.let {
                parseRulesJson(it.toString(), isCustom = true, isSubscribed = false)
            } ?: emptyList()

            val disabledSet = mutableSetOf<String>()
            root.optJSONArray("disabledRuleIds")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotBlank() }?.let { disabledSet += it }
                }
            }
            val strategyMap = root.optJSONObject("ruleStrategies")?.let { parseStrategyMap(it.toString()) }
                ?: emptyMap()
            val importedProfiles = root.optJSONArray("customProfiles")?.let {
                parseCustomProfiles(it.toString())
            } ?: emptyList()

            synchronized(lock) {
                val existingSubscribed = allRules.filter { it.isSubscribed }
                val existingCustomById = allRules.filter { it.isCustom }.associateBy { it.id }.toMutableMap()
                for (rule in importedCustomRules) {
                    existingCustomById[rule.id] = rule
                }
                val finalDisabled = if (root.has("disabledRuleIds")) {
                    disabledSet
                } else {
                    allRules.filter { !it.isEnabled }.map { it.id }.toSet()
                }
                val mergedStrategies = allRules.associate { it.id to it.strategy }.toMutableMap().apply {
                    putAll(strategyMap)
                }
                rebuildAllRulesLocked(
                    customRules = existingCustomById.values.toList(),
                    subscribedRules = existingSubscribed,
                    disabledIds = finalDisabled,
                    strategyMap = mergedStrategies
                )
                if (importedProfiles.isNotEmpty()) {
                    val existingCustomProfiles = _profiles.value.filter { !it.isBuiltIn }.associateBy { it.id }.toMutableMap()
                    for (p in importedProfiles) existingCustomProfiles[p.id] = p
                    _profiles.value = builtInProfiles + existingCustomProfiles.values
                    persistCustomProfiles(existingCustomProfiles.values.toList())
                }
            }

            persistCustomRules()
            persistDisabledIds()
            persistStrategies()
            ConfigImportResult(
                success = true,
                message = "配置已导入（自定义规则 ${importedCustomRules.size} 条，场景 ${importedProfiles.size} 个）",
                importedCustomRules = importedCustomRules.size,
                importedProfiles = importedProfiles.size
            )
        } catch (e: Exception) {
            ConfigImportResult(false, "配置 JSON 解析失败：${e.message ?: "格式无效"}")
        }
    }

    fun setRuleEnabled(id: String, enabled: Boolean) {
        synchronized(lock) {
            val idx = allRules.indexOfFirst { it.id == id }
            if (idx != -1) {
                allRules[idx] = allRules[idx].copy(isEnabled = enabled)
                rebuildDomainIndexLocked()
                refreshActiveProfileLocked()
            }
        }
        persistDisabledIds()
    }

    fun setRuleStrategy(id: String, strategy: AccelerationStrategy) {
        synchronized(lock) {
            val idx = allRules.indexOfFirst { it.id == id }
            if (idx != -1) {
                val rule = allRules[idx]
                val safeStrategy = if (strategy == AccelerationStrategy.REVERSE_PROXY_MIRROR && rule.mirrorHost == null) {
                    AccelerationStrategy.DOH_TLS_FRAGMENT
                } else {
                    strategy
                }
                allRules[idx] = rule.copy(strategy = safeStrategy)
                rebuildDomainIndexLocked()
            }
        }
        persistStrategies()
    }

    fun setRoutingMode(mode: RoutingMode) {
        _routingMode.value = mode
        prefs?.edit()?.putString(KEY_ROUTING_MODE, mode.name)?.apply()
    }

    fun setDoHProvider(provider: DoHProvider) {
        _dohProvider.value = provider
        DoHResolver.activeProvider = provider
        DoHResolver.clearCache()
        prefs?.edit()?.putString(KEY_DOH_PROVIDER, provider.id)?.apply()
    }

    fun setTlsFragmentEnabled(enabled: Boolean) {
        _tlsFragmentEnabled.value = enabled
        prefs?.edit()?.putBoolean(KEY_TLS_FRAGMENT, enabled)?.apply()
    }

    fun setTlsDesyncMode(mode: TlsDesyncMode) {
        _tlsDesyncMode.value = mode
        prefs?.edit()?.putString(KEY_TLS_DESYNC_MODE, mode.name)?.apply()
    }

    fun setAppSplitConfig(mode: AppSplitMode, packages: Set<String>) {
        val clean = packages.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        _appSplitMode.value = mode
        _selectedAppPackages.value = clean
        prefs?.edit()
            ?.putString(KEY_APP_SPLIT_MODE, mode.name)
            ?.putStringSet(KEY_APP_SPLIT_PACKAGES, clean)
            ?.apply()
    }

    fun setUpstreamProxy(config: UpstreamProxyConfig) {
        val cleanHost = config.host.trim().ifEmpty { "127.0.0.1" }
        val cleanPort = config.port.coerceIn(1, 65535)
        val normalized = config.copy(host = cleanHost, port = cleanPort)
        _upstreamProxy.value = normalized
        prefs?.edit()
            ?.putBoolean(KEY_UPSTREAM_ENABLED, normalized.enabled)
            ?.putString(KEY_UPSTREAM_HOST, normalized.host)
            ?.putInt(KEY_UPSTREAM_PORT, normalized.port)
            ?.putBoolean(KEY_UPSTREAM_SOCKS5, normalized.isSocks5)
            ?.apply()
    }

    fun isRuleEnabled(id: String): Boolean {
        synchronized(lock) {
            return allRules.find { it.id == id }?.isEnabled ?: true
        }
    }

    fun getEnabledCount(): Int {
        synchronized(lock) {
            return allRules.count { it.isEnabled }
        }
    }

    /**
     * Thread-safe snapshot used by packet/proxy IO threads.
     */
    fun snapshotRules(): List<AccelerationRule> = synchronized(lock) {
        allRules.toList()
    }

    fun findMatchingRule(requestedHost: String): AccelerationRule? {
        val hostLower = requestedHost.lowercase().trim().trimEnd('.')
        if (hostLower.isEmpty()) return null
        val index = domainSuffixIndex
        var best: IndexedRule? = null
        var start = 0
        while (true) {
            val suffix = if (start == 0) hostLower else hostLower.substring(start)
            val hit = index[suffix]
            if (hit != null && (best == null || hit.priority < best.priority)) {
                best = hit
            }
            val dot = hostLower.indexOf('.', start)
            if (dot < 0 || dot + 1 >= hostLower.length) break
            start = dot + 1
        }
        return best?.rule
    }

    private fun persistDisabledIds() {
        val sp = prefs ?: return
        val disabledIds = synchronized(lock) {
            allRules.filter { !it.isEnabled }.map { it.id }.toSet()
        }
        sp.edit().putStringSet(KEY_DISABLED, disabledIds).apply()
    }

    private fun persistStrategies() {
        val sp = prefs ?: return
        val json = JSONObject()
        synchronized(lock) {
            for (rule in allRules) {
                json.put(rule.id, rule.strategy.name)
            }
        }
        sp.edit().putString(KEY_STRATEGIES, json.toString()).apply()
    }

    private fun persistCustomRules() {
        val sp = prefs ?: return
        val json = synchronized(lock) { serializeRulesJson(allRules.filter { it.isCustom }) }
        sp.edit().putString(KEY_CUSTOM_RULES_JSON, json).apply()
    }

    private fun persistSubscribedRules(subscribedRules: List<AccelerationRule>) {
        val sp = prefs ?: return
        sp.edit().putString(KEY_SUBSCRIBED_RULES_JSON, serializeRulesJson(subscribedRules)).apply()
    }

    private fun serializeRulesJson(rules: List<AccelerationRule>): String {
        val arr = JSONArray()
        for (rule in rules) {
            val domArr = JSONArray()
            rule.domains.forEach { domArr.put(it) }
            val obj = JSONObject().apply {
                put("id", rule.id)
                put("name", rule.name)
                put("description", rule.description)
                put("category", rule.category.name)
                put("strategy", rule.strategy.name)
                if (rule.mirrorHost != null) put("mirrorHost", rule.mirrorHost)
                put("domains", domArr)
            }
            arr.put(obj)
        }
        return arr.toString()
    }

    /**
     * Parses a JSON array of rules. Used for both user-defined custom rules and
     * rules that arrived through a subscription, so the origin flags come from the caller.
     */
    private fun parseRulesJson(raw: String?, isCustom: Boolean, isSubscribed: Boolean): List<AccelerationRule> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<AccelerationRule>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                val name = obj.optString("name").trim()
                val domArr = obj.optJSONArray("domains") ?: continue
                val domains = mutableListOf<String>()
                for (j in 0 until domArr.length()) {
                    val d = domArr.optString(j).trim().lowercase()
                    if (d.isNotEmpty()) domains += d
                }
                if (id.isBlank() || name.isBlank() || domains.isEmpty()) continue
                val cat = RuleCategory.entries.firstOrNull { it.name == obj.optString("category") }
                    ?: RuleCategory.TOOLS
                val strat = AccelerationStrategy.fromName(obj.optString("strategy"))
                    ?: AccelerationStrategy.DOH_TLS_FRAGMENT
                val storedDescription = obj.optString("description")
                val description = if (isCustom || storedDescription.isBlank()) {
                    "用户自定义规则 · ${domains.joinToString(", ")}"
                } else {
                    storedDescription
                }
                val mirror = obj.optString("mirrorHost").takeIf { it.isNotBlank() }
                list += AccelerationRule(
                    id = id,
                    name = name,
                    description = description,
                    category = cat,
                    domains = domains,
                    strategy = strat,
                    mirrorHost = mirror,
                    isCustom = isCustom,
                    isSubscribed = isSubscribed
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun persistCustomProfiles(customProfiles: List<AccelerationProfile>) {
        val sp = prefs ?: return
        sp.edit().putString(KEY_CUSTOM_PROFILES_JSON, serializeProfilesJson(customProfiles)).apply()
    }

    private fun serializeProfilesJson(profiles: List<AccelerationProfile>): String {
        val arr = JSONArray()
        for (p in profiles) {
            val cats = JSONArray()
            p.enabledCategories?.forEach { cats.put(it.name) }
            val ids = JSONArray()
            p.enabledRuleIds?.forEach { ids.put(it) }
            val pkgs = JSONArray()
            p.selectedPackages.forEach { pkgs.put(it) }
            val obj = JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("description", p.description)
                put("enabledCategories", cats)
                put("enabledRuleIds", ids)
                put("routingMode", p.routingMode.name)
                put("appSplitMode", p.appSplitMode.name)
                put("selectedPackages", pkgs)
            }
            arr.put(obj)
        }
        return arr.toString()
    }

    private fun parseCustomProfiles(raw: String?): List<AccelerationProfile> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<AccelerationProfile>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                val name = obj.optString("name").trim()
                if (id.isBlank() || name.isBlank()) continue
                val categories = mutableSetOf<RuleCategory>()
                obj.optJSONArray("enabledCategories")?.let { cats ->
                    for (j in 0 until cats.length()) {
                        RuleCategory.entries.firstOrNull { it.name == cats.optString(j) }?.let { categories += it }
                    }
                }
                val ruleIds = mutableSetOf<String>()
                obj.optJSONArray("enabledRuleIds")?.let { ids ->
                    for (j in 0 until ids.length()) {
                        ids.optString(j).trim().takeIf { it.isNotBlank() }?.let { ruleIds += it }
                    }
                }
                val packages = mutableSetOf<String>()
                obj.optJSONArray("selectedPackages")?.let { pkgs ->
                    for (j in 0 until pkgs.length()) {
                        pkgs.optString(j).trim().takeIf { it.isNotBlank() }?.let { packages += it }
                    }
                }
                list += AccelerationProfile(
                    id = id,
                    name = name,
                    description = obj.optString("description"),
                    enabledCategories = categories.ifEmpty { null },
                    enabledRuleIds = ruleIds.ifEmpty { null },
                    routingMode = RoutingMode.fromName(obj.optString("routingMode")),
                    appSplitMode = AppSplitMode.fromName(obj.optString("appSplitMode")),
                    selectedPackages = packages,
                    isBuiltIn = false
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parseStrategyMap(raw: String?): Map<String, AccelerationStrategy> {
        if (raw.isNullOrBlank()) return emptyMap()
        return try {
            val json = JSONObject(raw)
            val result = mutableMapOf<String, AccelerationStrategy>()
            val keys = json.keys()
            while (keys.hasNext()) {
                val id = keys.next()
                AccelerationStrategy.fromName(json.optString(id))?.let {
                    result[id] = it
                }
            }
            result
        } catch (_: Exception) {
            emptyMap()
        }
    }
}
