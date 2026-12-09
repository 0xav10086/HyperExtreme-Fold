package com.frederic22.hyperextreme.ui

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 折叠屏四壁纸的裁剪页（新增，2026-12-08，0xav10086）。
// 交互与算法移植自 0xav10086 本人的 HyperWallpaper4 项目（AGPL-3.0）：
// 双指缩放 / 单指拖动 / 90° 旋转 / 填满·适应 / 黑底·白底，预览与落盘同一套几何。

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.frederic22.hyperextreme.applyAppSystemBars
import com.frederic22.hyperextreme.data.FoldControl
import com.frederic22.hyperextreme.data.FoldCrop
import com.frederic22.hyperextreme.data.FoldFitMode
import com.frederic22.hyperextreme.data.FoldSlot
import com.frederic22.hyperextreme.data.MaskPrefs
import com.frederic22.hyperextreme.requestHighRefreshRate
import com.frederic22.hyperextreme.resolveAppDark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 裁剪页的深色底（与上游预览/裁剪页同一观感）。 */
private val CROP_BG = Color(0xFF1A1A1A)
private val CROP_HINT = Color(0xFF9A9A9A)
private val CROP_ACCENT = Color(0xFFFFB74D)

/**
 * 折叠屏四壁纸裁剪页（独立 Activity，与上游「调整显示区域」同一种转场）。
 *
 * 输入：槽位 key（[FoldSlot.key]）；图片来自 `files/fold_wallpaper/sources/`。
 * 确认后按目标尺寸渲染到 `files/fold_wallpaper/rendered/`，并写回槽位状态；
 * 真正写入系统目录仍在详情页的「应用四张壁纸」里做。
 */
internal class FoldCropActivity : ComponentActivity() {

    companion object {
        private const val EXTRA_SLOT = "slot"

        fun intent(ctx: Context, slotKey: String): Intent =
            Intent(ctx, FoldCropActivity::class.java).putExtra(EXTRA_SLOT, slotKey)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        applyAppSystemBars(resolveAppDark(this, MaskPrefs(this).themeMode))
        super.onCreate(savedInstanceState)
        requestHighRefreshRate()
        val slotKey = intent.getStringExtra(EXTRA_SLOT).orEmpty()
        setContent {
            val prefs = remember { MaskPrefs(this) }
            val themeMode = remember { ThemeMode.of(prefs.themeMode) }
            val controller = rememberThemeController(themeMode, remember { prefs.monetColor })
            MiuixTheme(controller = controller, textStyles = HyperTextStyles) {
                FoldCropScreen(slotKey = slotKey, onClose = { finish() })
            }
        }
    }

    override fun finish() {
        runCatching { setResult(RESULT_OK) }
        super.finish()
    }
}

