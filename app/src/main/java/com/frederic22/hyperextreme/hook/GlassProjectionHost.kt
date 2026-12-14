package com.frederic22.hyperextreme.hook

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// SystemUI-resident real-time GlassProjection engine (2026-12-14, 0xav10086).
// Visual pipeline, blur pyramid, motion gating and custom switch-angle model adapted from
// GlassProjection / TabFold (MIT License: Copyright (c) 2026 spideytznn and GlassProjection
// contributors; Copyright (c) 2026 6ZLeo and TabFold contributors; inspired by Elijah Semyonov).
//
// Runs directly inside `com.android.systemui` (Uid=1000), requiring zero AccessibilityService,
// zero Wireless ADB and zero Shizuku. Completely orthogonal to HEF's wallpaper chains.

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import com.frederic22.hyperextreme.data.GlassFlag
import java.lang.reflect.Method
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.min

internal object GlassProjectionHost {

    private const val TYPE_FOLD_STATUS = 33171087
    private const val TYPE_DIG_SWITCH = 33171103
    private const val POLL_MS = 350L
    private const val DEFAULT_BUFFER_SIZE = 1260

    private val started = AtomicBoolean(false)
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    @Volatile
    private var config = GlassFlag.Config()

    @Volatile
    private var engine: Engine? = null

    private var fgListenerRegistered = false

    fun start() {
        if (!started.compareAndSet(false, true)) return
        Thread({
            HookRuntime.log("GLASS 轮询线程已启动")
            var lastConfig: GlassFlag.Config? = null
            while (true) {
                try {
                    val next = readConfig()
                    if (next != lastConfig) {
                        val prevActive = lastConfig?.active == true
                        lastConfig = next
                        config = next
                        if (next.active) {
                            val ctx = HookRuntime.appContext()
                            if (ctx != null) {
                                val eng = engine
                                if (eng == null) {
                                    HookRuntime.log(
                                        "GLASS 启动引擎（blur=${next.blurPercent}% start=${next.startAngle}° " +
                                            "stretch=${next.stretchPercent}% hold=${next.holdSeconds}s " +
                                            "global=${next.globalMode} customSwitch=${next.customSwitch} " +
                                            "open=${next.openAngle}° close=${next.closeAngle}°）",
                                    )
                                    val created = Engine(ctx.applicationContext)
                                    engine = created
                                    created.start(next)
                                } else {
                                    eng.updateConfig(next)
                                }
                            } else if (!prevActive) {
                                // Context not ready yet; retry next tick
                                lastConfig = null
                            }
                        } else if (prevActive || engine != null) {
                            HookRuntime.log("GLASS 开关=关 → 停止引擎")
                            stopEngine()
                        }
                    } else if (next.active && engine == null) {
                        // Retry startup once Context becomes available
                        val ctx = HookRuntime.appContext()
                        if (ctx != null) {
                            HookRuntime.log("GLASS Context 就绪 → 启动引擎")
                            val created = Engine(ctx.applicationContext)
                            engine = created
                            created.start(next)
                        }
                    }
                } catch (t: Throwable) {
                    HookRuntime.log("GLASS 轮询异常：${t.javaClass.simpleName}: ${t.message}")
                }
                try {
                    Thread.sleep(POLL_MS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
        }, "he-glass-poll").apply { isDaemon = true }.start()
    }

    private fun stopEngine() {
        val eng = engine
        engine = null
        eng?.stop()
    }

    private fun readConfig(): GlassFlag.Config {
        val active = HookRuntime.systemProperty(GlassFlag.PROP_ACTIVE) == "1"
        if (!active) return GlassFlag.Config(active = false)
        return GlassFlag.Config(
            active = true,
            blurPercent = propInt(GlassFlag.PROP_BLUR, GlassFlag.DEFAULT_BLUR).coerceIn(0, 200),
            startAngle = propInt(GlassFlag.PROP_START_ANGLE, GlassFlag.DEFAULT_START_ANGLE).coerceIn(1, 30),
            stretchPercent = propInt(GlassFlag.PROP_STRETCH, GlassFlag.DEFAULT_STRETCH).coerceIn(0, 125),
            holdSeconds = propInt(GlassFlag.PROP_HOLD_SEC, GlassFlag.DEFAULT_HOLD_SEC).coerceIn(1, 10),
            globalMode = HookRuntime.systemProperty(GlassFlag.PROP_GLOBAL) == "1",
            customSwitch = HookRuntime.systemProperty(GlassFlag.PROP_CUSTOM_SWITCH) == "1",
            openAngle = propInt(GlassFlag.PROP_OPEN_ANGLE, GlassFlag.DEFAULT_OPEN_ANGLE).coerceIn(10, 170),
            closeAngle = propInt(GlassFlag.PROP_CLOSE_ANGLE, GlassFlag.DEFAULT_CLOSE_ANGLE).coerceIn(10, 170),
        )
    }

    private fun propInt(key: String, default: Int): Int =
        HookRuntime.systemProperty(key).toIntOrNull() ?: default

    // ───────────────────────────── Active Engine ─────────────────────────────

    private class Engine(private val ctx: Context) {

        private val running = AtomicBoolean(false)
        private val wakeLock = Object()
        private var wakeVersion = 0L

        @Volatile
        private var cfg = GlassFlag.Config(active = true)

        @Volatile
        private var screenOn = true

        @Volatile
        private var screenWidth = 1080

        @Volatile
        private var screenHeight = 2520

        @Volatile
        private var displayRotation = Surface.ROTATION_0

        @Volatile
        private var displayOn = true

        @Volatile
        private var innerDisplay = false

        @Volatile
        private var sceneStartedAt = SystemClock.uptimeMillis()

        @Volatile
        private var pose = GlassFoldPose(physicalSensor = false, contactSupported = false)

        private val outputSurfaceRef = AtomicReference<Surface?>(null)
        @Volatile
        private var surfaceGen = 0

        private var sensorThread: HandlerThread? = null
        private var sensorHandler: Handler? = null
        private var sensorManager: SensorManager? = null
        private var displayManager: DisplayManager? = null
        private var powerManager: PowerManager? = null
        private var sensorsRegistered = false

        private var wm: WindowManager? = null
        private var overlayView: SurfaceView? = null
        private var blackoutControl: SurfaceControl? = null
        private var blackoutBitmap: Bitmap? = null
        @Volatile
        private var blackoutVisible = false
        private val blackoutLock = Any()
        private var screenReceiver: BroadcastReceiver? = null
        private var renderThread: Thread? = null

        private val bufferSize: Int = computeBufferSize()

        // DeviceStateManagerGlobal reflection for optional custom switch angles
        private var dsmGlobal: Any? = null
        private var dsmRequest: Method? = null
        private var dsmCancel: Method? = null
        private var dsmBuilderMethod: Method? = null
        private var dsmAvailable = false
        private val earlyModel = GlassEarlyDisplayModel()
        @Volatile
        private var activeDeviceState = -1
        private var lastSwitchCheckAt = 0L
        private var lastPanelSwitchAt = 0L

        private val sensorListener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                val sensor = event.sensor ?: return
                val ts = event.timestamp
                when (sensor.type) {
                    Sensor.TYPE_HINGE_ANGLE -> {
                        val a = event.values.getOrNull(0) ?: return
                        pose = pose.withAngle(a, ts)
                        updateCustomSwitchIfNeeded()
                        wake()
                    }
                    TYPE_FOLD_STATUS -> {
                        pose = pose.withFoldEvent(event.values, ts)
                        updateCustomSwitchIfNeeded()
                        wake()
                    }
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }

        private val displayListener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                if (displayId != Display.DEFAULT_DISPLAY) return
                refreshDisplayGeometry()
                wake()
            }
        }

        private val fgListener: (Int) -> Unit = {
            updateCustomSwitchIfNeeded()
            wake()
        }

        fun start(initial: GlassFlag.Config) {
            if (!running.compareAndSet(false, true)) return
            cfg = initial
            sensorManager = ctx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
            displayManager = ctx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            powerManager = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
            screenOn = runCatching { powerManager?.isInteractive != false }.getOrDefault(true)
            refreshDisplayGeometry()
            initDeviceStateReflection()

            val st = HandlerThread("he-glass-sensor").apply { isDaemon = true; start() }
            sensorThread = st
            val sh = Handler(st.looper)
            sensorHandler = sh

            runCatching { displayManager?.registerDisplayListener(displayListener, sh) }

            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    when (intent?.action) {
                        Intent.ACTION_SCREEN_ON -> {
                            screenOn = true
                            refreshDisplayGeometry()
                            sh.post { registerSensors() }
                            wake()
                        }
                        Intent.ACTION_SCREEN_OFF -> {
                            screenOn = false
                            setBlackoutVisible(false)
                            sh.post {
                                unregisterSensors()
                                cancelDeviceStateOverride("screen_off")
                            }
                            wake()
                        }
                    }
                }
            }
            screenReceiver = receiver
            runCatching {
                if (Build.VERSION.SDK_INT >= 33) {
                    ctx.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
                } else {
                    @Suppress("DEPRECATION")
                    ctx.registerReceiver(receiver, filter)
                }
            }

            if (!fgListenerRegistered) {
                fgListenerRegistered = true
                ForegroundGate.addListener { zone ->
                    engine?.fgListener?.invoke(zone)
                }
            }

            if (screenOn) {
                sh.post { registerSensors() }
            }

            mainHandler.post { attachOverlayWindow() }

            val rt = Thread({ renderLoop() }, "he-glass-gpu").apply { isDaemon = true }
            renderThread = rt
            rt.start()
        }

