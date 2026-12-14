package com.frederic22.hyperextreme.hook

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// 「滚动壁纸」渲染器（1.1.5，新增，2026-12-15，0xav10086）。
//
// 支持折叠屏内屏与外屏桌面（inner_home / outer_home）：
//   * 启动时将 Settings.Secure `pref_key_wallpaper_screen_scrolled_span` 置为 1（退出时还原），
//     触发 MIUI 桌面 DesktopWallpaperManager 实时通过 WallpaperManager.setWallpaperOffsets 上报页面偏移；
//   * 同时置位 `debug.hyperextreme.scroll_active=1`，由 miwallpaper 进程里的 ScrollOffsetBridge
//     将桌面 xOffset（0..1）经共享内存属性 `debug.hyperextreme.scroll_offset` 低延迟桥接过来；
//   * 在 GL 线程将宽图/长图按无拉伸 cover + 自动余量（窄图自动补水平可滚余量）裁剪并随 xOffset 平滑平移，
//     静止时零 GPU 重绘，滑动瞬间自动切至 ~120fps（8ms），内屏旋转时原地原子重建画布零闪烁。

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.display.DisplayManager
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.Surface
import android.view.SurfaceControl
import org.json.JSONObject
import java.lang.reflect.Method
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

internal object ScrollRenderer {

    private const val TAG = "SCROLL"
    private const val AUTHORITY = "io.github.bemlyav86happy.hyperextreme.fold.provider"
    private const val SECURE_SCROLL_SPAN = "pref_key_wallpaper_screen_scrolled_span"

    private fun log(msg: String) = HookRuntime.log("$TAG $msg")

    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    @Volatile private var runningKey: String? = null
    @Volatile private var runningSlot: String? = null
    @Volatile private var started = false
    @Volatile private var setPropMethod: Method? = null

    private val lock = Any()
    private var lastStartRunnable: Runnable? = null

    private fun ensureThread() {
        synchronized(lock) {
            if (thread == null) {
                thread = HandlerThread("he-scroll-gl").apply { start() }
                handler = Handler(thread!!.looper)
            }
        }
    }

    fun start(ctx: Context, key: String, sourceSlot: String) {
        if (key.isEmpty()) return
        if (runningKey == key && runningSlot == sourceSlot && started) return
        runningKey = key
        runningSlot = sourceSlot
        ensureThread()
        val h = handler ?: return
        val appCtx = ctx.applicationContext ?: ctx
        lastStartRunnable?.let { h.removeCallbacks(it) }
        val r = Runnable {
            if (runningKey != key || runningSlot != sourceSlot) return@Runnable
            stopInternal("restart")
            try {
                startInternal(appCtx, key, sourceSlot)
                started = true
            } catch (t: Throwable) {
                log("启动失败：${t.javaClass.simpleName}: ${t.message}")
                stopInternal("启动失败")
            }
        }
        lastStartRunnable = r
        h.post(r)
    }

    fun stop() {
        runningKey = null
        runningSlot = null
        val h = handler ?: return
        lastStartRunnable?.let { h.removeCallbacks(it) }
        h.post { stopInternal("stop") }
    }

    fun isRunning(): Boolean = started && runningKey != null

    fun isHealthy(): Boolean {
        if (!isRunning()) return false
        if (!hasDeskMountLive) return false
        return !isLeashStale()
    }

    fun isLeashStale(): Boolean {
        val old = attachedLeashSig ?: return false
        val now = WallpaperLeash.signature(javaClass.classLoader) ?: return false
        return now != old
    }

    /** 通知内屏横竖屏尺寸变化（由 FoldEffectRouter 调用），原地原子重建画布零闪烁。 */
    fun onDisplaySizeChanged() {
        if (!started) return
        handler?.post { handleDisplayChanged() }
    }

    // ───────────────────────────── 运行态（仅 GL 线程）─────────────────────────────

    private class Meta(
        val scrollRange: Float,
        val scrollReverse: Boolean,
        val scrollSmooth: Int,
        val scrollZoom: Float,
    )

    private class Mount(
        val sc: SurfaceControl,
        val surface: Surface,
        var eglSurface: EGLSurface? = null,
    )

    private var appCtx: Context? = null
    private var key: String = ""
    private var sourceSlot: String = ""
    private var meta: Meta? = null

    private val layers = WallpaperLayerCleanup("SCROLL")
    private var mountRequest = 0L
    private var mount: Mount? = null
    @Volatile private var attachedLeashSig: String? = null
    @Volatile private var hasDeskMountLive = false

