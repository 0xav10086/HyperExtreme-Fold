package com.frederic22.hyperextreme.ui

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 「滚动壁纸」二级页（1.1.5，新增，2026-12-15，0xav10086）。
// 为折叠屏内屏与外屏桌面配置横向宽图/长壁纸：桌面左右切屏时壁纸随页面平移。
// 支持实时拖动预览、滚动幅度/跟随手感/缩放余量/反向滚动配置，以及已保存素材的原地编辑与删除；
// 槽位分配在 功能 → 折叠屏四壁纸 中完成（支持内屏桌面与外屏桌面）。

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

private val ScrollRangeOptions = listOf(1.0f, 0.75f, 0.50f)
private val ScrollRangeLabels = listOf("100% · 完整全宽", "75% · 适中", "50% · 轻缓")

private val ScrollSmoothOptions = listOf(
    DynamicStore.SCROLL_SMOOTH_INSTANT,
    DynamicStore.SCROLL_SMOOTH_NORMAL,
    DynamicStore.SCROLL_SMOOTH_SOFT,
)
private val ScrollSmoothLabels = listOf("紧跟手指（零延迟）", "顺滑阻尼（推荐）", "柔和缓冲")

private val ScrollZoomOptions = listOf(1.0f, 1.15f, 1.30f)
private val ScrollZoomLabels = listOf("1.0× · 自动适配", "1.15× · 轻度放大", "1.30× · 加强余量")

