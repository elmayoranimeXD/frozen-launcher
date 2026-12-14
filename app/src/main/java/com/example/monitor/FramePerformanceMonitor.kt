package com.example.monitor

import android.os.Handler
import android.os.HandlerThread
import android.view.FrameMetrics
import android.view.Window
import com.example.crash.CrashReporter
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicLong

data class FramePerfSnapshot(
    val totalFrames: Long,
    val slowFrames: Long,
    val slowFramePercent: Float,
    val pssKb: Long
)

/**
 * Monitor ligero de fotogramas lentos (> 16.67 ms = 60 Hz) y PSS actual del proceso.
 * Utiliza un único HandlerThread compartido y `OnFrameMetricsAvailableListener` sin asignar
 * memoria por fotograma ni afectar el rendimiento en reposo.
 */
object FramePerformanceMonitor {

    private const val SLOW_FRAME_THRESHOLD_NS = 16_666_667L

    private val totalFrames = AtomicLong(0L)
    private val slowFrames = AtomicLong(0L)

    private val lock = Any()
    private var handlerThread: HandlerThread? = null
    private var metricsHandler: Handler? = null
    private var attachedWindowRef: WeakReference<Window>? = null
    private var activeListener: Window.OnFrameMetricsAvailableListener? = null

    fun start(window: Window) {
        synchronized(lock) {
            val currentWin = attachedWindowRef?.get()
            if (currentWin === window && activeListener != null) {
                return
            }
            if (currentWin != null && activeListener != null) {
                runCatching { currentWin.removeOnFrameMetricsAvailableListener(activeListener) }
            }

            val thread = handlerThread ?: HandlerThread("frost-frame-metrics").apply {
                isDaemon = true
                start()
            }.also { handlerThread = it }

            val handler = metricsHandler ?: Handler(thread.looper).also { metricsHandler = it }
            val listener = Window.OnFrameMetricsAvailableListener { _, frameMetrics, _ ->
                if (frameMetrics == null) return@OnFrameMetricsAvailableListener
                val totalNs = frameMetrics.getMetric(FrameMetrics.TOTAL_DURATION)
                if (totalNs > 0L) {
                    totalFrames.incrementAndGet()
                    if (totalNs > SLOW_FRAME_THRESHOLD_NS) {
                        slowFrames.incrementAndGet()
                    }
                }
            }

            val registered = runCatching {
                window.addOnFrameMetricsAvailableListener(listener, handler)
                true
            }.getOrDefault(false)

            if (registered) {
                attachedWindowRef = WeakReference(window)
                activeListener = listener
            } else {
                attachedWindowRef = null
                activeListener = null
            }
        }
    }

    fun stop(window: Window) {
        synchronized(lock) {
            val listener = activeListener ?: return
            val attached = attachedWindowRef?.get()
            if (attached == null || attached === window) {
                runCatching { window.removeOnFrameMetricsAvailableListener(listener) }
                attachedWindowRef = null
                activeListener = null
            }
        }
    }

    fun snapshot(): FramePerfSnapshot {
        val total = totalFrames.get().coerceAtLeast(0L)
        val slow = slowFrames.get().coerceIn(0L, total)
        val pct = if (total > 0L) (slow.toFloat() * 100f / total.toFloat()) else 0f
        return FramePerfSnapshot(
            totalFrames = total,
            slowFrames = slow,
            slowFramePercent = pct,
            pssKb = CrashReporter.getCurrentPssKb()
        )
    }

    internal fun recordFrameDurationNsForTest(durationNs: Long) {
        if (durationNs <= 0L) return
        totalFrames.incrementAndGet()
        if (durationNs > SLOW_FRAME_THRESHOLD_NS) {
            slowFrames.incrementAndGet()
        }
    }

    internal fun reset() {
        totalFrames.set(0L)
        slowFrames.set(0L)
    }
}
