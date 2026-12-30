package com.frederic22.hyperextreme.hook

// SPDX-License-Identifier: AGPL-3.0-only
// Copyright (C) 2026 0xav10086
//
// SystemUI-resident real-time GlassProjection engine (dual-screen + handoff fade).
// Visual pipeline, blur pyramid, motion gating and custom switch-angle model adapted from
// GlassProjection / TabFold (MIT License: Copyright (c) 2026 spideytznn and GlassProjection
// contributors; Copyright (c) 2026 6ZLeo and TabFold contributors; inspired by Elijah Semyonov).
//
// Runs directly inside `com.android.systemui` (Uid=1000), requiring zero AccessibilityService,
// zero Wireless ADB and zero Shizuku. Completely orthogonal to HEF's wallpaper chains.
//
// HARD RULES (AGENTS.md §4.1):
// - NEVER set `mirror.surface = null` on idle and rebind the same Surface (Android 16 stops frames).
// - NEVER arm cover early at 20° or pass `targetInner=true` into `FOLD_FRAG` for primary cover.
// - ALWAYS destroy `he-glass-secondary` immediately when Display 1 leaves STATE_ON (avoid SyncGroup 2s stall).
// - ALWAYS apply `setSkipScreenshot(true)` and `setTrustedOverlay(true)` on both primary & secondary overlays.

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.net.Uri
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
import com.frederic22.hyperextreme.data.MaskProvider
import java.io.File
import java.io.FileOutputStream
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

    private const val SNAP_DISK_COOLDOWN_MS = 15_000L
    private const val READ_PIXELS_SLOW_MS = 150L
    private const val READ_PIXELS_TRIP_COUNT = 3
    private val SLOTS = arrayOf("inner_home", "inner_lock", "outer_home", "outer_lock")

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
                                            "open=${next.openAngle}° close=${next.closeAngle}° " +
                                            "dual=${next.dualScreen} hotSwap=${next.hotSwap} " +
                                            "handoffFade=${next.handoffFade} style=${next.handoffStyle} " +
                                            "cyberHold=${next.cyberHoldMs}ms）",
                                    )
                                    val created = Engine(ctx.applicationContext)
                                    engine = created
                                    created.start(next)
                                } else {
                                    eng.updateConfig(next)
                                }
                            } else if (!prevActive) {
                                lastConfig = null
                            }
                        } else if (prevActive || engine != null) {
                            HookRuntime.log("GLASS 开关=关 → 停止引擎")
                            stopEngine()
                        }
                    } else if (next.active && engine == null) {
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
            holdSeconds = propInt(GlassFlag.PROP_HOLD_SEC, GlassFlag.DEFAULT_HOLD_SEC).coerceIn(0, 10),
            globalMode = HookRuntime.systemProperty(GlassFlag.PROP_GLOBAL) == "1",
            customSwitch = HookRuntime.systemProperty(GlassFlag.PROP_CUSTOM_SWITCH) == "1",
            openAngle = propInt(GlassFlag.PROP_OPEN_ANGLE, GlassFlag.DEFAULT_OPEN_ANGLE).coerceIn(5, 175),
            closeAngle = propInt(GlassFlag.PROP_CLOSE_ANGLE, GlassFlag.DEFAULT_CLOSE_ANGLE).coerceIn(2, 170),
            dualScreen = HookRuntime.systemProperty(GlassFlag.PROP_DUAL_SCREEN) == "1",
            hotSwap = HookRuntime.systemProperty(GlassFlag.PROP_HOT_SWAP) == "1",
            handoffFade = HookRuntime.systemProperty(GlassFlag.PROP_HANDOFF_FADE) != "0",
            handoffStyle = propInt(GlassFlag.PROP_HANDOFF_STYLE, GlassFlag.DEFAULT_HANDOFF_STYLE).coerceIn(0, 1),
            cyberHoldMs = propInt(GlassFlag.PROP_CYBER_HOLD_MS, GlassFlag.DEFAULT_CYBER_HOLD_MS).coerceIn(0, 800),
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

        // Primary overlay Surface
        private val outputSurfaceRef = AtomicReference<Surface?>(null)
        @Volatile
        private var surfaceGen = 0

        // Cached canonical portrait physical dimensions for complementary secondary-display guard
        @Volatile
        private var knownOuterW = 1080
        @Volatile
        private var knownOuterH = 2520
        @Volatile
        private var knownInnerW = 1916
        @Volatile
        private var knownInnerH = 2160

        // Secondary display overlay (`he-glass-secondary` on Display 1)
        @Volatile
        private var secDisplayId = -1
        @Volatile
        private var secWidth = 1080
        @Volatile
        private var secHeight = 2520
        @Volatile
        private var secRotation = Surface.ROTATION_0
        @Volatile
        private var secRawWidth = 0
        @Volatile
        private var secRawHeight = 0
        @Volatile
        private var secRawRotation = Surface.ROTATION_0
        @Volatile
        private var secDisplayOn = false
        private var lastSecCorrectedKey = ""
        private val secOutputSurfaceRef = AtomicReference<Surface?>(null)
        @Volatile
        private var secSurfaceGen = 0
        private var secWm: WindowManager? = null
        private var secOverlayView: SurfaceView? = null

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

        // Fixed 1260×1260 render buffer so snapshots remain compatible across folded/unfolded restarts.
        private val bufferSize: Int = DEFAULT_BUFFER_SIZE

        // Snapshot persistence state
        private val diskWriteCooldown = HashMap<String, Long>()
        private val pendingDiskBitmaps = HashMap<String, PendingDiskSnap>()
        private val pendingDiskLock = Any()
        private var slowReadStreak = 0
        private var readPixelsTripped = false
        private var snapshotDiskThread: Thread? = null

        // DeviceStateManagerGlobal reflection for custom switch angles & dual-screen states 5/6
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
            override fun onDisplayAdded(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) return
                refreshSecondaryDisplay()
                wake()
            }

            override fun onDisplayRemoved(displayId: Int) {
                if (displayId == secDisplayId) {
                    secDisplayId = -1
                    secDisplayOn = false
                    mainHandler.post { detachSecondaryOverlayWindow("display_removed") }
                    wake()
                }
            }

            override fun onDisplayChanged(displayId: Int) {
                if (displayId == Display.DEFAULT_DISPLAY) {
                    refreshDisplayGeometry()
                } else {
                    refreshSecondaryDisplay()
                }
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
            refreshSecondaryDisplay()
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
                            refreshSecondaryDisplay()
                            sh.post { registerSensors() }
                            wake()
                        }
                        Intent.ACTION_SCREEN_OFF -> {
                            screenOn = false
                            setBlackoutVisible(false)
                            mainHandler.post { detachSecondaryOverlayWindow("screen_off") }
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

            mainHandler.post {
                attachOverlayWindow()
                syncSecondaryOverlayWindow()
            }

            val rt = Thread({ renderLoop() }, "he-glass-gpu").apply { isDaemon = true }
            renderThread = rt
            rt.start()
        }

        fun updateConfig(next: GlassFlag.Config) {
            val prevSwitch = cfg.customSwitch || cfg.dualScreen
            cfg = next
            if (prevSwitch && !next.customSwitch && !next.dualScreen) {
                sensorHandler?.post { cancelDeviceStateOverride("disabled") }
            } else if (next.customSwitch || next.dualScreen) {
                sensorHandler?.post { updateCustomSwitchIfNeeded() }
            }
            mainHandler.post { syncSecondaryOverlayWindow() }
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
            mainHandler.post {
                detachSecondaryOverlayWindow("stop")
                detachOverlayWindow()
            }
            runCatching { renderThread?.join(1500) }
            renderThread = null
            runCatching { sensorThread?.quitSafely() }
            sensorThread = null
            sensorHandler = null
            synchronized(pendingDiskLock) {
                pendingDiskBitmaps.values.forEach { runCatching { if (!it.bitmap.isRecycled) it.bitmap.recycle() } }
                pendingDiskBitmaps.clear()
            }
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

        private fun currentSlot(): String {
            val inner = innerDisplay
            val locked = ForegroundGate.zone == ForegroundGate.KEYGUARD
            return when {
                inner && locked -> "inner_lock"
                inner -> "inner_home"
                locked -> "outer_lock"
                else -> "outer_home"
            }
        }

        private fun targetSecondarySlot(): String {
            val locked = ForegroundGate.zone == ForegroundGate.KEYGUARD
            return when {
                !innerDisplay && locked -> "inner_lock"
                !innerDisplay -> "inner_home"
                locked -> "outer_lock"
                else -> "outer_home"
            }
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
            val minDim = min(w, h)
            val maxDim = max(w, h)
            val inner = minDim >= 1500
            if (minDim > 0 && maxDim > 0) {
                if (inner) {
                    knownInnerW = minDim
                    knownInnerH = maxDim
                } else if (minDim.toFloat() / maxDim.toFloat() < 0.6f) {
                    knownOuterW = minDim
                    knownOuterH = maxDim
                }
            }
            val changed = w != screenWidth || h != screenHeight || rot != displayRotation || inner != innerDisplay
            screenWidth = w
            screenHeight = h
            displayRotation = rot
            displayOn = stateOn
            if (changed) {
                innerDisplay = inner
                sceneStartedAt = SystemClock.uptimeMillis()
                HookRuntime.log("GLASS 几何变化：${w}×${h} rot=$rot inner=$inner stateOn=$stateOn")
                refreshSecondaryDisplay(syncWindow = false)
            }
        }

        private fun readDisplayRawSize(display: Display): Triple<Int, Int, Int> {
            val rot = display.rotation and 3
            val mode = runCatching { display.mode }.getOrNull()
            if (mode != null && mode.physicalWidth > 0 && mode.physicalHeight > 0) {
                val mw = mode.physicalWidth
                val mh = mode.physicalHeight
                return if (rot % 2 == 1) Triple(mh, mw, rot) else Triple(mw, mh, rot)
            }
            val pt = Point()
            @Suppress("DEPRECATION")
            display.getRealSize(pt)
            return Triple(pt.x, pt.y, rot)
        }

        private fun refreshSecondaryDisplay(syncWindow: Boolean = true) {
            val dm = displayManager ?: return
            val displays = runCatching { dm.displays }.getOrNull().orEmpty()
            val getType = runCatching { Display::class.java.getMethod("getType") }.getOrNull()
            val sec = displays.firstOrNull { d ->
                d.displayId != Display.DEFAULT_DISPLAY &&
                    (runCatching { getType?.invoke(d) as? Int }.getOrNull() == 1) // Display.TYPE_INTERNAL
            } ?: displays.firstOrNull { d ->
                d.displayId != Display.DEFAULT_DISPLAY &&
                    d.name != "he-glass-mirror" &&
                    d.flags and Display.FLAG_PRIVATE == 0
            }
            if (sec == null) {
                if (secDisplayId >= 0 || secOverlayView != null) {
                    secDisplayId = -1
                    secDisplayOn = false
                    lastSecCorrectedKey = ""
                    if (syncWindow) {
                        mainHandler.post { detachSecondaryOverlayWindow("no_secondary_display") }
                    }
                }
                return
            }
            val (rawW, rawH, rawRot) = readDisplayRawSize(sec)
            secRawWidth = rawW
            secRawHeight = rawH
            secRawRotation = rawRot
            val resolved = GlassProjectionMath.resolveSecondaryDisplaySize(
                rawW = rawW,
                rawH = rawH,
                rawRotation = rawRot,
                activeDeviceState = activeDeviceState,
                primaryInner = innerDisplay,
                knownOuterW = knownOuterW,
                knownOuterH = knownOuterH,
                knownInnerW = knownInnerW,
                knownInnerH = knownInnerH,
            )
            if (!resolved.corrected) {
                val minDim = min(resolved.width, resolved.height)
                val maxDim = max(resolved.width, resolved.height)
                if (resolved.inner) {
                    knownInnerW = minDim
                    knownInnerH = maxDim
                } else {
                    knownOuterW = minDim
                    knownOuterH = maxDim
                }
                lastSecCorrectedKey = ""
            } else {
                val key = "${rawW}x${rawH}:$rawRot:$activeDeviceState:${resolved.width}x${resolved.height}"
                if (key != lastSecCorrectedKey) {
                    lastSecCorrectedKey = key
                    HookRuntime.log(
                        "GLASS 副屏尺寸滞后修正：raw=${rawW}×${rawH} rot=$rawRot state=$activeDeviceState → " +
                            "${resolved.width}×${resolved.height} inner=${resolved.inner}",
                    )
                }
            }
            val isOn = sec.state == Display.STATE_ON
            secDisplayId = sec.displayId
            secWidth = resolved.width
            secHeight = resolved.height
            secRotation = resolved.rotation
            val prevOn = secDisplayOn
            secDisplayOn = isOn
            if (prevOn != isOn) {
                HookRuntime.log(
                    "GLASS 副屏状态：id=${sec.displayId} ${secWidth}×${secHeight} rot=$secRotation " +
                        "inner=${resolved.inner} corrected=${resolved.corrected} stateOn=$isOn",
                )
            }
            if (syncWindow) {
                // REDLINE #5: Destroy he-glass-secondary IMMEDIATELY when Display 1 leaves STATE_ON.
                mainHandler.post {
                    if (isOn && cfg.dualScreen && running.get() && screenOn) {
                        attachSecondaryOverlayWindow(sec)
                    } else {
                        detachSecondaryOverlayWindow("state_off_or_disabled")
                    }
                }
            }
        }

        private fun syncSecondaryOverlayWindow() {
            if (!cfg.dualScreen || !running.get() || !screenOn) {
                detachSecondaryOverlayWindow("config_sync_off")
                return
            }
            val dm = displayManager ?: return
            val sec = if (secDisplayId >= 0) runCatching { dm.getDisplay(secDisplayId) }.getOrNull() else null
            if (sec != null && sec.state == Display.STATE_ON) {
                attachSecondaryOverlayWindow(sec)
            } else {
                detachSecondaryOverlayWindow("secondary_not_on")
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

        private fun isInteractiveScope(c: GlassFlag.Config): Boolean {
            if (!screenOn) return false
            if (c.globalMode) return true
            return ForegroundGate.zone != ForegroundGate.APP
        }

        private fun isRenderAllowed(c: GlassFlag.Config, fadeActive: Boolean): Boolean {
            if (!isInteractiveScope(c)) return false
            return displayOn || fadeActive
        }

        // ─────────────────────── Overlay Windows (Main Thread) ───────────────────────

        private fun createOverlayParams(titleName: String): WindowManager.LayoutParams {
            return WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                2026, // TYPE_DISPLAY_OVERLAY
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                title = titleName
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                preferredRefreshRate = 120f
                runCatching { fitInsetsTypes = 0 }
                runCatching {
                    WindowManager.LayoutParams::class.java
                        .getMethod("setTrustedOverlay")
                        .invoke(this)
                }
            }
        }

        private fun attachOverlayWindow() {
            if (!running.get() || overlayView != null) return
            val windowManager = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            if (windowManager == null) {
                HookRuntime.log("GLASS 无法获取 WindowManager")
                return
            }
            wm = windowManager
            val sv = SurfaceView(ctx)
            sv.setBackgroundColor(Color.TRANSPARENT)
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
                    applyLayerFlags(sv, "surfaceCreated", withBlackout = true)
                    mainHandler.postDelayed({
                        if (overlayView === sv) applyLayerFlags(sv, "delayed", withBlackout = true)
                    }, 150L)
                    outputSurfaceRef.set(holder.surface)
                    surfaceGen++
                    wake()
                }

                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                    applyLayerFlags(sv, "surfaceChanged", withBlackout = true)
                    outputSurfaceRef.set(holder.surface)
                    wake()
                }

                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    outputSurfaceRef.set(null)
                    surfaceGen++
                    wake()
                }
            })

            val candidateTypes = intArrayOf(2026, 2015, 2024)
            var attachedType = -1
            for (type in candidateTypes) {
                val lp = createOverlayParams("he-glass-projection").apply { this.type = type }
                if (runCatching { windowManager.addView(sv, lp) }.isSuccess) {
                    attachedType = type
                    break
                }
            }
            if (attachedType < 0) {
                HookRuntime.log("GLASS 无法挂载主屏覆盖窗口")
                return
            }
            overlayView = sv
            HookRuntime.log("GLASS 主屏覆盖窗口已挂载（type=$attachedType buffer=${bufferSize}×${bufferSize}）")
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

        private fun attachSecondaryOverlayWindow(secDisplay: Display) {
            if (!running.get() || !cfg.dualScreen || secOverlayView != null) return
            val secCtx = runCatching { ctx.createDisplayContext(secDisplay) }.getOrNull() ?: return
            val windowManager = secCtx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
            secWm = windowManager
            val sv = SurfaceView(secCtx)
            sv.setBackgroundColor(Color.TRANSPARENT)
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
                    applyLayerFlags(sv, "secSurfaceCreated", withBlackout = false)
                    refreshSecondaryDisplay(syncWindow = false)
                    secOutputSurfaceRef.set(holder.surface)
                    secSurfaceGen++
                    wake()
                }

                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                    applyLayerFlags(sv, "secSurfaceChanged", withBlackout = false)
                    refreshSecondaryDisplay(syncWindow = false)
                    secOutputSurfaceRef.set(holder.surface)
                    wake()
                }

                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    secOutputSurfaceRef.set(null)
                    secSurfaceGen++
                    wake()
                }
            })

            val candidateTypes = intArrayOf(2026, 2015, 2024)
            var attachedType = -1
            for (type in candidateTypes) {
                val lp = createOverlayParams("he-glass-secondary").apply { this.type = type }
                if (runCatching { windowManager.addView(sv, lp) }.isSuccess) {
                    attachedType = type
                    break
                }
            }
            if (attachedType < 0) {
                HookRuntime.log("GLASS 无法挂载副屏覆盖窗口（display=${secDisplay.displayId}）")
                secWm = null
                return
            }
            secOverlayView = sv
            HookRuntime.log("GLASS 副屏覆盖窗口 he-glass-secondary 已挂载（display=${secDisplay.displayId} type=$attachedType）")
        }

        private fun detachSecondaryOverlayWindow(reason: String) {
            val sv = secOverlayView ?: return
            secOverlayView = null
            secOutputSurfaceRef.set(null)
            secSurfaceGen++
            runCatching { secWm?.removeViewImmediate(sv) }
            secWm = null
            HookRuntime.log("GLASS 副屏覆盖窗口 he-glass-secondary 已立即销毁（reason=$reason）")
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

        private fun applyLayerFlags(sv: SurfaceView, tag: String, withBlackout: Boolean) {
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
                    if (withBlackout && rootSc != null && rootSc.isValid) {
                        ensureBlackoutControl(rootSc, vsc, setSkip, setTrusted)
                    }
                }
            }.onFailure {
                HookRuntime.log("GLASS setSkipScreenshot/Trusted 异常（$tag）：${it.javaClass.simpleName}: ${it.message}")
            }
            if (tag == "surfaceCreated" || tag == "secSurfaceCreated") {
                HookRuntime.log(
                    "GLASS layerFlags($tag): skipView=$okView skipRoot=$okRoot trustView=$trustView trustRoot=$trustRoot",
                )
            }
        }

        // ─────────────────────── Snapshot Disk I/O ───────────────────────

        private data class SlotMeta(val width: Int, val height: Int, val turn: Int)

        private data class PendingDiskSnap(val bitmap: Bitmap, val width: Int, val height: Int, val turn: Int)

        private fun defaultSlotMeta(slot: String): SlotMeta =
            if (slot.startsWith("inner_")) SlotMeta(knownInnerW, knownInnerH, 0)
            else SlotMeta(knownOuterW, knownOuterH, 0)

        private fun snapshotFile(slot: String) = File(ctx.cacheDir, "glass_snap_$slot.jpg")
        private fun snapshotMetaFile(slot: String) = File(ctx.cacheDir, "glass_snap_$slot.meta")

        private fun parseSlotMeta(slot: String): SlotMeta {
            val fallback = defaultSlotMeta(slot)
            val metaFile = snapshotMetaFile(slot)
            if (!metaFile.isFile) return fallback
            return runCatching {
                val parts = metaFile.readText().trim().split(':')
                if (parts.size >= 3) {
                    val dims = parts[0].split('x')
                    val w = dims.getOrNull(0)?.toIntOrNull() ?: 0
                    val h = dims.getOrNull(1)?.toIntOrNull() ?: 0
                    val t = parts[1].toIntOrNull() ?: 0
                    if (w > 0 && h > 0) SlotMeta(w, h, t and 3) else fallback
                } else {
                    fallback
                }
            }.getOrDefault(fallback)
        }

        private fun alignFallbackBitmapToPyramid(raw: Bitmap, meta: SlotMeta): Bitmap {
            val aligned = Bitmap.createBitmap(bufferSize, bufferSize, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(aligned)
            canvas.drawColor(Color.BLACK)
            val longest = max(meta.width, meta.height).toFloat().coerceAtLeast(1f)
            val extW = meta.width / longest
            val extH = meta.height / longest
            val dstW = bufferSize * extW * GlassBlurPyramid.CONTENT_SCALE
            val dstH = bufferSize * extH * GlassBlurPyramid.CONTENT_SCALE
            val left = (bufferSize - dstW) / 2f
            val top = (bufferSize - dstH) / 2f
            // COPY_FRAG stores bottom-up (row 0 = bottom of screen), so flip upright wallpaper vertically.
            canvas.save()
            canvas.scale(1f, -1f, bufferSize / 2f, bufferSize / 2f)
            canvas.drawBitmap(raw, null, RectF(left, top, left + dstW, top + dstH), null)
            canvas.restore()
            return aligned
        }

        private fun loadSnapshotFallbackBitmap(slot: String): Pair<Bitmap, SlotMeta>? {
            // 1. Prefer persisted disk snapshot (already in COPY_FRAG pyramid layout)
            val f = snapshotFile(slot)
            if (f.isFile && f.length() > 0L) {
                val bmp = runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
                if (bmp != null) return bmp to parseSlotMeta(slot)
            }
            // 2. Fallback to MaskProvider foldslot/<slot> (bypasses theme_magic SELinux MCS)
            val raw = runCatching {
                val uri = Uri.parse("content://${MaskProvider.AUTHORITY}/${MaskProvider.FOLDSLOT_SEGMENT}/$slot")
                ctx.contentResolver.openInputStream(uri)?.use { stream ->
                    val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
                    BitmapFactory.decodeStream(stream, null, opts)
                }
            }.getOrNull() ?: return null
            val meta = defaultSlotMeta(slot)
            return try {
                alignFallbackBitmapToPyramid(raw, meta) to meta
            } finally {
                if (!raw.isRecycled) raw.recycle()
            }
        }

        private fun enqueueSnapshotDiskWrite(slot: String, bmp: Bitmap, srcW: Int, srcH: Int, srcTurn: Int) {
            val item = PendingDiskSnap(bmp, srcW, srcH, srcTurn and 3)
            synchronized(pendingDiskLock) {
                pendingDiskBitmaps.put(slot, item)?.let { old ->
                    runCatching { if (!old.bitmap.isRecycled) old.bitmap.recycle() }
                }
                if (snapshotDiskThread?.isAlive == true) return
                val t = Thread({
                    while (running.get()) {
                        val next: Pair<String, PendingDiskSnap>? = synchronized(pendingDiskLock) {
                            val it = pendingDiskBitmaps.entries.iterator()
                            if (it.hasNext()) {
                                val e = it.next()
                                it.remove()
                                e.key to e.value
                            } else null
                        }
                        if (next == null) break
                        val (s, snap) = next
                        try {
                            val out = snapshotFile(s)
                            FileOutputStream(out).use { fos ->
                                snap.bitmap.compress(Bitmap.CompressFormat.JPEG, 82, fos)
                            }
                            snapshotMetaFile(s).writeText("${snap.width}x${snap.height}:${snap.turn}:${System.currentTimeMillis()}")
                        } catch (t: Throwable) {
                            HookRuntime.log("GLASS 快照写盘失败($s)：${t.message}")
                        } finally {
                            runCatching { if (!snap.bitmap.isRecycled) snap.bitmap.recycle() }
                        }
                    }
                }, "he-glass-snap-io").apply { isDaemon = true }
                snapshotDiskThread = t
                t.start()
            }
        }

        // ─────────────────────── Custom Switch / Dual Screen ───────────────────────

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
            val switchEnabled = c.customSwitch || c.dualScreen
            if (!switchEnabled || !dsmAvailable) {
                if (activeDeviceState >= 0) cancelDeviceStateOverride("off")
                return
            }
            val now = SystemClock.uptimeMillis()
            if (now - lastSwitchCheckAt < 30L) return
            lastSwitchCheckAt = now

            earlyModel.configure(c.openAngle, c.closeAngle, dualScreen = c.dualScreen)
            val allowed = running.get() && isInteractiveScope(c)
            val inApp = ForegroundGate.zone == ForegroundGate.APP
            val next = earlyModel.update(pose.angle(), allowed, innerDisplay, inApp = inApp)
            if (next != activeDeviceState) {
                val isPanelFlip = activeDeviceState >= 0 && next >= 0
                if (isPanelFlip && now - lastPanelSwitchAt < 450L) return
                applyDeviceState(next, pose.angle(), allowed, inApp)
                if (next >= 0) lastPanelSwitchAt = now
            }
        }

        private fun applyDeviceState(next: Int, angle: Float, allowed: Boolean, inApp: Boolean) {
            val g = dsmGlobal ?: return
            runCatching {
                if (next < 0) {
                    dsmCancel?.invoke(g)
                } else {
                    val builder = dsmBuilderMethod?.invoke(null, next)
                    val req = builder?.javaClass?.getMethod("build")?.invoke(builder)
                    dsmRequest?.invoke(g, req, null, null)
                }
                HookRuntime.log("GLASS 切屏状态：$activeDeviceState → $next（angle=$angle allowed=$allowed inApp=$inApp）")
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
            val dm = displayManager ?: return null
            val dpi = ctx.resources.displayMetrics.densityDpi.coerceAtLeast(160)
            return runCatching {
                dm.createVirtualDisplay(
                    "he-glass-mirror",
                    bufferSize,
                    bufferSize,
                    dpi,
                    inputSurface,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                )
            }.onSuccess {
                HookRuntime.log("GLASS VirtualDisplay 创建成功（AUTO_MIRROR ${bufferSize}×${bufferSize}）")
            }.onFailure { err ->
                HookRuntime.log("GLASS VirtualDisplay 创建失败：${err.javaClass.simpleName}: ${err.message}")
            }.getOrNull()
        }

        private fun renderLoop() {
            var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
            var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
            var eglConfig: EGLConfig? = null
            var eglWindow: EGLSurface = EGL14.EGL_NO_SURFACE
            var secEglWindow: EGLSurface = EGL14.EGL_NO_SURFACE
            var boundSurfaceGen = -1
            var boundSecSurfaceGen = -1

            var program = 0
            var pyramid: GlassBlurPyramid? = null
            var secPyramid: GlassBlurPyramid? = null
            var cyberOverlay: GlassCyberOverlay? = null
            var mirror: VirtualDisplay? = null
            var inputSurface: Surface? = null
            var surfaceTexture: SurfaceTexture? = null
            var oesTex = 0
            val sourceReady = AtomicBoolean(false)
            val snapTex = HashMap<String, Int>()
            val snapMeta = HashMap<String, SlotMeta>()
            val snapReady = HashSet<String>()
            var readBuffer: ByteBuffer? = null

            try {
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
                val uSourceTurn = GLES20.glGetUniformLocation(program, "sourceTurn")
                val uOpacity = GLES20.glGetUniformLocation(program, "opacity")
                val uStrength = GLES20.glGetUniformLocation(program, "blurStrength")
                val uScreen = GLES20.glGetUniformLocation(program, "screen")
                val uSourceScreen = GLES20.glGetUniformLocation(program, "sourceScreen")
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
                // REDLINE #3: Keep mirror bound to inputSurface for its entire lifetime (NEVER null + rebind).
                mirror = createMirrorVirtualDisplay(inputSurface)
                if (mirror == null) {
                    HookRuntime.log("GLASS 无法创建实时镜像，渲染线程退出")
                    return
                }

                val vertices = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
                vertices.put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).position(0)
                pyramid = GlassBlurPyramid(bufferSize, vertices)
                secPyramid = GlassBlurPyramid(bufferSize, vertices)
                cyberOverlay = GlassCyberOverlay(vertices)
                val engineStartAt = SystemClock.uptimeMillis()

                // Allocate 4-slot snapshot textures and warm from disk/provider fallback
                for (slot in SLOTS) {
                    val tex = pyramid.createSnapshotTexture()
                    snapTex[slot] = tex
                    loadSnapshotFallbackBitmap(slot)?.let { (bmp, meta) ->
                        try {
                            secPyramid.uploadLevel0Bitmap(bmp)
                            secPyramid.copyLevel0To(tex)
                            snapMeta[slot] = meta
                            snapReady.add(slot)
                        } finally {
                            if (!bmp.isRecycled) bmp.recycle()
                        }
                    }
                }

                GLES20.glUseProgram(program)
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
                var lastSecSlot = ""

                val angleMotion = GlassAngleMotion()
                val entrance = GlassEntrance()
                val holdGate = GlassFoldHoldGate()
                val returnMotion = GlassFoldReturnMotion()
                val screenFade = GlassScreenFade()
                val dualFade = GlassDualHandoffFade()
                val coverLayout = GlassCoverLayoutReady()
                val idleGate = GlassRenderIdleGate()
                val drawGate = GlassRenderDrawGate()
                var wasHeld = false
                var firstActiveLogged = false

                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                GLES20.glClearColor(0f, 0f, 0f, 0f)
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                EGL14.eglSwapBuffers(eglDisplay, eglWindow)

                HookRuntime.log("GLASS 渲染管线就绪（buffer=${bufferSize}×${bufferSize}，常驻绑定镜像，预载快照=${snapReady.size}/4）")

                while (running.get()) {
                    val observedWake = wakeVersion
                    val now = SystemClock.uptimeMillis()

                    // Handle primary output Surface recreation
                    val currentGen = surfaceGen
                    if (currentGen != boundSurfaceGen) {
                        val s = outputSurfaceRef.get()
                        if (eglWindow != EGL14.EGL_NO_SURFACE) {
                            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                            EGL14.eglDestroySurface(eglDisplay, eglWindow)
                            eglWindow = EGL14.EGL_NO_SURFACE
                        }
                        if (s == null || !s.isValid) {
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

                    // Handle secondary EGLSurface lifecycle
                    val curSecGen = secSurfaceGen
                    if (curSecGen != boundSecSurfaceGen) {
                        if (secEglWindow != EGL14.EGL_NO_SURFACE) {
                            EGL14.eglDestroySurface(eglDisplay, secEglWindow)
                            secEglWindow = EGL14.EGL_NO_SURFACE
                        }
                        val ss = secOutputSurfaceRef.get()
                        if (ss != null && ss.isValid) {
                            secEglWindow = runCatching {
                                EGL14.eglCreateWindowSurface(
                                    eglDisplay, eglConfig, ss, intArrayOf(EGL14.EGL_NONE), 0,
                                )
                            }.getOrDefault(EGL14.EGL_NO_SURFACE)
                        }
                        boundSecSurfaceGen = curSecGen
                        lastSecSlot = ""
                    }

                    val c = cfg
                    val interactiveAllowed = isInteractiveScope(c)
                    val inApp = ForegroundGate.zone == ForegroundGate.APP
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
                    // MIX Fold 3 natural flat double-guard: prevents residual tilt seam on first unfold.
                    val flatGuardBlocked = fullyOpened ||
                        (inner && p.rawAngle.isFinite() &&
                            p.rawAngle >= GlassProjectionMath.NATURAL_FLAT_REFERENCE - GlassProjectionMath.FLAT_ENTER_MARGIN)
                    val geomKey = "${sw}x${sh}:$rot:$inner"
                    val sceneChanged = geomKey != previousGeometry
                    if (sceneChanged) previousGeometry = geomKey

                    val sourceChanged = sourceReady.getAndSet(false)

                    val cyberMinHold = if (c.handoffStyle == GlassFlag.STYLE_CYBERPUNK) {
                        c.cyberHoldMs.toLong()
                    } else {
                        0L
                    }

                    // Compute handoff darkness (dual-screen vs single-screen)
                    val dualDarkness = if (c.dualScreen && interactiveAllowed) {
                        dualFade.update(
                            now = now,
                            angle = rawAngle,
                            inner = inner,
                            activeDeviceState = activeDeviceState,
                            geometry = "${sw}x${sh}:$rot",
                            freshFrame = sourceChanged,
                            enabled = c.handoffFade,
                            inApp = inApp,
                            closeAngle = c.closeAngle,
                            minHoldMs = cyberMinHold,
                        )
                    } else {
                        dualFade.reset()
                        0f
                    }

                    val allowed = isRenderAllowed(c, screenFade.active() || dualFade.active())
                    val poseBlocked = p.blocksProjection() || flatGuardBlocked || !allowed
                    val physicallyBlocked = GlassAngleMotion.hardBlocked(poseBlocked, fullyOpened, inner)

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

                    val singleFadeEnabled = !c.dualScreen && c.customSwitch && interactiveAllowed
                    screenFade.configure(c.openAngle, c.closeAngle)
                    screenFade.update(now, rawAngle, inner, singleFadeEnabled, held, minHoldMs = cyberMinHold)
                    val coverToken = screenFade.token()
                    val fadeActive = if (c.dualScreen) dualFade.active() else screenFade.active()
                    val darkness = if (c.dualScreen) dualDarkness else screenFade.darkness()
                    val fullBlackout = if (c.dualScreen) dualFade.isBlackout() else screenFade.backing()
                    val cyberActive = c.handoffStyle == GlassFlag.STYLE_CYBERPUNK && darkness > 0.001f
                    val timeSec = ((now - engineStartAt) % 600_000L) / 1000f
                    setBlackoutVisible(fullBlackout)

                    val coverReady = if (!c.dualScreen) {
                        coverLayout.update(
                            now = now,
                            nextToken = coverToken,
                            started = screenFade.startedAt(),
                            geometry = "${sw}x${sh}:$rot",
                            on = displayOn,
                            valid = sw > 0 && sh > 0,
                            fresh = sourceChanged,
                            minimumWait = max(if (inner) 120L else 450L, cyberMinHold),
                        )
                    } else false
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
                    val opacity = when {
                        waitingForCover -> 0f
                        else -> GlassProjectionMath.onsetOpacity(endpoint) * GlassFoldReturnMotion.coverage(amount)
                    }

                    val secActive = c.dualScreen && secDisplayOn && secEglWindow != EGL14.EGL_NO_SURFACE
                    val idle = idleGate.update(now, opacity > 0f, fadeActive || coverToken != 0L, sceneChanged)

                    // Update external OES frame if ready (mirror stays bound at all times)
                    var consumedSource = sourceChanged
                    if (consumedSource) {
                        GLES20.glActiveTexture(GLES20.GL_TEXTURE7)
                        runCatching {
                            surfaceTexture.updateTexImage()
                            surfaceTexture.getTransformMatrix(texMatrix)
                            hasTexture = true
                        }.onFailure { consumedSource = false }
                    }

                    val turn = GlassProjectionMath.turn(inner, rot, sw, sh)
                    val sourceGeomKey = "${sw}x${sh}:$turn"

                    if (hasTexture && (consumedSource || sourceGeomKey != pyramidGeometry)) {
                        pyramid.update(oesTex, texMatrix, sw, sh, turn)
                        pyramidGeometry = sourceGeomKey

                        // Capture 4-slot snapshot when idle at steady pose (not fading/tilting)
                        if (!inApp && !fadeActive && finalTilt < 0.5f && allowed) {
                            val slot = currentSlot()
                            snapTex[slot]?.let { dst ->
                                pyramid.copyLevel0To(dst)
                                snapMeta[slot] = SlotMeta(sw, sh, turn)
                                snapReady.add(slot)
                            }
                            if (!readPixelsTripped) {
                                val lastDisk = diskWriteCooldown[slot] ?: 0L
                                if (now - lastDisk >= SNAP_DISK_COOLDOWN_MS) {
                                    diskWriteCooldown[slot] = now
                                    val sz = pyramid.level0Size()
                                    val buf = readBuffer ?: ByteBuffer.allocateDirect(sz * sz * 4)
                                        .order(ByteOrder.nativeOrder()).also { readBuffer = it }
                                    val t0 = SystemClock.uptimeMillis()
                                    val ok = pyramid.readLevel0Pixels(buf)
                                    val cost = SystemClock.uptimeMillis() - t0
                                    if (cost > READ_PIXELS_SLOW_MS) {
                                        slowReadStreak++
                                        if (slowReadStreak >= READ_PIXELS_TRIP_COUNT) {
                                            readPixelsTripped = true
                                            HookRuntime.log("GLASS glReadPixels 连续 ${READ_PIXELS_TRIP_COUNT} 次超过 ${READ_PIXELS_SLOW_MS}ms，已熔断写盘")
                                        }
                                    } else {
                                        slowReadStreak = 0
                                    }
                                    if (ok) {
                                        val bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888)
                                        buf.position(0)
                                        bmp.copyPixelsFromBuffer(buf)
                                        enqueueSnapshotDiskWrite(slot, bmp, sw, sh, turn)
                                    }
                                }
                            }
                        }
                    }

                    // Render primary window
                    EGL14.eglMakeCurrent(eglDisplay, eglWindow, eglWindow, eglContext)
                    if (idle && !secActive) {
                        setBlackoutVisible(false)
                        if (idleGate.clearFrame) {
                            drawGate.reset()
                            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                            GLES20.glClearColor(0f, 0f, 0f, 0f)
                            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                            EGL14.eglSwapBuffers(eglDisplay, eglWindow)
                        }
                        awaitWake(observedWake, 250L)
                        continue
                    }

                    if (!firstActiveLogged && !idle) {
                        firstActiveLogged = true
                        HookRuntime.log(
                            "GLASS 首次激活渲染（${sw}×${sh} rot=$rot inner=$inner angle=$rawAngle eased=$eased dual=${c.dualScreen}）",
                        )
                    }

                    if (idle) {
                        if (idleGate.clearFrame) {
                            drawGate.reset()
                            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                            GLES20.glClearColor(0f, 0f, 0f, 0f)
                            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                            EGL14.eglSwapBuffers(eglDisplay, eglWindow)
                        }
                    } else if (cyberActive) {
                        // Native GLES 2.0 cyberpunk glitch handoff transition (100% offline, continuous time).
                        drawGate.reset()
                        val cyberAlpha = if (fullBlackout) 1f else darkness.coerceIn(0f, 1f)
                        cyberOverlay.draw(bufferSize, timeSec, cyberAlpha, sw, sh)
                        if (EGL14.eglSwapBuffers(eglDisplay, eglWindow) && coverReady && coverToken != 0L) {
                            screenFade.contentReady(coverToken, now)
                        }
                    } else if (c.dualScreen && dualFade.isBlackout()) {
                        // Locked solid black during HOLD_FOR_SWAP / WAIT / darkness >= 0.999f.
                        drawGate.reset()
                        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                        GLES20.glViewport(0, 0, bufferSize, bufferSize)
                        GLES20.glClearColor(0f, 0f, 0f, 1f)
                        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                        EGL14.eglSwapBuffers(eglDisplay, eglWindow)
                    } else if (c.dualScreen && darkness > 0.001f && (!hasTexture || pyramidGeometry != sourceGeomKey)) {
                        // Fallback scrim if revealing before a fresh texture matching the new geometry arrives.
                        drawGate.reset()
                        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                        GLES20.glViewport(0, 0, bufferSize, bufferSize)
                        GLES20.glClearColor(0f, 0f, 0f, darkness.coerceIn(0f, 1f))
                        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                        EGL14.eglSwapBuffers(eglDisplay, eglWindow)
                    } else if (!hasTexture) {
                        if (darkness > 0.999f) {
                            drawGate.reset()
                            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                            GLES20.glViewport(0, 0, bufferSize, bufferSize)
                            GLES20.glClearColor(0f, 0f, 0f, 1f)
                            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                            EGL14.eglSwapBuffers(eglDisplay, eglWindow)
                        }
                    } else {
                        val crop = GlassProjectionMath.cropFraction(eased, inner, c.stretchPercent) * motion
                        val strength = (c.blurPercent / 100f).coerceIn(0f, 2f)
                        val primaryFade = if (fadeActive || (c.dualScreen && darkness > 0.001f)) 1f else 0f
                        if (drawGate.draw(
                                consumedSource, sceneChanged || coverReady,
                                sw, sh, turn, inner, primaryFade > 0.5f,
                                finalTilt, crop, opacity, darkness, strength,
                            )
                        ) {
                            pyramid.bind(program, bufferSize, bufferSize)
                            GLES20.glUniform1f(uTilt, Math.toRadians(finalTilt.toDouble()).toFloat())
                            GLES20.glUniform1f(uCrop, crop)
                            GLES20.glUniform1f(uInner, if (inner) 1f else 0f)
                            GLES20.glUniform1f(uTurn, turn.toFloat())
                            GLES20.glUniform1f(uSourceTurn, turn.toFloat())
                            GLES20.glUniform1f(uOpacity, opacity)
                            GLES20.glUniform1f(uStrength, strength)
                            GLES20.glUniform2f(uScreen, sw.toFloat(), sh.toFloat())
                            GLES20.glUniform2f(uSourceScreen, sw.toFloat(), sh.toFloat())
                            GLES20.glUniform1f(uDarkness, darkness)
                            GLES20.glUniform1f(uFade, primaryFade)
                            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                            if (EGL14.eglSwapBuffers(eglDisplay, eglWindow) && coverReady && coverToken != 0L) {
                                screenFade.contentReady(coverToken, now)
                            }
                        }
                    }

                    // Render secondary window (`he-glass-secondary` on Display 1) via unified FOLD_FRAG
                    if (secActive) {
                        val secResolved = GlassProjectionMath.resolveSecondaryDisplaySize(
                            rawW = secRawWidth,
                            rawH = secRawHeight,
                            rawRotation = secRawRotation,
                            activeDeviceState = activeDeviceState,
                            primaryInner = inner,
                            knownOuterW = knownOuterW,
                            knownOuterH = knownOuterH,
                            knownInnerW = knownInnerW,
                            knownInnerH = knownInnerH,
                        )
                        val secW = secResolved.width
                        val secH = secResolved.height
                        val secRot = secResolved.rotation
                        val secInner = secResolved.inner
                        val secTarget = targetSecondarySlot()
                        val useLiveMirror = (activeDeviceState == GlassProjectionMath.STATE_DUAL_INNER_PRIMARY ||
                            activeDeviceState == GlassProjectionMath.STATE_DUAL_OUTER_PRIMARY) && inApp
                        if (EGL14.eglMakeCurrent(eglDisplay, secEglWindow, secEglWindow, eglContext)) {
                            if (c.handoffStyle == GlassFlag.STYLE_CYBERPUNK && dualDarkness > 0.001f) {
                                val secCyberAlpha = if (dualFade.isBlackout()) 1f else dualDarkness.coerceIn(0f, 1f)
                                cyberOverlay.draw(bufferSize, timeSec, secCyberAlpha, secW, secH)
                                EGL14.eglSwapBuffers(eglDisplay, secEglWindow)
                                drawGate.reset()
                            } else if (c.dualScreen && dualFade.isBlackout()) {
                                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
                                GLES20.glViewport(0, 0, bufferSize, bufferSize)
                                GLES20.glClearColor(0f, 0f, 0f, 1f)
                                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                                EGL14.eglSwapBuffers(eglDisplay, secEglWindow)
                            } else {
                                var activePyr: GlassBlurPyramid? = null
                                var srcW = sw
                                var srcH = sh
                                var srcTurn = turn
                                if (useLiveMirror && hasTexture) {
                                    activePyr = pyramid
                                } else if (snapReady.contains(secTarget)) {
                                    if (secTarget != lastSecSlot) {
                                        snapTex[secTarget]?.let { src ->
                                            secPyramid.updateFromLevel0Tex(src)
                                            lastSecSlot = secTarget
                                        }
                                    }
                                    val meta = snapMeta[secTarget] ?: defaultSlotMeta(secTarget)
                                    activePyr = secPyramid
                                    srcW = meta.width
                                    srcH = meta.height
                                    srcTurn = meta.turn
                                } else if (hasTexture) {
                                    activePyr = pyramid
                                }
                                if (activePyr != null) {
                                    val secTurn = GlassProjectionMath.turn(secInner, secRot, secW, secH)
                                    val secTilt = GlassProjectionMath.secondaryProjectionTilt(eased, poseBlocked || held)
                                    val secStrength = (c.blurPercent / 100f).coerceIn(0f, 2f)
                                    activePyr.bind(program, bufferSize, bufferSize)
                                    GLES20.glUniform1f(uTilt, Math.toRadians(secTilt.toDouble()).toFloat())
                                    GLES20.glUniform1f(uCrop, 0f)
                                    GLES20.glUniform1f(uInner, if (secInner) 1f else 0f)
                                    GLES20.glUniform1f(uTurn, secTurn.toFloat())
                                    GLES20.glUniform1f(uSourceTurn, srcTurn.toFloat())
                                    GLES20.glUniform1f(uOpacity, 1f)
                                    GLES20.glUniform1f(uStrength, secStrength)
                                    GLES20.glUniform2f(uScreen, secW.toFloat(), secH.toFloat())
                                    GLES20.glUniform2f(uSourceScreen, srcW.toFloat(), srcH.toFloat())
                                    GLES20.glUniform1f(uDarkness, dualDarkness)
                                    GLES20.glUniform1f(uFade, 1f)
                                    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
                                    EGL14.eglSwapBuffers(eglDisplay, secEglWindow)
                                    drawGate.reset()
                                }
                            }
                        }
                        EGL14.eglMakeCurrent(eglDisplay, eglWindow, eglWindow, eglContext)
                    }

                    if (idle && secActive) {
                        awaitWake(observedWake, 33L)
                    } else {
                        awaitWake(observedWake, 8L)
                    }
                }
            } catch (t: Throwable) {
                HookRuntime.log("GLASS 渲染异常：${t.javaClass.simpleName}: ${t.message}")
            } finally {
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
                runCatching {
                    if (snapTex.isNotEmpty()) {
                        val ids = snapTex.values.toIntArray()
                        GLES20.glDeleteTextures(ids.size, ids, 0)
                    }
                }
                runCatching { cyberOverlay?.close() }
                runCatching { secPyramid?.close() }
                runCatching { pyramid?.close() }
                runCatching { if (program != 0) GLES20.glDeleteProgram(program) }
                runCatching { if (oesTex != 0) GLES20.glDeleteTextures(1, intArrayOf(oesTex), 0) }
                runCatching {
                    if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
                        EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                        if (secEglWindow != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, secEglWindow)
                        if (eglWindow != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, eglWindow)
                        if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
                        EGL14.eglTerminate(eglDisplay)
                    }
                }
            }
        }
    }
}
