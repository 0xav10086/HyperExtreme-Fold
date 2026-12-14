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
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 动态壁纸类型；1.1.3 折叠动态，1.1.4 方向壁纸，1.1.5 滚动壁纸复用同一套存储。 */
enum class DynamicKind(val id: String) {
    FOLD_VIDEO("fold"),
    ORIENTATION("orient"),
    SCROLL("scroll"),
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
    /** 方向壁纸已配置的方向位图（bit0=竖屏0° / bit1=横屏左90° / bit2=倒置180° / bit3=横屏右270°）。 */
    val orientMask: Int = 0,
    /** 方向壁纸切换淡化时长（ms，默认 300）。 */
    val fadeMs: Int = DynamicStore.FADE_NORMAL,
    /** 方向壁纸触发方式：true = 随手持重力姿态，false = 仅随系统屏幕旋转。 */
    val followSensor: Boolean = true,
    /** 滚动壁纸滑动幅度（0.2..1.0，默认 1.0 = 全宽）。 */
    val scrollRange: Float = 1.0f,
    /** 滚动壁纸是否反向平移。 */
    val scrollReverse: Boolean = false,
    /** 滚动壁纸跟随手感：0=紧跟手指 / 1=顺滑阻尼 / 2=柔和缓冲。 */
    val scrollSmooth: Int = DynamicStore.SCROLL_SMOOTH_NORMAL,
    /** 滚动壁纸额外放大倍率（1.0..1.5，默认 1.0；窄图运行时会自动补余量）。 */
    val scrollZoom: Float = 1.0f,
    /** 折叠动态壁纸：完全展开态从锁屏解锁进入桌面时，是否从第 0 帧完整播完一遍。 */
    val playOnUnlock: Boolean = false,
) {
    /** 换素材不改 id：渲染器靠这个版本串判断要不要重载。 */
    val imageVer: String
        get() = listOf(
            id, frameCount, frameWidth, frameHeight, angleStart, angleEnd, stiffness,
            orientMask, fadeMs, followSensor,
            (scrollRange * 100).roundToInt(), scrollReverse, scrollSmooth, (scrollZoom * 100).roundToInt(),
            playOnUnlock, createdAt,
        ).joinToString("|").hashCode().toUInt().toString(16)

    val usable: Boolean
        get() = when (kind) {
            DynamicKind.FOLD_VIDEO -> frameCount > 0 && frameFile(0)?.isFile == true
            DynamicKind.ORIENTATION -> orientMask != 0 &&
                (0..3).any { hasOrientDir(it) && frameFile(it)?.isFile == true }
            DynamicKind.SCROLL -> frameCount > 0 && frameFile(0)?.isFile == true
        }

    fun hasOrientDir(dirIndex: Int): Boolean = dirIndex in 0..3 && (orientMask and (1 shl dirIndex)) != 0

    val orientDirCount: Int get() = (0..3).count { hasOrientDir(it) }

    fun firstOrientFile(): File? {
        for (i in 0..3) {
            if (hasOrientDir(i)) frameFile(i)?.takeIf { it.isFile }?.let { return it }
        }
        return preview
    }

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

    /** 方向壁纸过渡时长档位（ms）。 */
    const val FADE_FAST = 180
    const val FADE_NORMAL = 300
    const val FADE_SOFT = 450

    val ORIENT_DIR_NAMES = listOf("竖屏 0°", "横屏左 90°", "竖屏倒置 180°", "横屏右 270°")
    val ORIENT_DIR_SHORT = listOf("竖", "左横", "倒竖", "右横")

    fun orientSummary(item: DynamicItem): String {
        val dirs = (0..3).filter { item.hasOrientDir(it) }.joinToString("/") { ORIENT_DIR_SHORT[it] }
        val mode = if (item.followSensor) "随姿态" else "随旋转"
        return "${item.orientDirCount} 向（$dirs）· $mode · ${item.fadeMs}ms"
    }

    /** 滚动壁纸手感档位。 */
    const val SCROLL_SMOOTH_INSTANT = 0
    const val SCROLL_SMOOTH_NORMAL = 1
    const val SCROLL_SMOOTH_SOFT = 2

    val SCROLL_SMOOTH_NAMES = listOf("紧跟手指", "顺滑阻尼", "柔和缓冲")

    fun scrollSummary(item: DynamicItem): String {
        val pct = (item.scrollRange.coerceIn(0.2f, 1.0f) * 100f).roundToInt()
        val smooth = SCROLL_SMOOTH_NAMES.getOrElse(item.scrollSmooth) { SCROLL_SMOOTH_NAMES[1] }
        val rev = if (item.scrollReverse) " · 反向" else ""
        return "${item.frameWidth}×${item.frameHeight} · 幅度 ${pct}% · $smooth$rev"
    }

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
            orientMask = o.optInt("orientMask", 0),
            fadeMs = o.optInt("fadeMs", FADE_NORMAL).coerceIn(100, 1000),
            followSensor = o.optBoolean("followSensor", true),
            scrollRange = o.optDouble("scrollRange", 1.0).toFloat().coerceIn(0.2f, 1.0f),
            scrollReverse = o.optBoolean("scrollReverse", false),
            scrollSmooth = o.optInt("scrollSmooth", SCROLL_SMOOTH_NORMAL).coerceIn(0, 2),
            scrollZoom = o.optDouble("scrollZoom", 1.0).toFloat().coerceIn(1.0f, 1.5f),
            playOnUnlock = o.optBoolean("playOnUnlock", false),
        )
        if (!item.usable) return null
        item
    }.getOrNull()

    fun delete(item: DynamicItem) {
        runCatching { item.dir.deleteRecursively() }
    }

    /** 直接切换已有折叠动态素材的「展开解锁从头播放」开关（原地改 meta.json，无需重新抽帧）。 */
    fun setFoldPlayOnUnlock(item: DynamicItem, enabled: Boolean): DynamicItem? = runCatching {
        if (item.kind != DynamicKind.FOLD_VIDEO) return null
        val mf = File(item.dir, META)
        if (!mf.isFile) return null
        val o = JSONObject(mf.readText())
        o.put("playOnUnlock", enabled)
        mf.writeText(o.toString())
        load(item.dir)
    }.getOrNull()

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
        playOnUnlock: Boolean = false,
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
                        put("playOnUnlock", playOnUnlock)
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

    /**
     * 创建一套「方向壁纸」（1.1.4，仅内屏，IO 线程调用）。
     *
     * @param uris 长度为 4 的数组，下标对应 `0=竖屏0° / 1=横屏左90° / 2=竖屏倒置180° / 3=横屏右270°`，
     *             允许留空（至少需选 1 张；未配置的方向运行时自动按就近方向回退）。
     */
    fun createOrientation(
        ctx: Context,
        uris: Array<Uri?>,
        fadeMs: Int = FADE_NORMAL,
        followSensor: Boolean = true,
    ): DynamicItem {
        require(uris.size == 4) { "方向壁纸必须包含 4 个方向槽" }
        require(uris.any { it != null }) { "请至少为一个方向选择壁纸" }

        val innerW = FoldSlot.INNER_LOCK.targetWidth   // 1916
        val innerH = FoldSlot.INNER_LOCK.targetHeight  // 2160
        val id = newId(ctx)
        val tmp = File(root(ctx), ".tmp_$id")
        val framesDir = File(tmp, DynamicItem.FRAMES)
        if (!framesDir.mkdirs()) throw IllegalStateException("无法创建方向壁纸目录")

        var preview: Bitmap? = null
        var mask = 0
        try {
            for (dirIdx in 0..3) {
                val uri = uris[dirIdx] ?: continue
                val targetW = if (dirIdx % 2 == 0) innerW else innerH
                val targetH = if (dirIdx % 2 == 0) innerH else innerW
                val raw = decodeImageRespectExif(ctx, uri, max(targetW, targetH))
                    ?: throw IllegalStateException("无法读取「${ORIENT_DIR_NAMES[dirIdx]}」所选图片")
                var cropped: Bitmap? = null
                try {
                    cropped = scaleAndCropCover(raw, targetW, targetH)
                    writeJpeg(cropped, File(framesDir, String.format("f_%03d.jpg", dirIdx)), 92)
                    mask = mask or (1 shl dirIdx)
                    if (preview == null) {
                        preview = scaleShortSide(cropped, 540)
                    }
                } finally {
                    if (cropped != null && cropped !== raw) cropped.recycle()
                    raw.recycle()
                }
            }
            if (mask == 0) throw IllegalStateException("没有成功导入任何方向图片")
            preview?.let { writeJpeg(it, File(tmp, PREVIEW), 88) }
            val createdAt = System.currentTimeMillis()
            File(tmp, META).writeText(
                JSONObject().apply {
                    put("version", META_VERSION)
                    put("id", id)
                    put("kind", DynamicKind.ORIENTATION.id)
                    put("frames", 4)
                    put("frameWidth", innerW)
                    put("frameHeight", innerH)
                    put("orientMask", mask)
                    put("fadeMs", fadeMs.coerceIn(100, 1000))
                    put("followSensor", followSensor)
                    put("createdAt", createdAt)
                }.toString(),
            )
            val finalDir = File(root(ctx), id)
            if (!tmp.renameTo(finalDir)) {
                if (!tmp.copyRecursively(finalDir, overwrite = true)) {
                    throw IllegalStateException("方向壁纸落盘失败")
                }
                tmp.deleteRecursively()
            }
            return load(finalDir) ?: throw IllegalStateException("方向壁纸写入后读不出来")
        } finally {
            preview?.recycle()
            if (tmp.exists()) tmp.deleteRecursively()
        }
    }

    /**
     * 原地修改一套已保存的「方向壁纸」（保留原 id，刷新 imageVer；IO 线程调用）。
     *
     * @param existing    原套图
     * @param keepFiles   长度 4：若对应方向未选新图且原文件保留，传原 File；若被清除则传 null
     * @param newUris     长度 4：用户新选的图（优先于 keepFiles）
     */
    fun updateOrientation(
        ctx: Context,
        existing: DynamicItem,
        keepFiles: Array<File?>,
        newUris: Array<Uri?>,
        fadeMs: Int = FADE_NORMAL,
        followSensor: Boolean = true,
    ): DynamicItem {
        require(keepFiles.size == 4 && newUris.size == 4) { "方向壁纸必须包含 4 个方向槽" }
        require((0..3).any { newUris[it] != null || keepFiles[it]?.isFile == true }) {
            "请至少保留或选择一张方向壁纸"
        }

        val innerW = FoldSlot.INNER_LOCK.targetWidth
        val innerH = FoldSlot.INNER_LOCK.targetHeight
        val id = existing.id
        val tmp = File(root(ctx), ".tmp_edit_${id}_${System.currentTimeMillis()}")
        val framesDir = File(tmp, DynamicItem.FRAMES)
        if (!framesDir.mkdirs()) throw IllegalStateException("无法创建方向壁纸临时目录")

        var preview: Bitmap? = null
        var mask = 0
        try {
            for (dirIdx in 0..3) {
                val outFile = File(framesDir, String.format("f_%03d.jpg", dirIdx))
                val uri = newUris[dirIdx]
                val kept = keepFiles[dirIdx]?.takeIf { it.isFile }
                if (uri != null) {
                    val targetW = if (dirIdx % 2 == 0) innerW else innerH
                    val targetH = if (dirIdx % 2 == 0) innerH else innerW
                    val raw = decodeImageRespectExif(ctx, uri, max(targetW, targetH))
                        ?: throw IllegalStateException("无法读取「${ORIENT_DIR_NAMES[dirIdx]}」所选图片")
                    var cropped: Bitmap? = null
                    try {
                        cropped = scaleAndCropCover(raw, targetW, targetH)
                        writeJpeg(cropped, outFile, 92)
                        mask = mask or (1 shl dirIdx)
                        if (preview == null) preview = scaleShortSide(cropped, 540)
                    } finally {
                        if (cropped != null && cropped !== raw) cropped.recycle()
                        raw.recycle()
                    }
                } else if (kept != null) {
                    kept.copyTo(outFile, overwrite = true)
                    mask = mask or (1 shl dirIdx)
                    if (preview == null) {
                        val bmp = BitmapFactory.decodeFile(outFile.absolutePath)
                        if (bmp != null) {
                            preview = scaleShortSide(bmp, 540)
                            bmp.recycle()
                        }
                    }
                }
            }
            if (mask == 0) throw IllegalStateException("没有成功保存任何方向图片")
            preview?.let { writeJpeg(it, File(tmp, PREVIEW), 88) }
            val updatedAt = System.currentTimeMillis()
            File(tmp, META).writeText(
                JSONObject().apply {
                    put("version", META_VERSION)
                    put("id", id)
                    put("kind", DynamicKind.ORIENTATION.id)
                    put("frames", 4)
                    put("frameWidth", innerW)
                    put("frameHeight", innerH)
                    put("orientMask", mask)
                    put("fadeMs", fadeMs.coerceIn(100, 1000))
                    put("followSensor", followSensor)
                    put("createdAt", updatedAt)
                }.toString(),
            )
            val finalDir = existing.dir
            val backup = File(root(ctx), ".bak_${id}_${System.currentTimeMillis()}")
            if (finalDir.exists() && !finalDir.renameTo(backup)) {
                throw IllegalStateException("替换原方向套图目录失败")
            }
            val ok = tmp.renameTo(finalDir) || run {
                val copied = tmp.copyRecursively(finalDir, overwrite = true)
                if (copied) tmp.deleteRecursively()
                copied
            }
            if (!ok) {
                if (backup.exists()) backup.renameTo(finalDir)
                throw IllegalStateException("写入修改后的方向套图失败")
            }
            if (backup.exists()) backup.deleteRecursively()
            return load(finalDir) ?: throw IllegalStateException("修改后的方向套图读不出来")
        } finally {
            preview?.recycle()
            if (tmp.exists()) tmp.deleteRecursively()
        }
    }

    /**
     * 创建一套「滚动壁纸」（1.1.5，内屏 + 外屏桌面，IO 线程调用）。
     * 保留原图宽高比（不裁成单屏），仅在超出 `4096×2520` 安全纹理上限时等比缩放。
     */
    fun createScroll(
        ctx: Context,
        uri: Uri,
        scrollRange: Float = 1.0f,
        scrollReverse: Boolean = false,
        scrollSmooth: Int = SCROLL_SMOOTH_NORMAL,
        scrollZoom: Float = 1.0f,
    ): DynamicItem {
        val id = newId(ctx)
        val tmp = File(root(ctx), ".tmp_$id")
        val framesDir = File(tmp, DynamicItem.FRAMES)
        if (!framesDir.mkdirs()) throw IllegalStateException("无法创建滚动壁纸目录")
        var bmp: Bitmap? = null
        var preview: Bitmap? = null
        try {
            bmp = decodeScrollBitmap(ctx, uri)
                ?: throw IllegalStateException("无法读取所选图片")
            writeJpeg(bmp, File(framesDir, "f_000.jpg"), 92)
            preview = scaleLongSide(bmp, 960)
            writeJpeg(preview, File(tmp, PREVIEW), 88)
            val createdAt = System.currentTimeMillis()
            File(tmp, META).writeText(
                JSONObject().apply {
                    put("version", META_VERSION)
                    put("id", id)
                    put("kind", DynamicKind.SCROLL.id)
                    put("frames", 1)
                    put("frameWidth", bmp.width)
                    put("frameHeight", bmp.height)
                    put("scrollRange", scrollRange.coerceIn(0.2f, 1.0f).toDouble())
                    put("scrollReverse", scrollReverse)
                    put("scrollSmooth", scrollSmooth.coerceIn(0, 2))
                    put("scrollZoom", scrollZoom.coerceIn(1.0f, 1.5f).toDouble())
                    put("createdAt", createdAt)
                }.toString(),
            )
            val finalDir = File(root(ctx), id)
            if (!tmp.renameTo(finalDir)) {
                if (!tmp.copyRecursively(finalDir, overwrite = true)) {
                    throw IllegalStateException("滚动壁纸落盘失败")
                }
                tmp.deleteRecursively()
            }
            return load(finalDir) ?: throw IllegalStateException("滚动壁纸写入后读不出来")
        } finally {
            if (preview != null && preview !== bmp) preview.recycle()
            bmp?.recycle()
            if (tmp.exists()) tmp.deleteRecursively()
        }
    }

    /** 原地更新一套已保存的「滚动壁纸」（保留原 id，刷新 imageVer；IO 线程调用）。 */
    fun updateScroll(
        ctx: Context,
        existing: DynamicItem,
        newUri: Uri?,
        scrollRange: Float = 1.0f,
        scrollReverse: Boolean = false,
        scrollSmooth: Int = SCROLL_SMOOTH_NORMAL,
        scrollZoom: Float = 1.0f,
    ): DynamicItem {
        val id = existing.id
        val tmp = File(root(ctx), ".tmp_edit_${id}_${System.currentTimeMillis()}")
        val framesDir = File(tmp, DynamicItem.FRAMES)
        if (!framesDir.mkdirs()) throw IllegalStateException("无法创建滚动壁纸临时目录")
        var bmp: Bitmap? = null
        var preview: Bitmap? = null
        try {
            val outFrame = File(framesDir, "f_000.jpg")
            val fw: Int
            val fh: Int
            if (newUri != null) {
                bmp = decodeScrollBitmap(ctx, newUri)
                    ?: throw IllegalStateException("无法读取新选择的图片")
                writeJpeg(bmp, outFrame, 92)
                preview = scaleLongSide(bmp, 960)
                writeJpeg(preview, File(tmp, PREVIEW), 88)
                fw = bmp.width
                fh = bmp.height
            } else {
                val oldFrame = existing.frameFile(0)?.takeIf { it.isFile }
                    ?: throw IllegalStateException("原滚动壁纸文件不存在")
                oldFrame.copyTo(outFrame, overwrite = true)
                val oldPreview = existing.preview?.takeIf { it.isFile }
                if (oldPreview != null) {
                    oldPreview.copyTo(File(tmp, PREVIEW), overwrite = true)
                } else {
                    bmp = BitmapFactory.decodeFile(oldFrame.absolutePath)
                    if (bmp != null) {
                        preview = scaleLongSide(bmp, 960)
                        writeJpeg(preview, File(tmp, PREVIEW), 88)
                    }
                }
                fw = existing.frameWidth
                fh = existing.frameHeight
            }
            val updatedAt = System.currentTimeMillis()
            File(tmp, META).writeText(
                JSONObject().apply {
                    put("version", META_VERSION)
                    put("id", id)
                    put("kind", DynamicKind.SCROLL.id)
                    put("frames", 1)
                    put("frameWidth", fw)
                    put("frameHeight", fh)
                    put("scrollRange", scrollRange.coerceIn(0.2f, 1.0f).toDouble())
                    put("scrollReverse", scrollReverse)
                    put("scrollSmooth", scrollSmooth.coerceIn(0, 2))
                    put("scrollZoom", scrollZoom.coerceIn(1.0f, 1.5f).toDouble())
                    put("createdAt", updatedAt)
                }.toString(),
            )
            val finalDir = existing.dir
            val backup = File(root(ctx), ".bak_${id}_${System.currentTimeMillis()}")
            if (finalDir.exists() && !finalDir.renameTo(backup)) {
                throw IllegalStateException("替换原滚动壁纸目录失败")
            }
            val ok = tmp.renameTo(finalDir) || run {
                val copied = tmp.copyRecursively(finalDir, overwrite = true)
                if (copied) tmp.deleteRecursively()
                copied
            }
            if (!ok) {
                if (backup.exists()) backup.renameTo(finalDir)
                throw IllegalStateException("写入修改后的滚动壁纸失败")
            }
            if (backup.exists()) backup.deleteRecursively()
            return load(finalDir) ?: throw IllegalStateException("修改后的滚动壁纸读不出来")
        } finally {
            if (preview != null && preview !== bmp) preview.recycle()
            bmp?.recycle()
            if (tmp.exists()) tmp.deleteRecursively()
        }
    }

    /** 按原比例解码长/宽图，保证宽 ≤ 4096 且高 ≤ 2520，既清晰又不超过 GPU 纹理上限。 */
    private fun decodeScrollBitmap(ctx: Context, uri: Uri): Bitmap? = runCatching {
        val src = ImageDecoder.createSource(ctx.contentResolver, uri)
        ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width.coerceAtLeast(1)
            val h = info.size.height.coerceAtLeast(1)
            val scale = min(1f, min(4096f / w, 2520f / h))
            if (scale < 1f) {
                decoder.setTargetSize(
                    (w * scale).roundToInt().coerceAtLeast(1),
                    (h * scale).roundToInt().coerceAtLeast(1),
                )
            }
        }
    }.getOrNull()

    private fun scaleLongSide(src: Bitmap, maxLongSide: Int): Bitmap {
        val longest = max(src.width, src.height).coerceAtLeast(1)
        if (longest <= maxLongSide) return src
        val scale = maxLongSide.toFloat() / longest
        return Bitmap.createScaledBitmap(
            src,
            (src.width * scale).roundToInt().coerceAtLeast(1),
            (src.height * scale).roundToInt().coerceAtLeast(1),
            true,
        )
    }

    private fun decodeImageRespectExif(ctx: Context, uri: Uri, maxTargetEdge: Int): Bitmap? = runCatching {
        val src = ImageDecoder.createSource(ctx.contentResolver, uri)
        ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val longest = max(info.size.width, info.size.height).coerceAtLeast(1)
            val maxDecode = (maxTargetEdge * 1.5f).roundToInt().coerceAtLeast(2200)
            if (longest > maxDecode) {
                val scale = maxDecode.toFloat() / longest
                decoder.setTargetSize(
                    (info.size.width * scale).roundToInt().coerceAtLeast(1),
                    (info.size.height * scale).roundToInt().coerceAtLeast(1),
                )
            }
        }
    }.getOrNull()

    private fun scaleAndCropCover(src: Bitmap, targetW: Int, targetH: Int): Bitmap {
        val scale = max(targetW.toFloat() / src.width.coerceAtLeast(1), targetH.toFloat() / src.height.coerceAtLeast(1))
        val scaledW = (src.width * scale).roundToInt().coerceAtLeast(targetW)
        val scaledH = (src.height * scale).roundToInt().coerceAtLeast(targetH)
        val scaled = if (scaledW == src.width && scaledH == src.height) {
            src
        } else {
            Bitmap.createScaledBitmap(src, scaledW, scaledH, true)
        }
        val out = cropCover(scaled, targetW, targetH)
        if (scaled !== src && scaled !== out) scaled.recycle()
        return out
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
