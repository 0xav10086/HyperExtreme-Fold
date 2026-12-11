package com.frederic22.hyperextreme.ui

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 折叠屏四壁纸二级页（新增，2026-12-08，0xav10086）：
// 四槽位选图 / 裁剪 / 应用 / 恢复。选图复用 [ImagePick]，应用/恢复走 [com.frederic22.hyperextreme.data.RootShell]，
// 与视差/空间/光栅/Alive 通过 [WallpaperConflict] 互斥。

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.frederic22.hyperextreme.data.AliveItem
import com.frederic22.hyperextreme.data.AliveStore
import com.frederic22.hyperextreme.data.AodState
import com.frederic22.hyperextreme.data.FoldAliveControl
import com.frederic22.hyperextreme.data.FoldControl
import com.frederic22.hyperextreme.data.FoldParallaxControl
import com.frederic22.hyperextreme.data.FoldRasterControl
import com.frederic22.hyperextreme.data.FoldSpatialControl
import com.frederic22.hyperextreme.data.FoldSlot
import com.frederic22.hyperextreme.data.FoldSlotEffect
import com.frederic22.hyperextreme.data.FoldSlotState
import com.frederic22.hyperextreme.data.MaskPrefs
import com.frederic22.hyperextreme.data.MaskStore
import com.frederic22.hyperextreme.data.RasterGroup
import com.frederic22.hyperextreme.data.RasterStore
import com.frederic22.hyperextreme.spatial.SpatialDepth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * 二级页「折叠屏四壁纸」。
 *
 * 页面结构（最小闭环，视觉沿用上游卡片规范）：
 * 1. 说明卡：功能一句话 + root 提示；
 * 2. 四个槽位卡：缩略图 + 名称 + 状态；点卡片 = 已设置则进裁剪、未设置则选图；右侧「换图」；
 * 3. 动作卡：「应用四张壁纸」（主题色）与「恢复原生壁纸」；
 * 4. 一级页「当前运行」卡命中折叠屏四壁纸时会路由到本页。
 */
