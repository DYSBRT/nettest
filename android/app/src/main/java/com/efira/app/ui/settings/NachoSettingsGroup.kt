package com.efira.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.efira.app.BuildConfig
import com.efira.app.core.AppIconStyle
import com.efira.app.core.AppIconSwitcher
import com.efira.app.core.CustomCarrierMode
import com.efira.app.core.GlassMaterialMode
import com.efira.app.core.NachoAccent
import com.efira.app.core.NachoMood
import com.efira.app.core.NetTestExtras
import com.efira.app.core.Settings
import com.efira.app.ui.theme.AppType
import com.efira.app.ui.theme.appColors
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * NachoGlass & NetTest custom settings sections:
 * 1. Nachoneko full-body backdrop, 5 accents, Liquid Glass vs Battery-Saving Frosted Glass
 * 2. Custom / Hidden top-left carrier name
 * 3. Native Super Island refresh interval & customizable expanded carrier fields
 * 4. One-tap Upload & Download traffic puller URLs
 */
@Composable
fun NachoCustomSettingsGroups(settings: Settings) {
    val colors = appColors
    val context = LocalContext.current
    val accent by settings.accentTheme.state.collectAsStateWithLifecycle()
    val material by settings.glassMaterial.state.collectAsStateWithLifecycle()
    val liquidOpacity by settings.liquidGlassOpacity.state.collectAsStateWithLifecycle()
    val appIconStyle by settings.appIconStyle.state.collectAsStateWithLifecycle()
    val bgOn by settings.nachoBgEnabled.state.collectAsStateWithLifecycle()
    val bgMood by settings.nachoBgMood.state.collectAsStateWithLifecycle()
    val bgAlpha by settings.nachoBgAlpha.state.collectAsStateWithLifecycle()
    val bgX by settings.nachoBgXPct.state.collectAsStateWithLifecycle()
    val bgY by settings.nachoBgYPct.state.collectAsStateWithLifecycle()
    val bgScale by settings.nachoBgScalePct.state.collectAsStateWithLifecycle()

    val carrierMode by settings.customCarrierMode.state.collectAsStateWithLifecycle()
    val carrierText by settings.customCarrierText.state.collectAsStateWithLifecycle()

    val islandOn by settings.islandEnabled.state.collectAsStateWithLifecycle()
    val islandLeft by settings.islandLeftMode.state.collectAsStateWithLifecycle()
    val islandRightCombo by settings.islandRightCombo.state.collectAsStateWithLifecycle()
    val islandRightBw by settings.islandRightBw.state.collectAsStateWithLifecycle()
    val islandRightRsrp by settings.islandRightRsrp.state.collectAsStateWithLifecycle()
    val islandRightSinr by settings.islandRightSinr.state.collectAsStateWithLifecycle()
    val islandInterval by settings.islandIntervalMs.state.collectAsStateWithLifecycle()
    val showBandBw by settings.islandShowBandBw.state.collectAsStateWithLifecycle()
    val showArfcnPci by settings.islandShowArfcnPci.state.collectAsStateWithLifecycle()
    val showRsrp by settings.islandShowRsrp.state.collectAsStateWithLifecycle()
    val showSinr by settings.islandShowSinr.state.collectAsStateWithLifecycle()
    val showMimoMod by settings.islandShowMimoMod.state.collectAsStateWithLifecycle()

    val downUrl by settings.trafficDownUrl.state.collectAsStateWithLifecycle()
    val upUrl by settings.trafficUpUrl.state.collectAsStateWithLifecycle()
    val keepBgOnExit by settings.keepBackgroundOnExit.state.collectAsStateWithLifecycle()

    // 1. NachoGlass Theme, Liquid/Frosted Glass & Nachoneko Backdrop
    SettingsGroup("甘城猫猫与玻璃材质") {
        StackedRow("主题强调色", plain("5 种高对比配色，自动适配深浅模式文字可读性")) {
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                NachoAccent.entries.forEach { item ->
                    val col = Color(if (colors.isDark) item.darkHex else item.lightHex)
                    val selected = item == accent
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { settings.accentTheme.set(item) }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    ) {
                        Box(
                            Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(col)
                                .then(
                                    if (selected) Modifier.border(2.5.dp, colors.foreground, CircleShape)
                                    else Modifier.border(1.dp, colors.border, CircleShape)
                                ),
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            item.label,
                            style = AppType.px11.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal),
                            color = if (selected) colors.primary else colors.mutedForeground,
                        )
                    }
                }
            }
        }

        StackedRow("界面与底栏玻璃材质", plain("液态玻璃为柔和毛玻璃效果；纯色无模糊更省电流畅，两者均支持 Q 弹切换动画")) {
            Segmented(
                GlassMaterialMode.entries.map { Segment(it, it.label) },
                material,
                { settings.glassMaterial.set(it) },
            )
        }

        if (material == GlassMaterialMode.LIQUID) {
            StackedRow("液态玻璃透明度 (${((1f - liquidOpacity) * 100).roundToInt()}% 透光度)", plain("数值越低越通透，越高文字底衬越清晰")) {
                Slider(
                    value = liquidOpacity,
                    onValueChange = { settings.liquidGlassOpacity.set(it) },
                    valueRange = 0.35f..0.92f,
                )
            }
        }

        StackedRow("桌面应用图标颜色", plain("纯白信号图标搭配深色/主题色背景，切换后桌面图标几秒内生效")) {
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppIconStyle.entries.forEach { item ->
                    val col = Color(item.bgHex)
                    val selected = item == appIconStyle
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                if (item != appIconStyle) {
                                    settings.appIconStyle.set(item)
                                    AppIconSwitcher.apply(context, item)
                                }
                            }
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                    ) {
                        Box(
                            Modifier
                                .size(30.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(col)
                                .then(
                                    if (selected) Modifier.border(2.5.dp, colors.foreground, RoundedCornerShape(8.dp))
                                    else Modifier.border(1.dp, colors.border, RoundedCornerShape(8.dp))
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            // Tiny 3-bar white signal preview
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                                verticalAlignment = Alignment.Bottom,
                            ) {
                                Box(Modifier.size(3.dp, 6.dp).border(1.dp, Color.White, RoundedCornerShape(1.dp)))
                                Box(Modifier.size(3.dp, 10.dp).border(1.dp, Color.White, RoundedCornerShape(1.dp)))
                                Box(Modifier.size(3.dp, 14.dp).border(1.dp, Color.White, RoundedCornerShape(1.dp)))
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            item.label,
                            style = AppType.px11.copy(fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal),
                            color = if (selected) colors.primary else colors.mutedForeground,
                        )
                    }
                }
            }
        }

        SwitchRow("甘城猫猫全身背景", "在测试页与设置页底层展示甘城猫猫全身立绘", bgOn) {
            settings.nachoBgEnabled.set(it)
        }

        if (bgOn) {
            StackedRow("背景猫猫神情", null) {
                Segmented(
                    NachoMood.entries.map { Segment(it, it.label) },
                    bgMood,
                    { settings.nachoBgMood.set(it) },
                )
            }
            StackedRow("背景不透明度 (${(bgAlpha * 100).roundToInt()}%)", null) {
                Slider(
                    value = bgAlpha,
                    onValueChange = { settings.nachoBgAlpha.set(it) },
                    valueRange = 0.10f..0.85f,
                )
            }
            StackedRow("立绘水平位置 (${bgX.roundToInt()}%) / 垂直 (${bgY.roundToInt()}%) / 缩放 (${bgScale.roundToInt()}%)", null) {
                Column {
                    Slider(value = bgX, onValueChange = { settings.nachoBgXPct.set(it) }, valueRange = 0f..100f)
                    Slider(value = bgY, onValueChange = { settings.nachoBgYPct.set(it) }, valueRange = 0f..80f)
                    Slider(value = bgScale, onValueChange = { settings.nachoBgScalePct.set(it) }, valueRange = 40f..95f)
                }
            }
        }
    }

    // 2. Top-Left Carrier Name Customization
    SettingsGroup("左上角运营商名称") {
        StackedRow("运营商显示方式", plain("支持自定义任意显示文本，或直接关闭隐藏")) {
            Segmented(
                CustomCarrierMode.entries.map { Segment(it, it.label) },
                carrierMode,
                { settings.customCarrierMode.set(it) },
            )
        }
        if (carrierMode == CustomCarrierMode.CUSTOM) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                OutlinedTextField(
                    value = carrierText,
                    onValueChange = { settings.customCarrierText.set(it) },
                    label = { Text("自定义运营商名称") },
                    placeholder = { Text("例如：中国移动 5G-A") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }

    // 3. Native Super Island / Live Update & Power Saving
    SettingsGroup("原生超级岛与刷新省电") {
        SwitchRow(
            "开启原生超级岛 / 实时动态",
            "收起时左显载波组合、右显总频宽；展开显示全部载波详情（系统通知权限里请开启「实时动态」）",
            islandOn,
        ) { settings.islandEnabled.set(it) }

        if (islandOn) {
            StackedRow("灵动岛左侧显示", plain("默认信号图标（ColorOS / 全系统不裁切）；载波组合图标适合澎湃 OS")) {
                Segmented(
                    com.efira.app.core.IslandLeftMode.entries.map { Segment(it, it.label) },
                    islandLeft,
                    { settings.islandLeftMode.set(it) },
                )
            }
            SwitchRow("收起右侧依次显示：载波组合", "例如 B40C、N41+N28（默认开启）", islandRightCombo) { settings.islandRightCombo.set(it) }
            SwitchRow("收起右侧依次显示：总频宽", "例如 40MHz、130MHz（默认关闭）", islandRightBw) { settings.islandRightBw.set(it) }
            SwitchRow("收起右侧依次显示：主载波 RSRP", "例如 -80dBm", islandRightRsrp) { settings.islandRightRsrp.set(it) }
            SwitchRow("收起右侧依次显示：主载波 SINR", "例如 16dB", islandRightSinr) { settings.islandRightSinr.set(it) }
            StackedRow("数据刷新间隔（越长越省电）", plain("息屏自动休眠，且数据无变化时不重复刷新")) {
                Segmented(
                    listOf(
                        Segment(1000, "1s"),
                        Segment(2000, "2s"),
                        Segment(3000, "3s"),
                        Segment(5000, "5s"),
                        Segment(10000, "10s"),
                    ),
                    islandInterval,
                    { settings.islandIntervalMs.set(it) },
                )
            }
            SwitchRow("展开显示：频段与频宽", "例如 n41 100MHz、n28 30MHz", showBandBw) { settings.islandShowBandBw.set(it) }
            SwitchRow("展开显示：ARFCN / PCI", "例如 504990 / 752（变化少，推荐开启）", showArfcnPci) { settings.islandShowArfcnPci.set(it) }
            SwitchRow("展开显示：RSRP 信号强度", "例如 -81 dBm（关闭可减少刷新更省电）", showRsrp) { settings.islandShowRsrp.set(it) }
            SwitchRow("展开显示：SINR 信噪比", "例如 SINR 16（关闭可减少刷新更省电）", showSinr) { settings.islandShowSinr.set(it) }
            SwitchRow("展开显示：MIMO / 调制 / MCS", "例如 4L · 256QAM · MCS24", showMimoMod) { settings.islandShowMimoMod.set(it) }
        }
        SwitchRow(
            "退出后保留后台",
            "默认关闭（点击退出彻底不留后台）；开启后可提升启动速度",
            keepBgOnExit,
        ) { settings.keepBackgroundOnExit.set(it) }
    }

    // 4. One-Tap Upload & Download Traffic Puller URLs
    SettingsGroup("一键拉流量链接（测试页右上角）") {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                "点击测试数据页右上角最左侧的「↑上 / ↓下」按钮即可一键并发拉起流量，激活 CA 辅载波并观察峰值调制与速率。",
                style = AppType.xs,
                color = colors.mutedForeground,
                lineHeight = 16.sp,
            )
            OutlinedTextField(
                value = downUrl,
                onValueChange = { settings.trafficDownUrl.set(it) },
                label = { Text("下载拉流量链接 (GET)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = upUrl,
                onValueChange = { settings.trafficUpUrl.set(it) },
                label = { Text("上传拉流量链接 (POST)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
fun NetTestAboutAndLogsGroup() {
    val colors = appColors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exporting by remember { mutableStateOf(false) }

    SettingsGroup("诊断与关于") {
        // 1. Strictly on-demand diagnostic log export (zero background logging overhead)
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(enabled = !exporting) {
                    exporting = true
                    scope.launch {
                        try {
                            NetTestExtras.exportDiagnosticLog(context)
                        } finally {
                            exporting = false
                        }
                    }
                }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (exporting) "正在收集日志…" else "导出软件日志",
                    style = AppType.smMedium,
                    color = colors.foreground,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    "仅在点击时按需抓取运行日志，常态零后台记录、零额外耗电",
                    style = AppType.xs,
                    color = colors.mutedForeground,
                )
            }
            Text(
                if (exporting) "…" else "导出",
                style = AppType.smMedium,
                color = colors.primary,
            )
        }

        // 2. GitHub Repository link
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { NetTestExtras.openUrl(context, NetTestExtras.GITHUB_REPO_URL) }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("GitHub 开源仓库", style = AppType.smMedium, color = colors.foreground)
                Spacer(Modifier.height(2.dp))
                Text("DYSBRT/nettest · v${BuildConfig.VERSION_NAME}", style = AppType.xs, color = colors.mutedForeground)
            }
            Text("前往", style = AppType.smMedium, color = colors.primary)
        }

        // 3. Author QQ link (click to open QQ profile, fallback copy)
        Row(
            Modifier
                .fillMaxWidth()
                .clickable { NetTestExtras.openAuthorQq(context) }
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("联系作者 QQ", style = AppType.smMedium, color = colors.foreground)
                Spacer(Modifier.height(2.dp))
                Text(NetTestExtras.AUTHOR_QQ, style = AppType.xs, color = colors.mutedForeground)
            }
            Text("跳转 QQ", style = AppType.smMedium, color = colors.primary)
        }
    }
}
