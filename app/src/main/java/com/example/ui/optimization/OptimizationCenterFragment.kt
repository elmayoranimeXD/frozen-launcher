package com.example.ui.optimization

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.FrostLauncherApp
import com.example.R
import com.example.data.db.AppEntryEntity
import com.example.data.db.FrozenAppEntity
import com.example.data.prefs.PerformanceProfile
import com.example.databinding.FragmentOptimizationCenterBinding
import com.example.exec.CommandResult
import com.example.monitor.BatteryTelemetry
import com.example.monitor.BootReceiverEntry
import com.example.monitor.DailyFreedRamPoint
import com.example.monitor.MemoryTelemetry
import com.example.monitor.StorageTelemetry
import com.example.monitor.SystemTelemetryProvider
import com.example.theme.ResolvedFrostTheme
import com.example.ui.LauncherViewModel
import com.example.ui.util.HapticHelper
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Centro de optimización (v4a):
 * 1) Resumen de RAM, historial 7 días de RAM liberada, batería y almacenamiento (StatFs).
 * 2) Apps congeladas (estado real actual, marca temporal y acciones masivas o individuales).
 * 3) Apps activas con proceso vivo (PSS ordenado de mayor a menor, actualización cada 10 s solo aquí).
 * 4) Inicio automático (BOOT_COMPLETED) reversible con filtro estricto de apps protegidas.
 */
class OptimizationCenterFragment : Fragment() {

    private var _binding: FragmentOptimizationCenterBinding? = null
    private val binding get() = _binding!!

    private val viewModel: LauncherViewModel by activityViewModels()
    private val app: FrostLauncherApp get() = viewModel.getApplication()

    private var adapter: OptimizationCenterAdapter? = null
    private val defaultItemAnimator = DefaultItemAnimator()

    private var currentMemory: MemoryTelemetry = MemoryTelemetry()
    private var currentStorage: StorageTelemetry = StorageTelemetry()
    private var currentBattery: BatteryTelemetry = BatteryTelemetry()
    private var freedTodayKb: Long = 0L
    private var last7Days: List<DailyFreedRamPoint> = emptyList()
    private var hasPrivilege: Boolean = false

    private var frozenRows: List<OptRow.FrozenAppRow> = emptyList()
    private var activeRows: List<OptRow.ActiveAppRow> = emptyList()
    private var isLoadingActive: Boolean = false
    private var bootReceivers: List<BootReceiverEntry> = emptyList()
    private var isLoadingBoot: Boolean = false

    private val frozenInFlight = HashSet<String>()
    private val activeInFlight = HashSet<String>()
    private val bootInFlight = HashSet<String>()
    private var isBulkFrozenInFlight: Boolean = false
    private var isBulkBootInFlight: Boolean = false

    private var latestSuspendListApps: List<AppEntryEntity> = emptyList()
    private var latestFrozenEntities: List<FrozenAppEntity> = emptyList()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentOptimizationCenterBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val optAdapter = OptimizationCenterAdapter(app.iconCache).also { opt ->
            opt.listeners.onFreezeUnfrozenNow = { freezeAllUnfrozenNow() }
            opt.listeners.onUnsuspendAll = { unsuspendAllNow() }
            opt.listeners.onToggleFrozenApp = { row -> toggleFrozenApp(row) }
            opt.listeners.onFreezeActiveApp = { row -> freezeActiveApp(row) }
            opt.listeners.onToggleBootReceiver = { entry, enabled -> toggleBootReceiver(entry, enabled) }
            opt.listeners.onRestoreAllBootReceivers = { restoreAllBootReceivers() }
        }
        adapter = optAdapter

        binding.rvOptimizationCenter.layoutManager = LinearLayoutManager(requireContext())
        binding.rvOptimizationCenter.adapter = optAdapter
        binding.rvOptimizationCenter.setHasFixedSize(false)
        binding.rvOptimizationCenter.setItemViewCacheSize(12)