@Composable
internal fun FoldWallpaperDetail(state: MaskUiState) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { MaskPrefs(ctx) }

    var slots by remember { mutableStateOf(FoldControl.loadStates(ctx)) }
    var enabled by remember { mutableStateOf(prefs.foldActive) }
    var rasterGroups by remember { mutableStateOf<List<RasterGroup>>(emptyList()) }
    var spatialCandidates by remember {
        mutableStateOf<List<SpatialDepth.SpatialCandidate>>(emptyList())
    }
    var aliveCards by remember { mutableStateOf<List<AliveItem>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var pickSlot by remember { mutableStateOf<FoldSlot?>(null) }
    var showConflict by remember { mutableStateOf(false) }
    var conflictOther by remember { mutableStateOf<RunningWallpaper?>(null) }
    var pendingApply by remember { mutableStateOf(false) }

    LaunchedEffect(reload) {
        slots = withContext(Dispatchers.IO) { FoldControl.loadStates(ctx) }
        rasterGroups = withContext(Dispatchers.IO) {
            RasterStore.list(ctx, prefs.rasterGroupOrder).filter { !it.hasVideo }
        }
        spatialCandidates = withContext(Dispatchers.IO) {
            SpatialDepth.listCandidates(ctx, prefs.spatialCandidateOrder)
                .filter { it.hasLayers }
        }
        aliveCards = withContext(Dispatchers.IO) {
            AliveStore.list(ctx, prefs.aliveGroupOrder).filter { it.usable }
        }
        enabled = prefs.foldActive
    }

    val cropLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { reload++ }

    val picker = rememberLauncherForActivityResult(ImagePick.One()) { r ->
        val uri = ImagePick.consume(ctx, r).firstOrNull()
            ?: return@rememberLauncherForActivityResult
        val slot = pickSlot ?: return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            val result = withContext(Dispatchers.IO) {
                runCatching { FoldControl.importFromUri(ctx, uri, slot) }
            }
            busy = false
            result.onSuccess {
                reload++
                cropLauncher.launch(FoldCropActivity.intent(ctx, slot.key))
            }.onFailure {
                Toast.makeText(ctx, "导入失败：${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun doApply() {
        if (busy) return
        val effectCount = slots.values.count { it.effect != FoldSlotEffect.NONE }
        scope.launch {
            busy = true
            val result = withContext(Dispatchers.IO) { FoldControl.apply(ctx, slots) }
            busy = false
            result.onSuccess {
                enabled = true
                val anyImage = slots.values.any { it.hasImage }
                Toast.makeText(
                    ctx,
                    when {
                        effectCount > 0 && anyImage ->
                            "已应用壁纸与 $effectCount 个效果槽位（仅当前可见槽位生效）"
                        effectCount > 0 ->
                            "已应用 $effectCount 个效果槽位（仅当前可见槽位生效）"
                        else ->
                            "已应用四张壁纸；如未立即生效，请锁屏再解锁一次"
                    },
                    Toast.LENGTH_LONG,
                ).show()
            }.onFailure {
                Toast.makeText(ctx, "应用失败：${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    /** 任意槽位：切换「静态 / 视差 / 空间 / 光栅 / Alive」效果（2026-12-09/10）。 */
    fun setSlotEffect(
        slot: FoldSlot,
        effect: FoldSlotEffect,
        groupId: String? = null,
        spatialKey: String? = null,
        aliveId: String? = null,
    ) {
        if (busy) return
        val gid = if (effect == FoldSlotEffect.RASTER) {
            groupId ?: rasterGroups.firstOrNull()?.id
        } else {
            null
        }
        val skey = if (effect == FoldSlotEffect.SPATIAL) {
            spatialKey ?: spatialCandidates.firstOrNull()?.key
        } else {
            null
        }
        val aid = if (effect == FoldSlotEffect.ALIVE) {
            aliveId ?: aliveCards.firstOrNull()?.id
        } else {
            null
        }
        when (effect) {
            FoldSlotEffect.PARALLAX -> if (!FoldParallaxControl.isConfigured(ctx, slot)) {
                Toast.makeText(
                    ctx,
                    "请先在 功能 → 视差壁纸 选择背景，或为本槽位选择静态图片",
                    Toast.LENGTH_LONG,
                ).show()
                return
            }
            FoldSlotEffect.SPATIAL -> {
                if (skey == null) {
                    Toast.makeText(
                        ctx,
                        "请先在 功能 → 空间壁纸 选择图片并生成深度缓存",
                        Toast.LENGTH_LONG,
                    ).show()
                    return
                }
                if (!FoldSpatialControl.isConfigured(ctx, skey)) {
                    Toast.makeText(ctx, "空间缓存不可用", Toast.LENGTH_LONG).show()
                    return
                }
            }
            FoldSlotEffect.RASTER -> {
                if (gid == null) {
                    Toast.makeText(
                        ctx,
                        "请先在 功能 → 光栅壁纸 创建一组图片（视频组暂不支持折叠槽位）",
                        Toast.LENGTH_LONG,
                    ).show()
                    return
                }
                if (!FoldRasterControl.isConfigured(ctx, gid)) {
                    Toast.makeText(ctx, "光栅组不存在或不可用", Toast.LENGTH_LONG).show()
                    return
                }
            }
            FoldSlotEffect.ALIVE -> {
                if (!slot.isLock) {
                    Toast.makeText(
                        ctx,
                        "Alive 目前只支持锁屏槽位（AOD/锁屏）",
                        Toast.LENGTH_LONG,
                    ).show()
                    return
                }
                if (aid == null) {
                    Toast.makeText(
                        ctx,
                        "请先在 功能 → Alive壁纸 创建一张卡",
                        Toast.LENGTH_LONG,
                    ).show()
                    return
                }
                if (!FoldAliveControl.isConfigured(ctx, aid)) {
                    Toast.makeText(ctx, "Alive 卡不存在或没有锁屏图", Toast.LENGTH_LONG).show()
                    return
                }
                if (!AodState.enabled(ctx)) {
                    Toast.makeText(
                        ctx,
                        "请先在系统设置开启「息屏显示」",
                        Toast.LENGTH_LONG,
                    ).show()
                    return
                }
            }
            FoldSlotEffect.NONE -> Unit
        }
        scope.launch {
            val updated = withContext(Dispatchers.IO) {
                FoldControl.setEffect(ctx, slot, effect, gid, skey, aid)
            }
            slots = updated
        }
    }

    fun requestApply() {
        if (busy) return
        val hasImage = slots.values.any { it.hasImage }
        val hasEffect = slots.values.any { it.effect != FoldSlotEffect.NONE }
        if (!hasImage && !hasEffect) {
            Toast.makeText(
                ctx,
                "请先在功能页配置效果素材，或为静态槽位选择图片",
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        val other = WallpaperConflict.running(ctx, state, WallpaperChain.FOLD)
        if (other != null) {
            conflictOther = other
            pendingApply = true
            showConflict = true
        } else {
            doApply()
        }
    }

    fun doRestore() {
        if (busy) return
        scope.launch {
            busy = true
            val result = withContext(Dispatchers.IO) { FoldControl.restore(ctx) }
            busy = false
            result.onSuccess {
                enabled = false
                Toast.makeText(ctx, "已移除自定义壁纸，恢复原生壁纸", Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(ctx, "恢复失败：${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    fun openSlot(slot: FoldSlot, current: FoldSlotState) {
        if (busy) return
        if (current.hasImage) {
            cropLauncher.launch(FoldCropActivity.intent(ctx, slot.key))
        } else {
            pickSlot = slot
            picker.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        }
    }

    val effectCount = slots.values.count { it.effect != FoldSlotEffect.NONE }
    val hasAnyImage = slots.values.any { it.hasImage }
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
                    text = "在这里把功能页配置好的素材分配到内屏 / 外屏的锁屏 / 桌面槽位，再点应用。" +
                        "视差 / 空间 / 光栅 / Alive 的图片和参数请到各自功能页配置；" +
                        "只有「静态图片」槽位才需要在本页选图，它同时作为效果未就绪时的兜底。",
                    style = MiuixTheme.textStyles.body1,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (enabled) {
                        "当前已启用；重新应用后建议锁屏再解锁一次。"
                    } else {
                        "当前未启用。应用需要 root 权限，且 HyperExtreme 模块已启用。"
                    },
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }

        FoldSlot.entries.forEach { slot ->
            val current = slots[slot] ?: FoldSlotState()
            FoldSlotCard(
                slot = slot,
                state = current,
                enabled = !busy,
                rasterGroups = rasterGroups,
                spatialCandidates = spatialCandidates,
                aliveCards = aliveCards,
                onSelectEffect = { index ->
                    val effect = when (index) {
                        1 -> FoldSlotEffect.PARALLAX
                        2 -> FoldSlotEffect.SPATIAL
                        3 -> FoldSlotEffect.RASTER
                        4 -> FoldSlotEffect.ALIVE
                        else -> FoldSlotEffect.NONE
                    }
                    setSlotEffect(
                        slot,
                        effect,
                        if (effect == FoldSlotEffect.RASTER) current.rasterGroupId else null,
                        if (effect == FoldSlotEffect.SPATIAL) current.spatialKey else null,
                        if (effect == FoldSlotEffect.ALIVE) current.aliveId else null,
                    )
                },
                onSelectSpatialKey = { key ->
                    setSlotEffect(slot, FoldSlotEffect.SPATIAL, null, key)
                },
                onSelectAliveId = { id ->
                    setSlotEffect(slot, FoldSlotEffect.ALIVE, null, null, id)
                },
                onSelectRasterGroup = { groupId ->
                    setSlotEffect(slot, FoldSlotEffect.RASTER, groupId)
                },
                onOpen = { openSlot(slot, current) },
                onPick = {
                    if (!busy) {
                        pickSlot = slot
                        picker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                        )
                    }
                },
            )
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
                    onClick = { requestApply() },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColorsPrimary(),
                ) {
                    Text(
                        text = when {
                            busy -> "处理中…"
                            hasAnyImage && effectCount > 0 -> "应用壁纸与效果"
                            hasAnyImage -> "应用四张壁纸"
                            effectCount > 0 -> "应用效果配置"
                            else -> "请先配置壁纸或效果"
                        },
                        style = MiuixTheme.textStyles.button,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "恢复原生壁纸",
                    color = MiuixTheme.colorScheme.primary,
                    style = MiuixTheme.textStyles.button,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = !busy) { doRestore() }
                        .padding(vertical = 10.dp),
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = when {
                        effectCount > 0 ->
                            "已配置 $effectCount 个效果槽位；只有当前可见槽位生效，" +
                                "折叠/解锁时自动切换。应用后会重启壁纸服务。"
                        else ->
                            "应用后会重启壁纸服务；若未立即生效，锁屏再解锁一次。"
                    },
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
    }

    FeatureConflictDialog(
        show = showConflict,
        summary = conflictOther?.let { WallpaperConflict.summary(it, WallpaperChain.FOLD) } ?: "",
        onDismissRequest = {
            showConflict = false
            conflictOther = null
            pendingApply = false
        },
        onConfirmClose = {
            val other = conflictOther
            // 必须在挂起前捕获：AppGlassDialog 的 dismiss 回调会清 pendingApply，
            // 若在 disable() 之后才读，自动继续应用会永远不触发（2026-12-09 真机发现）。
            val shouldApply = pendingApply
            showConflict = false
            conflictOther = null
            pendingApply = false
            if (other != null) {
                scope.launch {
                    WallpaperConflict.disable(ctx, state, other)
                    if (shouldApply) {
                        doApply()
                    }
                }
            }
        },
    )
}

@Composable
private fun FoldSlotCard(
    slot: FoldSlot,
    state: FoldSlotState,
    enabled: Boolean,
    rasterGroups: List<RasterGroup>,
    spatialCandidates: List<SpatialDepth.SpatialCandidate>,
    aliveCards: List<AliveItem>,
    onSelectEffect: (Int) -> Unit,
    onSelectSpatialKey: (String) -> Unit,
    onSelectAliveId: (String) -> Unit,
    onSelectRasterGroup: (String) -> Unit,
    onOpen: () -> Unit,
    onPick: () -> Unit,
) {
    val ctx = LocalContext.current
    val haptic = rememberClickHaptic()
    val effectIndex = when (state.effect) {
        FoldSlotEffect.NONE -> 0
        FoldSlotEffect.PARALLAX -> 1
        FoldSlotEffect.SPATIAL -> 2
        FoldSlotEffect.RASTER -> 3
        FoldSlotEffect.ALIVE -> 4
    }
    val groupIndex = rasterGroups.indexOfFirst { it.id == state.rasterGroupId }
    val spatialIndex = spatialCandidates.indexOfFirst { it.key == state.spatialKey }
    val aliveIndex = aliveCards.indexOfFirst { it.id == state.aliveId }
    val isStatic = state.effect == FoldSlotEffect.NONE
    val rasterGroup = rasterGroups.getOrNull(groupIndex)
    val spatialCandidate = spatialCandidates.getOrNull(spatialIndex)
    val aliveItem = aliveCards.getOrNull(aliveIndex)
    val parallaxBg = MaskStore.parallaxFile(ctx).takeIf { it.isFile }
    val previewPath = when (state.effect) {
        FoldSlotEffect.NONE -> state.renderedPath
        FoldSlotEffect.PARALLAX -> state.renderedPath ?: parallaxBg?.absolutePath
        FoldSlotEffect.SPATIAL -> spatialCandidate?.cover?.absolutePath
        FoldSlotEffect.RASTER -> rasterGroup?.coverFile?.absolutePath
        FoldSlotEffect.ALIVE -> aliveItem?.coverFile?.absolutePath
    }
    val fallbackText = if (isStatic && !state.hasImage) "选图" else "未选择"
    val effectSummary = when (state.effect) {
        FoldSlotEffect.NONE ->
            if (state.hasImage) {
                "${slot.targetWidth} × ${slot.targetHeight} · 点击调整裁剪"
            } else {
                "静态图未选择"
            }
        FoldSlotEffect.PARALLAX -> "视差 · " + when {
            state.hasImage -> "本槽位静态图"
            parallaxBg != null -> "功能页背景"
            else -> "未配置背景"
        }
        FoldSlotEffect.SPATIAL -> "空间 · " +
            (spatialCandidate?.let { "缓存 ${spatialIndex + 1}" } ?: "未选择缓存")
        FoldSlotEffect.RASTER -> "光栅 · " +
            (rasterGroup?.let { "组 ${groupIndex + 1} · ${it.items.size} 张" } ?: "未选择组")
        FoldSlotEffect.ALIVE -> "Alive · " +
            (aliveItem?.let { "卡 ${aliveIndex + 1} · ${aliveStyleLabel(it)}" } ?: "未选择卡")
    }
    val configPage = when (state.effect) {
        FoldSlotEffect.NONE -> null
        FoldSlotEffect.PARALLAX -> DetailPage.ParallaxBg
        FoldSlotEffect.SPATIAL -> DetailPage.SpatialWallpaper
        FoldSlotEffect.RASTER -> DetailPage.RasterWallpaper
        FoldSlotEffect.ALIVE -> DetailPage.AliveWallpaper
    }
    val configLabel = when (state.effect) {
        FoldSlotEffect.NONE -> ""
        FoldSlotEffect.PARALLAX -> "视差壁纸"
        FoldSlotEffect.SPATIAL -> "空间壁纸"
        FoldSlotEffect.RASTER -> "光栅壁纸"
        FoldSlotEffect.ALIVE -> "Alive壁纸"
    }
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
                    .clickable(enabled = enabled && isStatic) {
                        haptic()
                        onOpen()
                    }
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SlotThumbnail(previewPath, fallbackText)
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = slot.title, style = MiuixTheme.textStyles.headline1)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = effectSummary,
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                if (isStatic) {
                    Text(
                        text = if (state.hasImage) "换图" else "选图",
                        color = if (enabled) {
                            MiuixTheme.colorScheme.primary
                        } else {
                            MiuixTheme.colorScheme.disabledOnSurface
                        },
                        style = MiuixTheme.textStyles.button,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = enabled) { onPick() }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                } else if (configPage != null) {
                    Text(
                        text = "去配置",
                        color = if (enabled) {
                            MiuixTheme.colorScheme.primary
                        } else {
                            MiuixTheme.colorScheme.disabledOnSurface
                        },
                        style = MiuixTheme.textStyles.button,
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(enabled = enabled) {
                                MaskDetailActivity.start(ctx, configPage)
                            }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }
            // 槽位化 v1.4（2026-12-12）：效果素材来自对应功能页，这里只做分配。
            DropdownRow(
                title = "效果",
                options = listOf(
                    "静态图片",
                    "视差壁纸",
                    "空间壁纸",
                    "光栅壁纸",
                    "Alive壁纸",
                ),
                selectedIndex = effectIndex,
                onSelect = onSelectEffect,
                summary = when (state.effect) {
                    FoldSlotEffect.NONE -> "本槽位选择静态图"
                    FoldSlotEffect.PARALLAX -> "使用功能页视差背景；本槽静态图优先"
                    FoldSlotEffect.SPATIAL -> "使用功能页空间缓存"
                    FoldSlotEffect.RASTER -> "使用功能页光栅组"
                    FoldSlotEffect.ALIVE -> "使用功能页 Alive 卡（仅锁屏槽位）"
                },
                enabled = enabled,
            )
            if (state.effect == FoldSlotEffect.SPATIAL) {
                if (spatialCandidates.isEmpty()) {
                    BasicComponent(
                        title = "空间缓存",
                        summary = "请先在 功能 → 空间壁纸 选择图片并生成深度缓存",
                        enabled = false,
                    )
                } else {
                    DropdownRow(
                        title = "空间缓存",
                        options = spatialCandidates.mapIndexed { index, candidate ->
                            "缓存 ${index + 1} · ${if (candidate.hasSource) "含原图" else "仅层图"}"
                        },
                        selectedIndex = spatialIndex,
                        onSelect = { index -> onSelectSpatialKey(spatialCandidates[index].key) },
                        summary = if (spatialIndex < 0) "未选择" else null,
                        enabled = enabled,
                    )
                    spatialCandidate?.let {
                        EffectAssetDescription(
                            text = "缓存 ${spatialIndex + 1} · " +
                                (if (it.hasSource) "含原图，可重算深度" else "仅层图，不可重算深度"),
                        )
                    }
                }
            }
            if (state.effect == FoldSlotEffect.ALIVE) {
                if (aliveCards.isEmpty()) {
                    BasicComponent(
                        title = "Alive 卡",
                        summary = "请先在 功能 → Alive壁纸 创建一张卡（需开启息屏显示）",
                        enabled = false,
                    )
                } else {
                    DropdownRow(
                        title = "Alive 卡",
                        options = aliveCards.mapIndexed { index, item ->
                            "卡 ${index + 1} · ${aliveStyleLabel(item)} · 锁屏"
                        },
                        selectedIndex = aliveIndex,
                        onSelect = { index -> onSelectAliveId(aliveCards[index].id) },
                        summary = if (aliveIndex < 0) "未选择" else null,
                        enabled = enabled,
                    )
                    aliveItem?.let {
                        EffectAssetDescription(
                            text = "卡 ${aliveIndex + 1} · ${aliveStyleLabel(it)} · 锁屏图" +
                                " · " + if (it.aodFollowLock) "AOD 跟随锁屏" else "AOD 独立",
                        )
                    }
                }
            }
            if (state.effect == FoldSlotEffect.RASTER) {
                if (rasterGroups.isEmpty()) {
                    BasicComponent(
                        title = "光栅组",
                        summary = "请先在 功能 → 光栅壁纸 创建一组图片（视频组暂不支持折叠槽位）",
                        enabled = false,
                    )
                } else {
                    DropdownRow(
                        title = "光栅组",
                        options = rasterGroups.mapIndexed { index, group ->
                            "组 ${index + 1} · ${group.items.size} 张"
                        },
                        selectedIndex = groupIndex,
                        onSelect = { index -> onSelectRasterGroup(rasterGroups[index].id) },
                        summary = if (groupIndex < 0) "未选择" else null,
                        enabled = enabled,
                    )
                    rasterGroup?.let {
                        EffectAssetDescription(
                            text = "组 ${groupIndex + 1} · ${it.items.size} 张图片 · " +
                                "镜像${if (it.mirror) "开" else "关"}",
                        )
                    }
                }
            }
            if (state.effect == FoldSlotEffect.PARALLAX) {
                if (!state.hasImage && parallaxBg == null) {
                    BasicComponent(
                        title = "视差背景",
                        summary = "请先在 功能 → 视差壁纸 选择背景，或切回静态图片选择本槽位图片",
                        enabled = false,
                    )
                } else {
                    EffectAssetDescription(
                        text = "背景来源：" + if (state.hasImage) "本槽位静态图" else "功能页视差背景",
                    )
                }
            }
            if (!isStatic && configPage != null) {
                Text(
                    text = "打开 功能 → $configLabel",
                    color = if (enabled) {
                        MiuixTheme.colorScheme.primary
                    } else {
                        MiuixTheme.colorScheme.disabledOnSurface
                    },
                    style = MiuixTheme.textStyles.button,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = enabled) {
                            MaskDetailActivity.start(ctx, configPage)
                        }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** 效果素材的文字描述（不重复放缩略图，缩略图已在槽位卡头部）。 */
@Composable
private fun EffectAssetDescription(text: String) {
    Text(
        text = text,
        style = MiuixTheme.textStyles.body2,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
    )
}

private fun aliveStyleLabel(item: AliveItem): String =
    if (item.style == AliveStore.STYLE_LIUGUANG) "留光" else "启航"

@Composable
private fun SlotThumbnail(path: String?, fallback: String = "未选择") {
    var bitmap by remember(path) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(path) {
        bitmap = withContext(Dispatchers.IO) { FoldControl.decodePreview(path, 256) }
    }
    Box(
        modifier = Modifier
            .size(64.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MiuixTheme.colorScheme.surfaceContainer),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = fallback,
                style = MiuixTheme.textStyles.body2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
    }
}
