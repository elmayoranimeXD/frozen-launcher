package com.example.util

import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import com.example.BuildConfig

/**
 * Medidor de latencia de apertura (solo activo en compilaciones DEBUG).
 * Registra en Logcat (`FrostTiming`):
 * 1) comando de habilitar (y vía usada: Binder directo vs fallback shell)
 * 2) confirmación de que está habilitada / intent listo
 * 3) startActivity
 * 4) primer frame (Choreographer + pérdida de foco de ventana hacia la app destino)
 */
object LaunchTimingLogger {

    const val TAG = "FrostTiming"

    @Volatile
    private var activeSession: Session? = null

    class Session(
        val packageName: String,
        val wasFrozen: Boolean
    ) {
        private val tapNanos: Long = SystemClock.elapsedRealtimeNanos()
        private var afterEnableNanos: Long = tapNanos
        private var afterConfirmNanos: Long = tapNanos
        private var afterStartActivityNanos: Long = tapNanos

        private var enableDurationMs: Double = 0.0
        private var confirmWaitMs: Double = 0.0
        private var startActivityDurationMs: Double = 0.0
        private var transportUsed: String = "none"
        private var retriesUsed: Int = 0
        private var launcherFrameLogged = false
        private var focusLostLogged = false

        fun markEnableDone(transport: String) {
            if (!BuildConfig.DEBUG) return
            val now = SystemClock.elapsedRealtimeNanos()
            enableDurationMs = (now - tapNanos) / 1_000_000.0
            afterEnableNanos = now
            transportUsed = transport.ifBlank { "unknown" }
            Log.d(
                TAG,
                "[$packageName] 1.enable_cmd=$enableDurationMs ms (via=$transportUsed, frozen=$wasFrozen)"
            )
        }

        fun markEnabledConfirmed(retries: Int) {
            if (!BuildConfig.DEBUG) return
            val now = SystemClock.elapsedRealtimeNanos()
            retriesUsed = retries
            confirmWaitMs = (now - afterEnableNanos) / 1_000_000.0
            afterConfirmNanos = now
            Log.d(
                TAG,
                "[$packageName] 2.enabled_confirmed=$confirmWaitMs ms (retries=$retriesUsed, since_tap=${elapsedSinceTapMs(now)} ms)"
            )
        }

        fun markStartActivityDone() {
            if (!BuildConfig.DEBUG) return
            val now = SystemClock.elapsedRealtimeNanos()
            startActivityDurationMs = (now - afterConfirmNanos) / 1_000_000.0
            afterStartActivityNanos = now
            Log.d(
                TAG,
                "[$packageName] 3.startActivity=$startActivityDurationMs ms (since_tap=${elapsedSinceTapMs(now)} ms)"
            )
            scheduleFirstFrameCallback()
        }

        fun markWindowFocusLostToTarget() {
            if (!BuildConfig.DEBUG || focusLostLogged) return
            val now = SystemClock.elapsedRealtimeNanos()
            val sinceTap = elapsedSinceTapMs(now)
            if (sinceTap > 10_000.0) return
            focusLostLogged = true
            Log.d(
                TAG,
                "[$packageName] 4b.target_window_focus=${formatMs(sinceTap)} ms desde toque | resumen: enable=${formatMs(enableDurationMs)}ms + confirm=${formatMs(confirmWaitMs)}ms + startActivity=${formatMs(startActivityDurationMs)}ms"
            )
        }

        fun cancel() {
            if (activeSession === this) {
                activeSession = null
            }
        }

        private fun scheduleFirstFrameCallback() {
            val postFrame = {
                try {
                    Choreographer.getInstance().postFrameCallback { frameTimeNanos ->
                        if (launcherFrameLogged) return@postFrameCallback
                        launcherFrameLogged = true
                        val now = SystemClock.elapsedRealtimeNanos()
                        val frameWaitMs = (now - afterStartActivityNanos) / 1_000_000.0
                        Log.d(
                            TAG,
                            "[$packageName] 4a.first_frame=${formatMs(frameWaitMs)} ms tras startActivity (frameTs=${frameTimeNanos / 1_000_000} ms, total_launcher=${formatMs(elapsedSinceTapMs(now))} ms)"
                        )
                    }
                } catch (_: Throwable) {
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) {
                postFrame()
            } else {
                android.os.Handler(Looper.getMainLooper()).post { postFrame() }
            }
        }

        private fun elapsedSinceTapMs(nowNanos: Long): Double =
            (nowNanos - tapNanos) / 1_000_000.0

        private fun formatMs(value: Double): String =
            String.format(java.util.Locale.US, "%.2f", value)
    }

    fun start(packageName: String, wasFrozen: Boolean): Session {
        val session = Session(packageName, wasFrozen)
        if (BuildConfig.DEBUG) {
            activeSession = session
            Log.d(TAG, "[$packageName] 0.tap (frozen=$wasFrozen)")
        }
        return session
    }

    fun onMainWindowFocusLost() {
        if (!BuildConfig.DEBUG) return
        activeSession?.markWindowFocusLostToTarget()
    }
}