@Composable
internal fun ScrollWallpaperDetail() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberPageScroll()

    var items by remember { mutableStateOf<List<DynamicItem>>(emptyList()) }
    var reload by remember { mutableIntStateOf(0) }
    var saving by remember { mutableStateOf(false) }

    var editingItem by remember { mutableStateOf<DynamicItem?>(null) }
    var editingTitle by remember { mutableStateOf("") }
    var keptFile by remember { mutableStateOf<File?>(null) }
    var pickedUri by remember { mutableStateOf<Uri?>(null) }
    var scrollRange by remember { mutableFloatStateOf(1.0f) }
    var scrollSmooth by remember { mutableIntStateOf(DynamicStore.SCROLL_SMOOTH_NORMAL) }
    var scrollZoom by remember { mutableFloatStateOf(1.0f) }
    var scrollReverse by remember { mutableStateOf(false) }
    var previewOffset by remember { mutableFloatStateOf(0.5f) }

    LaunchedEffect(reload) {
        items = withContext(Dispatchers.IO) { DynamicStore.list(ctx, DynamicKind.SCROLL) }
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
        pickedUri = uri
        keptFile = null
    }

    fun pickImage() {
        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    fun clearEditor() {
        editingItem = null
        editingTitle = ""
        pickedUri = null
        keptFile = null
        scrollRange = 1.0f
        scrollSmooth = DynamicStore.SCROLL_SMOOTH_NORMAL
        scrollZoom = 1.0f
        scrollReverse = false
        previewOffset = 0.5f
    }

    fun beginEdit(index: Int, item: DynamicItem) {
        editingItem = item
        editingTitle = "滚动图 ${index + 1}"
        pickedUri = null
        keptFile = item.frameFile(0)?.takeIf { it.isFile } ?: item.preview
        scrollRange = item.scrollRange
        scrollSmooth = item.scrollSmooth
        scrollZoom = item.scrollZoom
        scrollReverse = item.scrollReverse
        previewOffset = 0.5f
        scope.launch { scrollState.animateScrollTo(0) }
    }

    val hasImage = pickedUri != null || keptFile?.isFile == true

    fun saveItem() {
        if (saving) return
        val uriSnap = pickedUri
        val targetEdit = editingItem
        if (uriSnap == null && targetEdit == null) {
            AppToast.show(ctx, "请先选择一张宽图或全景图片")
            return
        }
        val rangeSnap = scrollRange
        val smoothSnap = scrollSmooth
        val zoomSnap = scrollZoom
        val revSnap = scrollReverse
        scope.launch {
            saving = true
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    if (targetEdit != null) {
                        DynamicStore.updateScroll(
                            ctx, targetEdit, uriSnap, rangeSnap, revSnap, smoothSnap, zoomSnap,
                        )
                    } else {
                        DynamicStore.createScroll(
                            ctx, uriSnap!!, rangeSnap, revSnap, smoothSnap, zoomSnap,
                        )
                    }
                }
            }
            saving = false
            res.onSuccess { item ->
                clearEditor()
                reload++
                val msg = if (targetEdit != null) {
                    "已更新滚动壁纸（${DynamicStore.scrollSummary(item)}）；如已应用请到「折叠屏四壁纸」重新点一次应用以刷新"
                } else {
                    "已保存滚动壁纸（${DynamicStore.scrollSummary(item)}），到「折叠屏四壁纸」分配到内屏/外屏桌面槽位"
                }
                AppToast.show(ctx, msg, long = true)
            }.onFailure {
                AppToast.show(ctx, "保存失败：${it.message}", long = true)
            }
        }
    }

    val fileStamp = keptFile?.let { "${it.absolutePath}:${it.lastModified()}" }
    val previewBmp by produceState<Bitmap?>(initialValue = null, key1 = pickedUri, key2 = fileStamp) {
        value = when {
            pickedUri != null -> withContext(Dispatchers.IO) {
                runCatching {
                    val src = ImageDecoder.createSource(ctx.contentResolver, pickedUri!!)
                    ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        val longest = max(info.size.width, info.size.height).coerceAtLeast(1)
                        val scale = 960f / longest
                        if (scale < 1f) {
                            decoder.setTargetSize(
                                (info.size.width * scale).roundToInt().coerceAtLeast(1),
                                (info.size.height * scale).roundToInt().coerceAtLeast(1),
                            )
                        }
                    }
                }.getOrNull()
            }
            keptFile != null && keptFile!!.isFile -> withContext(Dispatchers.IO) {
                FoldControl.decodePreview(keptFile!!.absolutePath, 960)
            }
            else -> null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(top = LocalTopBarHeight.current, bottom = 32.dp),
    ) {
        // ── 1. 新建 / 编辑滚动壁纸 ──
        SmallTitle(
            text = if (editingItem != null) "编辑：$editingTitle（内屏 + 外屏桌面）" else "新建滚动壁纸（内屏 + 外屏桌面）",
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
                    text = "建议选择横版宽图或全景图（如 21:9 / 32:9 / 电脑壁纸）；普通图片也会自动补足可滚动余量。拖动下方滑条可预览桌面切屏时的视野框。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.height(12.dp))
                val bmp = previewBmp
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MiuixTheme.colorScheme.surfaceContainer)
                        .clickable { pickImage() },
                    contentAlignment = Alignment.Center,
                ) {
                    if (bmp != null) {
                        val imgRatio = bmp.width.toFloat() / bmp.height.coerceAtLeast(1)
                        val viewRatio = 1916f / 2160f // 内屏示意视野比例
                        val visU = (viewRatio / (imgRatio * scrollZoom)).coerceIn(0.18f, 0.82f)
                        val travelU = (1f - visU) * scrollRange
                        val startU = (1f - visU - travelU) * 0.5f
                        val effT = if (scrollReverse) 1f - previewOffset else previewOffset
                        val winLeft = startU + effT * travelU

                        Image(
                            bitmap = bmp.asImageBitmap(),
                            contentDescription = "滚动壁纸预览",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        // 视野窗口高亮框（未进入当前视野的左右两侧轻微压暗）
                        Canvas(modifier = Modifier.fillMaxSize()) {
                            val leftPx = size.width * winLeft
                            val winW = size.width * visU
                            val dim = Color.Black.copy(alpha = 0.42f)
                            if (leftPx > 0f) {
                                drawRect(dim, Offset.Zero, Size(leftPx, size.height))
                            }
                            val rightX = leftPx + winW
                            if (rightX < size.width) {
                                drawRect(dim, Offset(rightX, 0f), Size(size.width - rightX, size.height))
                            }
                            drawRect(
                                color = Color.White.copy(alpha = 0.92f),
                                topLeft = Offset(leftPx, 2f),
                                size = Size(winW, size.height - 4f),
                                style = Stroke(width = 4f),
                            )
                        }
                    } else {
                        Text(
                            text = "点击选择宽图 / 全景图",
                            style = MiuixTheme.textStyles.body1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                if (bmp != null) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "预览桌面滑动（${(previewOffset * 100).roundToInt()}%）",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Text(
                            text = "点击图片更换",
                            style = MiuixTheme.textStyles.body2,
                            color = MiuixTheme.colorScheme.primary,
                            modifier = Modifier.clickable { pickImage() },
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Slider(
                        value = previewOffset,
                        onValueChange = { previewOffset = it },
                        valueRange = 0f..1f,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        // ── 2. 滚动参数 ──
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            insideMargin = PaddingValues(0.dp),
        ) {
            Column {
                DropdownRow(
                    title = "滚动幅度",
                    options = ScrollRangeLabels,
                    selectedIndex = ScrollRangeOptions.indexOfFirst {
                        kotlin.math.abs(it - scrollRange) < 0.05f
                    }.coerceAtLeast(0),
                    onSelect = { idx -> scrollRange = ScrollRangeOptions.getOrElse(idx) { 1.0f } },
                )
                DropdownRow(
                    title = "跟随手感",
                    options = ScrollSmoothLabels,
                    selectedIndex = ScrollSmoothOptions.indexOf(scrollSmooth).coerceAtLeast(1),
                    onSelect = { idx ->
                        scrollSmooth = ScrollSmoothOptions.getOrElse(idx) {
                            DynamicStore.SCROLL_SMOOTH_NORMAL
                        }
                    },
                )
                DropdownRow(
                    title = "画面缩放",
                    options = ScrollZoomLabels,
                    selectedIndex = ScrollZoomOptions.indexOfFirst {
                        kotlin.math.abs(it - scrollZoom) < 0.05f
                    }.coerceAtLeast(0),
                    onSelect = { idx -> scrollZoom = ScrollZoomOptions.getOrElse(idx) { 1.0f } },
                )
                SwitchRow(
                    title = "反向滚动",
                    summary = "开启后桌面翻页时壁纸朝反方向平移",
                    checked = scrollReverse,
                    onCheckedChange = { scrollReverse = it },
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
                    onClick = { saveItem() },
                    enabled = !saving && hasImage,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (saving) "正在保存…" else "保存修改")
                }
            }
        } else {
            Button(
                onClick = { saveItem() },
                enabled = !saving && hasImage,
                colors = ButtonDefaults.buttonColorsPrimary(),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
            ) {
                Text(if (saving) "正在保存…" else "保存为滚动壁纸")
            }
        }

        Spacer(Modifier.height(16.dp))

        // ── 3. 已保存滚动壁纸 ──
        SmallTitle(
            text = "已保存滚动壁纸（${items.size} 张）",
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
                    text = "还没有滚动壁纸。在上方选图保存后，前往「功能 → 折叠屏四壁纸」分配到内屏桌面或外屏桌面即可生效（桌面至少需要 2 页才会产生滑动偏移）。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        } else {
            items.forEachIndexed { index, item ->
                ScrollSavedCard(
                    index = index,
                    item = item,
                    isEditing = editingItem?.id == item.id,
                    onEdit = { beginEdit(index, item) },
                    onDelete = {
                        if (editingItem?.id == item.id) clearEditor()
                        scope.launch {
                            withContext(Dispatchers.IO) { DynamicStore.delete(item) }
                            reload++
                            AppToast.show(ctx, "已删除滚动图 ${index + 1}")
                        }
                    },
                )
                Spacer(Modifier.height(10.dp))
            }
        }
    }
}

@Composable
private fun ScrollSavedCard(
    index: Int,
    item: DynamicItem,
    isEditing: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val thumbFile = item.preview?.takeIf { it.isFile } ?: item.frameFile(0)
    val stamp = thumbFile?.let { "${it.absolutePath}:${it.lastModified()}" }
    val thumb by produceState<Bitmap?>(initialValue = null, key1 = item.id, key2 = stamp) {
        value = thumbFile?.takeIf { it.isFile }?.let { f ->
            withContext(Dispatchers.IO) { FoldControl.decodePreview(f.absolutePath, 720) }
        }
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .clickable { onEdit() },
        insideMargin = PaddingValues(12.dp),
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(2.2f)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MiuixTheme.colorScheme.surfaceContainer),
                contentAlignment = Alignment.Center,
            ) {
                val b = thumb
                if (b != null) {
                    Image(
                        bitmap = b.asImageBitmap(),
                        contentDescription = "滚动图 ${index + 1}",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isEditing) "滚动图 ${index + 1}（编辑中）" else "滚动图 ${index + 1}",
                        style = MiuixTheme.textStyles.headline1,
                        color = if (isEditing) {
                            MiuixTheme.colorScheme.primary
                        } else {
                            MiuixTheme.colorScheme.onSurface
                        },
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = DynamicStore.scrollSummary(item),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
                Button(
                    onClick = onEdit,
                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text("编辑")
                }
                Spacer(Modifier.padding(horizontal = 3.dp))
                Button(
                    onClick = onDelete,
                    insideMargin = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text("删除")
                }
            }
        }
    }
}