@Composable
private fun FoldCropScreen(slotKey: String, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val slot = remember(slotKey) { FoldSlot.fromKey(slotKey) }
    if (slot == null) {
        LaunchedEffect(Unit) { onClose() }
        return
    }

    var state by remember { mutableStateOf(FoldControl.loadState(ctx, slot)) }
    var bitmap by remember { mutableStateOf<Bitmap?>(null) }
    var crop by remember { mutableStateOf(state.crop) }
    val cropRef = rememberUpdatedState(crop)
    var previewSize by remember { mutableStateOf(IntSize.Zero) }
    var saving by remember { mutableStateOf(false) }

    LaunchedEffect(state.sourcePath, state.updatedAt) {
        crop = state.crop
        bitmap = withContext(Dispatchers.IO) {
            FoldControl.decodePreview(state.sourcePath, 2400)
        }
    }

    fun applyMode(target: FoldFitMode) {
        val bmp = bitmap ?: return
        crop = if (target == FoldFitMode.FILL) {
            FoldControl.constrainCrop(
                crop.copy(
                    fitMode = FoldFitMode.FILL,
                    scale = 1f,
                    offsetX = 0f,
                    offsetY = 0f,
                ),
                bmp.width,
                bmp.height,
                slot,
            )
        } else {
            crop.copy(
                fitMode = FoldFitMode.FIT,
                scale = 1f,
                offsetX = 0f,
                offsetY = 0f,
            )
        }
    }

    fun rotate() {
        val bmp = bitmap ?: return
        crop = FoldControl.constrainCrop(
            crop.copy(
                rotation = (crop.rotation + 90) % 360,
                scale = 1f,
                offsetX = 0f,
                offsetY = 0f,
            ),
            bmp.width,
            bmp.height,
            slot,
        )
    }

    fun confirm() {
        val bmp = bitmap ?: return
        if (saving) return
        val sourcePath = state.sourcePath ?: run {
            android.widget.Toast.makeText(ctx, "没有可用的源图片", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        saving = true
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    FoldControl.renderToFile(ctx, slot, sourcePath, crop)
                }
            }
            saving = false
            result.onSuccess { path ->
                val next = state.copy(
                    renderedPath = path,
                    crop = crop,
                    updatedAt = System.currentTimeMillis(),
                )
                FoldControl.saveState(ctx, slot, next)
                android.widget.Toast.makeText(
                    ctx,
                    "${slot.title}已保存，回到列表后点「应用四张壁纸」",
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
                onClose()
            }.onFailure {
                android.widget.Toast.makeText(
                    ctx,
                    "保存失败：${it.message}",
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    BackHandler { onClose() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CROP_BG),
    ) {
        // 顶栏：返回 / 槽位标题 + 目标尺寸 / 确定
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CropTextAction(text = "返回", onClick = onClose)
            Column(
                modifier = Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = slot.title,
                    color = Color.White,
                    style = MiuixTheme.textStyles.title4,
                )
                Text(
                    text = "${slot.targetWidth} × ${slot.targetHeight}",
                    color = CROP_HINT,
                    style = MiuixTheme.textStyles.body2,
                )
            }
            CropTextAction(
                text = if (saving) "保存中…" else "确定",
                enabled = bitmap != null && !saving,
                onClick = { if (bitmap != null && !saving) confirm() },
            )
        }

        // 预览：按槽位真实比例居中，几何与落盘完全一致
        BoxWithConstraints(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(16.dp),
            contentAlignment = Alignment.Center,
        ) {
            val aspect = slot.aspectRatio
            val maxW = maxWidth
            val maxH = maxHeight
            val previewWidth = if (maxW / maxH > aspect) maxH * aspect else maxW
            val previewHeight = previewWidth / aspect

            Box(
                modifier = Modifier
                    .size(previewWidth, previewHeight)
                    .clip(RoundedCornerShape(18.dp))
                    .background(
                        if (crop.fitMode == FoldFitMode.FIT && crop.whiteBackground) {
                            Color.White
                        } else {
                            Color.Black
                        },
                    )
                    .onSizeChanged { previewSize = it }
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val bmp = bitmap ?: return@detectTransformGestures
                            if (cropRef.value.fitMode != FoldFitMode.FILL) {
                                return@detectTransformGestures
                            }
                            if (previewSize.width <= 0 || previewSize.height <= 0) {
                                return@detectTransformGestures
                            }
                            val current = cropRef.value
                            val newScale = (current.scale * zoom).coerceIn(1f, 4f)
                            val panOutX = pan.x * slot.targetWidth / previewSize.width
                            val panOutY = pan.y * slot.targetHeight / previewSize.height
                            crop = FoldControl.constrainCrop(
                                current.copy(
                                    scale = newScale,
                                    offsetX = current.offsetX + panOutX,
                                    offsetY = current.offsetY + panOutY,
                                ),
                                bmp.width,
                                bmp.height,
                                slot,
                            )
                        }
                    },
            ) {
                val bmp = bitmap
                if (bmp != null) {
                    val image = remember(bmp) { bmp.asImageBitmap() }
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val t = FoldControl.computeTransform(bmp.width, bmp.height, slot, crop)
                        val scale = t.scale * size.width / slot.targetWidth
                        val offsetX = t.offsetX * size.width / slot.targetWidth
                        val offsetY = t.offsetY * size.height / slot.targetHeight
                        withTransform({
                            translate(
                                left = size.width / 2f + offsetX,
                                top = size.height / 2f + offsetY,
                            )
                            // Compose 的 rotate/scale 默认以画布中心为轴心，这里必须用图片原点。
                            rotate(degrees = t.rotation.toFloat(), pivot = Offset.Zero)
                            scale(scaleX = scale, scaleY = scale, pivot = Offset.Zero)
                            translate(left = -bmp.width / 2f, top = -bmp.height / 2f)
                        }) {
                            drawImage(image = image, filterQuality = FilterQuality.High)
                        }
                    }
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val stroke = 1.dp.toPx()
                        drawRect(
                            color = Color.White.copy(alpha = 0.25f),
                            style = androidx.compose.ui.graphics.drawscope.Stroke(stroke),
                        )
                        val thirdW = size.width / 3f
                        val thirdH = size.height / 3f
                        val gridColor = Color.White.copy(alpha = 0.12f)
                        for (i in 1..2) {
                            drawLine(
                                color = gridColor,
                                start = Offset(thirdW * i, 0f),
                                end = Offset(thirdW * i, size.height),
                                strokeWidth = stroke,
                            )
                            drawLine(
                                color = gridColor,
                                start = Offset(0f, thirdH * i),
                                end = Offset(size.width, thirdH * i),
                                strokeWidth = stroke,
                            )
                        }
                    }
                } else {
                    Text(text = "正在加载图片…", color = CROP_HINT)
                }
            }
        }

        // 底部操作区
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp)
                .padding(bottom = 12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CropTextAction(
                    text = if (crop.fitMode == FoldFitMode.FILL) "填满 ✓" else "填满",
                    color = if (crop.fitMode == FoldFitMode.FILL) CROP_ACCENT else Color.White,
                    onClick = { applyMode(FoldFitMode.FILL) },
                )
                CropTextAction(
                    text = if (crop.fitMode == FoldFitMode.FIT) "适应 ✓" else "适应",
                    color = if (crop.fitMode == FoldFitMode.FIT) CROP_ACCENT else Color.White,
                    onClick = { applyMode(FoldFitMode.FIT) },
                )
                CropTextAction(
                    text = "旋转 90°",
                    enabled = bitmap != null,
                    onClick = { if (bitmap != null) rotate() },
                )
                CropTextAction(
                    text = "重置",
                    enabled = bitmap != null,
                    onClick = { if (bitmap != null) crop = FoldCrop.DEFAULT },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (crop.fitMode == FoldFitMode.FIT) {
                    CropTextAction(
                        text = if (crop.whiteBackground) "背景：白底" else "背景：黑底",
                        color = CROP_ACCENT,
                        onClick = { crop = crop.copy(whiteBackground = !crop.whiteBackground) },
                    )
                }
                Text(
                    text = if (crop.fitMode == FoldFitMode.FILL) {
                        "双指缩放 / 单指拖动调整位置"
                    } else {
                        "完整显示图片，留边用黑/白底补齐"
                    },
                    color = CROP_HINT,
                    style = MiuixTheme.textStyles.body2,
                )
            }
        }
    }
}

/** 深色裁剪页上的文本按钮（不依赖 miuix TextButton 的参数式 API）。 */
@Composable
private fun CropTextAction(
    text: String,
    color: Color = Color.White,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Text(
        text = text,
        color = if (enabled) color else CROP_HINT,
        style = MiuixTheme.textStyles.button,
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 10.dp, vertical = 8.dp),
    )
}