        binding.btnOptBack.setOnClickListener {
            HapticHelper.tap(it, viewModel.preferences.value.hapticsEnabled)
            viewModel.closeOverlay()
        }
        binding.btnOptRefresh.setOnClickListener {
            HapticHelper.tap(it, viewModel.preferences.value.hapticsEnabled)
            refreshAllData(includeBootScan = true)
        }

        applyTheme(viewModel.resolvedTheme.value)
        observeViewModelFlows()
        refreshAllData(includeBootScan = true)
    }

    override fun onResume() {
        super.onResume()
        refreshSummaryAndActive(showLoadingIfEmpty = activeRows.isEmpty())
    }

    /**
     * Llamado por el temporizador único compartido (`SharedWidgetTicker`) cada 10 s
     * únicamente mientras el Centro de optimización está visible y la pantalla encendida.
     */
    fun onSharedTickerTick() {
        if (!isAdded || _binding == null) return
        refreshSummaryAndActive(showLoadingIfEmpty = false)
    }

    private fun observeViewModelFlows() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.resolvedTheme.collect { theme ->
                        applyTheme(theme)
                    }
                }
                launch {
                    app.iconCache.batchReadyPackages.collect { readyPackages ->
                        val b = _binding ?: return@collect
                        adapter?.notifyBatchReady(readyPackages, b.rvOptimizationCenter)
                    }
                }
                launch {
                    combine(
                        viewModel.suspendListApps,
                        app.launcherRepository.frozenApps
                    ) { listApps, frozenTable ->
                        listApps to frozenTable
                    }.collect { (listApps, frozenTable) ->
                        latestSuspendListApps = listApps
                        latestFrozenEntities = frozenTable
                        rebuildFrozenRows()
                        submitCombinedRows()
                    }
                }
                launch {
                    viewModel.preferences.collect {
                        refreshSummaryMetricsOnly()
                    }
                }
            }
        }
    }

    private fun applyTheme(theme: ResolvedFrostTheme) {
        val b = _binding ?: return
        b.tvOptTitle.setTextColor(theme.textColor)
        b.tvOptTitle.typeface = theme.typeface ?: Typeface.DEFAULT_BOLD
        val tint = ColorStateList.valueOf(theme.textColor)
        b.btnOptBack.imageTintList = tint
        b.btnOptRefresh.imageTintList = tint

        val targetAnimator = if (theme.performanceProfile == PerformanceProfile.LIGHT) {
            null
        } else {
            defaultItemAnimator
        }
        if (b.rvOptimizationCenter.itemAnimator !== targetAnimator) {
            b.rvOptimizationCenter.itemAnimator = targetAnimator
        }
        adapter?.updateTheme(theme, b.rvOptimizationCenter)
    }

    private fun refreshAllData(includeBootScan: Boolean) {
        refreshSummaryAndActive(showLoadingIfEmpty = activeRows.isEmpty())
        if (includeBootScan) {
            refreshBootReceivers()
        }
    }

    private fun refreshSummaryMetricsOnly() {
        viewLifecycleOwner.lifecycleScope.launch {
            loadSummaryMetricsSuspend()
            if (isAdded && _binding != null) {
                submitCombinedRows()
            }
        }
    }

    private fun refreshSummaryAndActive(showLoadingIfEmpty: Boolean) {
        val hadActiveLoading = isLoadingActive
        if (showLoadingIfEmpty) {
            isLoadingActive = true
            submitCombinedRows()
        }
        viewLifecycleOwner.lifecycleScope.launch {
            loadSummaryMetricsSuspend()
            if (hasPrivilege) {
                val scanned = scanActiveUserProcessesSuspend()
                activeRows = scanned
            } else {
                activeRows = emptyList()
            }
            if (showLoadingIfEmpty || hadActiveLoading) {
                isLoadingActive = false
            }
            rebuildFrozenRows()
            if (isAdded && _binding != null) {
                submitCombinedRows()
            }
        }
    }

    private suspend fun loadSummaryMetricsSuspend() = withContext(Dispatchers.IO) {
        val ctx = context?.applicationContext ?: return@withContext
        hasPrivilege = app.executorManager.hasPrivilegedExecutor
        if (!hasPrivilege) {
            val resolved = app.executorManager.resolveExecutor()
            hasPrivilege = (resolved.id == "root" || resolved.id == "shizuku") && resolved.isAvailable()
        }
        currentMemory = SystemTelemetryProvider.readMemoryTelemetry(ctx)
        currentStorage = SystemTelemetryProvider.readDeviceStorageStats(ctx)
        currentBattery = SystemTelemetryProvider.readBatteryTelemetry(ctx)

        val todayKey = SystemTelemetryProvider.todayDateKey()
        val prefsSnapshot = app.preferencesRepository.getSnapshot()
        val prefsTodayKb = if (prefsSnapshot.dailyFreedRamDate == todayKey) {
            prefsSnapshot.dailyFreedRamKb
        } else {
            0L
        }
        if (prefsTodayKb > 0L) {
            app.launcherRepository.ensureTodayFreedRamFloorKb(todayKey, prefsTodayKb)
        }
        val history = app.launcherRepository.getLast7DaysFreedRam()
        last7Days = history
        freedTodayKb = history.lastOrNull()?.freedKb ?: prefsTodayKb
    }

    @Suppress("DEPRECATION")
    private suspend fun scanActiveUserProcessesSuspend(): List<OptRow.ActiveAppRow> = withContext(Dispatchers.IO) {
        val ctx = context?.applicationContext ?: return@withContext emptyList()
        val executor = app.executorManager.resolveExecutor()
        if ((executor.id != "root" && executor.id != "shizuku") || !executor.isAvailable()) {
            return@withContext emptyList()
        }
        val cmdRes = executor.readActiveUserProcessesPss()
        val rawOutput = (cmdRes as? CommandResult.Success)?.output ?: return@withContext emptyList()
        val protectedPackages = app.safetyBlocklist.getDynamicBlocklist().keys
        val raw = SystemTelemetryProvider.parseActiveProcessesOutput(
            output = rawOutput,
            ignoredPackages = protectedPackages + ctx.packageName
        )
        if (raw.isEmpty()) return@withContext emptyList()

        val pm = ctx.packageManager
        val labelByPkg = latestSuspendListApps.associateBy({ it.packageName }, { it.label })

        val result = ArrayList<OptRow.ActiveAppRow>(raw.size)
        for (proc in raw) {
            val pkg = proc.packageName
            if (pkg == ctx.packageName || protectedPackages.contains(pkg)) continue
            val appInfo = try {
                pm.getApplicationInfo(pkg, PackageManager.MATCH_DISABLED_COMPONENTS)
            } catch (_: Throwable) {
                null
            } ?: continue

            val isUserApp = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) == 0 ||
                (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            if (!isUserApp) continue

            val label = labelByPkg[pkg] ?: try {
                pm.getApplicationLabel(appInfo).toString().ifBlank { pkg }
            } catch (_: Throwable) {
                pkg
            }

            result.add(
                OptRow.ActiveAppRow(
                    packageName = pkg,
                    label = label,
                    pids = proc.pids,
                    pssKb = proc.pssKb,
                    inFlight = activeInFlight.contains(pkg)
                )
            )
        }
        result.sortedWith(
            compareByDescending<OptRow.ActiveAppRow> { it.pssKb }
                .thenBy { it.label.lowercase() }
        )
    }

    private fun refreshBootReceivers() {
        isLoadingBoot = true
        submitCombinedRows()
        viewLifecycleOwner.lifecycleScope.launch {
            bootReceivers = app.bootReceiverManager.queryBootReceivers()
            isLoadingBoot = false
            if (isAdded && _binding != null) {
                submitCombinedRows()
            }
        }
    }

    private fun rebuildFrozenRows() {
        val frozenByPkg = latestFrozenEntities.associateBy { it.packageName }
        val map = LinkedHashMap<String, OptRow.FrozenAppRow>(latestSuspendListApps.size + latestFrozenEntities.size)

        for (entry in latestSuspendListApps) {
            val frozenEntity = frozenByPkg[entry.packageName]
            val liveInfo = app.appPackageMonitor.getAppInfoOrNull(entry.packageName)
            val isFrozenNow = if (liveInfo != null) {
                !liveInfo.enabled || (liveInfo.flags and ApplicationInfo.FLAG_SUSPENDED) != 0
            } else {
                frozenEntity?.isCurrentlyFrozen ?: entry.isSuspended
            }
            val frozenAt = frozenEntity?.frozenAt ?: 0L
            map[entry.packageName] = OptRow.FrozenAppRow(
                packageName = entry.packageName,
                label = entry.label,
                isFrozenNow = isFrozenNow,
                frozenAtMs = if (isFrozenNow || frozenAt > 0L) frozenAt else 0L,
                inFlight = frozenInFlight.contains(entry.packageName)
            )
        }

        for (frozenEntity in latestFrozenEntities) {
            if (map.containsKey(frozenEntity.packageName)) continue
            val liveInfo = app.appPackageMonitor.getAppInfoOrNull(frozenEntity.packageName)
            val isFrozenNow = if (liveInfo != null) {
                !liveInfo.enabled || (liveInfo.flags and ApplicationInfo.FLAG_SUSPENDED) != 0
            } else {
                frozenEntity.isCurrentlyFrozen
            }
            map[frozenEntity.packageName] = OptRow.FrozenAppRow(
                packageName = frozenEntity.packageName,
                label = frozenEntity.label,
                isFrozenNow = isFrozenNow,
                frozenAtMs = frozenEntity.frozenAt,
                inFlight = frozenInFlight.contains(frozenEntity.packageName)
            )
        }

        frozenRows = map.values.sortedWith(
            compareBy<OptRow.FrozenAppRow> { it.isFrozenNow } // descongeladas primero o por nombre? Mejor congeladas o descongeladas claras; alfabético tras agrupar
                .thenBy { it.label.lowercase() }
        )
    }

    private fun freezeAllUnfrozenNow() {
        if (isBulkFrozenInFlight) return
        isBulkFrozenInFlight = true
        submitCombinedRows()
        viewLifecycleOwner.lifecycleScope.launch {
            val res = app.suspensionManager.freezeUnfrozenSuspendListAppsNow()
            isBulkFrozenInFlight = false
            refreshSummaryAndActive(showLoadingIfEmpty = false)
            if (isAdded && _binding != null) {
                val msg = when {
                    res.attempted == 0 -> "Todas las apps de la lista ya estaban congeladas."
                    res.succeeded == res.attempted -> "Congeladas ahora: ${res.succeeded} apps."
                    else -> "Congeladas ${res.succeeded} de ${res.attempted}: ${res.errorMessage ?: "revisa Root/Shizuku"}"
                }
                showFeedback(msg)
            }
        }
    }

    private fun unsuspendAllNow() {
        if (isBulkFrozenInFlight) return
        isBulkFrozenInFlight = true
        submitCombinedRows()
        viewLifecycleOwner.lifecycleScope.launch {
            val res = app.suspensionManager.unsuspendAll()
            isBulkFrozenInFlight = false
            refreshSummaryAndActive(showLoadingIfEmpty = false)
            if (isAdded && _binding != null) {
                val msg = when {
                    res.attempted == 0 -> "No había apps congeladas ni suspendidas."
                    res.succeeded == res.attempted -> "Reactivadas ${res.succeeded} apps."
                    else -> "Reactivadas ${res.succeeded} de ${res.attempted}: ${res.errorMessage ?: ""}".trim()
                }
                showFeedback(msg)
            }
        }
    }

    private fun toggleFrozenApp(row: OptRow.FrozenAppRow) {
        if (frozenInFlight.contains(row.packageName)) return
        frozenInFlight.add(row.packageName)
        rebuildFrozenRows()
        submitCombinedRows()

        viewLifecycleOwner.lifecycleScope.launch {
            val result = if (row.isFrozenNow) {
                app.suspensionManager.unsuspendAppNow(row.packageName)
            } else {
                app.suspensionManager.suspendAppNow(row.packageName)
            }
            if (result is CommandResult.Success) {
                app.appPackageMonitor.syncAllApps()
            }
            frozenInFlight.remove(row.packageName)
            refreshSummaryAndActive(showLoadingIfEmpty = false)
            if (result is CommandResult.Failure && isAdded && _binding != null) {
                showFeedback(result.reason)
            }
        }
    }

    private fun freezeActiveApp(row: OptRow.ActiveAppRow) {
        if (activeInFlight.contains(row.packageName)) return
        activeInFlight.add(row.packageName)
        activeRows = activeRows.map {
            if (it.packageName == row.packageName) it.copy(inFlight = true) else it
        }
        submitCombinedRows()

        viewLifecycleOwner.lifecycleScope.launch {
            val result = app.suspensionManager.freezeActiveAppNow(
                packageName = row.packageName,
                knownPssKb = row.pssKb
            )
            activeInFlight.remove(row.packageName)
            when (result) {
                is CommandResult.Success -> {
                    app.appPackageMonitor.syncAllApps()
                    if (isAdded && _binding != null) {
                        showFeedback("Congelada y detenida: ${row.label}")
                    }
                    refreshSummaryAndActive(showLoadingIfEmpty = false)
                }
                is CommandResult.Failure -> {
                    activeRows = activeRows.map {
                        if (it.packageName == row.packageName) it.copy(inFlight = false) else it
                    }
                    submitCombinedRows()
                    if (isAdded && _binding != null) {
                        showFeedback(result.reason)
                    }
                }
            }
        }
    }

    private fun toggleBootReceiver(entry: BootReceiverEntry, enabled: Boolean) {
        if (bootInFlight.contains(entry.componentFlattened)) return
        bootInFlight.add(entry.componentFlattened)
        submitCombinedRows()

        viewLifecycleOwner.lifecycleScope.launch {
            val result = app.bootReceiverManager.setReceiverEnabled(entry, enabled)
            bootInFlight.remove(entry.componentFlattened)
            when (result) {
                is CommandResult.Success -> {
                    bootReceivers = bootReceivers.map { item ->
                        if (item.componentFlattened == entry.componentFlattened) {
                            item.copy(isEnabled = enabled)
                        } else {
                            item
                        }
                    }
                    submitCombinedRows()
                }
                is CommandResult.Failure -> {
                    submitCombinedRows()
                    if (isAdded && _binding != null) {
                        showFeedback(result.reason)
                    }
                }
            }
        }
    }

    private fun restoreAllBootReceivers() {
        if (isBulkBootInFlight) return
        isBulkBootInFlight = true
        submitCombinedRows()

        viewLifecycleOwner.lifecycleScope.launch {
            val res = app.bootReceiverManager.restoreAllBootReceivers()
            isBulkBootInFlight = false
            bootReceivers = app.bootReceiverManager.queryBootReceivers()
            submitCombinedRows()
            if (isAdded && _binding != null) {
                val msg = when {
                    res.attempted == 0 -> "Todos los receptores ya estaban activos."
                    res.succeeded == res.attempted -> "Restaurados ${res.succeeded} receptores de arranque."
                    else -> "Restaurados ${res.succeeded} de ${res.attempted}: ${res.errorMessage ?: ""}".trim()
                }
                showFeedback(msg)
            }
        }
    }

    private fun submitCombinedRows() {
        val currentAdapter = adapter ?: return
        val rows = ArrayList<OptRow>(16 + frozenRows.size + activeRows.size + bootReceivers.size)

        // 1. RESUMEN
        rows.add(
            OptRow.SummaryRow(
                memory = currentMemory,
                storage = currentStorage,
                battery = currentBattery,
                freedTodayKb = freedTodayKb,
                last7Days = last7Days,
                total7DaysKb = last7Days.sumOf { it.freedKb },
                hasPrivilegedExecutor = hasPrivilege
            )
        )

        // 2. APPS CONGELADAS
        val frozenNowCount = frozenRows.count { it.isFrozenNow }
        val unfrozenInListCount = frozenRows.count { !it.isFrozenNow }
        rows.add(
            OptRow.SectionHeaderRow(
                sectionId = "frozen",
                title = getString(R.string.optimization_frozen_title),
                subtitle = getString(R.string.optimization_frozen_subtitle, frozenRows.size, frozenNowCount),
                primaryActionLabel = getString(R.string.optimization_freeze_unfrozen_now),
                primaryEnabled = !isBulkFrozenInFlight && unfrozenInListCount > 0,
                secondaryActionLabel = getString(R.string.emergency_unsuspend_all),
                secondaryEnabled = !isBulkFrozenInFlight && frozenRows.isNotEmpty()
            )
        )
        if (frozenRows.isEmpty()) {
            rows.add(
                OptRow.StatusBannerRow(
                    bannerId = "frozen_empty",
                    message = getString(R.string.optimization_frozen_empty)
                )
            )
        } else {
            rows.addAll(frozenRows)
        }

        // 3. APPS ACTIVAS
        rows.add(
            OptRow.SectionHeaderRow(
                sectionId = "active",
                title = getString(R.string.optimization_active_title),
                subtitle = getString(R.string.optimization_active_subtitle)
            )
        )
        when {
            !hasPrivilege -> {
                rows.add(
                    OptRow.StatusBannerRow(
                        bannerId = "active_no_priv",
                        message = getString(R.string.optimization_active_no_privilege),
                        isWarning = true
                    )
                )
            }
            isLoadingActive && activeRows.isEmpty() -> {
                rows.add(
                    OptRow.StatusBannerRow(
                        bannerId = "active_loading",
                        message = getString(R.string.optimization_active_loading),
                        isLoading = true
                    )
                )
            }
            activeRows.isEmpty() -> {
                rows.add(
                    OptRow.StatusBannerRow(
                        bannerId = "active_empty",
                        message = getString(R.string.optimization_active_empty)
                    )
                )
            }
            else -> {
                rows.addAll(activeRows)
            }
        }

        // 4. INICIO AUTOMÁTICO (BOOT_COMPLETED)
        val disabledBootCount = bootReceivers.count { !it.isEnabled }
        rows.add(
            OptRow.SectionHeaderRow(
                sectionId = "boot",
                title = getString(R.string.optimization_boot_title),
                subtitle = if (!hasPrivilege) {
                    getString(R.string.optimization_boot_no_privilege)
                } else {
                    "${bootReceivers.size} receptores encontrados · $disabledBootCount desactivados"
                },
                warningText = getString(R.string.optimization_boot_warning),
                primaryActionLabel = getString(R.string.optimization_boot_restore_all),
                primaryEnabled = hasPrivilege && !isBulkBootInFlight && disabledBootCount > 0
            )
        )
        when {
            isLoadingBoot && bootReceivers.isEmpty() -> {
                rows.add(
                    OptRow.StatusBannerRow(
                        bannerId = "boot_loading",
                        message = getString(R.string.optimization_boot_loading),
                        isLoading = true
                    )
                )
            }
            bootReceivers.isEmpty() -> {
                rows.add(
                    OptRow.StatusBannerRow(
                        bannerId = "boot_empty",
                        message = getString(R.string.optimization_boot_empty)
                    )
                )
            }
            else -> {
                for (entry in bootReceivers) {
                    rows.add(
                        OptRow.BootReceiverRow(
                            entry = entry,
                            isPrivilegeAvailable = hasPrivilege,
                            inFlight = bootInFlight.contains(entry.componentFlattened)
                        )
                    )
                }
            }
        }

        currentAdapter.submitList(rows)
    }

    private fun showFeedback(message: String) {
        val root = _binding?.optimizationRoot ?: return
        Snackbar.make(root, message, Snackbar.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        adapter?.clearListeners()
        adapter = null
        _binding?.rvOptimizationCenter?.adapter = null
        _binding = null
        super.onDestroyView()
    }
}
