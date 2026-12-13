package com.frederic22.hyperextreme.data

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 折叠动态壁纸的素材仓库（新增，2026-12-13, 0xav10086）。
//
// 用户导入一段视频后，**在导入阶段**按用户设定的帧数均匀抽帧并落盘；
// 运行时（SystemUI 的 DynamicRenderer）只按折叠角度读取相邻两帧做交叉淡化，
// 不在开合过程中做 MediaCodec seek —— 这是与系统自带 480 帧视频方案最大的区别：
// 帧数、起止区间、角度映射都可调，且运行时没有解码器寻址抖动。

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import kotlin.math.min
import kotlin.math.roundToInt

/** 动态壁纸类型；1.1.3 只有折叠动态，后续方向 / 滚动复用同一套存储。 */
enum class DynamicKind(val id: String) {
    FOLD_VIDEO("fold"),
}

/**
 * 抽帧画质（2026-12-13 用户反馈「为什么是 960×960，不能是内屏大小」）。
 *
 * 帧统一裁成**内屏比例**（1916:2160），只是分辨率不同：
 * - [SCREEN] 直接输出内屏像素，最清晰，单帧约 16 MB，快速开合更容易掉帧；
 * - [HIGH] 短边 1440，清晰度与性能折中；
 * - [SMOOTH] 短边 960，最省内存，适合快速开合。
 */
enum class DynamicQuality(val id: Int, val label: String, val shortSide: Int) {
    SCREEN(2, "内屏分辨率（最清晰）", 0),
    HIGH(1, "高清（折中）", 1440),
    SMOOTH(0, "流畅（省内存）", 960);

    companion object {
        fun of(id: Int): DynamicQuality = entries.firstOrNull { it.id == id } ?: SCREEN
    }
}

/** 源视频信息（导入前预览用）。 */
internal data class VideoInfo(
    val durationMs: Long,
    val displayWidth: Int,
    val displayHeight: Int,
    val rotation: Int,
)

/**
 * 一组动态壁纸素材。
 *
 * [frameCount] 只对 [DynamicKind.FOLD_VIDEO] 有意义；
 * 方向 / 滚动后续在同一个目录下用不同文件名（`img_0.jpg` / `tile_0.jpg`）。
 */
internal data class DynamicItem(
    val id: String,
    val dir: File,
    val kind: DynamicKind,
    val frameCount: Int,
    val frameWidth: Int,
    val frameHeight: Int,
    val angleStart: Int,
    val angleEnd: Int,
    val stiffness: Int,
    val preview: File?,
    val createdAt: Long,
    val quality: DynamicQuality = DynamicQuality.SCREEN,
) {
    /** 换素材不改 id：渲染器靠这个版本串判断要不要重载。 */
    val imageVer: String
        get() = listOf(id, frameCount, frameWidth, frameHeight, angleStart, angleEnd, stiffness, createdAt)
            .joinToString("|").hashCode().toUInt().toString(16)

    val usable: Boolean get() = frameCount > 0 && frameFile(0)?.isFile == true

    fun frameFile(index: Int): File? {
        if (index < 0 || index >= frameCount) return null
        return File(File(dir, FRAMES), String.format("f_%03d.jpg", index))
    }

    companion object {
        const val FRAMES = "frames"
    }
}

internal object DynamicStore {

    private const val TAG = "HX-DYNAMIC"
    private const val ROOT = "dynamic"
    private const val META = "meta.json"
    private const val PREVIEW = "preview.jpg"
    private const val META_VERSION = 1

    /** 手感档位（与系统折叠动态壁纸的 stiffness 同一量纲，默认 200）。 */
    const val STIFFNESS_SOFT = 120
    const val STIFFNESS_NORMAL = 200
    const val STIFFNESS_FAST = 320

    fun root(ctx: Context): File = File(ctx.filesDir, ROOT)

    fun metaFile(dir: File): File = File(dir, META)

