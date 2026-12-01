package net.steampp.wattkit.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import net.steampp.wattkit.R
import net.steampp.wattkit.proxy.RuleManager
import net.steampp.wattkit.ui.cupertino.CupertinoColors
import net.steampp.wattkit.ui.cupertino.CupertinoTokens

/**
 * First-run 3-step onboarding:
 * 1. Dual-lane concept in plain language.
 * 2. Pick a starter scene (Steam / Pixiv / Dev / All).
 * 3. Explain local VPN permission & privacy before the system prompt appears.
 */
@Composable
fun OnboardingScreen(
    onFinished: (selectedProfileId: String?) -> Unit
) {
    var step by remember { mutableIntStateOf(0) }
    var selectedProfileId by remember { mutableStateOf("profile_all") }
    val profiles = remember { RuleManager.builtInProfiles }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CupertinoColors.systemGroupedBackground)
            .navigationBarsPadding()
            .padding(horizontal = 24.dp, vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Top bar: step indicator + skip
        Row(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(3) { index ->
                    Box(
                        modifier = Modifier
                            .height(6.dp)
                            .width(if (index == step) 22.dp else 6.dp)
                            .clip(CircleShape)
                            .background(
                                if (index <= step) CupertinoColors.brandPrimary
                                else CupertinoColors.systemGray4
                            )
                    )
                }
            }
            TextButton(onClick = { onFinished(null) }) {
                Text("跳过", color = CupertinoColors.secondaryLabel, fontSize = 14.sp)
            }
        }

        Column(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.Center
        ) {
            when (step) {
                0 -> {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        border = BorderStroke(0.5.dp, CupertinoColors.cardBorder),
                        modifier = Modifier.size(64.dp)
                    ) {
                        Image(
                            painter = painterResource(id = R.drawable.ic_lenulane_logo),
                            contentDescription = "LenuLane",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                    Spacer(modifier = Modifier.height(20.dp))
                    Text(
                        text = "只接管你选中的网站",
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = CupertinoColors.label
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "当 Steam 社区、Pixiv 或 GitHub 打不开时一键开启加速；微信、支付和日常国内网站始终走物理直连，不受任何影响。",
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                        color = CupertinoColors.secondaryLabel
                    )
                    Spacer(modifier = Modifier.height(22.dp))
                    OnboardingHighlightCard(
                        icon = Icons.Default.Bolt,
                        title = "加速轨",
                        subtitle = "命中规则的站点自动使用防污染 DNS 与抗阻断分片"
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OnboardingHighlightCard(
                        icon = Icons.Default.Wifi,
                        title = "直连轨",
                        subtitle = "未命中规则的日常流量直接走本机网卡，零额外延迟"
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OnboardingHighlightCard(
                        icon = Icons.Default.Shield,
                        title = "独立 Steam 令牌",
                        subtitle = "支持多账号码墙、硬件加密存储与加密文件备份"
                    )
                }

                1 -> {
                    Text(
                        text = "你最常访问哪些站点？",
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = CupertinoColors.label
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "选择一个常用场景，LenuLane 会自动为你启用对应规则。进入应用后随时可以切换或自定义。",
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                        color = CupertinoColors.secondaryLabel
                    )
                    Spacer(modifier = Modifier.height(20.dp))
                    profiles.forEach { profile ->
                        val isSelected = selectedProfileId == profile.id
                        Surface(
                            shape = RoundedCornerShape(CupertinoTokens.Radius.extraLarge),
                            color = if (isSelected) CupertinoColors.brandContainer else CupertinoColors.secondarySystemGroupedBackground,
                            border = BorderStroke(
                                width = if (isSelected) 1.5.dp else 0.5.dp,
                                color = if (isSelected) CupertinoColors.brandPrimary else CupertinoColors.cardBorder
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 10.dp)
                                .clickable { selectedProfileId = profile.id }
                        ) {
                            Row(
                                modifier = Modifier.padding(16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = profile.name,
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (isSelected) CupertinoColors.brandOnContainer else CupertinoColors.label
                                    )
                                    Spacer(modifier = Modifier.height(3.dp))
                                    Text(
                                        text = profile.description,
                                        fontSize = 13.sp,
                                        lineHeight = 18.sp,
                                        color = if (isSelected) CupertinoColors.brandOnContainer.copy(alpha = 0.85f) else CupertinoColors.secondaryLabel
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Icon(
                                    imageVector = if (isSelected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                                    contentDescription = if (isSelected) "已选择" else "未选择",
                                    tint = if (isSelected) CupertinoColors.brandPrimary else CupertinoColors.systemGray3
                                )
                            }
                        }
                    }
                }

                else -> {
                    Text(
                        text = "本地 VPN 权限说明",
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        color = CupertinoColors.label
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Android 要求所有免 Root 分流工具建立一个本地虚拟网卡。开启加速时系统会弹出确认框，这不是远程代理服务器。",
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                        color = CupertinoColors.secondaryLabel
                    )
                    Spacer(modifier = Modifier.height(22.dp))
                    OnboardingHighlightCard(
                        icon = Icons.Default.Lock,
                        title = "数据不出本机，不装 CA 证书",
                        subtitle = "全程使用 Android 系统信任链做严格证书校验，不解密你的 HTTPS 内容"
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OnboardingHighlightCard(
                        icon = Icons.Default.Notifications,
                        title = "通知栏与快捷磁贴控制",
                        subtitle = "开启后会请求通知权限，方便你在下拉状态栏随时查看状态或停止加速"
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    OnboardingHighlightCard(
                        icon = Icons.Default.Search,
                        title = "遇到打不开的网站？",
                        subtitle = "用内置「自助诊断」输入网址，自动测试并一键生成规则"
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (step > 0) {
                OutlinedButton(
                    onClick = { step-- },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text("上一步", color = CupertinoColors.label)
                }
            }
            Button(
                onClick = {
                    if (step < 2) {
                        step++
                    } else {
                        onFinished(selectedProfileId)
                    }
                },
                modifier = Modifier
                    .weight(if (step > 0) 2f else 1f)
                    .heightIn(min = 48.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = CupertinoColors.brandPrimary,
                    contentColor = CupertinoColors.onBrandPrimary
                )
            ) {
                Text(
                    text = when (step) {
                        0 -> "下一步"
                        1 -> "继续"
                        else -> "开始使用"
                    },
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

@Composable
private fun OnboardingHighlightCard(
    icon: ImageVector,
    title: String,
    subtitle: String
) {
    Surface(
        shape = RoundedCornerShape(CupertinoTokens.Radius.extraLarge),
        color = CupertinoColors.secondarySystemGroupedBackground,
        border = BorderStroke(0.5.dp, CupertinoColors.cardBorder),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(CupertinoColors.brandContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = CupertinoColors.brandOnContainer,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = CupertinoColors.label
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = CupertinoColors.secondaryLabel
                )
            }
        }
    }
}
