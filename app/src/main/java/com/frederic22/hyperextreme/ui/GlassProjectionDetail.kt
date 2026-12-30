package com.frederic22.hyperextreme.ui

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 「玻璃投影」（GlassProjection）二级页（新增，2026-12-14，0xav10086）。
// 独立于四壁纸与各条壁纸链：开合折叠屏时在 SystemUI 顶层实时镜像当前画面，
// 并按铰链角度施加透视裁切、圆角衰减边缘、7 级 GPU 高斯模糊金字塔与内屏跨轴溢出；
// 可选开启「自定义切屏角度」，覆盖系统默认的 30° 展开 / 10° 合拢切换阈值。

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.frederic22.hyperextreme.data.GlassFlag
import com.frederic22.hyperextreme.data.MaskPrefs
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.roundToInt

@Composable
internal fun GlassProjectionDetail() {
    val ctx = LocalContext.current
    val prefs = remember { MaskPrefs(ctx) }

    var active by remember { mutableStateOf(prefs.glassActive) }
    var globalMode by remember { mutableStateOf(prefs.glassGlobal) }
    var blurPercent by remember { mutableIntStateOf(prefs.glassBlur) }
    var startAngle by remember { mutableIntStateOf(prefs.glassStartAngle) }
    var stretchPercent by remember { mutableIntStateOf(prefs.glassStretch) }
    var holdSeconds by remember { mutableIntStateOf(prefs.glassHoldSec) }
    var customSwitch by remember { mutableStateOf(prefs.glassCustomSwitch) }
    var openAngle by remember { mutableIntStateOf(prefs.glassOpenAngle) }
    var closeAngle by remember { mutableIntStateOf(prefs.glassCloseAngle) }
    var dualScreen by remember { mutableStateOf(prefs.glassDualScreen) }
    var hotSwap by remember { mutableStateOf(prefs.glassHotSwap) }
    var handoffFade by remember { mutableStateOf(prefs.glassHandoffFade) }
    var handoffStyle by remember { mutableIntStateOf(prefs.glassHandoffStyle) }
    var cyberHoldMs by remember { mutableIntStateOf(prefs.glassCyberHoldMs) }

    fun pushCurrent() {
        GlassFlag.push(
            GlassFlag.Config(
                active = active,
                blurPercent = blurPercent,
                startAngle = startAngle,
                stretchPercent = stretchPercent,
                holdSeconds = holdSeconds,
                globalMode = globalMode,
                customSwitch = customSwitch,
                openAngle = openAngle,
                closeAngle = closeAngle,
                dualScreen = dualScreen,
                hotSwap = hotSwap,
                handoffFade = handoffFade,
                handoffStyle = handoffStyle,
                cyberHoldMs = cyberHoldMs,
            ),
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberPageScroll())
            .padding(top = LocalTopBarHeight.current, bottom = 32.dp),
    ) {
        // ── 1. 总开关与生效范围 ──
        SmallTitle(text = "开关与范围", insideMargin = PaddingValues(horizontal = 24.dp, vertical = 8.dp))
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            insideMargin = PaddingValues(0.dp),
        ) {
            Column {
                SwitchRow(
                    title = "启用玻璃投影",
                    summary = "独立于四壁纸与各动态壁纸链，直接运行于 SystemUI，无需无障碍或无线调试",
                    checked = active,
                    onCheckedChange = { on ->
                        active = on
                        prefs.setGlassActive(on)
                        pushCurrent()
                    },
                )
                SwitchRow(
                    title = "全局启用",
                    summary = "关闭时仅在桌面与亮屏锁屏生效；开启后应用内开合也生效",
                    checked = globalMode,
                    onCheckedChange = { on ->
                        globalMode = on
                        prefs.setGlassGlobal(on)
                        pushCurrent()
                    },
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // ── 2. 视觉参数 ──
        SmallTitle(text = "视觉参数", insideMargin = PaddingValues(horizontal = 24.dp, vertical = 8.dp))
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            insideMargin = PaddingValues(0.dp),
        ) {
            Column {
                ParallaxSliderRow(
                    title = "模糊强度",
                    summary = "7 级 GPU 高斯模糊金字塔系数（默认 100%）",
                    text = "$blurPercent%",
                    value = blurPercent.toFloat(),
                    range = 0f..200f,
                    steps = 39,
                    onValueChange = { blurPercent = (it / 5f).roundToInt() * 5 },
                    onFinished = {
                        prefs.setGlassBlur(blurPercent)
                        pushCurrent()
                    },
                )
                ParallaxSliderRow(
                    title = "动画起始角度",
                    summary = "从完全合拢展开超过该角度后开始投影（默认 1°）",
                    text = "${startAngle}°",
                    value = startAngle.toFloat(),
                    range = 1f..30f,
                    steps = 28,
                    onValueChange = { startAngle = it.roundToInt().coerceIn(1, 30) },
                    onFinished = {
                        prefs.setGlassStartAngle(startAngle)
                        pushCurrent()
                    },
                )
                ParallaxSliderRow(
                    title = "拉伸与裁切强度",
                    summary = "远离铰链一侧的透视位移与裁切幅度（默认 100%）",
                    text = "$stretchPercent%",
                    value = stretchPercent.toFloat(),
                    range = 0f..125f,
                    steps = 24,
                    onValueChange = { stretchPercent = (it / 5f).roundToInt() * 5 },
                    onFinished = {
                        prefs.setGlassStretch(stretchPercent)
                        pushCurrent()
                    },
                )
                ParallaxSliderRow(
                    title = "悬停恢复时间",
                    summary = "铰链停留在 10° 范围内超过该时长后自动恢复原画面；设为 0 表示关闭淡出（半折始终保持磨砂，默认 3 秒）",
                    text = if (holdSeconds == 0) "关闭" else "${holdSeconds} s",
                    value = holdSeconds.toFloat(),
                    range = 0f..10f,
                    steps = 9,
                    onValueChange = { holdSeconds = it.roundToInt().coerceIn(0, 10) },
                    onFinished = {
                        prefs.setGlassHoldSec(holdSeconds)
                        pushCurrent()
                    },
                )
            }
        }

        Spacer(Modifier.height(12.dp))

        // ── 3. 双屏同亮与切屏控制 ──
        SmallTitle(text = "双屏同亮与切屏控制", insideMargin = PaddingValues(horizontal = 24.dp, vertical = 8.dp))
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            insideMargin = PaddingValues(0.dp),
        ) {
            Column {
                SwitchRow(
                    title = "开合双屏同亮",
                    summary = "利用设备状态 5/6 与 Display 1 副屏实时投影：桌面/锁屏走端点交接（0→6→3 / 3→5→0）；应用内展开 5° 切内屏真布局，合拢 150° 切外屏真布局",
                    checked = dualScreen,
                    onCheckedChange = { on ->
                        dualScreen = on
                        prefs.setGlassDualScreen(on)
                        pushCurrent()
                    },
                )
                SwitchRow(
                    title = "主屏交接黑屏渐变（渐暗 / 渐亮）",
                    summary = "端点最后 7° 平滑渐暗（猛开/猛合 90ms 兜底），切换稳定后平滑渐亮揭开（默认开启）",
                    checked = handoffFade,
                    onCheckedChange = { on ->
                        handoffFade = on
                        prefs.setGlassHandoffFade(on)
                        pushCurrent()
                    },
                )
                DropdownRow(
                    title = "交接转场样式",
                    options = HandoffStyleOptions,
                    selectedIndex = handoffStyle.coerceIn(0, 1),
                    onSelect = { idx ->
                        val next = idx.coerceIn(0, 1)
                        handoffStyle = next
                        prefs.setGlassHandoffStyle(next)
                        pushCurrent()
                    },
                    summary = "同时适用于双屏交接与单屏自定义切屏；赛博朋克故障为纯原生 OpenGL 着色器（100% 离线，无 WebView）",
                )
                if (handoffStyle == GlassFlag.STYLE_CYBERPUNK) {
                    ParallaxSliderRow(
                        title = "赛博转场停留时长",
                        summary = "交接黑幕阶段的最短展示时长；设为 0 表示紧贴真实换屏空窗不额外停留（默认 350 ms）",
                        text = if (cyberHoldMs == 0) "紧贴换屏" else "$cyberHoldMs ms",
                        value = cyberHoldMs.toFloat(),
                        range = 0f..800f,
                        steps = 15,
                        onValueChange = { cyberHoldMs = ((it / 50f).roundToInt() * 50).coerceIn(0, 800) },
                        onFinished = {
                            prefs.setGlassCyberHoldMs(cyberHoldMs)
                            pushCurrent()
                        },
                    )
                }
                SwitchRow(
                    title = "实验性免断电热切换",
                    summary = "需在 Vector/LSPosed 中勾选「系统框架 (android)」并整机重启生效；抑制原生 CoverLeash 与切换黑边",
                    checked = hotSwap,
                    onCheckedChange = { on ->
                        hotSwap = on
                        prefs.setGlassHotSwap(on)
                        pushCurrent()
                    },
                )
                if (dualScreen) {
                    Button(
                        onClick = {
                            globalMode = true
                            customSwitch = true
                            dualScreen = true
                            hotSwap = true
                            handoffFade = true
                            openAngle = 5
                            closeAngle = 150
                            prefs.setGlassGlobal(true)
                            prefs.setGlassCustomSwitch(true)
                            prefs.setGlassDualScreen(true)
                            prefs.setGlassHotSwap(true)
                            prefs.setGlassHandoffFade(true)
                            prefs.setGlassOpenAngle(5)
                            prefs.setGlassCloseAngle(150)
                            pushCurrent()
                            AppToast.show(ctx, "已套用双屏推荐配置（展开 5° / 合拢 150°）")
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                    ) {
                        Text("套用双屏推荐配置")
                    }
                }
                SwitchRow(
                    title = "自定义展开 / 合拢切屏角度",
                    summary = "默认关闭（遵循 HyperOS 原生 30° 展开 / 10° 合拢）；开启后按角度平滑切屏（双屏模式下控制应用内快切阈值）",
                    checked = customSwitch,
                    onCheckedChange = { on ->
                        customSwitch = on
                        prefs.setGlassCustomSwitch(on)
                        pushCurrent()
                    },
                )
                if (customSwitch || dualScreen) {
                    ParallaxSliderRow(
                        title = "展开切内屏角度",
                        summary = "展开超过该角度时切入内屏（5..175°，推荐双屏 5° / 默认 60°）",
                        text = "${openAngle}°",
                        value = openAngle.toFloat(),
                        range = 5f..175f,
                        steps = 33,
                        onValueChange = { openAngle = ((it / 5f).roundToInt() * 5).coerceIn(5, 175) },
                        onFinished = {
                            prefs.setGlassOpenAngle(openAngle)
                            pushCurrent()
                        },
                    )
                    ParallaxSliderRow(
                        title = "合拢切外屏角度",
                        summary = "合拢低于该角度时切回外屏（2..170°，双屏推荐 150° 提前切外屏真单栏布局；偏好合拢到底再换屏可拉至 2°）",
                        text = "${closeAngle}°",
                        value = closeAngle.toFloat(),
                        range = 2f..170f,
                        steps = 167,
                        onValueChange = { closeAngle = it.roundToInt().coerceIn(2, 170) },
                        onFinished = {
                            prefs.setGlassCloseAngle(closeAngle)
                            pushCurrent()
                        },
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // ── 4. 恢复默认 ──
        Button(
            onClick = {
                prefs.resetGlassDefaults()
                globalMode = false
                blurPercent = GlassFlag.DEFAULT_BLUR
                startAngle = GlassFlag.DEFAULT_START_ANGLE
                stretchPercent = GlassFlag.DEFAULT_STRETCH
                holdSeconds = GlassFlag.DEFAULT_HOLD_SEC
                customSwitch = false
                openAngle = GlassFlag.DEFAULT_OPEN_ANGLE
                closeAngle = GlassFlag.DEFAULT_CLOSE_ANGLE
                dualScreen = false
                hotSwap = false
                handoffFade = true
                handoffStyle = GlassFlag.DEFAULT_HANDOFF_STYLE
                cyberHoldMs = GlassFlag.DEFAULT_CYBER_HOLD_MS
                pushCurrent()
                AppToast.show(ctx, "已恢复玻璃投影默认参数")
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
        ) {
            Text("恢复默认参数")
        }

        Spacer(Modifier.height(12.dp))

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            insideMargin = PaddingValues(16.dp),
        ) {
            Text(
                text = "说明：核心光学投影、7 级实时模糊金字塔与防误触门控移植自开源项目 GlassProjection / TabFold（MIT 许可），已针对 Xiaomi MIX Fold 3（babylon）的 fold_status 磁吸接触与原生竖屏内屏适配。赛博朋克故障转场视觉灵感源自 Cyberpunk Error page（ltrademark，MIT 许可），以纯原生 OpenGL ES 2.0 离线实现。静止展平或完全合拢 200ms 后自动断开镜像采样，零待机 GPU 占用。",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

private val HandoffStyleOptions = listOf("纯黑渐变", "赛博朋克故障")
