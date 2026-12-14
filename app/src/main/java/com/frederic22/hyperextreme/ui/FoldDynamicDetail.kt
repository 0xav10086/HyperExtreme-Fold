package com.frederic22.hyperextreme.ui

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 「折叠动态壁纸」二级页（新增，2026-12-13, 0xav10086）。
//
// 与「折叠屏四壁纸」分离：这里只负责**导入视频 / 预览 / 抽帧 / 参数**；
// 槽位分配（内屏锁屏 / 桌面）仍在 功能 → 折叠屏四壁纸 里完成。
//
// 素材模型与系统自带折叠动态壁纸的区别：
//   * 系统是固定 480 帧 mp4，角度只当 seek 进度；
//   * 我们在导入时抽帧（30 / 60 / 120 可选），运行时只做相邻帧交叉淡化，
//     支持任意视频、可截取起止区间，且开合时没有解码器 seek 抖动。

import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.frederic22.hyperextreme.data.DynamicItem
import com.frederic22.hyperextreme.data.DynamicKind
import com.frederic22.hyperextreme.data.DynamicQuality
import com.frederic22.hyperextreme.data.DynamicStore
import com.frederic22.hyperextreme.data.FoldControl
import com.frederic22.hyperextreme.data.VideoInfo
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
    var quality by remember { mutableStateOf(DynamicQuality.SCREEN) }
    var playOnUnlock by remember { mutableStateOf(false) }
    var trimStart by remember { mutableStateOf(0f) }
    var trimEnd by remember { mutableStateOf(1f) }
    var previewSec by remember { mutableStateOf(0f) }
    var pickedUri by remember { mutableStateOf<Uri?>(null) }
    var pickedInfo by remember { mutableStateOf<VideoInfo?>(null) }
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
        scope.launch {
            val info = withContext(Dispatchers.IO) { DynamicStore.readVideoInfo(ctx, uri) }
            if (info == null) {
                AppToast.show(ctx, "读不出视频信息，请换一个文件", long = true)
                return@launch
            }
            pickedUri = uri
            pickedInfo = info
            previewSec = 0f
            trimStart = 0f
            trimEnd = 1f
        }
    }

    fun startExtract() {
        val uri = pickedUri ?: return
        val info = pickedInfo ?: return
        if (importing) return
        val count = frameCount
        val start = trimStart
        val end = trimEnd
        val stiff = stiffness
        val q = quality
        val unlockPlay = playOnUnlock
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
                        quality = q,
                        playOnUnlock = unlockPlay,
                        onProgress = { done, total ->
                            progress = if (total <= 0) 0f else done.toFloat() / total
                        },
                        isCancelled = { cancelRequested },
                    )
                }
            }
            importing = false
            result.onSuccess { item ->
                pickedUri = null
                pickedInfo = null
                reload++
                AppToast.show(
                    ctx,
                    "已生成 ${item.frameCount} 帧 ${item.frameWidth}×${item.frameHeight}，" +
                        "到 折叠屏四壁纸 分配到内屏槽位",
                    long = true,
                )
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
                        "默认按内屏分辨率抽帧；快速开合较多时可改用「流畅」画质。",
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
                    title = "抽帧画质",
                    options = DynamicQuality.entries.map { it.label },
                    selectedIndex = DynamicQuality.entries.indexOf(quality).coerceAtLeast(0),
                    onSelect = { quality = DynamicQuality.entries.getOrElse(it) { DynamicQuality.SCREEN } },
                    summary = when (quality) {
                        DynamicQuality.SCREEN ->
                            "内屏 1916×2160 · 最清晰；单帧约 16 MB，快速开合更吃性能"
                        DynamicQuality.HIGH -> "短边 1440 · 清晰度与性能折中"
                        DynamicQuality.SMOOTH -> "短边 960 · 最省内存，快速开合更稳"
                    },
                    enabled = !importing,
                )
                DropdownRow(
                    title = "抽帧数量",
                    options = FrameCountLabels,
                    selectedIndex = FrameCounts.indexOf(frameCount).coerceAtLeast(1),
                    onSelect = { frameCount = FrameCounts.getOrElse(it) { 60 } },
                    summary = "数量越多越顺滑，占用的存储也越大",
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
                SwitchRow(
                    title = "展开解锁时从头播放",
                    summary = "完全展开状态下从锁屏进入桌面时，从第 0 帧完整播放一遍（下方已有视频也可直接开关）",
                    checked = playOnUnlock,
                    onCheckedChange = { playOnUnlock = it },
                    enabled = !importing,
                )
            }
        }

        if (pickedUri == null || pickedInfo == null) {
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
                            picker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly),
                            )
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !importing,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text(
                            text = "选择视频",
                            style = MiuixTheme.textStyles.button,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "选完会先进入预览，确认起止区间后再抽帧。",
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        } else {
            val info = pickedInfo!!
            val uri = pickedUri!!
            val durationSec = (info.durationMs / 1000f).coerceAtLeast(0.1f)
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(top = 12.dp),
                insideMargin = PaddingValues(0.dp),
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "视频预览",
                        style = MiuixTheme.textStyles.headline1,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "${info.displayWidth}×${info.displayHeight} · " +
                            String.format(java.util.Locale.US, "%.1f 秒", durationSec),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Spacer(Modifier.height(10.dp))
                    VideoPreviewImage(
                        uri = uri,
                        info = info,
                        timeMs = (previewSec * 1000).toLong(),
                    )
                    Spacer(Modifier.height(8.dp))
                    ParallaxSliderRow(
                        title = "预览位置",
                        text = String.format(java.util.Locale.US, "%.1f s", previewSec),
                        value = previewSec,
                        range = 0f..durationSec,
                        steps = (durationSec * 10).toInt().coerceIn(1, 600),
                        enabled = !importing,
                        onValueChange = { previewSec = it },
                        onFinished = {},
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
                            previewSec = trimStart * durationSec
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
                            previewSec = trimEnd * durationSec
                        },
                        onFinished = {},
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = { startExtract() },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !importing,
                        colors = ButtonDefaults.buttonColorsPrimary(),
                    ) {
                        Text(
                            text = if (importing) "正在抽帧…" else "开始抽帧",
                            style = MiuixTheme.textStyles.button,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (importing) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "进度 ${(progress * 100).toInt()}%",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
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
                    } else {
                        Text(
                            text = "重新选择视频",
                            color = MiuixTheme.colorScheme.primary,
                            style = MiuixTheme.textStyles.button,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    pickedUri = null
                                    pickedInfo = null
                                    picker.launch(
                                        PickVisualMediaRequest(
                                            ActivityResultContracts.PickVisualMedia.VideoOnly,
                                        ),
                                    )
                                }
                                .padding(vertical = 8.dp),
                        )
                    }
                }
            }
        }

        items.forEachIndexed { index, item ->
            DynamicItemCard(
                index = index,
                item = item,
                enabled = !importing,
                onTogglePlayOnUnlock = { on ->
                    scope.launch {
                        withContext(Dispatchers.IO) { DynamicStore.setFoldPlayOnUnlock(item, on) }
                        reload++
                        AppToast.show(
                            ctx,
                            if (on) "已开启展开解锁从头播放；请到「折叠屏四壁纸」重新点一次应用生效"
                            else "已关闭展开解锁从头播放；请到「折叠屏四壁纸」重新点一次应用生效",
                            long = true,
                        )
                    }
                },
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
private fun VideoPreviewImage(uri: Uri, info: VideoInfo, timeMs: Long) {
    val ctx = LocalContext.current
    val thumbs = remember(uri) { VideoThumbs(ctx, uri) }
    DisposableEffect(uri) {
        onDispose { thumbs.release() }
    }
    val aspect = if (info.displayHeight > 0) {
        info.displayWidth.toFloat() / info.displayHeight
    } else {
        1f
    }
    val previewH = 540
    val previewW = (previewH * aspect).toInt().coerceIn(120, 1280)
    // 拖动时按 100ms 量化，避免每个像素都触发一次硬件解码。
    val quantized = (timeMs / 100L) * 100L
    val bmp by produceState<Bitmap?>(null, uri, quantized) {
        value = thumbs.frame(quantized, previewW, previewH, priority = true, exact = true)
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(260.dp),
        contentAlignment = Alignment.Center,
    ) {
        val frame = bmp
        if (frame != null) {
            Image(
                bitmap = frame.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
        } else {
            Text(
                text = "正在读取视频帧…",
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}

@Composable
private fun DynamicItemCard(
    index: Int,
    item: DynamicItem,
    enabled: Boolean,
    onTogglePlayOnUnlock: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(top = 12.dp),
        insideMargin = PaddingValues(0.dp),
    ) {
        Column {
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
                            "${item.angleStart}°～${item.angleEnd}° · ${item.quality.label}",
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
            SwitchRow(
                title = "展开解锁时从头播放",
                summary = "完全展开从锁屏进入桌面时完整播放一遍（中途合拢立即交回铰链控制）",
                checked = item.playOnUnlock,
                onCheckedChange = onTogglePlayOnUnlock,
                enabled = enabled,
            )
        }
    }
}