        fun updateConfig(next: GlassFlag.Config) {
            val prevSwitch = cfg.customSwitch
            cfg = next
            if (prevSwitch && !next.customSwitch) {
                sensorHandler?.post { cancelDeviceStateOverride("disabled") }
            } else if (next.customSwitch) {
                sensorHandler?.post { updateCustomSwitchIfNeeded() }
            }
            wake()
        }

        fun stop() {
            if (!running.compareAndSet(true, false)) return
            wake()
            runCatching { screenReceiver?.let { ctx.unregisterReceiver(it) } }
            screenReceiver = null
            runCatching { displayManager?.unregisterDisplayListener(displayListener) }
            sensorHandler?.post {
                unregisterSensors()
                cancelDeviceStateOverride("stop")
            }
            mainHandler.post { detachOverlayWindow() }
            runCatching { renderThread?.join(1500) }
            renderThread = null
            runCatching { sensorThread?.quitSafely() }
            sensorThread = null
            sensorHandler = null
            HookRuntime.log("GLASS 引擎已停止")
        }

        private fun wake() {
            synchronized(wakeLock) {
                wakeVersion++
                wakeLock.notifyAll()
            }
        }

        private fun awaitWake(observed: Long, timeoutMs: Long) {
            synchronized(wakeLock) {
                if (wakeVersion != observed || !running.get()) return
                try {
                    wakeLock.wait(timeoutMs.coerceAtLeast(1L))
                } catch (_: InterruptedException) {
                }
            }
        }

        private fun computeBufferSize(): Int {
            val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val d = dm?.getDisplay(Display.DEFAULT_DISPLAY)
            val pt = Point()
            if (d != null) {
                @Suppress("DEPRECATION")
                d.getRealSize(pt)
                val maxEdge = max(pt.x, pt.y)
                if (maxEdge >= 2000) return (maxEdge / 2).coerceIn(1080, 1280)
            }
            return DEFAULT_BUFFER_SIZE
        }

