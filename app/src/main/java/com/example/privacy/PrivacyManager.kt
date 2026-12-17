package com.example.privacy

import android.os.SystemClock
import com.example.data.prefs.UnlockTimeoutOption
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * Gestor en memoria del estado de desbloqueo temporal de carpetas bloqueadas y Espacio privado (v4c).
 * - Soporta tiempos configurables: 30 s, 2 min o hasta apagar la pantalla.
 * - Al apagarse la pantalla (`onScreenOff`) o bloquear manualmente (`lockAllNow`),
 *   invalida todas las sesiones al instante y emite un evento para cerrar capas abiertas.
 */
class PrivacyManager(
    private val clockElapsedMs: () -> Long = { SystemClock.elapsedRealtime() }
) {

    sealed interface LockEvent {
        data object ScreenOffRelock : LockEvent
        data object ManualRelock : LockEvent
    }

    private val lock = Any()

    /** `Long.MAX_VALUE` indica desbloqueado hasta apagar la pantalla; `0L` indica bloqueado. */
    private var privateSpaceDeadlineMs: Long = 0L
    private val folderDeadlinesMs = HashMap<String, Long>()

    private val _lockEvents = MutableSharedFlow<LockEvent>(extraBufferCapacity = 8)
    val lockEvents: SharedFlow<LockEvent> = _lockEvents.asSharedFlow()

    fun isPrivateSpaceUnlocked(): Boolean {
        synchronized(lock) {
            return isDeadlineActive(privateSpaceDeadlineMs).also { active ->
                if (!active) privateSpaceDeadlineMs = 0L
            }
        }
    }

    fun markPrivateSpaceUnlocked(option: UnlockTimeoutOption) {
        synchronized(lock) {
            privateSpaceDeadlineMs = computeDeadline(option)
        }
    }

    fun lockPrivateSpace() {
        synchronized(lock) {
            privateSpaceDeadlineMs = 0L
        }
    }

    fun isFolderUnlocked(folderId: String): Boolean {
        if (folderId.isBlank()) return false
        synchronized(lock) {
            val deadline = folderDeadlinesMs[folderId] ?: return false
            val active = isDeadlineActive(deadline)
            if (!active) {
                folderDeadlinesMs.remove(folderId)
            }
            return active
        }
    }

    fun markFolderUnlocked(folderId: String, option: UnlockTimeoutOption) {
        if (folderId.isBlank()) return
        synchronized(lock) {
            folderDeadlinesMs[folderId] = computeDeadline(option)
        }
    }

    fun lockFolder(folderId: String) {
        if (folderId.isBlank()) return
        synchronized(lock) {
            folderDeadlinesMs.remove(folderId)
        }
    }

    fun onScreenOff() {
        synchronized(lock) {
            privateSpaceDeadlineMs = 0L
            folderDeadlinesMs.clear()
        }
        _lockEvents.tryEmit(LockEvent.ScreenOffRelock)
    }

    fun lockAllNow() {
        synchronized(lock) {
            privateSpaceDeadlineMs = 0L
            folderDeadlinesMs.clear()
        }
        _lockEvents.tryEmit(LockEvent.ManualRelock)
    }

    fun activeUnlockedFolderCount(): Int {
        synchronized(lock) {
            val now = clockElapsedMs()
            val iter = folderDeadlinesMs.entries.iterator()
            var count = 0
            while (iter.hasNext()) {
                val entry = iter.next()
                val d = entry.value
                if (d == Long.MAX_VALUE || (d > 0L && now < d)) {
                    count++
                } else {
                    iter.remove()
                }
            }
            return count
        }
    }

    private fun computeDeadline(option: UnlockTimeoutOption): Long {
        return if (option == UnlockTimeoutOption.UNTIL_SCREEN_OFF || option.durationMs < 0L) {
            Long.MAX_VALUE
        } else {
            clockElapsedMs() + option.durationMs
        }
    }

    private fun isDeadlineActive(deadline: Long): Boolean {
        if (deadline <= 0L) return false
        if (deadline == Long.MAX_VALUE) return true
        return clockElapsedMs() < deadline
    }
}