    /** 扫描某一类动态素材。 */
    fun list(ctx: Context, kind: DynamicKind, order: List<String> = emptyList()): List<DynamicItem> =
        runCatching {
            val found = root(ctx).listFiles()
                ?.mapNotNull { if (it.isDirectory) load(it) else null }
                ?.filter { it.kind == kind && it.usable }
                ?.sortedByDescending { it.createdAt }
                ?: emptyList()
            if (order.isEmpty()) return@runCatching found
            val byId = found.associateBy { it.id }
            order.mapNotNull { byId[it] } + found.filterNot { it.id in order }
        }.onFailure {
            Log.w(TAG, "扫描失败：${it.message}")
        }.getOrElse { emptyList() }

    fun load(ctx: Context, id: String): DynamicItem? {
        if (!id.matches(Regex("^[0-9]{6,20}$"))) return null
        return load(File(root(ctx), id))
    }

    fun load(dir: File): DynamicItem? = runCatching {
        val meta = File(dir, META)
        if (!meta.isFile) return null
        val o = JSONObject(meta.readText())
        val kind = DynamicKind.entries.firstOrNull { it.id == o.optString("kind") } ?: return null
        val frames = o.optInt("frames", 0)
        if (frames <= 0) return null
        val fw = o.optInt("frameWidth", 0)
        val fh = o.optInt("frameHeight", 0)
        // 1.1.3 的旧素材没有 `quality` 字段，按实际帧尺寸回填，避免把 960×960 标成「内屏分辨率」。
        val quality = if (o.has("quality")) {
            DynamicQuality.of(o.optInt("quality", DynamicQuality.SCREEN.id))
        } else {
            when {
                fw >= 1900 && fh >= 2100 -> DynamicQuality.SCREEN
                fw >= 1400 || fh >= 1400 -> DynamicQuality.HIGH
                else -> DynamicQuality.SMOOTH
            }
        }
        val item = DynamicItem(
            id = o.optString("id").ifEmpty { dir.name },
            dir = dir,
            kind = kind,
            frameCount = frames,
            frameWidth = fw,
            frameHeight = fh,
            angleStart = o.optInt("angleStart", 60),
            angleEnd = o.optInt("angleEnd", 175),
            stiffness = o.optInt("stiffness", STIFFNESS_NORMAL),
            preview = File(dir, PREVIEW).takeIf { it.isFile },
            createdAt = o.optLong("createdAt", dir.name.toLongOrNull() ?: 0L),
            quality = quality,
        )
        if (!item.usable) return null
        item
    }.getOrNull()

    fun delete(item: DynamicItem) {
        runCatching { item.dir.deleteRecursively() }
    }

    /** 读源视频时长 / 显示尺寸 / 旋转（IO 线程；导入前预览用）。 */
    fun readVideoInfo(ctx: Context, uri: Uri): VideoInfo? = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(ctx, uri)
            val duration = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: return null
            val encW = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: return null
            val encH = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: return null
            val rotation = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull()?.let { ((it % 360) + 360) % 360 } ?: 0
            val rotated = rotation == 90 || rotation == 270
            VideoInfo(
                durationMs = duration,
                displayWidth = if (rotated) encH else encW,
                displayHeight = if (rotated) encW else encH,
                rotation = rotation,
            )
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrNull()

