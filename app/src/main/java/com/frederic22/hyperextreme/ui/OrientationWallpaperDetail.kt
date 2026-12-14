package com.frederic22.hyperextreme.ui

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 「方向壁纸」二级页（1.1.4，新增，2026-12-14，0xav10086）。
// 为折叠屏内屏配置最多 4 个方向（竖屏 0° / 横屏左 90° / 竖屏倒置 180° / 横屏右 270°）的壁纸套图，
// 支持保存后预览全部 4 个方向并原地编辑修改、调节过渡时长与触发方式；槽位分配在 功能 → 折叠屏四壁纸 中完成。

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

private val OrientFadeOptions = listOf(
    DynamicStore.FADE_FAST,
    DynamicStore.FADE_NORMAL,
    DynamicStore.FADE_SOFT,
)
private val OrientFadeLabels = listOf("快速 · 180ms", "标准 · 300ms", "柔和 · 450ms")

@Composable
internal fun OrientationWallpaperDetail() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberPageScroll()

    var items by remember { mutableStateOf<List<DynamicItem>>(emptyList()) }
    var reload by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }

    // editingItem != null 表示正在修改已有预设；null 表示新建套图
    var editingItem by remember { mutableStateOf<DynamicItem?>(null) }
    var editingTitle by remember { mutableStateOf("") }
    val keptFiles = remember { mutableStateListOf<File?>(null, null, null, null) }
    val pickedUris = remember { mutableStateListOf<Uri?>(null, null, null, null) }
    var pendingDir by remember { mutableIntStateOf(-1) }
    var fadeMs by remember { mutableIntStateOf(DynamicStore.FADE_NORMAL) }
    var followSensor by remember { mutableStateOf(true) }

    LaunchedEffect(reload) {
        items = withContext(Dispatchers.IO) { DynamicStore.list(ctx, DynamicKind.ORIENTATION) }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) reload++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val picker = rememberLauncherForActivityResult(ImagePick.One()) { result ->
        val uri = ImagePick.consume(ctx, result).firstOrNull() ?: return@rememberLauncherForActivityResult
        val dir = pendingDir
        if (dir in 0..3) {
            pickedUris[dir] = uri
            keptFiles[dir] = null
        }
        pendingDir = -1
    }

    fun pickFor(dir: Int) {
        pendingDir = dir
        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    fun clearEditor() {
        editingItem = null
        editingTitle = ""
        for (i in 0..3) {
            pickedUris[i] = null
            keptFiles[i] = null
        }
        fadeMs = DynamicStore.FADE_NORMAL
        followSensor = true
    }

    fun beginEdit(index: Int, item: DynamicItem) {
        editingItem = item
        editingTitle = "方向套图 ${index + 1}"
        for (i in 0..3) {
            pickedUris[i] = null
            keptFiles[i] = if (item.hasOrientDir(i)) item.frameFile(i)?.takeIf { it.isFile } else null
        }
        fadeMs = item.fadeMs
        followSensor = item.followSensor
        scope.launch { scrollState.animateScrollTo(0) }
    }

    val hasAnyImage = (0..3).any { pickedUris[it] != null || keptFiles[it]?.isFile == true }

    fun saveSet() {
        if (saving) return
        val newSnap = Array(4) { pickedUris[it] }
        val keptSnap = Array(4) { keptFiles[it] }
        if ((0..3).none { newSnap[it] != null || keptSnap[it]?.isFile == true }) {
            AppToast.show(ctx, "请至少为一个方向选择壁纸")
            return
        }
        val fMs = fadeMs
        val sensor = followSensor
        val targetEdit = editingItem
        scope.launch {
            saving = true
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    if (targetEdit != null) {
                        DynamicStore.updateOrientation(ctx, targetEdit, keptSnap, newSnap, fMs, sensor)
                    } else {
                        DynamicStore.createOrientation(ctx, newSnap, fMs, sensor)
                    }
                }
            }
            saving = false
            res.onSuccess { item ->
                clearEditor()
                reload++
                val msg = if (targetEdit != null) {
                    "已更新方向壁纸（${DynamicStore.orientSummary(item)}）；如已应用请到「折叠屏四壁纸」重新点一次应用以刷新"
                } else {
                    "已保存方向壁纸（${DynamicStore.orientSummary(item)}），到「折叠屏四壁纸」分配到内屏槽位"
                }
                AppToast.show(ctx, msg, long = true)
            }.onFailure {
                AppToast.show(ctx, "保存失败：${it.message}", long = true)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(top = LocalTopBarHeight.current, bottom = 32.dp),
    ) {
        // ── 1. 新建 / 编辑四方向套图 ──
        SmallTitle(
            text = if (editingItem != null) "编辑：$editingTitle（仅内屏）" else "新建方向壁纸（仅内屏）",
            insideMargin = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
        )
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            insideMargin = PaddingValues(14.dp),
        ) {
            Column {
                Text(
                    text = if (editingItem != null) {
                        "点击任意方向替换图片或点「清除」移除；保存后保留原套图 ID。"
                    } else {
                        "点击任意方向槽位选图；允许只配置其中 2～3 个方向（如仅竖屏 + 横屏），未配置方向会自动就近回退。"
                    },
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OrientSlotTile(
                        label = DynamicStore.ORIENT_DIR_NAMES[0],
                        uri = pickedUris[0],
                        existingFile = keptFiles[0],
                        modifier = Modifier.weight(1f),
                        onPick = { pickFor(0) },
                        onClear = { pickedUris[0] = null; keptFiles[0] = null },
                    )
                    OrientSlotTile(
                        label = DynamicStore.ORIENT_DIR_NAMES[1],
                        uri = pickedUris[1],
                        existingFile = keptFiles[1],
                        modifier = Modifier.weight(1f),
                        onPick = { pickFor(1) },
                        onClear = { pickedUris[1] = null; keptFiles[1] = null },
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OrientSlotTile(
                        label = DynamicStore.ORIENT_DIR_NAMES[2],
                        uri = pickedUris[2],
                        existingFile = keptFiles[2],
                        modifier = Modifier.weight(1f),
                        onPick = { pickFor(2) },
                        onClear = { pickedUris[2] = null; keptFiles[2] = null },
                    )
                    OrientSlotTile(
                        label = DynamicStore.ORIENT_DIR_NAMES[3],
                        uri = pickedUris[3],
                        existingFile = keptFiles[3],
                        modifier = Modifier.weight(1f),
                        onPick = { pickFor(3) },
                        onClear = { pickedUris[3] = null; keptFiles[3] = null },
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // ── 2. 切换参数 ──
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            insideMargin = PaddingValues(0.dp),
        ) {
            Column {
                SwitchRow(
                    title = "随手持姿态切换",
                    summary = "开启后通过重力传感器检测 4 个方向（自动旋转开启时倒置 180° 也会带动屏幕内容一并翻转；关闭自动旋转时壁纸仍可随手持方向正向显示）；关闭后仅随系统旋转切换",
                    checked = followSensor,
                    onCheckedChange = { followSensor = it },
                )
                DropdownRow(
                    title = "切换过渡时长",
                    options = OrientFadeLabels,
                    selectedIndex = OrientFadeOptions.indexOf(fadeMs).coerceAtLeast(1),
                    onSelect = { idx ->
                        fadeMs = OrientFadeOptions.getOrElse(idx) { DynamicStore.FADE_NORMAL }
                    },
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        if (editingItem != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = { clearEditor() },
                    enabled = !saving,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("取消编辑")
                }
                Button(
                    onClick = { saveSet() },
                    enabled = !saving && hasAnyImage,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (saving) "正在保存…" else "保存修改")
                }
            }
        } else {
            Button(
                onClick = { saveSet() },
                enabled = !saving && hasAnyImage,
                colors = ButtonDefaults.buttonColorsPrimary(),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
            ) {
                Text(if (saving) "正在裁切保存…" else "保存为方向壁纸")
            }
        }

        Spacer(Modifier.height(16.dp))

        // ── 3. 已保存套图（展示全部 4 个方向缩略图，支持编辑与删除）──
        SmallTitle(
            text = "已保存方向壁纸（${items.size} 套）",
            insideMargin = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
        )
        if (items.isEmpty()) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                insideMargin = PaddingValues(16.dp),
            ) {
                Text(
                    text = "还没有方向壁纸。在上方至少选 1 张图保存后，前往「功能 → 折叠屏四壁纸」分配到内屏锁屏或内屏桌面即可生效。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        } else {
            items.forEachIndexed { index, item ->
                OrientSavedCard(
                    index = index,
                    item = item,
                    isEditing = editingItem?.id == item.id,
                    onEdit = { beginEdit(index, item) },
                    onDelete = {
                        if (editingItem?.id == item.id) clearEditor()
                        scope.launch {
                            withContext(Dispatchers.IO) { DynamicStore.delete(item) }
                            reload++
                            AppToast.show(ctx, "已删除方向套图 ${index + 1}")
                        }
                    },
                )
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}

@Composable
private fun OrientSlotTile(
    label: String,
    uri: Uri?,
    existingFile: File?,
    modifier: Modifier = Modifier,
    onPick: () -> Unit,
    onClear: () -> Unit,
) {
    val ctx = LocalContext.current
    val fileStamp = existingFile?.let { "${it.absolutePath}:${it.lastModified()}" }
    val thumb by produceState<Bitmap?>(initialValue = null, key1 = uri, key2 = fileStamp) {
        value = when {
            uri != null -> withContext(Dispatchers.IO) {
                runCatching {
                    val src = ImageDecoder.createSource(ctx.contentResolver, uri)
                    ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        val longest = max(info.size.width, info.size.height).coerceAtLeast(1)
                        val scale = 360f / longest
                        if (scale < 1f) {
                            decoder.setTargetSize(
                                (info.size.width * scale).roundToInt().coerceAtLeast(1),
                                (info.size.height * scale).roundToInt().coerceAtLeast(1),
                            )
                        }
                    }
                }.getOrNull()
            }
            existingFile != null && existingFile.isFile -> withContext(Dispatchers.IO) {
                FoldControl.decodePreview(existingFile.absolutePath, 360)
            }
            else -> null
        }
    }
    val hasContent = uri != null || (existingFile != null && existingFile.isFile)
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(12.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer)
                .clickable { onPick() },
            contentAlignment = Alignment.Center,
        ) {
            val bmp = thumb
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = label,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    text = "点击选图\n$label",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    textAlign = TextAlign.Center,
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            if (hasContent) {
                Text(
                    text = "清除",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.clickable { onClear() },
                )
            }
        }
    }
}

@Composable
private fun OrientSavedCard(
    index: Int,
    item: DynamicItem,
    isEditing: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        insideMargin = PaddingValues(14.dp),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isEditing) "方向套图 ${index + 1}（编辑中）" else "方向套图 ${index + 1}",
                        style = MiuixTheme.textStyles.headline1,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = DynamicStore.orientSummary(item),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Button(onClick = onEdit) {
                    Text("编辑")
                }
                Spacer(Modifier.width(8.dp))
                Button(onClick = onDelete) {
                    Text("删除")
                }
            }
            Spacer(Modifier.height(10.dp))
            // 展示全部 4 个方向的预览图，一眼看到竖/左横/倒竖/右横分别配了什么
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (d in 0..3) {
                    val f = if (item.hasOrientDir(d)) item.frameFile(d)?.takeIf { it.isFile } else null
                    OrientMiniPreview(
                        shortLabel = DynamicStore.ORIENT_DIR_SHORT[d],
                        file = f,
                        versionKey = item.imageVer,
                        modifier = Modifier.weight(1f),
                        onClick = onEdit,
                    )
                }
            }
        }
    }
}

@Composable
private fun OrientMiniPreview(
    shortLabel: String,
    file: File?,
    versionKey: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val bmp by produceState<Bitmap?>(initialValue = null, key1 = file?.absolutePath, key2 = versionKey) {
        value = if (file != null && file.isFile) {
            withContext(Dispatchers.IO) { FoldControl.decodePreview(file.absolutePath, 200) }
        } else {
            null
        }
    }
    Column(
        modifier = modifier.clickable { onClick() },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(RoundedCornerShape(8.dp))
                .background(MiuixTheme.colorScheme.surfaceContainer),
            contentAlignment = Alignment.Center,
        ) {
            val b = bmp
            if (b != null) {
                Image(
                    bitmap = b.asImageBitmap(),
                    contentDescription = shortLabel,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    text = "回退",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = shortLabel,
            style = MiuixTheme.textStyles.footnote1,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}
