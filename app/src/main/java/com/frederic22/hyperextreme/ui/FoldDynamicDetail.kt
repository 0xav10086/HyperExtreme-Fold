package com.frederic22.hyperextreme.ui

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 「折叠动态壁纸」二级页（新增，2026-12-13, 0xav10086）。
//
// 与「折叠屏四壁纸」分离：这里只负责**导入视频 / 抽帧 / 参数**；
// 槽位分配（内屏锁屏 / 桌面）仍在 功能 → 折叠屏四壁纸 里完成。
//
// 素材模型与系统自带折叠动态壁纸的区别：
//   * 系统是固定 480 帧 mp4，角度只当 seek 进度；
//   * 我们在导入时抽帧（30 / 60 / 120 可选），运行时只做相邻帧交叉淡化，
//     支持任意视频、可截取起止区间，且开合时没有解码器 seek 抖动。

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.frederic22.hyperextreme.data.DynamicItem
import com.frederic22.hyperextreme.data.DynamicKind
import com.frederic22.hyperextreme.data.DynamicStore
import com.frederic22.hyperextreme.data.FoldControl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val FrameCounts = listOf(30, 60, 120)
private val FrameCountLabels = listOf("30 帧 · 最省空间", "60 帧 · 推荐", "120 帧 · 最顺滑")
private val Stiffnesses = listOf(120, 200, 320)
private val StiffnessLabels = listOf("柔和", "标准（对齐系统）", "跟手")

