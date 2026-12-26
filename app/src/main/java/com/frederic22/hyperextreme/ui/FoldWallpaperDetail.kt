package com.frederic22.hyperextreme.ui

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 折叠屏四壁纸二级页（新增，2026-12-08，0xav10086）：
// 四槽位效果分配 / 应用 / 恢复。静态图在「功能 → 静态壁纸」配置，
// 视差/空间/光栅/Alive 素材在各自功能页配置；本页只做槽位分配与应用。
// 应用/恢复走 [com.frederic22.hyperextreme.data.RootShell]，与其它壁纸链通过 [WallpaperConflict] 互斥。

import android.graphics.Bitmap
import android.widget.Toast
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.frederic22.hyperextreme.data.AliveItem
import com.frederic22.hyperextreme.data.AliveStore
import com.frederic22.hyperextreme.data.AodState
import com.frederic22.hyperextreme.data.DynamicItem
import com.frederic22.hyperextreme.data.DynamicStore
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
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
 * 2. 四个槽位卡：效果素材缩略图 + 名称 + 状态；「去配置」跳对应功能页；
 * 3. 动作卡：「应用壁纸与效果」与「恢复原生壁纸」；
 * 4. 一级页「当前运行」卡命中折叠屏四壁纸时会路由到本页。
 * 静态图配置已拆到「功能 → 静态壁纸」页，本页不再弹相册。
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
    var dynamicItems by remember { mutableStateOf<List<DynamicItem>>(emptyList()) }
    var orientItems by remember { mutableStateOf<List<DynamicItem>>(emptyList()) }
    var scrollItems by remember { mutableStateOf<List<DynamicItem>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var showConflict by remember { mutableStateOf(false) }
    var conflictOther by remember { mutableStateOf<RunningWallpaper?>(null) }
    var pendingApply by remember { mutableStateOf(false) }

    LaunchedEffect(reload) {
        slots = withContext(Dispatchers.IO) {
            FoldControl.normalizeAlivePairs(ctx, FoldControl.loadStates(ctx))
        }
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
        dynamicItems = withContext(Dispatchers.IO) {
            DynamicStore.list(ctx, com.frederic22.hyperextreme.data.DynamicKind.FOLD_VIDEO)
        }
        orientItems = withContext(Dispatchers.IO) {
            DynamicStore.list(ctx, com.frederic22.hyperextreme.data.DynamicKind.ORIENTATION)
        }
        scrollItems = withContext(Dispatchers.IO) {
            DynamicStore.list(ctx, com.frederic22.hyperextreme.data.DynamicKind.SCROLL)
        }
        enabled = prefs.foldActive
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) reload++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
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
                            "已应用壁纸与 $effectCount 个效果槽位，直接上划返回桌面即可生效"
                        effectCount > 0 ->
                            "已应用 $effectCount 个效果槽位，直接上划返回桌面即可生效"
                        else ->
                            "已应用四张壁纸，直接上划返回桌面即可生效"
                    },
                    Toast.LENGTH_LONG,
                ).show()
            }.onFailure {
                Toast.makeText(ctx, "应用失败：${it.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    /** 任意槽位：切换「静态 / 视差 / 空间 / 光栅 / Alive / 折叠动态」效果。 */
    fun setSlotEffect(
        slot: FoldSlot,
        effect: FoldSlotEffect,
        groupId: String? = null,
        spatialKey: String? = null,
        aliveId: String? = null,
        dynamicId: String? = null,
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
        val did = when (effect) {
            FoldSlotEffect.FOLD_VIDEO -> dynamicId?.takeIf { id -> dynamicItems.any { it.id == id } }
                ?: dynamicItems.firstOrNull()?.id
            FoldSlotEffect.ORIENTATION -> dynamicId?.takeIf { id -> orientItems.any { it.id == id } }
                ?: orientItems.firstOrNull()?.id
            FoldSlotEffect.SCROLL -> dynamicId?.takeIf { id -> scrollItems.any { it.id == id } }
                ?: scrollItems.firstOrNull()?.id
            else -> null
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
            FoldSlotEffect.FOLD_VIDEO -> {
                if (!slot.isInner) {
                    Toast.makeText(ctx, "折叠动态壁纸只支持内屏锁屏 / 桌面槽位", Toast.LENGTH_LONG).show()
                    return
                }
                if (did == null) {
                    Toast.makeText(
                        ctx,
                        "请先在 功能 → 折叠动态壁纸 导入一段视频",
                        Toast.LENGTH_LONG,
                    ).show()
                    return
                }
                if (dynamicItems.none { it.id == did }) {
                    Toast.makeText(ctx, "折叠动态素材不存在，请重新导入", Toast.LENGTH_LONG).show()
                    return
                }
            }
            FoldSlotEffect.ORIENTATION -> {
                if (!slot.isInner) {
                    Toast.makeText(ctx, "方向壁纸只支持内屏锁屏 / 桌面槽位", Toast.LENGTH_LONG).show()
                    return
                }
                if (did == null) {
                    Toast.makeText(
                        ctx,
                        "请先在 功能 → 方向壁纸 创建一套四方向壁纸",
                        Toast.LENGTH_LONG,
                    ).show()
                    return
                }
                if (orientItems.none { it.id == did }) {
                    Toast.makeText(ctx, "方向壁纸套图不存在，请重新创建", Toast.LENGTH_LONG).show()
                    return
                }
            }
            FoldSlotEffect.SCROLL -> {
                if (!slot.isHome) {
                    Toast.makeText(ctx, "滚动壁纸只支持内屏 / 外屏桌面槽位", Toast.LENGTH_LONG).show()
                    return
                }
                if (did == null) {
                    Toast.makeText(
                        ctx,
                        "请先在 功能 → 滚动壁纸 导入一张宽图或全景图",
                        Toast.LENGTH_LONG,
                    ).show()
                    return
                }
                if (scrollItems.none { it.id == did }) {
                    Toast.makeText(ctx, "滚动壁纸素材不存在，请重新创建", Toast.LENGTH_LONG).show()
                    return
                }
            }
            FoldSlotEffect.NONE -> Unit
        }
        scope.launch {
            val updated = withContext(Dispatchers.IO) {
                FoldControl.setEffect(ctx, slot, effect, gid, skey, aid, did)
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
                    text = "本页只负责把功能页配置好的素材分配到内屏 / 外屏的锁屏 / 桌面槽位，再点应用。" +
                        "静态图请到 功能 → 静态壁纸 配置；视差 / 空间 / 光栅 / Alive 的素材请到各自功能页配置。",
                    style = MiuixTheme.textStyles.body1,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "应用后，系统壁纸的「显示层」由 HEF 接管：有静态图的槽位使用静态图，" +
                        "纯效果槽位会自动生成一张效果封面作为锁屏/桌面切换时的兜底。\n" +
                        "HEF 不会改写系统壁纸文件；恢复原生后立即回到你原来的壁纸。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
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
            val siblingState = slots[slot.sibling] ?: FoldSlotState()
            val aliveLockedBySibling = slot.isHome &&
                siblingState.effect == FoldSlotEffect.ALIVE
            FoldSlotCard(
                slot = slot,
                state = current,
                enabled = !busy,
                aliveLockedBySibling = aliveLockedBySibling,
                siblingTitle = slot.sibling.title,
                rasterGroups = rasterGroups,
                spatialCandidates = spatialCandidates,
                aliveCards = aliveCards,
                dynamicItems = dynamicItems,
                orientItems = orientItems,
                scrollItems = scrollItems,
                onSelectEffect = { effect ->
                    setSlotEffect(
                        slot,
                        effect,
                        if (effect == FoldSlotEffect.RASTER) current.rasterGroupId else null,
                        if (effect == FoldSlotEffect.SPATIAL) current.spatialKey else null,
                        if (effect == FoldSlotEffect.ALIVE) current.aliveId else null,
                        if (effect == current.effect &&
                            (effect == FoldSlotEffect.FOLD_VIDEO ||
                                effect == FoldSlotEffect.ORIENTATION ||
                                effect == FoldSlotEffect.SCROLL)
                        ) {
                            current.dynamicId
                        } else {
                            null
                        },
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
                onSelectDynamicId = { id ->
                    setSlotEffect(slot, FoldSlotEffect.FOLD_VIDEO, null, null, null, id)
                },
                onSelectOrientId = { id ->
                    setSlotEffect(slot, FoldSlotEffect.ORIENTATION, null, null, null, id)
                },
                onSelectScrollId = { id ->
                    setSlotEffect(slot, FoldSlotEffect.SCROLL, null, null, null, id)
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
                                "折叠/解锁时自动切换。纯效果槽位会生成封面兜底，不改写系统壁纸文件。"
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
    aliveLockedBySibling: Boolean,
    siblingTitle: String,
    rasterGroups: List<RasterGroup>,
    spatialCandidates: List<SpatialDepth.SpatialCandidate>,
    aliveCards: List<AliveItem>,
    dynamicItems: List<DynamicItem>,
    orientItems: List<DynamicItem>,
    scrollItems: List<DynamicItem>,
    onSelectEffect: (FoldSlotEffect) -> Unit,
    onSelectSpatialKey: (String) -> Unit,
    onSelectAliveId: (String) -> Unit,
    onSelectRasterGroup: (String) -> Unit,
    onSelectDynamicId: (String) -> Unit,
    onSelectOrientId: (String) -> Unit,
    onSelectScrollId: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val haptic = rememberClickHaptic()
    // 折叠动态与方向壁纸仅支持内屏；滚动壁纸仅支持桌面（内屏 + 外屏）。
    val effectOptions = buildList {
        add(FoldSlotEffect.NONE)
        add(FoldSlotEffect.PARALLAX)
        add(FoldSlotEffect.SPATIAL)
        add(FoldSlotEffect.RASTER)
        add(FoldSlotEffect.ALIVE)
        if (slot.isInner) {
            add(FoldSlotEffect.FOLD_VIDEO)
            add(FoldSlotEffect.ORIENTATION)
        }
        if (slot.isHome) {
            add(FoldSlotEffect.SCROLL)
        }
    }
    val effectLabels = effectOptions.map {
        when (it) {
            FoldSlotEffect.NONE -> "静态图片"
            FoldSlotEffect.PARALLAX -> "视差壁纸"
            FoldSlotEffect.SPATIAL -> "空间壁纸"
            FoldSlotEffect.RASTER -> "光栅壁纸"
            FoldSlotEffect.ALIVE -> "Alive壁纸"
            FoldSlotEffect.FOLD_VIDEO -> "折叠动态壁纸"
            FoldSlotEffect.ORIENTATION -> "方向壁纸"
            FoldSlotEffect.SCROLL -> "滚动壁纸"
        }
    }
    val effectIndex = effectOptions.indexOf(state.effect).coerceAtLeast(0)
    val groupIndex = rasterGroups.indexOfFirst { it.id == state.rasterGroupId }
    val spatialIndex = spatialCandidates.indexOfFirst { it.key == state.spatialKey }
    val aliveIndex = aliveCards.indexOfFirst { it.id == state.aliveId }
    val dynamicIndex = dynamicItems.indexOfFirst { it.id == state.dynamicId }
    val orientIndex = orientItems.indexOfFirst { it.id == state.dynamicId }
    val scrollIndex = scrollItems.indexOfFirst { it.id == state.dynamicId }
    val isStatic = state.effect == FoldSlotEffect.NONE
    val rasterGroup = rasterGroups.getOrNull(groupIndex)
    val spatialCandidate = spatialCandidates.getOrNull(spatialIndex)
    val aliveItem = aliveCards.getOrNull(aliveIndex)
    val dynamicItem = dynamicItems.getOrNull(dynamicIndex)
    val orientItem = orientItems.getOrNull(orientIndex)
    val scrollItem = scrollItems.getOrNull(scrollIndex)
    val parallaxBg = MaskStore.parallaxFile(ctx).takeIf { it.isFile }
    val previewPath = when (state.effect) {
        FoldSlotEffect.NONE -> state.renderedPath
        FoldSlotEffect.PARALLAX -> state.renderedPath ?: parallaxBg?.absolutePath
        FoldSlotEffect.SPATIAL -> spatialCandidate?.cover?.absolutePath
        FoldSlotEffect.RASTER -> rasterGroup?.coverFile?.absolutePath
        FoldSlotEffect.ALIVE -> if (slot.isHome) {
            aliveItem?.desktopSource?.absolutePath ?: aliveItem?.coverFile?.absolutePath
        } else {
            aliveItem?.coverFile?.absolutePath
        }
        FoldSlotEffect.FOLD_VIDEO -> dynamicItem?.preview?.absolutePath
        FoldSlotEffect.ORIENTATION -> orientItem?.preview?.absolutePath ?: orientItem?.firstOrientFile()?.absolutePath
        FoldSlotEffect.SCROLL -> scrollItem?.preview?.absolutePath ?: scrollItem?.frameFile(0)?.absolutePath
    }
    val fallbackText = if (isStatic && !state.hasImage) "未配置" else "未选择"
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
        FoldSlotEffect.FOLD_VIDEO -> "折叠动态 · " +
            (dynamicItem?.let { "${it.frameCount} 帧 · ${it.angleStart}°～${it.angleEnd}°" }
                ?: "未选择视频")
        FoldSlotEffect.ORIENTATION -> "方向 · " +
            (orientItem?.let { DynamicStore.orientSummary(it) } ?: "未选择套图")
        FoldSlotEffect.SCROLL -> "滚动 · " +
            (scrollItem?.let { DynamicStore.scrollSummary(it) } ?: "未选择宽图")
    }
    val configPage = when (state.effect) {
        FoldSlotEffect.NONE -> DetailPage.StaticWallpaper
        FoldSlotEffect.PARALLAX -> DetailPage.ParallaxBg
        FoldSlotEffect.SPATIAL -> DetailPage.SpatialWallpaper
        FoldSlotEffect.RASTER -> DetailPage.RasterWallpaper
        FoldSlotEffect.ALIVE -> DetailPage.AliveWallpaper
        FoldSlotEffect.FOLD_VIDEO -> DetailPage.FoldDynamic
        FoldSlotEffect.ORIENTATION -> DetailPage.OrientationWallpaper
        FoldSlotEffect.SCROLL -> DetailPage.ScrollWallpaper
    }
    val configLabel = when (state.effect) {
        FoldSlotEffect.NONE -> "静态壁纸"
        FoldSlotEffect.PARALLAX -> "视差壁纸"
        FoldSlotEffect.SPATIAL -> "空间壁纸"
        FoldSlotEffect.RASTER -> "光栅壁纸"
        FoldSlotEffect.ALIVE -> "Alive壁纸"
        FoldSlotEffect.FOLD_VIDEO -> "折叠动态壁纸"
        FoldSlotEffect.ORIENTATION -> "方向壁纸"
        FoldSlotEffect.SCROLL -> "滚动壁纸"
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
                    .clickable(enabled = enabled) {
                        haptic()
                        MaskDetailActivity.start(ctx, configPage)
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
            // 槽位化 v1.4（2026-12-12）：效果素材来自对应功能页，这里只做分配。
            DropdownRow(
                title = "效果",
                options = effectLabels,
                selectedIndex = effectIndex,
                onSelect = { index -> onSelectEffect(effectOptions[index]) },
                summary = if (aliveLockedBySibling) {
                    "跟随 $siblingTitle 的 Alive 卡；要改效果请先到锁屏槽关闭 Alive"
                } else {
                    when (state.effect) {
                        FoldSlotEffect.NONE -> "使用功能页静态壁纸"
                        FoldSlotEffect.PARALLAX -> "使用功能页视差背景；本槽静态图优先"
                        FoldSlotEffect.SPATIAL -> "使用功能页空间缓存"
                        FoldSlotEffect.RASTER -> "使用功能页光栅组"
                        FoldSlotEffect.ALIVE -> "使用功能页 Alive 卡；锁屏槽用锁屏图/AOD，桌面槽用桌面图"
                        FoldSlotEffect.FOLD_VIDEO -> "随内屏开合角度播放；素材在 功能 → 折叠动态壁纸 导入"
                        FoldSlotEffect.ORIENTATION -> "随内屏手持姿态/旋转平滑切换四方向壁纸；套图在 功能 → 方向壁纸 创建"
                        FoldSlotEffect.SCROLL -> "桌面左右切屏时宽图跟随平移；宽图在 功能 → 滚动壁纸 导入"
                    }
                },
                enabled = enabled && !aliveLockedBySibling,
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
                            "卡 ${index + 1} · ${aliveStyleLabel(item)} · 锁屏/桌面"
                        },
                        selectedIndex = aliveIndex,
                        onSelect = { index -> onSelectAliveId(aliveCards[index].id) },
                        summary = when {
                            aliveLockedBySibling -> "跟随 $siblingTitle"
                            aliveIndex < 0 -> "未选择"
                            else -> null
                        },
                        enabled = enabled && !aliveLockedBySibling,
                    )
                    if (aliveLockedBySibling) {
                        EffectAssetDescription(
                            text = "已锁定：跟随 $siblingTitle 的 Alive 卡；要换卡请到锁屏槽修改。",
                        )
                    }
                    aliveItem?.let {
                        val imagePart = if (slot.isHome) {
                            if (it.desktop != null && !it.followLock) {
                                "桌面图"
                            } else {
                                "桌面图（与锁屏一致）"
                            }
                        } else {
                            "锁屏图 · " + if (it.aodFollowLock) "AOD 跟随锁屏" else "AOD 独立"
                        }
                        EffectAssetDescription(
                            text = "卡 ${aliveIndex + 1} · ${aliveStyleLabel(it)} · $imagePart",
                        )
                    }
                }
            }
            if (state.effect == FoldSlotEffect.FOLD_VIDEO) {
                if (dynamicItems.isEmpty()) {
                    BasicComponent(
                        title = "折叠动态素材",
                        summary = "请先在 功能 → 折叠动态壁纸 导入一段视频",
                        enabled = false,
                    )
                } else {
                    DropdownRow(
                        title = "动态素材",
                        options = dynamicItems.mapIndexed { index, item ->
                            "视频 ${index + 1} · ${item.frameCount} 帧 · " +
                                "${item.angleStart}°～${item.angleEnd}°"
                        },
                        selectedIndex = dynamicIndex,
                        onSelect = { index -> onSelectDynamicId(dynamicItems[index].id) },
                        summary = if (dynamicIndex < 0) "未选择" else null,
                        enabled = enabled,
                    )
                    dynamicItem?.let {
                        EffectAssetDescription(
                            text = "视频 ${dynamicIndex + 1} · ${it.frameCount} 帧 · " +
                                "内屏开合时按角度插帧；锁屏槽与桌面槽选同一段视频可解锁复用",
                        )
                    }
                }
            }
            if (state.effect == FoldSlotEffect.ORIENTATION) {
                if (orientItems.isEmpty()) {
                    BasicComponent(
                        title = "方向壁纸套图",
                        summary = "请先在 功能 → 方向壁纸 创建一套四方向壁纸",
                        enabled = false,
                    )
                } else {
                    DropdownRow(
                        title = "方向套图",
                        options = orientItems.mapIndexed { index, item ->
                            "套图 ${index + 1} · ${DynamicStore.orientSummary(item)}"
                        },
                        selectedIndex = orientIndex,
                        onSelect = { index -> onSelectOrientId(orientItems[index].id) },
                        summary = if (orientIndex < 0) "未选择" else null,
                        enabled = enabled,
                    )
                    orientItem?.let {
                        EffectAssetDescription(
                            text = "套图 ${orientIndex + 1} · ${DynamicStore.orientSummary(it)} · " +
                                "内屏锁屏与桌面选同一套可解锁无缝复用",
                        )
                    }
                }
            }
            if (state.effect == FoldSlotEffect.SCROLL) {
                if (scrollItems.isEmpty()) {
                    BasicComponent(
                        title = "滚动壁纸素材",
                        summary = "请先在 功能 → 滚动壁纸 导入一张宽图或全景图",
                        enabled = false,
                    )
                } else {
                    DropdownRow(
                        title = "滚动素材",
                        options = scrollItems.mapIndexed { index, item ->
                            "滚动图 ${index + 1} · ${DynamicStore.scrollSummary(item)}"
                        },
                        selectedIndex = scrollIndex,
                        onSelect = { index -> onSelectScrollId(scrollItems[index].id) },
                        summary = if (scrollIndex < 0) "未选择" else null,
                        enabled = enabled,
                    )
                    scrollItem?.let {
                        EffectAssetDescription(
                            text = "滚动图 ${scrollIndex + 1} · ${DynamicStore.scrollSummary(it)} · " +
                                "桌面左右翻页时实时平移（桌面需至少 2 页）",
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
                        summary = "请先在 功能 → 视差壁纸 选择背景，或到 功能 → 静态壁纸 为本槽位选图",
                        enabled = false,
                    )
                } else {
                    EffectAssetDescription(
                        text = "背景来源：" + if (state.hasImage) "本槽位静态图" else "功能页视差背景",
                    )
                }
            }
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

@Composable
private fun aliveStyleLabel(item: AliveItem): String =
    androidx.compose.ui.res.stringResource(
        ALIVE_STYLE_LABELS.getOrElse(item.style) { ALIVE_STYLE_LABELS.first() },
    )

@Composable
internal fun SlotThumbnail(path: String?, fallback: String = "未选择") {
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