    private var screenW = 0
    private var screenH = 0
    private var imgW = 0
    private var imgH = 0
    private var eglDisplay: EGLDisplay? = null
    private var eglContext: EGLContext? = null
    private var eglConfig: EGLConfig? = null

    private var program = 0
    private var texId = 0
    private var uTex = -1
    private var uUvRect = -1
    private var quad: FloatBuffer? = null

    private var visU = 1f
    private var visV = 1f
    private var uStart = 0f
    private var maxTravelU = 0f
    private var vOffset = 0f

    private var targetX = 0.5f
    private var currentX = 0.5f
    private var lastDrawnX = Float.NaN
    private var lastRawProp = ""
    private var lastMoveAt = 0L
    private var lastStepAt = 0L

    private var savedScrollSpan: Int? = null
    private var displayManager: DisplayManager? = null
    private var displayListenerRegistered = false

    private var interactive = true
    private var lastInteractiveCheck = 0L
    private var tickScheduled = false

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            handleDisplayChanged()
        }
    }

    private val tickRunnable = object : Runnable {
        override fun run() {
            if (!started) return
            tickScheduled = false
            val now = SystemClock.uptimeMillis()
            try {
                if (now - lastInteractiveCheck >= 500L) {
                    lastInteractiveCheck = now
                    refreshInteractive()
                }
                if (interactive) {
                    pollOffset(now)
                    val dt = if (lastStepAt == 0L) 0.016f else {
                        ((now - lastStepAt) / 1000f).coerceIn(0.001f, 0.05f)
                    }
                    lastStepAt = now
                    stepOffset(dt)
                    if (lastDrawnX.isNaN() || abs(currentX - lastDrawnX) >= 0.00025f) {
                        drawCurrent()
                        lastDrawnX = currentX
                    }
                }
            } catch (t: Throwable) {
                log("绘制异常：${t.javaClass.simpleName}: ${t.message}")
            }
            scheduleNext(now)
        }
    }

    private fun scheduleNext(now: Long = SystemClock.uptimeMillis()) {
        if (!started || tickScheduled) return
        tickScheduled = true
        val moving = abs(targetX - currentX) >= 0.0003f || (now - lastMoveAt) < 280L
        val delay = when {
            !interactive -> 500L
            moving -> 8L
            else -> 32L
        }
        handler?.postDelayed(tickRunnable, delay)
    }

    // ───────────────────────────── 启动 / 停止 ─────────────────────────────

    private fun startInternal(ctx: Context, key: String, slot: String) {
        appCtx = ctx
        this.key = key
        sourceSlot = slot
        interactive = true
        lastInteractiveCheck = 0L
        lastStepAt = 0L
        lastDrawnX = Float.NaN
        lastRawProp = ""

        val m = readMeta(ctx, key) ?: throw IllegalStateException("滚动壁纸 meta 读不出来")
        meta = m

        val sz = HookRuntime.wallpaperScreenSize()
        screenW = sz.width
        screenH = sz.height
        if (screenW <= 0 || screenH <= 0) throw IllegalStateException("屏幕尺寸异常")

        // 先开启桌面滚动上报与偏移桥，让 MIUI 桌面立刻开始下发 xOffset
        enableLauncherScroll(ctx)
        writeProperty(ScrollOffsetBridge.PROP_ACTIVE, "1")

        // 一、EGL
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val ver = IntArray(2)
        check(EGL14.eglInitialize(eglDisplay, ver, 0, ver, 1)) { "eglInitialize 失败" }
        val cfgAttrs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE,
        )
        val cfgs = arrayOfNulls<EGLConfig>(1)
        val num = IntArray(1)
        check(EGL14.eglChooseConfig(eglDisplay, cfgAttrs, 0, cfgs, 0, 1, num, 0) && num[0] > 0) {
            "eglChooseConfig 失败"
        }
        eglConfig = cfgs[0]
        eglContext = EGL14.eglCreateContext(
            eglDisplay, eglConfig, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )

        // 二、桌面层 SurfaceControl（滚动壁纸仅作用在桌面）
        mountRequest = layers.requestStart()
        layers.begin(mountRequest)
        val sc = SurfaceControl.Builder()
            .setName("he-scroll-desk")
            .setBufferSize(screenW, screenH)
            .build()
        layers.track(sc)
        val surface = Surface(sc)
        val es = EGL14.eglCreateWindowSurface(
            eglDisplay, eglConfig, surface, intArrayOf(EGL14.EGL_NONE), 0,
        )
        mount = Mount(sc, surface, es)
        check(EGL14.eglMakeCurrent(eglDisplay, es, es, eglContext)) { "eglMakeCurrent 失败" }

        // 三、着色器 + Quad
        program = buildProgram(VERT, FRAG)
        check(program != 0) { "shader 编译失败" }
        uTex = GLES20.glGetUniformLocation(program, "uTex")
        uUvRect = GLES20.glGetUniformLocation(program, "uUvRect")
        quad = ByteBuffer.allocateDirect(QUAD.size * 4)
            .order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(QUAD); position(0) }

        // 四、加载长壁纸纹理并计算无拉伸平移窗口
        loadTexture(ctx, key)
        recomputeGeometry()

        // 读取当前已知偏移（若尚无上报则居中 0.5f），并在挂载前先出首帧，杜绝黑闪
        val initX = parseOffsetProp(HookRuntime.systemProperty(ScrollOffsetBridge.PROP_OFFSET)) ?: 0.5f
        targetX = initX
        currentX = initX
        lastMoveAt = SystemClock.uptimeMillis()
        drawCurrent()
        lastDrawnX = currentX

        // 五、挂载到桌面壁纸 leash + 屏幕旋转监听
        attachToLeashWithRetry()
        displayManager = ctx.getSystemService(DisplayManager::class.java)
        registerDisplayListener()

        started = true
        scheduleNext()
        log(
            "已启动 key=$key slot=$sourceSlot 屏幕=${screenW}×$screenH 图=${imgW}×$imgH " +
                "visU=${"%.3f".format(visU)} travel=${"%.3f".format(maxTravelU)} " +
                "range=${m.scrollRange} smooth=${m.scrollSmooth} rev=${m.scrollReverse} initX=${"%.3f".format(initX)}",
        )
    }

    private fun stopInternal(reason: String) {
        if (!started && eglDisplay == null && mount == null) {
            // 仍确保关闭桥接与还原设置
            writeProperty(ScrollOffsetBridge.PROP_ACTIVE, "0")
            restoreLauncherScroll()
            return
        }
        started = false
        handler?.removeCallbacks(tickRunnable)
        tickScheduled = false
        unregisterDisplayListener()
        writeProperty(ScrollOffsetBridge.PROP_ACTIVE, "0")
        restoreLauncherScroll()

        mount?.let { m ->
            runCatching { m.surface.release() }
            eglDisplay?.let { d -> m.eglSurface?.let { es -> runCatching { EGL14.eglDestroySurface(d, es) } } }
            m.eglSurface = null
        }
        mount = null
        hasDeskMountLive = false
        attachedLeashSig = null
        runCatching { layers.detach() }

        if (program != 0) runCatching { GLES20.glDeleteProgram(program) }
        program = 0
        if (texId != 0) runCatching { GLES20.glDeleteTextures(1, intArrayOf(texId), 0) }
        texId = 0

        eglDisplay?.let { d ->
            runCatching {
                EGL14.eglMakeCurrent(d, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            }
            eglContext?.let { c -> runCatching { EGL14.eglDestroyContext(d, c) } }
            runCatching { EGL14.eglTerminate(d) }
        }
        eglContext = null
        eglDisplay = null
        eglConfig = null
        meta = null
        appCtx = null
        log("已停止（$reason）")
    }

    // ───────────────────────────── 桌面滚动开关 & 偏移读取 ─────────────────────────────

    private fun enableLauncherScroll(ctx: Context) {
        runCatching {
            val cr = ctx.contentResolver
            val prev = Settings.Secure.getInt(cr, SECURE_SCROLL_SPAN, 0)
            if (savedScrollSpan == null) savedScrollSpan = prev
            if (prev != 1) {
                Settings.Secure.putInt(cr, SECURE_SCROLL_SPAN, 1)
                log("已开启桌面滚动上报（$SECURE_SCROLL_SPAN: $prev → 1）")
            }
        }.onFailure {
            log("写入 $SECURE_SCROLL_SPAN 失败：${it.javaClass.simpleName}: ${it.message}")
        }
    }

    private fun restoreLauncherScroll() {
        val prev = savedScrollSpan ?: return
        val ctx = appCtx ?: HookRuntime.appContext() ?: return
        savedScrollSpan = null
        runCatching {
            if (prev != 1) {
                Settings.Secure.putInt(ctx.contentResolver, SECURE_SCROLL_SPAN, prev)
                log("已还原桌面滚动设置（$SECURE_SCROLL_SPAN → $prev）")
            }
        }
    }

    private fun pollOffset(now: Long) {
        val raw = HookRuntime.systemProperty(ScrollOffsetBridge.PROP_OFFSET).trim()
        if (raw.isEmpty() || raw == lastRawProp) return
        lastRawProp = raw
        val parsed = parseOffsetProp(raw) ?: return
        if (abs(parsed - targetX) >= 0.0002f) {
            targetX = parsed
            lastMoveAt = now
        }
    }

    private fun parseOffsetProp(raw: String): Float? {
        val s = raw.trim()
        if (s.isEmpty()) return null
        val first = s.substringBefore(',').toIntOrNull() ?: return null
        return (first / 10000f).coerceIn(0f, 1f)
    }

    private fun stepOffset(dt: Float) {
        val diff = targetX - currentX
        if (abs(diff) < 0.00025f) {
            currentX = targetX
            return
        }
        val smooth = meta?.scrollSmooth ?: 1
        when (smooth) {
            0 -> currentX = targetX
            2 -> {
                val a = 1f - exp(-dt / 0.11f)
                currentX += diff * a
            }
            else -> {
                val a = 1f - exp(-dt / 0.045f)
                currentX += diff * a
            }
        }
    }

    // ───────────────────────────── 几何计算 & 渲染 ─────────────────────────────

    /**
     * 计算无拉伸平移采样窗口：
     * - 宽图（`imgAspect > screenAspect`）：默认全高贴合，横向按全宽或用户 `scrollRange` 滑动；
     * - 窄图 / 方图：自动补足至少 24% 水平可滚余量（上限 2.2x 放大），保证用户选普通照片也能看到滚动效果。
     */
    private fun recomputeGeometry() {
        val m = meta ?: return
        if (screenW <= 0 || screenH <= 0 || imgW <= 0 || imgH <= 0) {
            visU = 1f; visV = 1f; uStart = 0f; maxTravelU = 0f; vOffset = 0f
            return
        }
        val sw = screenW.toFloat()
        val sh = screenH.toFloat()
        val iw = imgW.toFloat()
        val ih = imgH.toFloat()
        val coverBase = max(sw / iw, sh / ih)
        val userZoom = m.scrollZoom.coerceIn(1.0f, 1.5f)
        var scale = coverBase * userZoom
        if (iw * scale < sw * 1.18f) {
            scale = max(scale, (sw * 1.24f) / iw).coerceAtMost(coverBase * 2.2f)
        }
        val drawW = iw * scale
        val drawH = ih * scale
        visU = (sw / drawW).coerceIn(0.10f, 1.0f)
        visV = (sh / drawH).coerceIn(0.10f, 1.0f)
        val range = m.scrollRange.coerceIn(0.2f, 1.0f)
        maxTravelU = ((1.0f - visU) * range).coerceAtLeast(0f)
        uStart = (1.0f - visU - maxTravelU) * 0.5f
        vOffset = (1.0f - visV) * 0.5f
    }

    private fun drawCurrent() {
        val d = eglDisplay ?: return
        val c = eglContext ?: return
        val mnt = mount ?: return
        val es = mnt.eglSurface ?: return
        if (!mnt.sc.isValid || texId == 0) return
        if (!EGL14.eglMakeCurrent(d, es, es, c)) return
        renderQuad()
        EGL14.eglSwapBuffers(d, es)
    }

    private fun renderQuad() {
        val rev = meta?.scrollReverse == true
        val t = (if (rev) 1f - currentX else currentX).coerceIn(0f, 1f)
        val uOff = uStart + t * maxTravelU

        GLES20.glViewport(0, 0, screenW, screenH)
        GLES20.glUseProgram(program)
        val pos = GLES20.glGetAttribLocation(program, "aPos")
        val q = quad ?: return
        q.position(0)
        GLES20.glEnableVertexAttribArray(pos)
        GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 0, q)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texId)
        GLES20.glUniform1i(uTex, 0)
        GLES20.glUniform4f(uUvRect, uOff, vOffset, visU, visV)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }

    // ───────────────────────────── 旋转重建 & 亮屏自愈 ─────────────────────────────

    private fun handleDisplayChanged() {
        if (!started) return
        val sz = HookRuntime.wallpaperScreenSize()
        if (sz.width > 0 && sz.height > 0 && (sz.width != screenW || sz.height != screenH)) {
            resizeMountAtomically(sz.width, sz.height)
        }
    }

    private fun resizeMountAtomically(newW: Int, newH: Int) {
        val d = eglDisplay ?: return
        val cfg = eglConfig ?: return
        val ctx = eglContext ?: return
        val old = mount ?: return

        val oldW = screenW
        val oldH = screenH
        screenW = newW
        screenH = newH
        recomputeGeometry()

        var newSc: SurfaceControl? = null
        var newSurface: Surface? = null
        var newEs: EGLSurface? = null
        try {
            val leash = deskLeash() ?: throw IllegalStateException("桌面 leash 不可用")
            newSc = SurfaceControl.Builder()
                .setName("he-scroll-desk")
                .setBufferSize(newW, newH)
                .build()
            layers.track(newSc)
            newSurface = Surface(newSc)
            newEs = EGL14.eglCreateWindowSurface(d, cfg, newSurface, intArrayOf(EGL14.EGL_NONE), 0)
            if (EGL14.eglMakeCurrent(d, newEs, newEs, ctx)) {
                renderQuad()
                EGL14.eglSwapBuffers(d, newEs)
            }
            SurfaceControl.Transaction().use { tx ->
                tx.reparent(newSc, leash)
                tx.setVisibility(newSc, true)
                if (old.sc.isValid) {
                    tx.setVisibility(old.sc, false)
                    tx.reparent(old.sc, null)
                }
                tx.apply()
            }
            runCatching { old.surface.release() }
            old.eglSurface?.let { es -> runCatching { EGL14.eglDestroySurface(d, es) } }
            layers.discard(listOf(old.sc))
            mount = Mount(newSc, newSurface, newEs)
            lastDrawnX = currentX
            attachedLeashSig = WallpaperLeash.signature(javaClass.classLoader)
            log("画布原子重建：${oldW}×$oldH → ${newW}×$newH（visU=${"%.3f".format(visU)}）")
        } catch (t: Throwable) {
            log("画布重建失败：${t.javaClass.simpleName}: ${t.message}")
            screenW = oldW
            screenH = oldH
            recomputeGeometry()
            runCatching { newSurface?.release() }
            newEs?.let { es -> runCatching { EGL14.eglDestroySurface(d, es) } }
            newSc?.let { layers.discard(listOf(it)) }
        }
    }

    private fun refreshInteractive() {
        val ctx = appCtx ?: return
        val pm = ctx.getSystemService(PowerManager::class.java)
        val now = pm?.isInteractive ?: true
        if (now == interactive) return
        interactive = now
        if (now) {
            lastStepAt = 0L
            if (mount?.sc?.isValid != true || isLeashStale()) {
                val k = key
                val slot = sourceSlot
                val c = appCtx
                if (c != null) {
                    stopInternal("层失效")
                    handler?.post {
                        if (runningKey == k && runningSlot == slot) {
                            runCatching { startInternal(c, k, slot); started = true }
                        }
                    }
                }
            }
        }
    }

    private fun registerDisplayListener() {
        if (displayListenerRegistered) return
        runCatching {
            displayManager?.registerDisplayListener(displayListener, handler)
            displayListenerRegistered = true
        }
    }

    private fun unregisterDisplayListener() {
        if (!displayListenerRegistered) return
        runCatching { displayManager?.unregisterDisplayListener(displayListener) }
        displayListenerRegistered = false
    }

    // ───────────────────────────── 资源读取 & 挂载 ─────────────────────────────

    private fun loadTexture(ctx: Context, k: String) {
        val bmp = ctx.contentResolver.openInputStream(
            Uri.parse("content://$AUTHORITY/dynamic/$k/frame/0"),
        )?.use {
            BitmapFactory.decodeStream(
                it, null,
                BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 },
            )
        } ?: throw IllegalStateException("滚动壁纸图片解码失败")
        imgW = bmp.width
        imgH = bmp.height
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0])
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
        bmp.recycle()
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
        texId = t[0]
    }

    private fun readMeta(ctx: Context, key: String): Meta? = runCatching {
        val text = ctx.contentResolver.openInputStream(
            Uri.parse("content://$AUTHORITY/dynamic/$key/meta"),
        )?.bufferedReader()?.use { it.readText() } ?: return null
        val o = JSONObject(text)
        if (o.optString("kind") != "scroll") return null
        Meta(
            scrollRange = o.optDouble("scrollRange", 1.0).toFloat().coerceIn(0.2f, 1.0f),
            scrollReverse = o.optBoolean("scrollReverse", false),
            scrollSmooth = o.optInt("scrollSmooth", 1).coerceIn(0, 2),
            scrollZoom = o.optDouble("scrollZoom", 1.0).toFloat().coerceIn(1.0f, 1.5f),
        )
    }.getOrNull()

    private fun deskLeash(): SurfaceControl? {
        val wmgClass = Class.forName("android.view.WindowManagerGlobal", false, javaClass.classLoader)
        val inst = wmgClass.getMethod("getInstance").invoke(null)
        val gw = wmgClass.getMethod(
            "getWallpaperByShowWhenLocked",
            Int::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
        )
        fun leashOf(locked: Boolean): SurfaceControl? {
            val token = runCatching { gw.invoke(inst, 0, locked) }.getOrNull() ?: return null
            return runCatching { token.javaClass.getMethod("getLeash").invoke(token) as? SurfaceControl }.getOrNull()
        }
        return leashOf(false) ?: leashOf(true)
    }

    private fun attachToLeash(allowFallback: Boolean, finalAttempt: Boolean) {
        val mnt = mount ?: throw IllegalStateException("挂载目标未创建")
        val wmgClass = Class.forName("android.view.WindowManagerGlobal", false, javaClass.classLoader)
        val inst = wmgClass.getMethod("getInstance").invoke(null)
        val gw = wmgClass.getMethod(
            "getWallpaperByShowWhenLocked",
            Int::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
        )
        fun leashOf(locked: Boolean): SurfaceControl? {
            val token = runCatching { gw.invoke(inst, 0, locked) }.getOrNull() ?: return null
            return runCatching { token.javaClass.getMethod("getLeash").invoke(token) as? SurfaceControl }.getOrNull()
        }
        val desk = leashOf(false)
        val lock = leashOf(true)
        val separateLock = WallpaperLeash.hasSeparateLockWallpaper(appCtx)
        val leash = when {
            desk != null -> desk
            lock == null -> throw IllegalStateException("桌面与锁屏壁纸 leash 均未就绪")
            separateLock == true && !finalAttempt -> throw IllegalStateException("桌面壁纸 leash 尚未就绪")
            separateLock == null && !allowFallback && !finalAttempt -> throw IllegalStateException("桌面壁纸 leash 暂未就绪")
            else -> lock
        }
        val tx = SurfaceControl.Transaction()
        tx.reparent(mnt.sc, leash)
        tx.setVisibility(mnt.sc, true)
        layers.mount(tx)
        hasDeskMountLive = true
        attachedLeashSig = WallpaperLeash.signature(javaClass.classLoader)
    }

    private fun attachToLeashWithRetry() {
        var attempt = 0
        while (true) {
            try {
                attachToLeash(allowFallback = attempt >= 4, finalAttempt = attempt >= 23)
                return
            } catch (e: IllegalStateException) {
                if (!layers.acceptingLayers) throw e
                attempt++
                if (attempt >= 24) throw e
                try {
                    Thread.sleep(250L)
                } catch (_: InterruptedException) {
                    throw e
                }
            }
        }
    }

    private fun writeProperty(key: String, value: String) {
        runCatching {
            val m = setPropMethod ?: Class.forName("android.os.SystemProperties")
                .getMethod("set", String::class.java, String::class.java)
                .also { setPropMethod = it }
            m.invoke(null, key, value)
        }
    }

    // ───────────────────────────── 着色器 ─────────────────────────────

    private fun buildProgram(vert: String, frag: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vert)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, frag)
        val p = GLES20.glCreateProgram()
        GLES20.glAttachShader(p, vs)
        GLES20.glAttachShader(p, fs)
        GLES20.glLinkProgram(p)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        val ok = IntArray(1)
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) {
            GLES20.glDeleteProgram(p)
            return 0
        }
        return p
    }

    private fun compileShader(type: Int, src: String): Int {
        val s = GLES20.glCreateShader(type)
        GLES20.glShaderSource(s, src)
        GLES20.glCompileShader(s)
        return s
    }

    private val QUAD = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)

    private const val VERT = """
        attribute vec2 aPos;
        varying vec2 vUv;
        void main() {
            gl_Position = vec4(aPos, 0.0, 1.0);
            vUv = vec2((aPos.x + 1.0) * 0.5, (1.0 - aPos.y) * 0.5);
        }
    """

    private const val FRAG = """
        precision highp float;
        uniform sampler2D uTex;
        uniform vec4 uUvRect;
        varying vec2 vUv;
        void main() {
            vec2 uv = uUvRect.xy + vUv * uUvRect.zw;
            gl_FragColor = texture2D(uTex, uv);
        }
    """
}