@Composable
internal fun FoldDynamicDetail() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var items by remember { mutableStateOf<List<DynamicItem>>(emptyList()) }
    var frameCount by remember { mutableIntStateOf(60) }
    var stiffness by remember { mutableIntStateOf(200) }
    var trimStart by remember { mutableStateOf(0f) }
    var trimEnd by remember { mutableStateOf(1f) }
    var importing by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var reload by remember { mutableIntStateOf(0) }
    var cancelRequested by remember { mutableStateOf(false) }

    LaunchedEffect(reload) {
        items = withContext(Dispatchers.IO) { DynamicStore.list(ctx, DynamicKind.FOLD_VIDEO) }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) reload++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val picker = rememberLauncherForActivityResult(ImagePick.Video()) { result ->
        val uri = ImagePick.consume(ctx, result).firstOrNull()
            ?: return@rememberLauncherForActivityResult
        if (importing) return@rememberLauncherForActivityResult
        val count = frameCount
        val start = trimStart
        val end = trimEnd
        val stiff = stiffness
        scope.launch {
            importing = true
            progress = 0f
            cancelRequested = false
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    DynamicStore.createFoldVideo(
                        ctx = ctx,
                        uri = uri,
                        frameCount = count,
                        trimStart = start,
                        trimEnd = end,
                        stiffness = stiff,
                        onProgress = { done, total ->
                            progress = if (total <= 0) 0f else done.toFloat() / total
                        },
                        isCancelled = { cancelRequested },
                    )
                }
            }
            importing = false
            result.onSuccess { item ->
                reload++
                AppToast.show(ctx, "已生成 ${item.frameCount} 帧，到 折叠屏四壁纸 分配到内屏槽位")
            }.onFailure {
                AppToast.show(ctx, "导入失败：${it.message}", long = true)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberPageScroll())
            .padding(top = LocalTopBarHeight.current, bottom = 32.dp),
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .padding(top = 12.dp),
            insideMargin = PaddingValues(0.dp),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "导入一段视频，模块在导入时自动抽帧；内屏开合时按铰链角度在相邻帧之间" +
                        "连续淡化。只作用于内屏锁屏 / 桌面槽位，外屏保持原有壁纸。",
                    style = MiuixTheme.textStyles.body1,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "角度范围固定 60°～175°；低于 60° 时内屏本身不显示。" +
                        "抽帧数量越多越顺滑，占用的存储也越大。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .padding(top = 12.dp),
            insideMargin = PaddingValues(0.dp),
        ) {
            Column {
                DropdownRow(
                    title = "抽帧数量",
                    options = FrameCountLabels,
                    selectedIndex = FrameCounts.indexOf(frameCount).coerceAtLeast(1),
                    onSelect = { frameCount = FrameCounts.getOrElse(it) { 60 } },
                    summary = "只影响下一次导入；已生成的素材需要重新导入才会变",
                    enabled = !importing,
                )
                DropdownRow(
                    title = "弹簧手感",
                    options = StiffnessLabels,
                    selectedIndex = Stiffnesses.indexOf(stiffness).coerceAtLeast(1),
                    onSelect = { stiffness = Stiffnesses.getOrElse(it) { 200 } },
                    summary = "角度跟随的阻尼；标准档与系统折叠动态壁纸一致",
                    enabled = !importing,
                )
                ParallaxSliderRow(
                    title = "视频起点",
                    text = "${(trimStart * 100).toInt()}%",
                    value = trimStart,
                    range = 0f..0.98f,
                    steps = 98,
                    enabled = !importing,
                    onValueChange = {
                        trimStart = it.coerceAtMost(trimEnd - 0.01f)
                    },
                    onFinished = {},
                )
                ParallaxSliderRow(
                    title = "视频终点",
                    text = "${(trimEnd * 100).toInt()}%",
                    value = trimEnd,
                    range = 0.01f..1f,
                    steps = 98,
                    enabled = !importing,
                    onValueChange = {
                        trimEnd = it.coerceAtLeast(trimStart + 0.01f)
                    },
                    onFinished = {},
                )
                Text(
                    text = "只取视频的中间一段时，用上面两个滑块截取；整段就保持 0%～100%。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp)
                .padding(top = 12.dp),
            insideMargin = PaddingValues(0.dp),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Button(
                    onClick = {
                        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
                    },
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !importing,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) {
                    Text(
                        text = if (importing) "正在抽帧…" else "导入视频并抽帧",
                        style = MiuixTheme.textStyles.button,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (importing) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "进度 ${(progress * 100).toInt()}%（${(progress * frameCount).toInt()} / $frameCount 帧）",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "取消",
                        color = MiuixTheme.colorScheme.primary,
                        style = MiuixTheme.textStyles.button,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { cancelRequested = true }
                            .padding(vertical = 8.dp),
                    )
                }
            }
        }

        items.forEachIndexed { index, item ->
            DynamicItemCard(
                index = index,
                item = item,
                enabled = !importing,
                onDelete = {
                    val used = FoldControl.loadStates(ctx).values.any { it.dynamicId == item.id }
                    if (used) {
                        AppToast.show(ctx, "这段视频已分配到槽位，请先到 折叠屏四壁纸 改成别的素材")
                    } else {
                        DynamicStore.delete(item)
                        reload++
                        AppToast.show(ctx, "已删除视频 ${index + 1}")
                    }
                },
            )
        }

        Text(
            text = "生成后到 功能 → 折叠屏四壁纸，把内屏锁屏 / 桌面槽位设为「折叠动态壁纸」，" +
                "再选择这段素材并应用。",
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

@Composable
private fun DynamicItemCard(
    index: Int,
    item: DynamicItem,
    enabled: Boolean,
    onDelete: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(top = 12.dp),
        insideMargin = PaddingValues(0.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SlotThumbnail(item.preview?.absolutePath, "视频")
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "视频 ${index + 1}",
                    style = MiuixTheme.textStyles.headline1,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "${item.frameCount} 帧 · ${item.frameWidth}×${item.frameHeight} · " +
                        "${item.angleStart}°～${item.angleEnd}° · 手感 ${item.stiffness}",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Text(
                text = "删除",
                color = if (enabled) {
                    MiuixTheme.colorScheme.primary
                } else {
                    MiuixTheme.colorScheme.disabledOnSurface
                },
                style = MiuixTheme.textStyles.button,
                modifier = Modifier
                    .clickable(enabled = enabled) { onDelete() }
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
    }
}