        private fun refreshDisplayGeometry() {
            val d = displayManager?.getDisplay(Display.DEFAULT_DISPLAY) ?: return
            val pt = Point()
            @Suppress("DEPRECATION")
            d.getRealSize(pt)
            val w = pt.x
            val h = pt.y
            val rot = d.rotation
            val stateOn = d.state == Display.STATE_ON
            val inner = min(w, h) >= 1500
            val changed = w != screenWidth || h != screenHeight || rot != displayRotation || inner != innerDisplay
            screenWidth = w
            screenHeight = h
            displayRotation = rot
            displayOn = stateOn
            if (changed) {
                innerDisplay = inner
                sceneStartedAt = SystemClock.uptimeMillis()
                HookRuntime.log("GLASS 几何变化：${w}×${h} rot=$rot inner=$inner stateOn=$stateOn")
            }
        }

        private fun registerSensors() {
            if (!running.get() || sensorsRegistered) return
            val sm = sensorManager ?: return
            val sh = sensorHandler ?: return
            val hingeCandidates = runCatching { sm.getSensorList(Sensor.TYPE_HINGE_ANGLE) }.getOrNull().orEmpty()
            val hinge = hingeCandidates.firstOrNull { !it.isWakeUpSensor }
                ?: sm.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE)
            val foldCandidates = runCatching { sm.getSensorList(TYPE_FOLD_STATUS) }.getOrNull().orEmpty()
            val foldSensor = foldCandidates.firstOrNull { !it.isWakeUpSensor } ?: foldCandidates.firstOrNull()
            pose = GlassFoldPose(
                physicalSensor = foldSensor != null,
                contactSupported = foldSensor != null,
            )
            var okHinge = false
            var okFold = false
            if (hinge != null) {
                okHinge = sm.registerListener(sensorListener, hinge, 20_000, sh)
            }
            if (foldSensor != null) {
                okFold = sm.registerListener(sensorListener, foldSensor, SensorManager.SENSOR_DELAY_NORMAL, sh)
            }
            sensorsRegistered = okHinge || okFold
            HookRuntime.log(
                "GLASS 传感器注册：hinge=$okHinge(${hinge?.name ?: "none"}) " +
                    "fold_status=$okFold(${foldSensor?.name ?: "none"})",
            )
            // One-shot diagnostic read of akmhallswitch if present (unregisters after 1st sample)
            val digSensor = runCatching { sm.getDefaultSensor(TYPE_DIG_SWITCH) }.getOrNull()
            if (digSensor != null) {
                val once = object : SensorEventListener {
                    override fun onSensorChanged(ev: SensorEvent) {
                        runCatching { sm.unregisterListener(this) }
                        val vals = ev.values.take(10).joinToString(",") { "%.1f".format(it) }
                        HookRuntime.log("GLASS digswitch(${digSensor.name}) len=${ev.values.size} vals=[$vals]")
                    }
                    override fun onAccuracyChanged(s: Sensor?, a: Int) = Unit
                }
                runCatching { sm.registerListener(once, digSensor, 20_000, sh) }
            }
        }

        private fun unregisterSensors() {
            if (!sensorsRegistered) return
            runCatching { sensorManager?.unregisterListener(sensorListener) }
            sensorsRegistered = false
        }

        /**
         * 交互态与场景门控：只认真正亮灭屏（[screenOn] / `PowerManager.isInteractive`），
         * **不认**切屏过渡期短暂闪烁的 `Display.STATE_OFF`（[displayOn]）。
         * 否则自定义切屏刚发出 `requestState(0/2)` 后 ~70ms 面板断电瞬间会被误判为
         * `allowed=false` → 立即 `cancelStateRequest()`，引发 1916×2160 ↔ 1080×2520 高频震荡并打乱桌面布局。
         */
        private fun isInteractiveScope(c: GlassFlag.Config): Boolean {
            if (!screenOn) return false
            if (c.globalMode) return true
            return ForegroundGate.zone != ForegroundGate.APP
        }

        private fun isRenderAllowed(c: GlassFlag.Config, fadeActive: Boolean): Boolean {
            if (!isInteractiveScope(c)) return false
            return displayOn || fadeActive
        }

        // ─────────────────────── Overlay Window (Main Thread) ───────────────────────

        private fun attachOverlayWindow() {
            if (!running.get() || overlayView != null) return
            val windowManager = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            if (windowManager == null) {
                HookRuntime.log("GLASS 无法获取 WindowManager")
                return
            }
            wm = windowManager
            val sv = SurfaceView(ctx)
            sv.setBackgroundColor(android.graphics.Color.TRANSPARENT)
            sv.setZOrderOnTop(true)
            sv.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            if (Build.VERSION.SDK_INT >= 34) {
                runCatching { sv.setSurfaceLifecycle(SurfaceView.SURFACE_LIFECYCLE_FOLLOWS_ATTACHMENT) }
            }
            sv.holder.setFormat(PixelFormat.TRANSLUCENT)
            sv.holder.setFixedSize(bufferSize, bufferSize)
            sv.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    runCatching {
                        holder.surface.setFrameRate(120f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                    }
                    applySkipScreenshot(sv, "surfaceCreated")
                    mainHandler.postDelayed({ if (overlayView === sv) applySkipScreenshot(sv, "delayed") }, 150L)
                    outputSurfaceRef.set(holder.surface)
                    surfaceGen++
                    wake()
                }

                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                    applySkipScreenshot(sv, "surfaceChanged")
                    outputSurfaceRef.set(holder.surface)
                    wake()
                }

                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    outputSurfaceRef.set(null)
                    surfaceGen++
                    wake()
                }
            })

            val candidateTypes = intArrayOf(
                2026, // TYPE_DISPLAY_OVERLAY
                2015, // TYPE_SECURE_SYSTEM_OVERLAY
                2024, // TYPE_NAVIGATION_BAR_PANEL
            )
            var attachedType = -1
            for (type in candidateTypes) {
                val lp = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    type,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    PixelFormat.TRANSLUCENT,
                ).apply {
                    gravity = Gravity.TOP or Gravity.START
                    title = "he-glass-projection"
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    preferredRefreshRate = 120f
                    runCatching { fitInsetsTypes = 0 }
                    // 标记为可信系统覆盖层：防止 Android 12+ Untrusted Touch Occlusion 拦截下层
                    // 全面屏手势（GestureStubLeft/Right/Home，uid=10140）与第三方应用触控。
                    runCatching {
                        WindowManager.LayoutParams::class.java
                            .getMethod("setTrustedOverlay")
                            .invoke(this)
                    }
                }
                val ok = runCatching { windowManager.addView(sv, lp) }.isSuccess
                if (ok) {
                    attachedType = type
                    break
                }
            }
            if (attachedType < 0) {
                HookRuntime.log("GLASS 无法挂载覆盖窗口（全部窗口类型均失败）")
                return
            }
            overlayView = sv
            HookRuntime.log("GLASS 覆盖窗口已挂载（type=$attachedType buffer=${bufferSize}×${bufferSize}）")
        }

        private fun detachOverlayWindow() {
            destroyBlackoutControl()
            val sv = overlayView ?: return
            overlayView = null
            outputSurfaceRef.set(null)
            surfaceGen++
            runCatching { wm?.removeViewImmediate(sv) }
            wm = null
        }

        private fun ensureBlackoutControl(rootSc: SurfaceControl, viewSc: SurfaceControl?, setSkip: Method?, setTrusted: Method?) {
            synchronized(blackoutLock) {
                if (blackoutControl != null && blackoutControl!!.isValid) {
                    if (viewSc != null && viewSc.isValid) {
                        runCatching {
                            SurfaceControl.Transaction().use { tx ->
                                SurfaceControl.Transaction::class.java
                                    .getMethod("setRelativeLayer", SurfaceControl::class.java, SurfaceControl::class.java, Int::class.javaPrimitiveType)
                                    .invoke(tx, blackoutControl, viewSc, -1)
                                tx.apply()
                            }
                        }
                    }
                    return
                }
                destroyBlackoutLocked()
                runCatching {
                    val pixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                    pixel.eraseColor(Color.BLACK)
                    val hw = pixel.copy(Bitmap.Config.HARDWARE, false)
                    pixel.recycle()
                    if (hw == null) return
                    val sc = SurfaceControl.Builder()
                        .setName("he-glass-blackout")
                        .setParent(rootSc)
                        .setBufferSize(1, 1)
                        .setOpaque(true)
                        .setHidden(true)
                        .build()
                    hw.hardwareBuffer.use { hb ->
                        SurfaceControl.Transaction().use { tx ->
                            tx.setBuffer(sc, hb)
                            tx.setScale(sc, 2600f, 2600f)
                            tx.setPosition(sc, 0f, 0f)
                            if (viewSc != null && viewSc.isValid) {
                                runCatching {
                                    SurfaceControl.Transaction::class.java
                                        .getMethod("setRelativeLayer", SurfaceControl::class.java, SurfaceControl::class.java, Int::class.javaPrimitiveType)
                                        .invoke(tx, sc, viewSc, -1)
                                }
                            } else {
                                tx.setLayer(sc, -1)
                            }
                            setSkip?.invoke(tx, sc, true)
                            setTrusted?.invoke(tx, sc, true)
                            tx.apply()
                        }
                    }
                    blackoutBitmap = hw
                    blackoutControl = sc
                    blackoutVisible = false
                    HookRuntime.log("GLASS 黑底层 he-glass-blackout 已就绪")
                }.onFailure {
                    HookRuntime.log("GLASS 黑底层创建失败：${it.javaClass.simpleName}: ${it.message}")
                    destroyBlackoutLocked()
                }
            }
        }

        private fun setBlackoutVisible(visible: Boolean) {
            if (blackoutVisible == visible) return
            synchronized(blackoutLock) {
                val sc = blackoutControl
                if (sc == null || !sc.isValid) {
                    blackoutVisible = false
                    return
                }
                if (blackoutVisible == visible) return
                runCatching {
                    SurfaceControl.Transaction().use { tx ->
                        tx.setVisibility(sc, visible)
                        tx.apply()
                    }
                    blackoutVisible = visible
                }
            }
        }

        private fun destroyBlackoutControl() {
            synchronized(blackoutLock) { destroyBlackoutLocked() }
        }

        private fun destroyBlackoutLocked() {
            blackoutVisible = false
            val sc = blackoutControl
            blackoutControl = null
            if (sc != null) {
                runCatching {
                    if (sc.isValid) {
                        SurfaceControl.Transaction().use { tx ->
                            tx.setVisibility(sc, false)
                            tx.reparent(sc, null)
                            tx.apply()
                        }
                    }
                    sc.release()
                }
            }
            val bmp = blackoutBitmap
            blackoutBitmap = null
            runCatching { if (bmp != null && !bmp.isRecycled) bmp.recycle() }
        }

        private fun applySkipScreenshot(sv: SurfaceView, tag: String) {
            val setSkip = runCatching {
                SurfaceControl.Transaction::class.java.getMethod(
                    "setSkipScreenshot",
                    SurfaceControl::class.java,
                    Boolean::class.javaPrimitiveType,
                )
            }.getOrNull()
            val setTrusted = runCatching {
                SurfaceControl.Transaction::class.java.getMethod(
                    "setTrustedOverlay",
                    SurfaceControl::class.java,
                    Boolean::class.javaPrimitiveType,
                )
            }.getOrNull()
            var okView = false
            var okRoot = false
            var trustView = false
            var trustRoot = false
            runCatching {
                SurfaceControl.Transaction().use { tx ->
                    val vsc = sv.surfaceControl
                    if (vsc != null && vsc.isValid) {
                        if (setSkip != null) {
                            setSkip.invoke(tx, vsc, true)
                            okView = true
                        }
                        if (setTrusted != null) {
                            setTrusted.invoke(tx, vsc, true)
                            trustView = true
                        }
                    }
                    val rootSc = runCatching {
                        val vri = View::class.java.getMethod("getViewRootImpl").invoke(sv)
                        vri?.javaClass?.getMethod("getSurfaceControl")?.invoke(vri) as? SurfaceControl
                    }.getOrNull()
                    if (rootSc != null && rootSc.isValid) {
                        if (setSkip != null) {
                            setSkip.invoke(tx, rootSc, true)
                            okRoot = true
                        }
                        if (setTrusted != null) {
                            setTrusted.invoke(tx, rootSc, true)
                            trustRoot = true
                        }
                    }
                    if (okView || okRoot || trustView || trustRoot) tx.apply()
                    if (rootSc != null && rootSc.isValid) {
                        ensureBlackoutControl(rootSc, vsc, setSkip, setTrusted)
                    }
                }
            }.onFailure {
                HookRuntime.log("GLASS setSkipScreenshot/Trusted 异常（$tag）：${it.javaClass.simpleName}: ${it.message}")
            }
            if (tag == "surfaceCreated" || tag == "delayed") {
                HookRuntime.log(
                    "GLASS layerFlags($tag): skipView=$okView skipRoot=$okRoot trustView=$trustView trustRoot=$trustRoot",
                )
            }
        }

        // ─────────────────────── Custom Switch Angle ───────────────────────

        private fun initDeviceStateReflection() {
            runCatching {
                val gCls = Class.forName("android.hardware.devicestate.DeviceStateManagerGlobal")
                val reqCls = Class.forName("android.hardware.devicestate.DeviceStateRequest")
                val cbCls = Class.forName("android.hardware.devicestate.DeviceStateRequest\$Callback")
                dsmGlobal = gCls.getMethod("getInstance").invoke(null)
                dsmCancel = gCls.getMethod("cancelStateRequest")
                dsmRequest = gCls.getMethod(
                    "requestState",
                    reqCls,
                    java.util.concurrent.Executor::class.java,
                    cbCls,
                )
                dsmBuilderMethod = reqCls.getMethod("newBuilder", Int::class.javaPrimitiveType)
                dsmAvailable = dsmGlobal != null && dsmCancel != null && dsmRequest != null && dsmBuilderMethod != null
                HookRuntime.log("GLASS DeviceState 反射=${dsmAvailable}")
            }.onFailure {
                dsmAvailable = false
                HookRuntime.log("GLASS DeviceState 反射失败：${it.javaClass.simpleName}: ${it.message}")
            }
        }

        private fun updateCustomSwitchIfNeeded() {
            val c = cfg
            if (!c.customSwitch || !dsmAvailable) {
                if (activeDeviceState >= 0) cancelDeviceStateOverride("off")
                return
            }
            val now = SystemClock.uptimeMillis()
            if (now - lastSwitchCheckAt < 30L) return
            lastSwitchCheckAt = now

            earlyModel.configure(c.openAngle, c.closeAngle)
            val allowed = running.get() && isInteractiveScope(c)
            val next = earlyModel.update(pose.angle(), allowed, innerDisplay)
            if (next != activeDeviceState) {
                // 0 ↔ 2 面板切换之间加 450ms 冷却防抖，避免快速来回微晃打爆 DisplayManager / Launcher；
                // 释放覆写（next < 0，如 ≤3°、≥175°、灭屏、退回普通应用）不受冷却限制，立刻放行。
                val isPanelFlip = activeDeviceState >= 0 && next >= 0
                if (isPanelFlip && now - lastPanelSwitchAt < 450L) return
                applyDeviceState(next, pose.angle(), allowed)
                if (next >= 0) lastPanelSwitchAt = now
            }
        }

        private fun applyDeviceState(next: Int, angle: Float, allowed: Boolean) {
            val g = dsmGlobal ?: return
            runCatching {
                if (next < 0) {
                    dsmCancel?.invoke(g)
                } else {
                    val builder = dsmBuilderMethod?.invoke(null, next)
                    val req = builder?.javaClass?.getMethod("build")?.invoke(builder)
                    dsmRequest?.invoke(g, req, null, null)
                }
                HookRuntime.log("GLASS 切屏状态：$activeDeviceState → $next（angle=$angle allowed=$allowed）")
                activeDeviceState = next
            }.onFailure {
                HookRuntime.log("GLASS 切屏请求异常（state=$next）：${it.javaClass.simpleName}: ${it.message}")
            }
        }

        private fun cancelDeviceStateOverride(reason: String) {
            earlyModel.reset()
            if (activeDeviceState < 0) return
            val g = dsmGlobal ?: return
            runCatching { dsmCancel?.invoke(g) }
            HookRuntime.log("GLASS 释放切屏覆写（原=$activeDeviceState reason=$reason）")
            activeDeviceState = -1
        }

        // ─────────────────────── GPU Render Loop ───────────────────────

        private fun createMirrorVirtualDisplay(inputSurface: Surface): VirtualDisplay? {
            // Path 1: hidden static DisplayManager.createVirtualDisplay(name, w, h, displayIdToMirror, surface)
            val staticAttempt = runCatching {
                val m = DisplayManager::class.java.getMethod(
                    "createVirtualDisplay",
                    String::class.java,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Surface::class.java,
                )
                m.invoke(null, "he-glass-mirror", bufferSize, bufferSize, 0, inputSurface) as? VirtualDisplay
            }
            staticAttempt.getOrNull()?.let { vd ->
                HookRuntime.log("GLASS VirtualDisplay 创建成功（static 5-arg ${bufferSize}×${bufferSize}）")
                return vd
            }
            val err1 = staticAttempt.exceptionOrNull()
            HookRuntime.log(
                "GLASS static createVirtualDisplay 失败：${err1?.javaClass?.simpleName}: " +
                    "${err1?.cause?.message ?: err1?.message} → 尝试实例接口",
            )

            // Path 2: DisplayManager instance createVirtualDisplay with AUTO_MIRROR
            val dm = displayManager ?: return null
            val dpi = ctx.resources.displayMetrics.densityDpi.coerceAtLeast(160)
            val instAttempt = runCatching {
                dm.createVirtualDisplay(
                    "he-glass-mirror",
                    bufferSize,
                    bufferSize,
                    dpi,
                    inputSurface,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                )
            }
            instAttempt.getOrNull()?.let { vd ->
                HookRuntime.log("GLASS VirtualDisplay 创建成功（AUTO_MIRROR ${bufferSize}×${bufferSize}）")
                return vd
            }
            val err2 = instAttempt.exceptionOrNull()
            HookRuntime.log(
                "GLASS AUTO_MIRROR createVirtualDisplay 失败：${err2?.javaClass?.simpleName}: " +
                    "${err2?.cause?.message ?: err2?.message}",
            )
            return null
        }

        private fun renderLoop() {
            var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
            var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
            var eglConfig: EGLConfig? = null
            var eglWindow: EGLSurface = EGL14.EGL_NO_SURFACE
            var boundSurfaceGen = -1

            var program = 0
            var pyramid: GlassBlurPyramid? = null
            var mirror: VirtualDisplay? = null
            var inputSurface: Surface? = null
            var surfaceTexture: SurfaceTexture? = null
            var oesTex = 0
            val sourceReady = AtomicBoolean(false)

            try {
                // Wait for first valid output Surface
                while (running.get() && outputSurfaceRef.get()?.isValid != true) {
                    awaitWake(wakeVersion, 100L)
                }
                if (!running.get()) return

                eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
                val ver = IntArray(2)
                if (!EGL14.eglInitialize(eglDisplay, ver, 0, ver, 1)) {
                    throw IllegalStateException("eglInitialize failed")
                }
                val configs = arrayOfNulls<EGLConfig>(1)
                val num = IntArray(1)
                EGL14.eglChooseConfig(
                    eglDisplay,
                    intArrayOf(
                        EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                        EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                        EGL14.EGL_RED_SIZE, 8,
                        EGL14.EGL_GREEN_SIZE, 8,
                        EGL14.EGL_BLUE_SIZE, 8,
                        EGL14.EGL_ALPHA_SIZE, 8,
                        EGL14.EGL_NONE,
                    ),
                    0, configs, 0, 1, num, 0,
                )
                eglConfig = configs[0] ?: throw IllegalStateException("No EGLConfig")
                eglContext = EGL14.eglCreateContext(
                    eglDisplay,
                    eglConfig,
                    EGL14.EGL_NO_CONTEXT,
                    intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE),
                    0,
                )
                val firstSurface = outputSurfaceRef.get() ?: return
                boundSurfaceGen = surfaceGen
                eglWindow = EGL14.eglCreateWindowSurface(
                    eglDisplay, eglConfig, firstSurface, intArrayOf(EGL14.EGL_NONE), 0,
                )
                if (!EGL14.eglMakeCurrent(eglDisplay, eglWindow, eglWindow, eglContext)) {
                    throw IllegalStateException("eglMakeCurrent failed")
                }

                program = GlassBlurPyramid.buildProgram(GlassBlurPyramid.FOLD_FRAG)
                val uTilt = GLES20.glGetUniformLocation(program, "tilt")
                val uCrop = GLES20.glGetUniformLocation(program, "crop")
                val uInner = GLES20.glGetUniformLocation(program, "inner")
                val uTurn = GLES20.glGetUniformLocation(program, "turn")
                val uOpacity = GLES20.glGetUniformLocation(program, "opacity")
                val uStrength = GLES20.glGetUniformLocation(program, "blurStrength")
                val uScreen = GLES20.glGetUniformLocation(program, "screen")
                val uDarkness = GLES20.glGetUniformLocation(program, "screenDarkness")
                val uFade = GLES20.glGetUniformLocation(program, "screenFadeActive")

                val textures = IntArray(1)
                GLES20.glGenTextures(1, textures, 0)
                oesTex = textures[0]
                GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
                GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

                surfaceTexture = SurfaceTexture(oesTex).apply {
                    setDefaultBufferSize(bufferSize, bufferSize)
                    setOnFrameAvailableListener({
                        sourceReady.set(true)
                        wake()
                    }, mainHandler)
                }
                inputSurface = Surface(surfaceTexture)
                mirror = createMirrorVirtualDisplay(inputSurface)
                if (mirror == null) {
                    HookRuntime.log("GLASS 无法创建实时镜像，渲染线程退出")
                    return
                }
                // Start detached until projection actually becomes visible (0 idle GPU cost)
                mirror.surface = null
                var sourceAttached = false

                val vertices = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
                vertices.put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0)
                pyramid = GlassBlurPyramid(bufferSize, vertices)

                GLES20.glUseProgram(program)
                // MATCH_PARENT SurfaceView stretches fixed bufferSize×bufferSize to screen -> canvasSize = 0
                GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "canvasSize"), 0f)
                GLES20.glUniform1f(
                    GLES20.glGetUniformLocation(program, "spillFraction"),
                    GlassProjectionMath.INNER_SPILL_FRACTION,
                )
                GLES20.glUniform1f(
                    GLES20.glGetUniformLocation(program, "hingeDistanceFraction"),
                    GlassProjectionMath.OUTER_HINGE_DISTANCE_FRACTION,
                )
                GLES20.glViewport(0, 0, bufferSize, bufferSize)

                val texMatrix = FloatArray(16)
                var hasTexture = false
                var previousGeometry = ""
                var pyramidGeometry = ""

                val angleMotion = GlassAngleMotion()
                val entrance = GlassEntrance()
                val holdGate = GlassFoldHoldGate()
                val returnMotion = GlassFoldReturnMotion()
                val screenFade = GlassScreenFade()
                val coverLayout = GlassCoverLayoutReady()
                val idleGate = GlassRenderIdleGate()
                val drawGate = GlassRenderDrawGate()
                var wasHeld = false
                var firstActiveLogged = false

                // Clear initial surface transparent once
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                GLES20.glClearColor(0f, 0f, 0f, 0f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                EGL14.eglSwapBuffers(eglDisplay, eglWindow)

                HookRuntime.log("GLASS 渲染管线就绪（buffer=${bufferSize}×${bufferSize}，初始空闲待命）")

                while (running.get()) {
                    val observedWake = wakeVersion
                    val now = SystemClock.uptimeMillis()

                    // Handle output Surface recreation if WindowManager recreated it
                    val currentGen = surfaceGen
                    if (currentGen != boundSurfaceGen) {
                        val s = outputSurfaceRef.get()
                        if (eglWindow != EGL14.EGL_NO_SURFACE) {
                            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                            EGL14.eglDestroySurface(eglDisplay, eglWindow)
                            eglWindow = EGL14.EGL_NO_SURFACE
                        }
                        if (s == null || !s.isValid) {
                            if (sourceAttached) {
                                mirror.surface = null
                                sourceAttached = false
                            }
                            awaitWake(observedWake, 100L)
                            continue
                        }
                        eglWindow = EGL14.eglCreateWindowSurface(
                            eglDisplay, eglConfig, s, intArrayOf(EGL14.EGL_NONE), 0,
                        )
                        if (!EGL14.eglMakeCurrent(eglDisplay, eglWindow, eglWindow, eglContext)) {
                            throw IllegalStateException("eglMakeCurrent rebound failed")
                        }
                        boundSurfaceGen = currentGen
                        pyramidGeometry = ""
                        idleGate.reset()
                        drawGate.reset()
                    }

                    val c = cfg
                    val interactiveAllowed = isInteractiveScope(c)
                    val p = pose
                    val inner = innerDisplay
                    val sw = screenWidth
                    val sh = screenHeight
                    val rot = displayRotation

                    if (sw <= 0 || sh <= 0) {
                        awaitWake(observedWake, 100L)
                        continue
                    }

                    val rawAngle = p.angle()
                    val fullyOpened = p.fullyOpened()
                    val allowed = isRenderAllowed(c, screenFade.active())
                    val poseBlocked = p.blocksProjection() || !allowed
                    val physicallyBlocked = GlassAngleMotion.hardBlocked(poseBlocked, fullyOpened, inner)

                    val geomKey = "${sw}x${sh}:$rot:$inner"
                    val sceneChanged = geomKey != previousGeometry
                    if (sceneChanged) previousGeometry = geomKey

                    val eased = angleMotion.update(now, rawAngle, inner, poseBlocked, fullyOpened, sceneChanged)
                    val startAngle = c.startAngle
                    val tilt = GlassProjectionMath.effectTilt(eased, inner, startAngle, physicallyBlocked)
                    val endpoint = GlassProjectionMath.endpointOpacity(eased, inner, startAngle, physicallyBlocked)
                    val visible = GlassProjectionMath.endpointOpacity(
                        if (inner) eased else rawAngle, inner, startAngle, physicallyBlocked,
                    ) > 0f

                    holdGate.configure(c.holdSeconds, startAngle)
                    val held = if (fullyOpened && inner) {
                        wasHeld
                    } else {
                        holdGate.update(now, rawAngle, interactiveAllowed && !p.blocksProjection())
                    }
                    wasHeld = held

                    screenFade.configure(c.openAngle, c.closeAngle)
                    screenFade.update(now, rawAngle, inner, c.customSwitch && interactiveAllowed, held)
                    val coverToken = screenFade.token()
                    val fadeActive = screenFade.active()
                    val darkness = screenFade.darkness()
                    setBlackoutVisible(screenFade.backing())

                    val sourceChanged = sourceReady.getAndSet(false)
                    val coverReady = coverLayout.update(
                        now = now,
                        nextToken = coverToken,
                        started = screenFade.startedAt(),
                        geometry = "${sw}x${sh}:$rot",
                        on = displayOn,
                        valid = sw > 0 && sh > 0,
                        fresh = sourceChanged,
                        minimumWait = if (inner) 120L else 450L,
                    )
                    val waitingForCover = coverToken != 0L && !coverReady
                    val entry = when {
                        waitingForCover -> {
                            entrance.update(now, false, false)
                            0f
                        }
                        coverReady -> entrance.update(now, visible, true, now - 180L, if (inner) 180 else 80)
                        else -> entrance.update(now, visible, sceneChanged, sceneStartedAt, if (inner) 180 else 80)
                    }

                    val amount = returnMotion.update(now, held, physicallyBlocked)
                    val motion = GlassProjectionMath.onsetMotion(endpoint, entry) * amount
                    val finalTilt = tilt * motion
                    val opacity = if (waitingForCover) {
                        0f
                    } else {
                        GlassProjectionMath.onsetOpacity(endpoint) * GlassFoldReturnMotion.coverage(amount)
                    }

                    val idle = idleGate.update(now, opacity > 0f, fadeActive || coverToken != 0L, sceneChanged)
                    if (idle) {
                        setBlackoutVisible(false)
                        if (idleGate.clearFrame) {
                            drawGate.reset()
                            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                            GLES20.glClearColor(0f, 0f, 0f, 0f)
                            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                            EGL14.eglSwapBuffers(eglDisplay, eglWindow)
                        }
                        if (sourceAttached && idleGate.detach(now)) {
                            mirror.surface = null
                            sourceAttached = false
                            hasTexture = false
                        }
                        awaitWake(observedWake, if (sourceAttached) 20L else 250L)
                        continue
                    }

                    if (!firstActiveLogged) {
                        firstActiveLogged = true
                        HookRuntime.log(
                            "GLASS 首次激活渲染（${sw}×${sh} rot=$rot inner=$inner angle=$rawAngle eased=$eased）",
                        )
                    }

                    var consumedSource = sourceChanged
                    if (!sourceAttached) {
                        GLES20.glActiveTexture(GLES20.GL_TEXTURE7)
                        runCatching { surfaceTexture.updateTexImage() }
                        sourceReady.set(false)
                        consumedSource = false
                        hasTexture = false
                        mirror.surface = inputSurface
                        sourceAttached = true
                    }

                    if (consumedSource) {
                        GLES20.glActiveTexture(GLES20.GL_TEXTURE7)
                        surfaceTexture.updateTexImage()
                        surfaceTexture.getTransformMatrix(texMatrix)
                        hasTexture = true
                    }
                    if (!hasTexture) {
                        // 等待新画面期间如果正在切屏黑底，直接画纯黑帧并继续等待源帧
                        if (darkness > 0.999f) {
                            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                            GLES20.glClearColor(0f, 0f, 0f, 1f)
                            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                            EGL14.eglSwapBuffers(eglDisplay, eglWindow)
                        }
                        awaitWake(observedWake, 8L)
                        continue
                    }

                    val turn = GlassProjectionMath.turn(inner, rot, sw, sh)
                    val sourceGeomKey = "${sw}x${sh}:$turn"
                    val crop = GlassProjectionMath.cropFraction(eased, inner, c.stretchPercent) * motion
                    val strength = (c.blurPercent / 100f).coerceIn(0f, 2f)

                    if (!drawGate.draw(
                            consumedSource, sceneChanged || coverReady,
                            sw, sh, turn, inner, fadeActive,
                            finalTilt, crop, opacity, darkness, strength,
                        )
                    ) {
                        awaitWake(observedWake, 8L)
                        continue
                    }

                    if (consumedSource || sourceGeomKey != pyramidGeometry) {
                        pyramid.update(oesTex, texMatrix, sw, sh, turn)
                        pyramid.bind(program, bufferSize, bufferSize)
                        pyramidGeometry = sourceGeomKey
                    }

                    if (drawGate.parametersChanged) {
                        GLES20.glUniform1f(uTilt, Math.toRadians(finalTilt.toDouble()).toFloat())
                        GLES20.glUniform1f(uCrop, crop)
                        GLES20.glUniform1f(uInner, if (inner) 1f else 0f)
                        GLES20.glUniform1f(uTurn, turn.toFloat())
                        GLES20.glUniform1f(uOpacity, opacity)
                        GLES20.glUniform1f(uStrength, strength)
                        GLES20.glUniform2f(uScreen, sw.toFloat(), sh.toFloat())
                        GLES20.glUniform1f(uDarkness, darkness)
                        GLES20.glUniform1f(uFade, if (fadeActive) 1f else 0f)
                    }

                    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                    if (!EGL14.eglSwapBuffers(eglDisplay, eglWindow)) {
                        HookRuntime.log("GLASS eglSwapBuffers 失败，等待下次 surface 恢复")
                        awaitWake(observedWake, 50L)
                    } else if (coverReady && coverToken != 0L) {
                        // 首帧已画在黑底之上，通知 ScreenFade 启动 160ms 平滑渐亮
                        screenFade.contentReady(coverToken, now)
                    }
                }
            } catch (t: Throwable) {
                HookRuntime.log("GLASS 渲染异常：${t.javaClass.simpleName}: ${t.message}")
            } finally {
                // Clear transparent before tearing down so no frozen frame lingers
                runCatching {
                    if (eglDisplay != EGL14.EGL_NO_DISPLAY && eglWindow != EGL14.EGL_NO_SURFACE &&
                        eglContext != EGL14.EGL_NO_CONTEXT &&
                        EGL14.eglMakeCurrent(eglDisplay, eglWindow, eglWindow, eglContext)
                    ) {
                        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                        GLES20.glClearColor(0f, 0f, 0f, 0f)
                        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                        EGL14.eglSwapBuffers(eglDisplay, eglWindow)
                    }
                }
                runCatching { mirror?.release() }
                runCatching { inputSurface?.release() }
                runCatching { surfaceTexture?.release() }
                runCatching { pyramid?.close() }
                runCatching { if (program != 0) GLES20.glDeleteProgram(program) }
                runCatching { if (oesTex != 0) GLES20.glDeleteTextures(1, intArrayOf(oesTex), 0) }
                runCatching {
                    if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                        EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                        if (eglWindow != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglWindow)
                        if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                        EGL14.eglTerminate(eglDisplay)
                    }
                }
            }
        }
    }
}
