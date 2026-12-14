package com.frederic22.hyperextreme.hook

// MODIFIED(2026-12-15, 0xav10086): 1.1.6.1 递增 z 序挂载与 SurfaceFlinger 提交回调，支持跨效果先挂新层后撤旧层。

import android.os.Handler
import android.os.Looper
import android.view.SurfaceControl
import com.frederic22.hyperextreme.data.HookWallpaperControl.Chain
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** 管理当前一轮挂层。摘层不依赖 GL 线程能否及时从交换缓冲返回。 */
internal class WallpaperLayerCleanup(private val label: String) {
    private val handles = linkedSetOf<SurfaceControl>()
    private val zAssigned = hashSetOf<SurfaceControl>()
    // 本 fork 的 DYN / ORIENT / SCROLL 不在独立三链枚举中，按可空匹配避免 IllegalArgumentException。
    private val chain: Chain? = Chain.entries.find { it.name == label }
    private var generation = 0L
    private var mountedRecord: String? = null
    private var requested = 0L
    @Volatile var acceptingLayers = false
        private set

    @Synchronized fun requestStart(): Long = ++requested

    @Synchronized fun isLatest(request: Long): Boolean = requested == request

    fun begin(request: Long, key: String = ""): Boolean {
        // Provider 调用在 GL 线程执行，不持有挂层锁，停用可以立即取消本轮。
        val c = chain
        val current = if (c != null && key.isNotEmpty()) WallpaperOwner.generation(c, key) else 0L
        return accept(request, current)
    }

    @Synchronized private fun accept(request: Long, current: Long): Boolean {
        if (requested != request) return false
        generation = current
        acceptingLayers = true
        return true
    }

    @Synchronized fun track(surface: SurfaceControl) {
        if (!acceptingLayers) {
            surface.release()
            error("挂层已取消")
        }
        handles.add(surface)
    }

    @Synchronized fun mount(transaction: SurfaceControl.Transaction) {
        check(acceptingLayers) { "挂层已取消" }
        // 为新挂载的层分配严格递增的正 z 序（>0），保证新层始终盖在系统壁纸（z=0）
        // 与尚未撤下的旧效果层之上，实现跨效果切换零空档、零闪图。
        val z = nextLayerZ.incrementAndGet()
        for (sc in handles) {
            if (sc.isValid && zAssigned.add(sc)) {
                runCatching { transaction.setLayer(sc, z) }
            }
        }
        val seq = mountSeq.incrementAndGet()
        runCatching {
            transaction.addTransactionCommittedListener(Executor { main.post(it) }) {
                notifyMounted(label, seq)
            }
        }.onFailure {
            main.post { notifyMounted(label, seq) }
        }
        transaction.apply()
        mountedRecord = chain?.let { WallpaperOwner.mounted(it, generation, requested) }
    }

    @Synchronized fun whileActive(block: () -> Unit) {
        if (acceptingLayers) block()
    }

    @Synchronized fun cancel() {
        requested++
        detach()
    }

    @Synchronized fun detach() {
        acceptingLayers = false
        val layers = handles.toList()
        handles.clear()
        zAssigned.clear()
        retire(layers, mountedRecord)
        mountedRecord = null
    }

    @Synchronized fun discard(layers: List<SurfaceControl>) {
        val dropped = layers.filter { handles.remove(it) }
        dropped.forEach { zAssigned.remove(it) }
        retire(dropped)
    }

    private fun retire(layers: List<SurfaceControl>, record: String? = null, attempt: Int = 1) {
        if (layers.isEmpty()) return
        runCatching {
            SurfaceControl.Transaction().use { tx ->
                for (layer in layers) if (layer.isValid) {
                    tx.setVisibility(layer, false).reparent(layer, null)
                }
                tx.addTransactionCommittedListener(Executor { main.post(it) }) {
                    layers.forEach(SurfaceControl::release)
                    if (record != null) chain?.let { WallpaperOwner.retired(it, record) }
                    HookRuntime.log("$label 停用撤层已提交（${layers.size} 层）")
                }
                tx.apply()
            }
        }.onFailure {
            HookRuntime.log("$label 撤层事务失败（第 $attempt 次）：$it")
            if (attempt < 3) main.postDelayed({ retire(layers, record, attempt + 1) }, 40L)
        }
    }

    companion object {
        private val main by lazy { Handler(Looper.getMainLooper()) }
        private val nextLayerZ = AtomicInteger(0)
        private val mountSeq = AtomicLong(0L)
        private val latestSeqByLabel = ConcurrentHashMap<String, Long>()
        @Volatile private var onMountedListener: ((label: String, seq: Long) -> Unit)? = null

        fun setOnMountedListener(listener: ((label: String, seq: Long) -> Unit)?) {
            onMountedListener = listener
        }

        fun mountSeqOf(label: String): Long = latestSeqByLabel[label] ?: 0L

        private fun notifyMounted(label: String, seq: Long) {
            latestSeqByLabel.compute(label) { _, prev ->
                if (prev == null || seq > prev) seq else prev
            }
            runCatching { onMountedListener?.invoke(label, seq) }
        }
    }
}