    /**
     * 导入视频并抽帧（IO 线程调用）。
     *
     * 帧统一裁成内屏比例（1916:2160），[quality] 只决定输出分辨率。
     *
     * @param frameCount 30 / 60 / 120
     * @param trimStart  0..1（视频起点）
     * @param trimEnd    0..1（视频终点）
     * @param onProgress (已完成帧数, 总帧数)
     * @param isCancelled 返回 true 时中止并清理目录
     */
    fun createFoldVideo(
        ctx: Context,
        uri: Uri,
        frameCount: Int,
        trimStart: Float,
        trimEnd: Float,
        stiffness: Int,
        quality: DynamicQuality = DynamicQuality.SCREEN,
        angleStart: Int = 60,
        angleEnd: Int = 175,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
        isCancelled: () -> Boolean = { false },
    ): DynamicItem {
        require(frameCount in 2..240) { "抽帧数量必须在 2..240 之间" }
        val start = trimStart.coerceIn(0f, 0.98f)
        val end = trimEnd.coerceIn(start + 0.01f, 1f)

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(ctx, uri)
            val durationMs = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: throw IllegalStateException("读不出视频时长")
            if (durationMs <= 0L) throw IllegalStateException("视频时长无效")
            val encW = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: throw IllegalStateException("读不出视频宽度")
            val encH = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: throw IllegalStateException("读不出视频高度")
            val rotation = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                ?.toIntOrNull()?.let { ((it % 360) + 360) % 360 } ?: 0
            val rotated = rotation == 90 || rotation == 270
            val dispW = if (rotated) encH else encW
            val dispH = if (rotated) encW else encH

            // 输出统一为内屏比例（1916:2160），画质只改分辨率。
            val targetW: Int
            val targetH: Int
            if (quality == DynamicQuality.SCREEN) {
                targetW = FoldSlot.INNER_LOCK.targetWidth
                targetH = FoldSlot.INNER_LOCK.targetHeight
            } else {
                targetW = quality.shortSide
                targetH = (targetW * FoldSlot.INNER_LOCK.targetHeight.toFloat() /
                    FoldSlot.INNER_LOCK.targetWidth).roundToInt().coerceAtLeast(1)
            }
            val targetAspect = targetW.toFloat() / targetH
            val srcAspect = dispW.toFloat() / dispH.coerceAtLeast(1)
            // 先按 cover 放大到刚好盖住目标，再中心裁切；这样抽出来的帧就是屏幕比例。
            val reqDispW: Int
            val reqDispH: Int
            if (srcAspect > targetAspect) {
                reqDispH = targetH
                reqDispW = (targetH * srcAspect).roundToInt().coerceAtLeast(targetW)
            } else {
                reqDispW = targetW
                reqDispH = (targetW / srcAspect).roundToInt().coerceAtLeast(targetH)
            }
            // MediaMetadataRetriever 按**编码方向**出帧：90/270 时请求尺寸要交换。
            val reqW = if (rotated) reqDispH else reqDispW
            val reqH = if (rotated) reqDispW else reqDispH

            val startUs = (durationMs * 1000.0 * start).toLong()
            val endUs = (durationMs * 1000.0 * end).toLong()
            val spanUs = (endUs - startUs).coerceAtLeast(1L)

            val id = newId(ctx)
            val tmp = File(root(ctx), ".tmp_$id")
            val framesDir = File(tmp, DynamicItem.FRAMES)
            if (!framesDir.mkdirs()) throw IllegalStateException("无法创建素材目录")
            var preview: Bitmap? = null
            try {
                for (i in 0 until frameCount) {
                    if (isCancelled()) throw CancellationException("用户取消")
                    val t = if (frameCount <= 1) {
                        startUs
                    } else {
                        startUs + spanUs * i / (frameCount - 1)
                    }
                    val raw = extractFrame(retriever, t, reqW, reqH)
                        ?: throw IllegalStateException("第 ${i + 1} 帧抽不出来")
                    val rotatedBmp = rotate(raw, rotation)
                    var cropped: Bitmap? = null
                    try {
                        cropped = cropCover(rotatedBmp, targetW, targetH)
                        val out = File(framesDir, String.format("f_%03d.jpg", i))
                        writeJpeg(cropped, out, 88)
                        if (i == frameCount / 2) {
                            preview = scaleShortSide(cropped, 540)
                        }
                    } finally {
                        if (cropped != null && cropped !== rotatedBmp) cropped.recycle()
                        if (rotatedBmp !== raw) raw.recycle()
                        rotatedBmp.recycle()
                    }
                    onProgress(i + 1, frameCount)
                }
                preview?.let { writeJpeg(it, File(tmp, PREVIEW), 88) }
                val createdAt = System.currentTimeMillis()
                File(tmp, META).writeText(
                    JSONObject().apply {
                        put("version", META_VERSION)
                        put("id", id)
                        put("kind", DynamicKind.FOLD_VIDEO.id)
                        put("frames", frameCount)
                        put("frameWidth", targetW)
                        put("frameHeight", targetH)
                        put("angleStart", angleStart)
                        put("angleEnd", angleEnd)
                        put("stiffness", stiffness)
                        put("quality", quality.id)
                        put("trimStart", start.toDouble())
                        put("trimEnd", end.toDouble())
                        put("sourceDurationMs", durationMs)
                        put("sourceRotation", rotation)
                        put("createdAt", createdAt)
                    }.toString(),
                )
                val finalDir = File(root(ctx), id)
                if (!tmp.renameTo(finalDir)) {
                    // 极少数文件系统上 rename 失败：退化为复制后再删临时目录。
                    if (!tmp.copyRecursively(finalDir, overwrite = true)) {
                        throw IllegalStateException("素材落盘失败")
                    }
                    tmp.deleteRecursively()
                }
                return load(finalDir) ?: throw IllegalStateException("素材写入后读不出来")
            } finally {
                preview?.recycle()
                if (tmp.exists()) tmp.deleteRecursively()
            }
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun extractFrame(
        retriever: MediaMetadataRetriever,
        timeUs: Long,
        reqW: Int,
        reqH: Int,
    ): Bitmap? {
        val scaled = runCatching {
            retriever.getScaledFrameAtTime(
                timeUs,
                MediaMetadataRetriever.OPTION_CLOSEST,
                reqW,
                reqH,
            )
        }.getOrNull()
        if (scaled != null) return scaled
        // 少数编码器 / 容器上 getScaledFrameAtTime 会返回 null，退回原尺寸再缩放。
        val raw = runCatching {
            retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
        }.getOrNull() ?: return null
        if (raw.width == reqW && raw.height == reqH) return raw
        val scaledRaw = Bitmap.createScaledBitmap(raw, reqW, reqH, true)
        if (scaledRaw !== raw) raw.recycle()
        return scaledRaw
    }

    private fun cropCover(src: Bitmap, targetW: Int, targetH: Int): Bitmap {
        if (src.width == targetW && src.height == targetH) return src
        if (src.width < targetW || src.height < targetH) {
            // 理论上 req 尺寸已经 ≥ target；极少数解码器返回偏小帧时兜底放大。
            return Bitmap.createScaledBitmap(src, targetW, targetH, true)
        }
        val x = ((src.width - targetW) / 2).coerceAtLeast(0)
        val y = ((src.height - targetH) / 2).coerceAtLeast(0)
        return Bitmap.createBitmap(src, x, y, targetW, targetH)
    }

    private fun rotate(bmp: Bitmap, degrees: Int): Bitmap {
        if (degrees % 360 == 0) return bmp
        val m = Matrix().apply { postRotate(degrees.toFloat()) }
        val out = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        if (out !== bmp) bmp.recycle()
        return out
    }

    private fun scaleShortSide(bmp: Bitmap, shortSide: Int): Bitmap {
        val short = min(bmp.width, bmp.height).coerceAtLeast(1)
        val s = shortSide.toFloat() / short
        if (s >= 1f) return bmp.copy(Bitmap.Config.ARGB_8888, false)
        return Bitmap.createScaledBitmap(
            bmp,
            (bmp.width * s).roundToInt().coerceAtLeast(1),
            (bmp.height * s).roundToInt().coerceAtLeast(1),
            true,
        )
    }

    private fun writeJpeg(bmp: Bitmap, file: File, quality: Int) {
        file.parentFile?.mkdirs()
        FileOutputStream(file).use { out ->
            if (!bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)) {
                throw IllegalStateException("JPEG 写入失败：${file.name}")
            }
        }
    }

    private fun newId(ctx: Context): String {
        var id = System.currentTimeMillis().toString()
        while (File(root(ctx), id).exists() || File(root(ctx), ".tmp_$id").exists()) {
            id = (id.toLong() + 1).toString()
        }
        return id
    }

    class CancellationException(message: String) : RuntimeException(message)

    /** 供 UI 预览：解一帧（不解全量，避免进页面就吃几十 MB）。 */
    fun previewBitmap(item: DynamicItem, index: Int = item.frameCount / 2): Bitmap? {
        val file = item.frameFile(index.coerceIn(0, item.frameCount - 1)) ?: return null
        return runCatching {
            BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 },
            )
        }.getOrNull()
    }
}
