package com.example.smart

import com.example.crash.CrashReporter
import com.example.data.db.AppLaunchEventEntity
import com.example.data.db.LauncherRepository
import com.example.data.prefs.PreferencesRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Gestor del Escritorio inteligente (v4b):
 * - Registra aperturas en un búfer en memoria y las persiste por lotes en segundo plano.
 * - Aplica retención automática de 90 días.
 * - Respeta interruptor global y lista de apps excluidas (nunca registradas ni sugeridas).
 * - Mantiene en caché las listas calculadas y SOLO recalcula cuando al menos un widget
 *   inteligente está visible y ha habido nuevas aperturas o un cambio de franja horaria.
 */
class SmartDesktopManager(
    private val repository: LauncherRepository,
    private val prefsRepo: PreferencesRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() }
) {

    companion object {
        const val BATCH_FLUSH_THRESHOLD = 5
        const val BATCH_FLUSH_DELAY_MS = 3_000L
        private const val PRUNE_INTERVAL_MS = 24L * 60L * 60L * 1000L
    }

    private val scope = CoroutineScope(
        SupervisorJob() + ioDispatcher + CrashReporter.coroutineExceptionHandler
    )
    private val bufferLock = Any()
    private val computeMutex = Mutex()
    private val pendingEvents = ArrayDeque<AppLaunchEventEntity>()
    private var scheduledFlushJob: Job? = null

    @Volatile
    private var enabledCached: Boolean = true

    @Volatile
    private var excludedCached: Set<String> = emptySet()

    @Volatile
    private var hiddenCached: Set<String> = emptySet()

    private fun isBlockedPackage(packageName: String): Boolean =
        packageName in excludedCached || packageName in hiddenCached

    private fun allBlockedCached(): Set<String> {
        val ex = excludedCached
        val hi = hiddenCached
        return when {
            ex.isEmpty() -> hi
            hi.isEmpty() -> ex
            else -> ex + hi
        }
    }

    @Volatile
    private var lastPruneAttemptMs: Long = 0L

    private val revisionCounter = AtomicLong(0L)
    private val recomputationCounter = AtomicInteger(0)

    private val _revisionFlow = MutableStateFlow(0L)
    val revisionFlow: StateFlow<Long> = _revisionFlow.asStateFlow()

    private val _snapshot = MutableStateFlow(SmartDesktopSnapshot(enabled = true, hasComputed = false))
    val snapshot: StateFlow<SmartDesktopSnapshot> = _snapshot.asStateFlow()

    val recomputationCount: Int
        get() = recomputationCounter.get()

    val pendingBufferSize: Int
        get() = synchronized(bufferLock) { pendingEvents.size }

    init {
        scope.launch {
            prefsRepo.preferencesFlow
                .map { it.smartDesktopEnabled }
                .distinctUntilChanged()
                .collect { enabled ->
                    val changed = enabledCached != enabled
                    enabledCached = enabled
                    if (!enabled) {
                        clearPendingBufferOnly()
                        val rev = bumpRevision()
                        val nowCtx = SmartAppScorer.extractTimeContext(clock(), zoneIdProvider())
                        _snapshot.value = SmartDesktopSnapshot(
                            enabled = false,
                            hasComputed = true,
                            computedHour = nowCtx.hourOfDay,
                            computedIsWeekend = nowCtx.isWeekend,
                            revision = rev
                        )
                    } else if (changed) {
                        bumpRevision()
                    }
                }
        }
        scope.launch {
            repository.smartExcludedPackages
                .distinctUntilChanged()
                .collect {
                    computeMutex.withLock {
                        val latest = repository.getSmartExcludedPackagesOnce()
                        val prev = excludedCached
                        excludedCached = latest
                        if (latest != prev) {
                            removePackagesFromPendingBuffer(latest)
                            val rev = bumpRevision()
                            filterActiveSnapshot(latest, rev - 1L)
                        }
                    }
                }
        }
        scope.launch {
            repository.hiddenPackages
                .distinctUntilChanged()
                .collect {
                    computeMutex.withLock {
                        val latest = repository.getHiddenPackagesOnce()
                        val prev = hiddenCached
                        hiddenCached = latest
                        if (latest != prev) {
                            removePackagesFromPendingBuffer(latest)
                            val rev = bumpRevision()
                            filterActiveSnapshot(latest, rev - 1L)
                        }
                    }
                }
        }
    }

    private fun filterActiveSnapshot(blocked: Set<String>, newRevision: Long) {
        val current = _snapshot.value
        if (current.hasComputed && blocked.isNotEmpty()) {
            val filteredSuggested = current.suggestedNowPackages.filterNot { it in blocked }
            _snapshot.value = current.copy(
                recentPackages = current.recentPackages.filterNot { it in blocked },
                mostUsed7DaysPackages = current.mostUsed7DaysPackages.filterNot { it in blocked },
                mostUsed30DaysPackages = current.mostUsed30DaysPackages.filterNot { it in blocked },
                suggestedNowPackages = filteredSuggested,
                hasEnoughSuggestionData = filteredSuggested.isNotEmpty(),
                revision = newRevision
            )
        }
    }

    /**
     * Registra una apertura desde el launcher en el búfer de escritura por lotes.
     * No bloquea el hilo principal y omite apps excluidas o si la función está desactivada.
     */
    fun recordAppLaunch(packageName: String, nowMillis: Long = clock()): Boolean {
        val cleanPkg = packageName.trim()
        if (cleanPkg.isEmpty()) return false
        if (!enabledCached) return false
        if (isBlockedPackage(cleanPkg)) return false

        val ctx = SmartAppScorer.extractTimeContext(nowMillis, zoneIdProvider())
        val event = AppLaunchEventEntity(
            packageName = cleanPkg,
            timestampMs = nowMillis,
            hourOfDay = ctx.hourOfDay,
            isWeekend = ctx.isWeekend
        )

        val shouldFlushImmediately: Boolean
        synchronized(bufferLock) {
            if (!enabledCached || isBlockedPackage(cleanPkg)) return false
            pendingEvents.addLast(event)
            shouldFlushImmediately = pendingEvents.size >= BATCH_FLUSH_THRESHOLD
        }

        bumpRevision()

        if (shouldFlushImmediately) {
            flushPendingWritesAsync()
        } else {
            scheduleDebouncedFlush()
        }
        return true
    }

    private fun scheduleDebouncedFlush() {
        synchronized(bufferLock) {
            scheduledFlushJob?.cancel()
            scheduledFlushJob = scope.launch {
                delay(BATCH_FLUSH_DELAY_MS)
                flushPendingWrites()
            }
        }
    }

    fun flushPendingWritesAsync() {
        scope.launch {
            flushPendingWrites()
        }
    }

    /**
     * Escribe el lote pendiente en Room y ejecuta limpieza de retención de 90 días si corresponde.
     */
    suspend fun flushPendingWrites(): Int {
        val batch: List<AppLaunchEventEntity>
        synchronized(bufferLock) {
            scheduledFlushJob?.cancel()
            scheduledFlushJob = null
            if (pendingEvents.isEmpty()) {
                batch = emptyList()
            } else {
                val blockedNow = allBlockedCached()
                batch = pendingEvents.filter { it.packageName !in blockedNow }
                pendingEvents.clear()
            }
        }

        if (batch.isNotEmpty()) {
            val latestExcluded = repository.getSmartExcludedPackagesOnce()
            val latestHidden = repository.getHiddenPackagesOnce()
            excludedCached = latestExcluded
            hiddenCached = latestHidden
            val latestBlocked = latestExcluded + latestHidden
            val filtered = if (latestBlocked.isEmpty()) {
                batch
            } else {
                batch.filter { it.packageName !in latestBlocked }
            }
            if (filtered.isNotEmpty()) {
                repository.insertLaunchEventsBatch(filtered)
            }
            pruneRetentionIfDue(clock())
            return filtered.size
        }

        pruneRetentionIfDue(clock())
        return 0
    }

    suspend fun pruneRetentionIfDue(nowMillis: Long = clock(), force: Boolean = false): Int {
        if (!force && (nowMillis - lastPruneAttemptMs) < PRUNE_INTERVAL_MS && lastPruneAttemptMs > 0L) {
            return 0
        }
        lastPruneAttemptMs = nowMillis
        val cutoff = SmartAppScorer.retentionCutoffMillis(nowMillis)
        return repository.pruneLaunchEventsOlderThan(cutoff)
    }

    /**
     * Recalcula la caché SOLO si hay al menos un widget inteligente visible y se produjo
     * una nueva apertura/cambio de configuración o cambió la franja horaria / tipo de día.
     */
    suspend fun refreshIfNeeded(
        hasVisibleSmartWidget: Boolean,
        nowMillis: Long = clock(),
        force: Boolean = false
    ): SmartDesktopSnapshot {
        if (!hasVisibleSmartWidget && !force) {
            return _snapshot.value
        }

        val currentEnabled = prefsRepo.getSnapshot().smartDesktopEnabled
        enabledCached = currentEnabled
        val nowCtx = SmartAppScorer.extractTimeContext(nowMillis, zoneIdProvider())
        val targetRevision = revisionCounter.get()

        val cached = _snapshot.value
        if (!force &&
            cached.hasComputed &&
            cached.enabled == currentEnabled &&
            cached.revision == targetRevision &&
            cached.computedHour == nowCtx.hourOfDay &&
            cached.computedIsWeekend == nowCtx.isWeekend
        ) {
            return cached
        }

        return computeMutex.withLock {
            val recheckedEnabled = prefsRepo.getSnapshot().smartDesktopEnabled
            enabledCached = recheckedEnabled
            val latestRevision = revisionCounter.get()
            val latestCached = _snapshot.value
            if (!force &&
                latestCached.hasComputed &&
                latestCached.enabled == recheckedEnabled &&
                latestCached.revision == latestRevision &&
                latestCached.computedHour == nowCtx.hourOfDay &&
                latestCached.computedIsWeekend == nowCtx.isWeekend
            ) {
                return@withLock latestCached
            }

            if (!recheckedEnabled) {
                val disabledSnap = SmartDesktopSnapshot(
                    enabled = false,
                    hasComputed = true,
                    computedHour = nowCtx.hourOfDay,
                    computedIsWeekend = nowCtx.isWeekend,
                    revision = latestRevision
                )
                _snapshot.value = disabledSnap
                recomputationCounter.incrementAndGet()
                return@withLock disabledSnap
            }

            flushPendingWrites()

            val excluded = repository.getSmartExcludedPackagesOnce()
            val hidden = repository.getHiddenPackagesOnce()
            excludedCached = excluded
            hiddenCached = hidden
            val allBlocked = excluded + hidden
            val installedOrFrozen = repository.getUnifiedAppsOnce()
                .map { it.packageName }
                .filterNot { it in hidden }
                .toSet()
            val allowedPackages = if (installedOrFrozen.isEmpty()) null else installedOrFrozen
            val cutoff = SmartAppScorer.retentionCutoffMillis(nowMillis)
            val events = repository.getLaunchEventsSinceOnce(cutoff)

            val computed = SmartAppScorer.computeSnapshot(
                events = events,
                excludedPackages = allBlocked,
                allowedPackages = allowedPackages,
                nowMillis = nowMillis,
                zoneId = zoneIdProvider(),
                enabled = true,
                revision = latestRevision
            )
            _snapshot.value = computed
            recomputationCounter.incrementAndGet()
            computed
        }
    }

    fun refreshIfNeededAsync(hasVisibleSmartWidget: Boolean) {
        if (!hasVisibleSmartWidget) return
        scope.launch {
            refreshIfNeeded(hasVisibleSmartWidget = true)
        }
    }

    suspend fun setEnabled(enabled: Boolean) {
        enabledCached = enabled
        prefsRepo.setSmartDesktopEnabled(enabled)
        if (!enabled) {
            clearPendingBufferOnly()
        }
        val rev = bumpRevision()
        if (!enabled) {
            val nowCtx = SmartAppScorer.extractTimeContext(clock(), zoneIdProvider())
            _snapshot.value = SmartDesktopSnapshot(
                enabled = false,
                hasComputed = true,
                computedHour = nowCtx.hourOfDay,
                computedIsWeekend = nowCtx.isWeekend,
                revision = rev
            )
        }
    }

    suspend fun clearHistory() {
        computeMutex.withLock {
            clearPendingBufferOnly()
            repository.clearAllLaunchEvents()
            val rev = bumpRevision()
            val nowCtx = SmartAppScorer.extractTimeContext(clock(), zoneIdProvider())
            _snapshot.value = SmartDesktopSnapshot(
                enabled = enabledCached,
                hasComputed = true,
                recentPackages = emptyList(),
                mostUsed7DaysPackages = emptyList(),
                mostUsed30DaysPackages = emptyList(),
                suggestedNowPackages = emptyList(),
                hasEnoughSuggestionData = false,
                computedHour = nowCtx.hourOfDay,
                computedIsWeekend = nowCtx.isWeekend,
                revision = rev
            )
        }
    }

    suspend fun setExcludedPackages(packages: Set<String>) {
        computeMutex.withLock {
            excludedCached = packages
            removePackagesFromPendingBuffer(packages)
            repository.replaceSmartExcludedApps(packages)
            bumpRevision()
            val current = _snapshot.value
            if (current.hasComputed) {
                val allBlocked = packages + hiddenCached
                val filteredSuggested = current.suggestedNowPackages.filterNot { it in allBlocked }
                _snapshot.value = current.copy(
                    recentPackages = current.recentPackages.filterNot { it in allBlocked },
                    mostUsed7DaysPackages = current.mostUsed7DaysPackages.filterNot { it in allBlocked },
                    mostUsed30DaysPackages = current.mostUsed30DaysPackages.filterNot { it in allBlocked },
                    suggestedNowPackages = filteredSuggested,
                    hasEnoughSuggestionData = filteredSuggested.isNotEmpty(),
                    revision = -1L
                )
            }
        }
    }

    /**
     * Oculta una app (v4c): añade el paquete a `hiddenCached`, limpia eventos pendientes
     * y caché activa de inmediato, y purga su historial en Room.
     */
    suspend fun purgeHiddenPackage(packageName: String) {
        val clean = packageName.trim()
        if (clean.isEmpty()) return
        computeMutex.withLock {
            val single = setOf(clean)
            hiddenCached = hiddenCached + clean
            removePackagesFromPendingBuffer(single)
            repository.hideApp(clean, clock())
            bumpRevision()
            filterActiveSnapshot(single, -1L)
        }
    }

    suspend fun onPackageUnhidden(packageName: String) {
        val clean = packageName.trim()
        if (clean.isEmpty()) return
        computeMutex.withLock {
            hiddenCached = hiddenCached - clean
            repository.unhideApp(clean)
            bumpRevision()
        }
    }

    private fun clearPendingBufferOnly() {
        synchronized(bufferLock) {
            scheduledFlushJob?.cancel()
            scheduledFlushJob = null
            pendingEvents.clear()
        }
    }

    private fun removePackagesFromPendingBuffer(packages: Set<String>) {
        if (packages.isEmpty()) return
        synchronized(bufferLock) {
            if (pendingEvents.isNotEmpty()) {
                val kept = pendingEvents.filter { it.packageName !in packages }
                pendingEvents.clear()
                kept.forEach { pendingEvents.addLast(it) }
            }
        }
    }

    private fun bumpRevision(): Long {
        val next = revisionCounter.incrementAndGet()
        _revisionFlow.value = next
        return next
    }
}
