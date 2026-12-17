package com.example.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.BuildConfig
import com.example.FrostLauncherApp
import com.example.R
import com.example.crash.CrashReporter
import com.example.monitor.FramePerformanceMonitor
import com.example.data.db.AppEntryEntity
import com.example.data.prefs.ControlPanelGesture
import com.example.data.prefs.DefaultSuspendTiming
import com.example.data.prefs.ExecutorPreference
import com.example.data.prefs.FrostPreferences
import com.example.data.prefs.PerformanceProfile
import com.example.data.prefs.PrivateSpaceGesture
import com.example.data.prefs.ScreenOffSuspendTiming
import com.example.data.prefs.SuspendCommandMethod
import com.example.data.prefs.ThemeMode
import com.example.data.prefs.UnlockTimeoutOption
import com.example.databinding.FragmentSettingsBinding
import com.example.databinding.ItemCrashReportRowBinding
import com.example.databinding.ItemInstalledThemeRowBinding
import com.example.databinding.ItemSettingsHeaderBinding
import com.example.suspend.FrostAccessibilityService
import com.example.theme.FrostThemeSpec
import com.example.theme.InstalledThemeEntry
import com.example.theme.ResolvedFrostTheme
import com.example.theme.RevertThemeResult
import com.example.theme.StagedThemePreview
import com.example.theme.ThemeAppliedEvent
import com.example.theme.ThemePackageManager
import com.example.theme.ThemeValidationException
import com.example.theme.ThemeValidationReport
import com.example.ui.LauncherViewModel
import com.example.ui.common.CrashReportUiHelper
import com.example.ui.util.BlurHelper
import com.example.ui.util.FrostDialogStyler
import com.example.ui.util.GlassSurfaceTier
import com.example.ui.util.HapticHelper
import com.example.ui.util.MotionHelper
import com.example.ui.util.showFrostThemed
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File
import java.nio.charset.StandardCharsets
import kotlin.math.roundToInt

class SettingsFragment : Fragment() {

    companion object {
        private const val REQ_CODE_SHIZUKU = 4102
    }

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    private val viewModel: LauncherViewModel by activityViewModels()
    private val app: FrostLauncherApp get() = viewModel.getApplication()

    private var headerAdapter: SettingsHeaderAdapter? = null
    private var suspendListAdapter: SuspendListAdapter? = null
    private var concatAdapter: ConcatAdapter? = null
    private lateinit var linearLayoutManager: LinearLayoutManager
    private val defaultItemAnimator = DefaultItemAnimator()

    private var isBindingPrefs = false
    private var allSuspendApps: List<AppEntryEntity> = emptyList()
    private var filteredSuspendApps: List<AppEntryEntity> = emptyList()
    private var searchQuery: String = ""
    private var isSelectionMode: Boolean = false
    private val selectedPackages = LinkedHashSet<String>()
    private var frozenCount: Int = 0
    private var lastExecutorBannerText: String? = null
    private var lastShowGrantShizuku: Boolean = false
    private var lastAccStatusText: String? = null
    private var lastShowExactAlarms: Boolean = false
    private var lastBlurHintText: String = ""

    private var pendingExportSpec: FrostThemeSpec? = null
    private var pendingExportDir: File? = null
    private var pendingJsonBgUri: Uri? = null
    private var onJsonBgPickedCallback: ((Uri) -> Unit)? = null
    private var activeInfoSnackbar: Snackbar? = null
    private var activeUndoSnackbar: Snackbar? = null
    private var activeUndoToken: Long = -1L
    private var isTearingDownView: Boolean = false
    private var themeProgressDialog: AlertDialog? = null
    private var themeProgressMessageView: TextView? = null

    private val importThemeLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                handleImportThemeUri(uri)
            }
        }

    private val pickJsonBgLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                pendingJsonBgUri = uri
                onJsonBgPickedCallback?.invoke(uri)
            }
        }

    private val pickStandaloneBgLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                handleStandaloneBackgroundUri(uri)
            }
        }

    private val exportThemeLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            val spec = pendingExportSpec
            val dir = pendingExportDir
            pendingExportSpec = null
            pendingExportDir = null
            if (uri != null && spec != null) {
                handleExportThemeUri(uri, spec, dir)
            }
        }

    private val shizukuPermissionListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            val b = _binding
            if (!isAdded || b == null || requestCode != REQ_CODE_SHIZUKU) {
                return@OnRequestPermissionResultListener
            }
            val granted = grantResult == PackageManager.PERMISSION_GRANTED
            val msg = if (granted) {
                app.executorManager.warmupAsync()
                "Permiso de Shizuku concedido."
            } else {
                "Permiso de Shizuku denegado."
            }
            Snackbar.make(b.settingsRoot, msg, Snackbar.LENGTH_SHORT).show()
            refreshSystemStatus()
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        isTearingDownView = false
        activeUndoToken = -1L

        try {
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Throwable) {
        }

        setupToolbarAndBatchListeners()
        setupUnifiedRecycler()
        applyThemeToSettingsChrome(viewModel.resolvedTheme.value)
        observeData()
        updateBlurHint()
    }

    override fun onResume() {
        super.onResume()
        refreshSystemStatus()
        updateBlurHint()
        headerAdapter?.currentBinding?.let {
            syncCrashReportsUi(it)
            syncThemesUi(it)
        }
    }

    override fun onDestroyView() {
        try {
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
        } catch (_: Throwable) {
        }
        onJsonBgPickedCallback = null
        isTearingDownView = true
        activeInfoSnackbar?.dismiss()
        activeInfoSnackbar = null
        activeUndoSnackbar?.dismiss()
        activeUndoSnackbar = null
        activeUndoToken = -1L
        dismissThemeProcessingProgress()
        binding.rvSettingsUnified.adapter = null
        suspendListAdapter?.clearListeners()
        suspendListAdapter = null
        headerAdapter?.clearReferences()
        headerAdapter = null
        concatAdapter = null
        _binding = null
        super.onDestroyView()
    }

    private fun setupToolbarAndBatchListeners() {
        binding.btnSettingsBack.setOnClickListener {
            HapticHelper.tap(it, viewModel.preferences.value.hapticsEnabled)
            viewModel.closeOverlay()
        }

        binding.btnBatchSelectAll.setOnClickListener {
            val visiblePkgs = filteredSuspendApps.map { it.packageName }
            if (selectedPackages.containsAll(visiblePkgs) && visiblePkgs.isNotEmpty()) {
                selectedPackages.removeAll(visiblePkgs.toSet())
            } else {
                selectedPackages.addAll(visiblePkgs)
            }
            submitSuspendRows()
            updateBatchBar()
        }

        binding.btnBatchCancel.setOnClickListener {
            exitSelectionMode()
        }

        binding.btnBatchMode.setOnClickListener {
            showBatchModeDialog()
        }

        binding.btnBatchTiming.setOnClickListener {
            showBatchTimingDialog()
        }

        binding.btnBatchException.setOnClickListener {
            showBatchExceptionDialog()
        }
    }

    private fun setupUnifiedRecycler() {
        val vm = viewModel
        val application = app
        val initialTheme = vm.resolvedTheme.value
        val header = SettingsHeaderAdapter().apply {
            updateTheme(initialTheme)
            onHeaderCreatedListener = { hb -> setupHeaderListeners(hb) }
            onHeaderBindListener = { hb -> syncHeaderState(hb) }
        }
        headerAdapter = header

        val suspendAdapter = SuspendListAdapter(
            iconCache = vm.iconCache,
            globalMethodProvider = { vm.preferences.value.suspendCommandMethod },
            globalTimingProvider = { vm.preferences.value.defaultSuspendTiming },
            globalCustomSecondsProvider = { vm.preferences.value.defaultCustomDelaySeconds }
        ).apply {
            updateTheme(initialTheme)
            listeners.onPickMode = { entry ->
                vm.requestChangeModeDialog(entry)
            }
            listeners.onPickTiming = { entry ->
                if (isAdded) showPerAppTimingDialog(entry)
            }
            listeners.onToggleKeepAlive = { entry, keepAlive ->
                if (isAdded) {
                    viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                        application.launcherRepository.setKeepAliveException(entry.packageName, keepAlive)
                    }
                }
            }
            listeners.onRemove = { entry ->
                if (isAdded) {
                    viewLifecycleOwner.lifecycleScope.launch {
                        application.suspensionManager.unfreezePermanently(entry.packageName)
                    }
                }
            }
            listeners.onToggleSelection = { entry ->
                if (isAdded) togglePackageSelection(entry.packageName)
            }
            listeners.onLongPressSelect = { entry ->
                if (isAdded) {
                    if (!isSelectionMode) {
                        isSelectionMode = true
                    }
                    togglePackageSelection(entry.packageName)
                }
            }
        }
        suspendListAdapter = suspendAdapter

        val concatConfig = ConcatAdapter.Config.Builder()
            .setIsolateViewTypes(true)
            .setStableIdMode(ConcatAdapter.Config.StableIdMode.ISOLATED_STABLE_IDS)
            .build()
        val combinedAdapter = ConcatAdapter(concatConfig, header, suspendAdapter)
        concatAdapter = combinedAdapter

        linearLayoutManager = LinearLayoutManager(binding.root.context).apply {
            initialPrefetchItemCount = 8
        }

        binding.rvSettingsUnified.apply {
            layoutManager = linearLayoutManager
            adapter = combinedAdapter
            setItemViewCacheSize(16)
            recycledViewPool.setMaxRecycledViews(1, 24)
        }
    }

    private fun applyThemeToSettingsChrome(theme: ResolvedFrostTheme) {
        val b = _binding ?: return
        b.tvSettingsTitle.setTextColor(theme.textColor)
        b.tvSettingsTitle.typeface = theme.typeface ?: Typeface.DEFAULT_BOLD
        b.btnSettingsBack.imageTintList = ColorStateList.valueOf(theme.textColor)
        MotionHelper.attachPressScaleFeedback(b.btnSettingsBack) { viewModel.resolvedTheme.value }

        BlurHelper.applyGlassSurface(
            view = b.layoutBatchActions,
            theme = theme,
            cornerRadiusDp = theme.dockCornerRadiusDp,
            alpha = maxOf(theme.settingsAlpha, 232).coerceIn(0, 255),
            shadowElevationDp = 12f,
            tier = GlassSurfaceTier.FLOATING
        )
        val regularTf = theme.typeface ?: Typeface.DEFAULT
        val boldTf = theme.typeface ?: Typeface.DEFAULT_BOLD
        b.tvBatchSelectionCount.setTextColor(theme.accentColor)
        b.tvBatchSelectionCount.typeface = boldTf
        listOf(b.btnBatchSelectAll, b.btnBatchCancel).forEach { btn ->
            btn.setTextColor(theme.textColor)
            btn.typeface = regularTf
        }
        listOf(b.btnBatchMode, b.btnBatchTiming, b.btnBatchException).forEach { btn ->
            btn.setTextColor(theme.textColor)
            btn.typeface = boldTf
            btn.strokeColor = ColorStateList.valueOf(theme.outlineColor)
        }

        val targetAnimator = if (theme.performanceProfile == PerformanceProfile.LIGHT) {
            null
        } else {
            defaultItemAnimator
        }
        if (b.rvSettingsUnified.itemAnimator !== targetAnimator) {
            b.rvSettingsUnified.itemAnimator = targetAnimator
        }
    }

    private fun setupHeaderListeners(hb: ItemSettingsHeaderBinding) {
        val vm = viewModel
        val application = app
        hb.btnSettingsUnsuspendAll.setOnClickListener {
            HapticHelper.tap(it, vm.preferences.value.hapticsEnabled)
            vm.requestEmergencyUnsuspendAll()
        }

        hb.btnOpenOptimizationCenter.setOnClickListener {
            HapticHelper.tap(it, vm.preferences.value.hapticsEnabled)
            vm.openOptimizationCenter(fromSettings = true)
        }

        hb.btnSettingsReorganize.setOnClickListener {
            HapticHelper.tap(it, vm.preferences.value.hapticsEnabled)
            vm.requestReorganize()
        }

        hb.chipGroupTheme.setOnCheckedStateChangeListener { group, checkedIds ->
            if (isBindingPrefs || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            HapticHelper.tap(group, vm.preferences.value.hapticsEnabled)
            val mode = when (checkedIds.first()) {
                R.id.chipThemeLight -> ThemeMode.LIGHT
                R.id.chipThemeDark -> ThemeMode.DARK
                else -> ThemeMode.SYSTEM
            }
            viewLifecycleOwner.lifecycleScope.launch {
                app.preferencesRepository.setThemeMode(mode)
            }
        }

        hb.switchBlur.setOnCheckedChangeListener { btn, isChecked ->
            if (isBindingPrefs) return@setOnCheckedChangeListener
            HapticHelper.toggle(btn, vm.preferences.value.hapticsEnabled)
            viewLifecycleOwner.lifecycleScope.launch {
                app.preferencesRepository.setBlurEnabled(isChecked)
            }
        }

        hb.switchHaptics.setOnCheckedChangeListener { btn, isChecked ->
            if (isBindingPrefs) return@setOnCheckedChangeListener
            HapticHelper.toggle(btn, isChecked)
            viewLifecycleOwner.lifecycleScope.launch {
                app.preferencesRepository.setHapticsEnabled(isChecked)
            }
        }

        hb.chipGroupPerformanceProfile.setOnCheckedStateChangeListener { group, checkedIds ->
            if (isBindingPrefs || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            HapticHelper.tap(group, vm.preferences.value.hapticsEnabled)
            val profile = when (checkedIds.first()) {
                R.id.chipProfileLight -> PerformanceProfile.LIGHT
                R.id.chipProfileFull -> PerformanceProfile.FULL
                else -> PerformanceProfile.BALANCED
            }
            viewLifecycleOwner.lifecycleScope.launch {
                app.preferencesRepository.setPerformanceProfile(profile)
            }
        }

        hb.sliderDesktopTextScale.addOnChangeListener { _, value, fromUser ->
            val pct = (value * 100f).roundToInt()
            hb.tvTextScaleValue.text = "$pct%"
            if (fromUser && !isBindingPrefs) {
                viewLifecycleOwner.lifecycleScope.launch {
                    app.preferencesRepository.setDesktopTextScale(value)
                }
            }
        }
        hb.sliderDesktopTextScale.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) = Unit
            override fun onStopTrackingTouch(slider: Slider) {
                if (!isBindingPrefs) {
                    viewLifecycleOwner.lifecycleScope.launch {
                        app.preferencesRepository.setDesktopTextScale(slider.value)
                    }
                }
            }
        })

        hb.btnImportThemeZip.setOnClickListener {
            HapticHelper.tap(it, vm.preferences.value.hapticsEnabled)
            try {
                importThemeLauncher.launch(
                    arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
                )
            } catch (_: Throwable) {
                importThemeLauncher.launch(arrayOf("*/*"))
            }
        }

        hb.sliderWallpaperScrimIntensity.addOnChangeListener { _, value, fromUser ->
            val pct = value.roundToInt().coerceIn(0, 100)
            hb.tvScrimIntensityValue.text = "$pct%"
            if (fromUser && !isBindingPrefs) {
                val intensity = (pct / 100f).coerceIn(0f, 1f)
                viewLifecycleOwner.lifecycleScope.launch {
                    app.preferencesRepository.setWallpaperScrimIntensity(intensity)
                }
            }
        }
        hb.sliderWallpaperScrimIntensity.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) = Unit
            override fun onStopTrackingTouch(slider: Slider) {
                if (!isBindingPrefs) {
                    val intensity = (slider.value.roundToInt().coerceIn(0, 100) / 100f).coerceIn(0f, 1f)
                    viewLifecycleOwner.lifecycleScope.launch {
                        app.preferencesRepository.setWallpaperScrimIntensity(intensity)
                    }
                }
            }
        })

        hb.btnExportCurrentTheme.setOnClickListener {
            HapticHelper.tap(it, vm.preferences.value.hapticsEnabled)
            val (spec, dir) = vm.themeManager.buildExportSpecForCurrent()
            startExportTheme(spec, dir)
        }

        hb.btnImportThemeJson.setOnClickListener {
            HapticHelper.tap(it, vm.preferences.value.hapticsEnabled)
            showPasteThemeJsonDialog()
        }

        hb.btnPickThemeBackground.setOnClickListener {
            HapticHelper.tap(it, vm.preferences.value.hapticsEnabled)
            launchImagePicker(pickStandaloneBgLauncher)
        }

        hb.btnCopyAiInstructions.setOnClickListener {
            HapticHelper.tap(it, vm.preferences.value.hapticsEnabled)
            copyAiInstructionsToClipboard()
        }

        hb.btnShareThemeTemplate.setOnClickListener {
            HapticHelper.tap(it, vm.preferences.value.hapticsEnabled)
            shareCurrentThemeTemplate()
        }

        hb.btnOpenStyleGallery.visibility = if (BuildConfig.DEBUG) View.VISIBLE else View.GONE
        hb.btnOpenStyleGallery.setOnClickListener {
            if (!BuildConfig.DEBUG || !isAdded) return@setOnClickListener
            val ctx = context ?: return@setOnClickListener
            HapticHelper.tap(it, vm.preferences.value.hapticsEnabled)
            StyleGalleryDialogHelper.show(ctx, vm.resolvedTheme.value, application.iconCache)
        }

        hb.chipGroupDesktopCols.setOnCheckedStateChangeListener { group, checkedIds ->
            if (isBindingPrefs || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            HapticHelper.tap(group, vm.preferences.value.hapticsEnabled)
            val cols = when (checkedIds.first()) {
                R.id.chipCols3 -> 3
                R.id.chipCols5 -> 5
                R.id.chipCols6 -> 6
                else -> 4
            }
            vm.updateDesktopGridSize(cols, vm.preferences.value.desktopRows)
        }

        hb.chipGroupDesktopRows.setOnCheckedStateChangeListener { group, checkedIds ->
            if (isBindingPrefs || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            HapticHelper.tap(group, vm.preferences.value.hapticsEnabled)
            val rows = when (checkedIds.first()) {
                R.id.chipRows4 -> 4
                R.id.chipRows5 -> 5
                R.id.chipRows7 -> 7
                R.id.chipRows8 -> 8
                else -> 6
            }
            vm.updateDesktopGridSize(vm.preferences.value.desktopColumns, rows)
        }

        hb.chipGroupDefaultFolderSize.setOnCheckedStateChangeListener { group, checkedIds ->
            if (isBindingPrefs || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            HapticHelper.tap(group, vm.preferences.value.hapticsEnabled)
            val (sx, sy) = when (checkedIds.first()) {
                R.id.chipFolderSize2x1 -> 2 to 1
                R.id.chipFolderSize2x2 -> 2 to 2
                else -> 1 to 1
            }
            vm.updateDefaultFolderSpan(sx, sy)
        }

        hb.sliderFolderTitleScale.addOnChangeListener { _, value, fromUser ->
            val pct = (value * 100f).roundToInt()
            hb.tvFolderTitleScaleValue.text = "$pct%"
            if (fromUser && !isBindingPrefs) {
                vm.updateFolderTitleTextScale(value)
            }
        }
        hb.sliderFolderTitleScale.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) = Unit
            override fun onStopTrackingTouch(slider: Slider) {
                if (!isBindingPrefs) {
                    vm.updateFolderTitleTextScale(slider.value)
                }
            }
        })

        hb.switchAllowWidgetOverlap.setOnCheckedChangeListener { btn, isChecked ->
            if (isBindingPrefs || !isAdded) return@setOnCheckedChangeListener
            val ctx = context ?: return@setOnCheckedChangeListener
            HapticHelper.toggle(btn, vm.preferences.value.hapticsEnabled)
            if (isChecked) {
                viewLifecycleOwner.lifecycleScope.launch {
                    app.preferencesRepository.setAllowWidgetOverlap(true)
                }
            } else {
                viewLifecycleOwner.lifecycleScope.launch {
                    val hasOverlaps = vm.hasOverlappingDesktopItems()
                    if (!isAdded) return@launch
                    if (!hasOverlaps) {
                        app.preferencesRepository.setAllowWidgetOverlap(false)
                    } else {
                        isBindingPrefs = true
                        hb.switchAllowWidgetOverlap.isChecked = true
                        isBindingPrefs = false
                        MaterialAlertDialogBuilder(ctx)
                            .setTitle(R.string.widget_overlap_disable_title)
                            .setMessage(R.string.widget_overlap_disable_message)
                            .setPositiveButton(R.string.confirm) { _, _ ->
                                if (isAdded) {
                                    vm.disableWidgetOverlapAndResolve()
                                }
                            }
                            .setNegativeButton(R.string.cancel, null)
                            .showFrostThemed(vm.resolvedTheme.value)
                    }
                }
            }
        }

        hb.switchSmartDesktopEnabled.setOnCheckedChangeListener { btn, isChecked ->
            if (isBindingPrefs || !isAdded) return@setOnCheckedChangeListener
            HapticHelper.toggle(btn, vm.preferences.value.hapticsEnabled)
            vm.setSmartDesktopEnabled(isChecked)
        }

        hb.btnSmartExcludedApps.setOnClickListener { v ->
            val ctx = context ?: return@setOnClickListener
            if (!isAdded) return@setOnClickListener
            HapticHelper.tap(v, vm.preferences.value.hapticsEnabled)
            SmartDesktopDialogsHelper.showExcludedAppsDialog(
                context = ctx,
                currentExcluded = vm.smartExcludedPackages.value,
                allApps = vm.visibleApps.value,
                iconCache = application.iconCache,
                theme = vm.resolvedTheme.value,
                onSaveExcluded = { updated ->
                    vm.setSmartExcludedPackages(updated)
                    _binding?.let { b ->
                        Snackbar.make(
                            b.settingsRoot,
                            getString(R.string.smart_desktop_excluded_saved, updated.size),
                            Snackbar.LENGTH_SHORT
                        ).show()
                    }
                }
            )
        }

        hb.btnClearSmartHistory.setOnClickListener { v ->
            val ctx = context ?: return@setOnClickListener
            if (!isAdded) return@setOnClickListener
            HapticHelper.tap(v, vm.preferences.value.hapticsEnabled)
            MaterialAlertDialogBuilder(ctx)
                .setTitle(R.string.smart_desktop_clear_history_title)
                .setMessage(R.string.smart_desktop_clear_history_message)
                .setPositiveButton(R.string.smart_desktop_clear_history_btn) { _, _ ->
                    if (!isAdded) return@setPositiveButton
                    vm.clearSmartDesktopHistory {
                        _binding?.let { b ->
                            Snackbar.make(
                                b.settingsRoot,
                                R.string.smart_desktop_clear_history_done,
                                Snackbar.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .showFrostThemed(vm.resolvedTheme.value)
        }

        // ---- Privacidad (v4c) ----
        hb.btnSettingsPrivateSpace.setOnClickListener { v ->
            HapticHelper.tap(v, vm.preferences.value.hapticsEnabled)
            vm.requestOpenPrivateSpace(fromSettings = true)
        }

        hb.btnSettingsLockedFolders.setOnClickListener { v ->
            HapticHelper.tap(v, vm.preferences.value.hapticsEnabled)
            vm.requestManageLockedFolders()
        }

        hb.btnSettingsAddPrivateWidget.setOnClickListener { v ->
            HapticHelper.tap(v, vm.preferences.value.hapticsEnabled)
            vm.addDesktopWidget(
                widgetType = com.example.ui.home.DesktopWidgetType.PRIVATE_SPACE,
                preferredPage = 0,
                overrideSpanX = 2,
                overrideSpanY = 1
            )
            Snackbar.make(v, R.string.privacy_add_desktop_widget_added, Snackbar.LENGTH_SHORT).show()
        }

        hb.chipGroupUnlockTimeout.setOnCheckedStateChangeListener { group, checkedIds ->
            if (isBindingPrefs || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            HapticHelper.tap(group, vm.preferences.value.hapticsEnabled)
            val option = when (checkedIds.first()) {
                R.id.chipUnlockTimeout30s -> UnlockTimeoutOption.THIRTY_SECONDS
                R.id.chipUnlockTimeoutScreenOff -> UnlockTimeoutOption.UNTIL_SCREEN_OFF
                else -> UnlockTimeoutOption.TWO_MINUTES
            }
            vm.setUnlockTimeoutOption(option)
        }

        hb.chipGroupPrivateGesture.setOnCheckedStateChangeListener { group, checkedIds ->
            if (isBindingPrefs || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            HapticHelper.tap(group, vm.preferences.value.hapticsEnabled)
            val gesture = when (checkedIds.first()) {
                R.id.chipGestureLongPressSearch -> PrivateSpaceGesture.LONG_PRESS_SEARCH
                R.id.chipGestureDisabled -> PrivateSpaceGesture.DISABLED
                else -> PrivateSpaceGesture.DOUBLE_TAP_HEADER
            }
            vm.setPrivateSpaceGesture(gesture)
        }

        hb.switchHideAppLabels.setOnCheckedChangeListener { btn, isChecked ->
            if (isBindingPrefs || !isAdded) return@setOnCheckedChangeListener
            HapticHelper.toggle(btn, vm.preferences.value.hapticsEnabled)
            vm.setHideAppLabelsEnabled(isChecked)
        }

        val scopeListener = android.widget.CompoundButton.OnCheckedChangeListener { btn, _ ->
            if (isBindingPrefs || !isAdded) return@OnCheckedChangeListener
            HapticHelper.tap(btn, vm.preferences.value.hapticsEnabled)
            vm.setHideLabelsScope(
                desktop = hb.chipHideScopeDesktop.isChecked,
                drawer = hb.chipHideScopeDrawer.isChecked,
                folders = hb.chipHideScopeFolders.isChecked
            )
        }
        hb.chipHideScopeDesktop.setOnCheckedChangeListener(scopeListener)
        hb.chipHideScopeDrawer.setOnCheckedChangeListener(scopeListener)
        hb.chipHideScopeFolders.setOnCheckedChangeListener(scopeListener)

        hb.switchQuickPrivacyMode.setOnCheckedChangeListener { btn, isChecked ->
            if (isBindingPrefs || !isAdded) return@setOnCheckedChangeListener
            HapticHelper.toggle(btn, vm.preferences.value.hapticsEnabled)
            vm.setQuickPrivacyMode(isChecked)
        }

        hb.chipGroupControlPanelGesture.setOnCheckedStateChangeListener { group, checkedIds ->
            if (isBindingPrefs || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            HapticHelper.tap(group, vm.preferences.value.hapticsEnabled)
            val gesture = when (checkedIds.first()) {
                R.id.chipControlGestureDoubleTap -> ControlPanelGesture.DOUBLE_TAP_EMPTY
                R.id.chipControlGestureDisabled -> ControlPanelGesture.DISABLED
                else -> ControlPanelGesture.SWIPE_DOWN_EMPTY
            }
            vm.setControlPanelGesture(gesture)
        }

        hb.btnSettingsOpenControlPanel.setOnClickListener { v ->
            HapticHelper.tap(v, vm.preferences.value.hapticsEnabled)
            vm.requestOpenControlPanelSheet()
        }

        hb.btnSettingsAddControlWidget.setOnClickListener { v ->
            HapticHelper.tap(v, vm.preferences.value.hapticsEnabled)
            vm.addDesktopWidget(
                widgetType = com.example.ui.home.DesktopWidgetType.CONTROL_PANEL,
                preferredPage = 0,
                overrideSpanX = 4,
                overrideSpanY = 2
            )
            Snackbar.make(v, R.string.settings_control_widget_added, Snackbar.LENGTH_SHORT).show()
        }

        hb.chipGroupExecutor.setOnCheckedStateChangeListener { group, checkedIds ->
            if (isBindingPrefs || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            HapticHelper.tap(group, vm.preferences.value.hapticsEnabled)
            val pref = when (checkedIds.first()) {
                R.id.chipExecRoot -> ExecutorPreference.ROOT
                R.id.chipExecShizuku -> ExecutorPreference.SHIZUKU
                R.id.chipExecNone -> ExecutorPreference.NONE
                else -> ExecutorPreference.AUTO
            }
            viewLifecycleOwner.lifecycleScope.launch {
                app.preferencesRepository.setExecutorPreference(pref)
                refreshSystemStatus()
            }
        }

        hb.chipGroupMethod.setOnCheckedStateChangeListener { group, checkedIds ->
            if (isBindingPrefs || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            HapticHelper.tap(group, vm.preferences.value.hapticsEnabled)
            val method = if (checkedIds.first() == R.id.chipMethodSuspend) {
                SuspendCommandMethod.PM_SUSPEND
            } else {
                SuspendCommandMethod.PM_DISABLE
            }
            viewLifecycleOwner.lifecycleScope.launch {
                app.preferencesRepository.setSuspendCommandMethod(method)
            }
        }

        hb.chipGroupDefaultTiming.setOnCheckedStateChangeListener { group, checkedIds ->
            if (isBindingPrefs || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            HapticHelper.tap(group, vm.preferences.value.hapticsEnabled)
            when (checkedIds.first()) {
                R.id.chipTimingClose -> viewLifecycleOwner.lifecycleScope.launch {
                    app.preferencesRepository.setDefaultSuspendTiming(DefaultSuspendTiming.ON_CLOSE)
                }
                R.id.chipTiming1Min -> viewLifecycleOwner.lifecycleScope.launch {
                    app.preferencesRepository.setDefaultSuspendTiming(DefaultSuspendTiming.ONE_MINUTE)
                }
                R.id.chipTiming5Min -> viewLifecycleOwner.lifecycleScope.launch {
                    app.preferencesRepository.setDefaultSuspendTiming(DefaultSuspendTiming.FIVE_MINUTES)
                }
                R.id.chipTimingNever -> viewLifecycleOwner.lifecycleScope.launch {
                    app.preferencesRepository.setDefaultSuspendTiming(DefaultSuspendTiming.NEVER)
                }
                R.id.chipTimingCustom -> promptCustomSecondsDialog(
                    initialSeconds = viewModel.preferences.value.defaultCustomDelaySeconds
                ) { seconds ->
                    viewLifecycleOwner.lifecycleScope.launch {
                        app.preferencesRepository.setDefaultCustomDelaySeconds(seconds)
                        app.preferencesRepository.setDefaultSuspendTiming(DefaultSuspendTiming.CUSTOM)
                    }
                }
            }
        }

        hb.chipGroupScreenOffTiming.setOnCheckedStateChangeListener { group, checkedIds ->
            if (isBindingPrefs || checkedIds.isEmpty()) return@setOnCheckedStateChangeListener
            HapticHelper.tap(group, vm.preferences.value.hapticsEnabled)
            when (checkedIds.first()) {
                R.id.chipScreenOffOff -> viewLifecycleOwner.lifecycleScope.launch {
                    app.preferencesRepository.setScreenOffSuspendTiming(ScreenOffSuspendTiming.OFF)
                    app.suspensionManager.onScreenOn()
                }
                R.id.chipScreenOffImmediate -> viewLifecycleOwner.lifecycleScope.launch {
                    app.preferencesRepository.setScreenOffSuspendTiming(ScreenOffSuspendTiming.IMMEDIATE)
                }
                R.id.chipScreenOff1Min -> viewLifecycleOwner.lifecycleScope.launch {
                    app.preferencesRepository.setScreenOffSuspendTiming(ScreenOffSuspendTiming.ONE_MINUTE)
                }
                R.id.chipScreenOff5Min -> viewLifecycleOwner.lifecycleScope.launch {
                    app.preferencesRepository.setScreenOffSuspendTiming(ScreenOffSuspendTiming.FIVE_MINUTES)
                }
                R.id.chipScreenOffCustom -> promptCustomSecondsDialog(
                    initialSeconds = viewModel.preferences.value.screenOffCustomDelaySeconds,
                    minSeconds = 10,
                    maxSeconds = 3600,
                    title = "Retraso al apagar pantalla (segundos)"
                ) { seconds ->
                    viewLifecycleOwner.lifecycleScope.launch {
                        app.preferencesRepository.setScreenOffCustomDelaySeconds(seconds)
                        app.preferencesRepository.setScreenOffSuspendTiming(ScreenOffSuspendTiming.CUSTOM)
                    }
                }
            }
        }

        hb.btnGrantShizuku.setOnClickListener {
            try {
                if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                    Shizuku.requestPermission(REQ_CODE_SHIZUKU)
                }
            } catch (t: Throwable) {
                Snackbar.make(
                    binding.settingsRoot,
                    "No se pudo solicitar permiso Shizuku: ${t.message}",
                    Snackbar.LENGTH_LONG
                ).show()
            }
        }

        hb.btnOpenAccessibility.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        hb.btnOpenExactAlarms.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                    data = Uri.parse("package:${ctx.packageName}")
                }
                startActivity(intent)
            }
        }

        hb.switchAllowSystemApps.setOnCheckedChangeListener { btn, isChecked ->
            if (isBindingPrefs || !isAdded) return@setOnCheckedChangeListener
            val ctx = context ?: return@setOnCheckedChangeListener
            HapticHelper.toggle(btn, vm.preferences.value.hapticsEnabled)
            if (isChecked) {
                isBindingPrefs = true
                hb.switchAllowSystemApps.isChecked = false
                isBindingPrefs = false

                MaterialAlertDialogBuilder(ctx)
                    .setTitle(R.string.system_apps_warning_title)
                    .setMessage(R.string.system_apps_warning_message)
                    .setPositiveButton(R.string.confirm) { _, _ ->
                        if (isAdded) {
                            viewLifecycleOwner.lifecycleScope.launch {
                                application.preferencesRepository.setAllowSystemAppsInSuspendList(true)
                            }
                        }
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .showFrostThemed(vm.resolvedTheme.value)
            } else {
                viewLifecycleOwner.lifecycleScope.launch {
                    application.preferencesRepository.setAllowSystemAppsInSuspendList(false)
                }
            }
        }

        hb.btnImportDisabledApps.setOnClickListener {
            if (!isAdded) return@setOnClickListener
            viewLifecycleOwner.lifecycleScope.launch {
                val detected = application.appPackageMonitor.findAdoptableDisabledApps()
                vm.requestImportDisabledAppsDialog(
                    candidates = detected,
                    title = "Importar apps deshabilitadas (${detected.size})"
                )
            }
        }

        hb.btnViewBlocklist.setOnClickListener {
            if (isAdded) showProtectedBlocklistDialog()
        }

        hb.btnDeleteAllReports.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            val b = _binding ?: return@setOnClickListener
            val count = CrashReporter.deleteAllReports(ctx)
            syncCrashReportsUi(hb)
            val msg = if (count > 0) {
                "Se borraron $count reportes de errores."
            } else {
                "No había reportes que borrar."
            }
            Snackbar.make(b.settingsRoot, msg, Snackbar.LENGTH_SHORT).show()
        }

        hb.btnExitSafeMode.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            val b = _binding ?: return@setOnClickListener
            CrashReporter.clearSafeModeState(ctx)
            application.executorManager.warmupAsync()
            application.appPackageMonitor.start(safeMode = false)
            syncCrashReportsUi(hb)
            Snackbar.make(
                b.settingsRoot,
                "Modo seguro desactivado. Servicios y precarga restaurados.",
                Snackbar.LENGTH_LONG
            ).show()
        }

        hb.btnAddAppToSuspendList.setOnClickListener {
            if (isAdded) showAddAppPickerDialog()
        }

        hb.btnToggleMultiSelect.setOnClickListener {
            if (isSelectionMode) {
                exitSelectionMode()
            } else {
                isSelectionMode = true
                submitSuspendRows()
                updateBatchBar()
                syncHeaderCounts(hb)
            }
        }

        hb.btnClearSuspendSearch.setOnClickListener {
            hb.etSuspendSearch.setText("")
        }

        hb.etSuspendSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val newQuery = s?.toString()?.trim().orEmpty()
                if (newQuery != searchQuery) {
                    searchQuery = newQuery
                    hb.btnClearSuspendSearch.visibility =
                        if (searchQuery.isEmpty()) View.GONE else View.VISIBLE
                    applyFilterAndSubmit()
                }
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    private fun syncHeaderState(hb: ItemSettingsHeaderBinding) {
        bindPreferences(hb, viewModel.preferences.value)
        hb.tvBlurSupportHint.text = lastBlurHintText
        lastExecutorBannerText?.let {
            hb.tvExecutorStatusBanner.text = it
            hb.tvExecutorStatusBanner.visibility = View.VISIBLE
        }
        hb.btnGrantShizuku.visibility = if (lastShowGrantShizuku) View.VISIBLE else View.GONE
        lastAccStatusText?.let { hb.tvAccessibilityStatus.text = it }
        hb.btnOpenExactAlarms.visibility = if (lastShowExactAlarms) View.VISIBLE else View.GONE
        syncCrashReportsUi(hb)
        syncThemesUi(hb)
        syncSmartDesktopExcludedUi(hb, viewModel.smartExcludedPackages.value)
        syncPrivacyUi(hb)
        syncHeaderCounts(hb)
    }

    private fun syncPrivacyUi(hb: ItemSettingsHeaderBinding) {
        if (!isAdded) return
        val hiddenCount = viewModel.hiddenPackages.value.size
        val lockedFolderCount = viewModel.foldersWithApps.value.count { it.folder.isLocked }
        hb.btnSettingsPrivateSpace.text = getString(R.string.privacy_private_space_btn, hiddenCount)
        hb.btnSettingsLockedFolders.text = getString(R.string.privacy_locked_folders_btn, lockedFolderCount)
    }

    private fun syncSmartDesktopExcludedUi(hb: ItemSettingsHeaderBinding, excluded: Set<String>) {
        if (!isAdded) return
        val count = excluded.size
        hb.btnSmartExcludedApps.text = getString(R.string.smart_desktop_excluded_btn, count)
        hb.tvSmartExcludedSummary.text = if (count == 0) {
            getString(R.string.smart_desktop_excluded_summary_empty)
        } else {
            getString(R.string.smart_desktop_excluded_summary_count, count)
        }
    }

    private fun syncThemesUi(hb: ItemSettingsHeaderBinding) {
        val ctx = context ?: return
        val resolved = viewModel.resolvedTheme.value
        val themes = viewModel.installedThemes.value

        hb.tvActiveThemeSummary.text =
            "Tema activo: ${resolved.name} (v${resolved.version}) • Perfil: ${resolved.performanceProfile.labelEs}"

        hb.btnOpenStyleGallery.visibility = if (BuildConfig.DEBUG) View.VISIBLE else View.GONE

        val perf = FramePerformanceMonitor.snapshot()
        val pssKb = perf.pssKb
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024f * 1024f)
        val framesPart = if (perf.totalFrames > 0L) {
            String.format(
                java.util.Locale.US,
                " • Frames lentos: %d/%d (%.1f%%)",
                perf.slowFrames,
                perf.totalFrames,
                perf.slowFramePercent
            )
        } else {
            ""
        }
        val pssText = if (pssKb > 0) {
            val pssMb = pssKb / 1024f
            String.format(java.util.Locale.US, "Memoria PSS: %.1f MB • Heap: %.1f MB%s", pssMb, usedMb, framesPart)
        } else {
            String.format(java.util.Locale.US, "Heap Java en uso: %.1f MB%s", usedMb, framesPart)
        }
        hb.tvThemePssStats.text = pssText

        val container = hb.llInstalledThemes
        container.removeAllViews()
        val inflater = LayoutInflater.from(ctx)
        for (entry in themes) {
            val row = ItemInstalledThemeRowBinding.inflate(inflater, container, false)
            val isActive = entry.id == resolved.themeId
            BlurHelper.applyThemedSurfaceCard(
                view = row.root,
                surfaceColor = resolved.surfaceColor,
                outlineColor = if (isActive) resolved.accentColor else resolved.outlineColor,
                cornerRadiusDp = resolved.dockCornerRadiusDp.coerceAtMost(20f),
                alpha = maxOf(resolved.settingsAlpha, 195).coerceIn(0, 255)
            )
            row.tvThemeRowName.text = entry.spec.name
            row.tvThemeRowName.setTextColor(resolved.textColor)
            row.tvThemeRowName.typeface = resolved.typeface ?: Typeface.DEFAULT_BOLD

            val kind = if (entry.isBuiltIn) "Integrado" else "Importado"
            row.tvThemeRowMeta.text = "v${entry.spec.version} • $kind • Modo: ${entry.spec.mode.key}"
            row.tvThemeRowMeta.setTextColor(resolved.textSecondaryColor)
            row.tvThemeRowMeta.typeface = resolved.typeface ?: Typeface.DEFAULT

            row.tvThemeRowActiveBadge.visibility = if (isActive) View.VISIBLE else View.GONE
            row.tvThemeRowActiveBadge.setTextColor(resolved.accentColor)
            row.btnThemeApply.isEnabled = !isActive
            row.btnThemeApply.text = if (isActive) "En uso" else "Aplicar"
            row.btnThemeApply.setOnClickListener {
                if (!isAdded) return@setOnClickListener
                HapticHelper.tap(it, viewModel.preferences.value.hapticsEnabled)
                viewLifecycleOwner.lifecycleScope.launch {
                    viewModel.themeManager.applyThemeById(entry.id)
                }
            }

            row.btnThemeExport.setOnClickListener {
                if (!isAdded) return@setOnClickListener
                startExportTheme(entry.spec, entry.installDir)
            }

            if (entry.isBuiltIn) {
                row.btnThemeDelete.visibility = View.GONE
            } else {
                row.btnThemeDelete.visibility = View.VISIBLE
                row.btnThemeDelete.setOnClickListener {
                    confirmDeleteTheme(entry)
                }
            }
            container.addView(row.root)
        }
    }

    private fun confirmDeleteTheme(entry: InstalledThemeEntry) {
        val ctx = context ?: return
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Borrar tema '${entry.spec.name}'")
            .setMessage("Se eliminará el paquete de tema guardado localmente. Si está activo, se restaurará el tema por defecto.")
            .setPositiveButton("Borrar") { _, _ ->
                if (!isAdded) return@setPositiveButton
                viewLifecycleOwner.lifecycleScope.launch {
                    viewModel.themeManager.deleteCustomTheme(entry.id)
                    _binding?.let { b ->
                        Snackbar.make(b.settingsRoot, "Tema '${entry.spec.name}' borrado.", Snackbar.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(viewModel.resolvedTheme.value)
    }

    private fun handleImportThemeUri(uri: Uri) {
        val ctx = context ?: return
        if (!isAdded) return
        showThemeProcessingProgress("Importando paquete de tema…")
        viewLifecycleOwner.lifecycleScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    ThemePackageManager.inspectAndStageZip(ctx.applicationContext, uri) { msg ->
                        updateThemeProcessingProgress(msg)
                    }
                }
            } finally {
                dismissThemeProcessingProgress()
            }
            if (!isAdded) return@launch
            result.onSuccess { staged ->
                presentStagedThemePreview(staged)
            }.onFailure { err ->
                CrashReporter.recordThemeFailureReport(
                    ctx.applicationContext,
                    uri.lastPathSegment ?: "zip_import",
                    "Error validando ZIP importado: ${err.message}",
                    err
                )
                showValidationErrorDialog(err, uri.lastPathSegment ?: "tema.zip")
            }
        }
    }

    private fun handleStandaloneBackgroundUri(uri: Uri) {
        val ctx = context ?: return
        if (!isAdded) return
        val (baseSpec, sourceDir) = viewModel.themeManager.buildCurrentBaseSpecAndDir()
        showThemeProcessingProgress("Procesando imagen de fondo…")
        viewLifecycleOwner.lifecycleScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    ThemePackageManager.inspectAndStageBackgroundForSpec(
                        context = ctx.applicationContext,
                        baseSpec = baseSpec,
                        sourceDir = sourceDir,
                        backgroundUri = uri
                    ) { msg ->
                        updateThemeProcessingProgress(msg)
                    }
                }
            } finally {
                dismissThemeProcessingProgress()
            }
            if (!isAdded) return@launch
            result.onSuccess { staged ->
                presentStagedThemePreview(staged)
            }.onFailure { err ->
                CrashReporter.recordThemeFailureReport(
                    ctx.applicationContext,
                    uri.lastPathSegment ?: "background_image",
                    "Error validando imagen de fondo: ${err.message}",
                    err
                )
                showValidationErrorDialog(err, uri.lastPathSegment ?: "imagen_fondo")
            }
        }
    }

    private fun showPasteThemeJsonDialog() {
        val ctx = context ?: return
        if (!isAdded) return
        pendingJsonBgUri = null

        val density = resources.displayMetrics.density
        val pad = (18 * density).roundToInt()
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (12 * density).roundToInt(), pad, (6 * density).roundToInt())
        }

        val activeTheme = viewModel.resolvedTheme.value
        val jsonInput = EditText(ctx).apply {
            hint = getString(R.string.theme_paste_json_hint)
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            typeface = Typeface.MONOSPACE
            textSize = 12f
            minLines = 6
            maxLines = 12
            gravity = Gravity.TOP or Gravity.START
            FrostDialogStyler.styleEditText(this, activeTheme)
            typeface = Typeface.MONOSPACE
        }
        container.addView(jsonInput)

        val btnPasteClipboard = MaterialButton(
            ctx,
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = getString(R.string.theme_paste_from_clipboard)
            setTextColor(activeTheme.textColor)
            strokeColor = ColorStateList.valueOf(activeTheme.outlineColor)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (6 * density).roundToInt()
            }
            setOnClickListener {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val clipText = cm?.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()
                if (!clipText.isNullOrBlank()) {
                    jsonInput.setText(clipText)
                }
            }
        }
        container.addView(btnPasteClipboard)

        val tvBgStatus = TextView(ctx).apply {
            text = getString(R.string.theme_optional_bg_none)
            textSize = 12f
            setTextColor(activeTheme.textSecondaryColor)
            setPadding(0, (10 * density).roundToInt(), 0, (4 * density).roundToInt())
        }
        container.addView(tvBgStatus)

        val btnPickBg = MaterialButton(ctx).apply {
            text = getString(R.string.theme_choose_optional_bg)
            setTextColor(activeTheme.onAccentColor)
            backgroundTintList = ColorStateList.valueOf(activeTheme.accentColor)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener {
                launchImagePicker(pickJsonBgLauncher)
            }
        }
        container.addView(btnPickBg)

        onJsonBgPickedCallback = { uri ->
            val label = uri.lastPathSegment?.substringAfterLast('/') ?: "imagen"
            tvBgStatus.text = getString(R.string.theme_optional_bg_selected, label)
        }

        val scroll = ScrollView(ctx).apply { addView(container) }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.theme_paste_json_title)
            .setView(scroll)
            .setPositiveButton(R.string.theme_validate_and_preview) { _, _ ->
                val rawJson = jsonInput.text?.toString().orEmpty()
                val chosenBg = pendingJsonBgUri
                pendingJsonBgUri = null
                onJsonBgPickedCallback = null
                if (!isAdded) return@setPositiveButton
                showThemeProcessingProgress("Validando tema…")
                viewLifecycleOwner.lifecycleScope.launch {
                    val result = try {
                        withContext(Dispatchers.IO) {
                            ThemePackageManager.inspectAndStageJson(
                                context = ctx.applicationContext,
                                jsonText = rawJson,
                                optionalBackgroundUri = chosenBg
                            ) { msg ->
                                updateThemeProcessingProgress(msg)
                            }
                        }
                    } finally {
                        dismissThemeProcessingProgress()
                    }
                    if (!isAdded) return@launch
                    result.onSuccess { staged ->
                        presentStagedThemePreview(staged)
                    }.onFailure { err ->
                        CrashReporter.recordThemeFailureReport(
                            ctx.applicationContext,
                            "json_pegado",
                            "Error validando JSON pegado: ${err.message}",
                            err
                        )
                        showValidationErrorDialog(err, "JSON pegado")
                    }
                }
            }
            .setNegativeButton(R.string.cancel) { _, _ ->
                pendingJsonBgUri = null
                onJsonBgPickedCallback = null
            }
            .setOnDismissListener {
                onJsonBgPickedCallback = null
            }
            .showFrostThemed(activeTheme)
    }

    private fun presentStagedThemePreview(staged: StagedThemePreview) {
        val curCtx = context ?: return
        ThemePreviewDialogHelper.showPreviewDialog(
            context = curCtx,
            themeManager = viewModel.themeManager,
            staged = staged,
            iconCache = app.iconCache,
            onApply = { confirmed ->
                if (!isAdded) return@showPreviewDialog
                viewLifecycleOwner.lifecycleScope.launch {
                    val res = viewModel.themeManager.installAndMaybeApplyStagedTheme(confirmed, applyNow = true)
                    res.onFailure { err ->
                        _binding?.let { b ->
                            Snackbar.make(
                                b.settingsRoot,
                                "Error al aplicar el tema: ${err.message}",
                                Snackbar.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            },
            onInstallOnly = { confirmed ->
                if (!isAdded) return@showPreviewDialog
                viewLifecycleOwner.lifecycleScope.launch {
                    val res = viewModel.themeManager.installAndMaybeApplyStagedTheme(confirmed, applyNow = false)
                    _binding?.let { b ->
                        val msg = res.fold(
                            onSuccess = { "Tema '${it.spec.name}' guardado en la lista." },
                            onFailure = { "Error al guardar el tema: ${it.message}" }
                        )
                        Snackbar.make(b.settingsRoot, msg, Snackbar.LENGTH_LONG).show()
                    }
                }
            },
            onCancel = { cancelled ->
                cancelled.stagingDir.deleteRecursively()
            }
        )
    }

    private fun showThemeProcessingProgress(initialMessage: String) {
        val ctx = context ?: return
        if (!isAdded) return
        dismissThemeProcessingProgress()
        val density = resources.displayMetrics.density
        val pad = (20 * density).roundToInt()
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        val spinner = ProgressBar(ctx).apply {
            isIndeterminate = true
        }
        val activeTheme = viewModel.resolvedTheme.value
        val tv = TextView(ctx).apply {
            text = initialMessage
            textSize = 14f
            setTextColor(activeTheme.textColor)
            setPadding((16 * density).roundToInt(), 0, 0, 0)
        }
        row.addView(spinner)
        row.addView(tv)
        themeProgressMessageView = tv
        themeProgressDialog = MaterialAlertDialogBuilder(ctx)
            .setTitle("Procesando tema")
            .setView(row)
            .setCancelable(false)
            .create()
            .also {
                it.show()
                FrostDialogStyler.style(it, activeTheme)
            }
    }

    private fun updateThemeProcessingProgress(message: String) {
        val b = _binding ?: return
        b.settingsRoot.post {
            if (isAdded && !isTearingDownView) {
                themeProgressMessageView?.text = message
            }
        }
    }

    private fun dismissThemeProcessingProgress() {
        runCatching { themeProgressDialog?.dismiss() }
        themeProgressDialog = null
        themeProgressMessageView = null
    }

    private fun showValidationErrorDialog(err: Throwable, sourceLabel: String) {
        val ctx = context ?: return
        val formattedText = if (err is ThemeValidationException) {
            err.report.formatForUserAndAi()
        } else {
            ThemeValidationReport(
                sourceName = sourceLabel,
                issues = emptyList()
            ).formatForUserAndAi() + "\n\nDetalle: ${err.message ?: "Error desconocido"}"
        }

        val activeTheme = viewModel.resolvedTheme.value
        val density = resources.displayMetrics.density
        val pad = (18 * density).roundToInt()
        val body = TextView(ctx).apply {
            text = formattedText
            typeface = Typeface.MONOSPACE
            textSize = 12f
            setTextColor(activeTheme.textColor)
            setTextIsSelectable(true)
            setPadding(pad, (12 * density).roundToInt(), pad, (8 * density).roundToInt())
        }
        val scroll = ScrollView(ctx).apply { addView(body) }

        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.theme_validation_error_title)
            .setView(scroll)
            .setPositiveButton(R.string.theme_copy_errors) { _, _ ->
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("theme_validation_errors", formattedText))
                _binding?.let { b ->
                    activeInfoSnackbar = Snackbar.make(b.settingsRoot, R.string.theme_validation_errors_copied, Snackbar.LENGTH_SHORT).also {
                        it.show()
                    }
                }
            }
            .setNegativeButton(R.string.close, null)
            .showFrostThemed(activeTheme)
    }

    private fun copyAiInstructionsToClipboard() {
        val ctx = context ?: return
        if (!isAdded) return
        viewLifecycleOwner.lifecycleScope.launch {
            val contentResult = withContext(Dispatchers.IO) {
                runCatching {
                    ctx.applicationContext.assets.open("TEMA_PARA_IA.md")
                        .bufferedReader(StandardCharsets.UTF_8)
                        .use { it.readText() }
                }
            }
            if (!isAdded) return@launch
            contentResult.onSuccess { text ->
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("TEMA_PARA_IA.md", text))
                CrashReporter.recordAction("Copiar instrucciones de tema para IA (${text.length} chars)")
                _binding?.let { b ->
                    activeInfoSnackbar = Snackbar.make(b.settingsRoot, R.string.theme_ai_instructions_copied, Snackbar.LENGTH_SHORT).also {
                        it.show()
                    }
                }
            }.onFailure { err ->
                _binding?.let { b ->
                    Snackbar.make(
                        b.settingsRoot,
                        "${getString(R.string.theme_ai_instructions_error)} ${err.message.orEmpty()}",
                        Snackbar.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun shareCurrentThemeTemplate() {
        val ctx = context ?: return
        if (!isAdded) return
        val (spec, dir) = viewModel.themeManager.buildExportSpecForCurrent()
        viewLifecycleOwner.lifecycleScope.launch {
            val zipResult = withContext(Dispatchers.IO) {
                ThemePackageManager.buildShareableTemplateZip(ctx.applicationContext, spec, dir)
            }
            if (!isAdded) return@launch
            zipResult.onSuccess { file ->
                try {
                    val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", file)
                    val sendIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/zip"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        putExtra(Intent.EXTRA_SUBJECT, "Plantilla tema Frost Launcher (${spec.name})")
                        clipData = ClipData.newRawUri(file.name, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    CrashReporter.recordAction("Compartir plantilla de tema (${spec.id})")
                    startActivity(Intent.createChooser(sendIntent, getString(R.string.theme_share_template)))
                } catch (t: Throwable) {
                    _binding?.let { b ->
                        Snackbar.make(
                            b.settingsRoot,
                            "No se pudo compartir la plantilla: ${t.message}",
                            Snackbar.LENGTH_LONG
                        ).show()
                    }
                }
            }.onFailure { err ->
                _binding?.let { b ->
                    Snackbar.make(
                        b.settingsRoot,
                        "Error al preparar plantilla ZIP: ${err.message}",
                        Snackbar.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun launchImagePicker(launcher: ActivityResultLauncher<Array<String>>) {
        try {
            launcher.launch(arrayOf("image/webp", "image/png", "image/jpeg"))
        } catch (_: Throwable) {
            launcher.launch(arrayOf("image/*"))
        }
    }

    private fun showThemeUndoSnackbar(event: ThemeAppliedEvent, durationMs: Int = 10_000) {
        val b = _binding ?: return
        if (!isAdded) return
        val token = event.previousSnapshot.applicationToken
        if (activeUndoToken == token && activeUndoSnackbar?.isShownOrQueued == true) {
            return
        }
        activeInfoSnackbar?.dismiss()
        activeInfoSnackbar = null
        activeUndoSnackbar?.dismiss()
        activeUndoToken = token
        val sb = Snackbar.make(
            b.settingsRoot,
            getString(R.string.theme_applied_with_undo, event.appliedEntry.spec.name),
            durationMs.coerceIn(1_500, 10_000)
        )
        sb.setAction(R.string.theme_revert_previous) {
            if (!isAdded) return@setAction
            viewLifecycleOwner.lifecycleScope.launch {
                when (val result = viewModel.themeManager.revertToPreviousTheme(event.previousSnapshot)) {
                    is RevertThemeResult.Restored -> {
                        _binding?.let { cur ->
                            Snackbar.make(
                                cur.settingsRoot,
                                getString(R.string.theme_reverted_to, result.restoredName),
                                Snackbar.LENGTH_SHORT
                            ).show()
                        }
                    }
                    is RevertThemeResult.FallbackToDefault -> {
                        _binding?.let { cur ->
                            Snackbar.make(
                                cur.settingsRoot,
                                getString(R.string.theme_previous_deleted_fallback, result.missingThemeName),
                                Snackbar.LENGTH_LONG
                            ).show()
                        }
                    }
                    RevertThemeResult.StaleIgnored -> Unit
                }
            }
        }
        sb.addCallback(object : Snackbar.Callback() {
            override fun onDismissed(transientBottomBar: Snackbar?, dismissEvent: Int) {
                if (activeUndoSnackbar === transientBottomBar) {
                    activeUndoSnackbar = null
                    activeUndoToken = -1L
                }
                if (!isTearingDownView &&
                    dismissEvent != DISMISS_EVENT_CONSECUTIVE
                ) {
                    viewModel.themeManager.clearPendingUndo(token)
                }
            }
        })
        activeUndoSnackbar = sb
        sb.show()
    }

    private fun startExportTheme(spec: FrostThemeSpec, dir: File?) {
        pendingExportSpec = spec
        pendingExportDir = dir
        val safeName = spec.id.ifBlank { "frost_theme" }
        exportThemeLauncher.launch("$safeName.zip")
    }

    private fun handleExportThemeUri(uri: Uri, spec: FrostThemeSpec, dir: File?) {
        val ctx = context ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val res = withContext(Dispatchers.IO) {
                ctx.contentResolver.openOutputStream(uri)?.use { out ->
                    ThemePackageManager.exportThemeToZip(spec, dir, out)
                } ?: Result.failure(IllegalStateException("No se pudo abrir el destino para exportar."))
            }
            if (!isAdded) return@launch
            _binding?.let { b ->
                val msg = res.fold(
                    onSuccess = { "Tema '${spec.name}' exportado en formato ZIP." },
                    onFailure = { "Error exportando tema: ${it.message}" }
                )
                Snackbar.make(b.settingsRoot, msg, Snackbar.LENGTH_LONG).show()
            }
        }
    }

    private fun syncCrashReportsUi(hb: ItemSettingsHeaderBinding) {
        val ctx = context ?: return
        val safeMode = CrashReporter.isSafeModeActive
        hb.layoutSafeModeCard.visibility = if (safeMode) View.VISIBLE else View.GONE
        if (safeMode) {
            hb.tvSafeModeDetails.text =
                "Modo seguro activo (${CrashReporter.recentCrashCountInWindow} cierres en <1 min): sin precarga de iconos ni servicios opcionales."
        }

        val reports = CrashReporter.listReports(ctx)
        hb.tvCrashReportsSummary.text = when (reports.size) {
            0 -> "No hay reportes de errores guardados (todo local, máx. 10)."
            1 -> "1 reporte guardado en Android/data/.../logs"
            else -> "${reports.size} reportes guardados (máx. 10, hasta 200 KB c/u)"
        }
        hb.btnDeleteAllReports.isEnabled = reports.isNotEmpty()

        val theme = viewModel.resolvedTheme.value
        val regularTf = theme.typeface ?: Typeface.DEFAULT
        val boldTf = theme.typeface ?: Typeface.DEFAULT_BOLD
        hb.tvSafeModeDetails.setTextColor(theme.textColor)
        hb.tvSafeModeDetails.typeface = regularTf

        val container = hb.llCrashReportsList
        container.removeAllViews()
        val inflater = LayoutInflater.from(ctx)
        for (report in reports) {
            val rowBinding = ItemCrashReportRowBinding.inflate(inflater, container, false)
            BlurHelper.applyThemedSurfaceCard(
                view = rowBinding.root,
                surfaceColor = theme.surfaceColor,
                outlineColor = theme.outlineColor,
                cornerRadiusDp = 12f,
                alpha = maxOf(theme.settingsAlpha, 190).coerceIn(0, 255),
                isDark = theme.isDark
            )
            rowBinding.tvReportName.text = report.name
            rowBinding.tvReportName.setTextColor(theme.textColor)
            rowBinding.tvReportName.typeface = boldTf
            rowBinding.tvReportMeta.text =
                "${CrashReportUiHelper.formatDate(report.lastModifiedMillis)} • ${CrashReportUiHelper.formatSize(report.sizeBytes)} • Tocar para ver"
            rowBinding.tvReportMeta.setTextColor(theme.textSecondaryColor)
            rowBinding.tvReportMeta.typeface = regularTf
            rowBinding.btnShareReport.setTextColor(theme.textColor)
            rowBinding.btnShareReport.typeface = boldTf
            rowBinding.btnShareReport.backgroundTintList = ColorStateList.valueOf(
                ColorUtils.setAlphaComponent(theme.accentColor, if (theme.isDark) 44 else 32)
            )
            rowBinding.root.setOnClickListener {
                val clickCtx = context ?: return@setOnClickListener
                CrashReportUiHelper.showReportContentDialog(clickCtx, report.file)
            }
            rowBinding.btnShareReport.setOnClickListener {
                val clickCtx = context ?: return@setOnClickListener
                CrashReportUiHelper.shareReport(clickCtx, report.file)
            }
            container.addView(rowBinding.root)
        }
    }

    private fun syncHeaderCounts(hb: ItemSettingsHeaderBinding) {
        hb.tvSuspendedCountInfo.text = if (frozenCount == 1) {
            "1 app congelada o suspendida actualmente."
        } else {
            "$frozenCount apps congeladas o suspendidas actualmente."
        }

        hb.tvSuspendListCount.text = when {
            searchQuery.isNotBlank() -> "${filteredSuspendApps.size} de ${allSuspendApps.size} apps"
            allSuspendApps.size == 1 -> "1 app en lista"
            else -> "${allSuspendApps.size} apps en lista"
        }

        hb.btnToggleMultiSelect.text = if (isSelectionMode) "Listo" else "Seleccionar"

        if (filteredSuspendApps.isEmpty()) {
            hb.tvSuspendListEmpty.visibility = View.VISIBLE
            hb.tvSuspendListEmpty.text = if (allSuspendApps.isEmpty()) {
                "No has añadido apps todavía. Toca 'Añadir' o mantén pulsada una app en el cajón."
            } else {
                "No hay coincidencias para \"$searchQuery\"."
            }
        } else {
            hb.tvSuspendListEmpty.visibility = View.GONE
        }

        hb.btnClearSuspendSearch.visibility = if (searchQuery.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun observeData() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.preferences.collect { prefs ->
                        headerAdapter?.currentBinding?.let { bindPreferences(it, prefs) }
                    }
                }

                launch {
                    viewModel.resolvedTheme.collect { theme ->
                        applyThemeToSettingsChrome(theme)
                        headerAdapter?.updateTheme(theme)
                        headerAdapter?.currentBinding?.let { syncThemesUi(it) }
                        _binding?.let { b ->
                            suspendListAdapter?.updateTheme(theme, b.rvSettingsUnified)
                        }
                    }
                }

                launch {
                    viewModel.installedThemes.collect {
                        headerAdapter?.currentBinding?.let { syncThemesUi(it) }
                    }
                }

                launch {
                    viewModel.themeManager.pendingUndo.collect { pending ->
                        if (pending == null) {
                            activeUndoSnackbar?.dismiss()
                            activeUndoSnackbar = null
                            activeUndoToken = -1L
                        } else {
                            val remainingMs = pending.expiresAtElapsedMs - android.os.SystemClock.elapsedRealtime()
                            if (remainingMs > 0L) {
                                showThemeUndoSnackbar(pending.event, remainingMs.toInt())
                            } else {
                                viewModel.themeManager.clearPendingUndo(pending.event.previousSnapshot.applicationToken)
                            }
                        }
                    }
                }

                launch {
                    viewModel.themeManager.themeMessages.collect { msg ->
                        _binding?.let { b ->
                            Snackbar.make(b.settingsRoot, msg, Snackbar.LENGTH_LONG).show()
                        }
                    }
                }

                launch {
                    viewModel.suspendListApps.collect { list ->
                        allSuspendApps = list
                        val validPkgs = list.map { it.packageName }.toSet()
                        selectedPackages.retainAll(validPkgs)
                        applyFilterAndSubmit()
                    }
                }

                launch {
                    viewModel.apps.collect { apps ->
                        frozenCount = apps.count { it.isSuspended }
                        headerAdapter?.currentBinding?.let { syncHeaderCounts(it) }
                    }
                }

                launch {
                    viewModel.smartExcludedPackages.collect { excluded ->
                        headerAdapter?.currentBinding?.let { syncSmartDesktopExcludedUi(it, excluded) }
                    }
                }

                launch {
                    viewModel.hiddenPackages.collect {
                        headerAdapter?.currentBinding?.let { syncPrivacyUi(it) }
                    }
                }

                launch {
                    viewModel.foldersWithApps.collect {
                        headerAdapter?.currentBinding?.let { syncPrivacyUi(it) }
                    }
                }

                launch {
                    app.iconCache.batchReadyPackages.collect { readyPackages ->
                        val b = _binding ?: return@collect
                        suspendListAdapter?.notifyBatchReady(readyPackages, b.rvSettingsUnified)
                    }
                }
            }
        }
    }

    private fun applyFilterAndSubmit() {
        val snapshot = allSuspendApps.toList()
        val query = searchQuery
        filteredSuspendApps = if (query.isBlank()) {
            snapshot
        } else {
            val q = query.lowercase()
            snapshot.filter {
                it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q)
            }
        }
        submitSuspendRows()
        headerAdapter?.currentBinding?.let { syncHeaderCounts(it) }
        updateBatchBar()
    }

    private fun submitSuspendRows() {
        val rows = filteredSuspendApps.map { entry ->
            SuspendRowItem(
                entry = entry,
                isSelectionMode = isSelectionMode,
                isSelected = selectedPackages.contains(entry.packageName)
            )
        }
        suspendListAdapter?.submitList(rows)
    }

    private fun togglePackageSelection(packageName: String) {
        if (selectedPackages.contains(packageName)) {
            selectedPackages.remove(packageName)
        } else {
            selectedPackages.add(packageName)
        }
        submitSuspendRows()
        updateBatchBar()
        headerAdapter?.currentBinding?.let { syncHeaderCounts(it) }
    }

    private fun exitSelectionMode() {
        isSelectionMode = false
        selectedPackages.clear()
        submitSuspendRows()
        updateBatchBar()
        headerAdapter?.currentBinding?.let { syncHeaderCounts(it) }
    }

    private fun updateBatchBar() {
        val b = _binding ?: return
        if (!isSelectionMode) {
            b.layoutBatchActions.visibility = View.GONE
            return
        }
        b.layoutBatchActions.visibility = View.VISIBLE
        val count = selectedPackages.size
        b.tvBatchSelectionCount.text = when (count) {
            0 -> "Toca apps para seleccionar"
            1 -> "1 seleccionada"
            else -> "$count seleccionadas"
        }
        val hasSelection = count > 0
        b.btnBatchMode.isEnabled = hasSelection
        b.btnBatchTiming.isEnabled = hasSelection
        b.btnBatchException.isEnabled = hasSelection
    }

    private fun bindPreferences(hb: ItemSettingsHeaderBinding, prefs: FrostPreferences) {
        isBindingPrefs = true
        when (prefs.themeMode) {
            ThemeMode.SYSTEM -> hb.chipGroupTheme.check(R.id.chipThemeSystem)
            ThemeMode.LIGHT -> hb.chipGroupTheme.check(R.id.chipThemeLight)
            ThemeMode.DARK -> hb.chipGroupTheme.check(R.id.chipThemeDark)
        }
        hb.switchBlur.isChecked = prefs.blurEnabled
        hb.switchHaptics.isChecked = prefs.hapticsEnabled
        hb.switchAllowSystemApps.isChecked = prefs.allowSystemAppsInSuspendList

        when (prefs.performanceProfile) {
            PerformanceProfile.LIGHT -> hb.chipGroupPerformanceProfile.check(R.id.chipProfileLight)
            PerformanceProfile.BALANCED -> hb.chipGroupPerformanceProfile.check(R.id.chipProfileBalanced)
            PerformanceProfile.FULL -> hb.chipGroupPerformanceProfile.check(R.id.chipProfileFull)
        }
        hb.tvPerformanceHint.text = when (prefs.performanceProfile) {
            PerformanceProfile.LIGHT ->
                "Ligero: fuerza desenfoque OFF, acorta transiciones y desactiva animadores pesados (máx. 60 fps en gama baja)."
            PerformanceProfile.BALANCED ->
                "Equilibrado: animaciones suaves y desenfoque moderado (hasta 48px)."
            PerformanceProfile.FULL ->
                "Completo: desenfoque máximo del tema, animaciones completas y ganchos futuros (parallax/partículas) habilitados."
        }

        val snappedScale = ((prefs.desktopTextScale.coerceIn(0.75f, 1.50f) * 20f).roundToInt() / 20f)
        if (kotlin.math.abs(hb.sliderDesktopTextScale.value - snappedScale) > 0.01f) {
            hb.sliderDesktopTextScale.value = snappedScale
        }
        hb.tvTextScaleValue.text = "${(snappedScale * 100f).roundToInt()}%"

        val snappedScrimPct = (((prefs.wallpaperScrimIntensity.coerceIn(0f, 1f) * 20f).roundToInt()) * 5).coerceIn(0, 100)
        if (kotlin.math.abs(hb.sliderWallpaperScrimIntensity.value - snappedScrimPct.toFloat()) > 0.5f) {
            hb.sliderWallpaperScrimIntensity.value = snappedScrimPct.toFloat()
        }
        hb.tvScrimIntensityValue.text = "$snappedScrimPct%"

        when (prefs.desktopColumns) {
            3 -> hb.chipGroupDesktopCols.check(R.id.chipCols3)
            5 -> hb.chipGroupDesktopCols.check(R.id.chipCols5)
            6 -> hb.chipGroupDesktopCols.check(R.id.chipCols6)
            else -> hb.chipGroupDesktopCols.check(R.id.chipCols4)
        }
        when (prefs.desktopRows) {
            4 -> hb.chipGroupDesktopRows.check(R.id.chipRows4)
            5 -> hb.chipGroupDesktopRows.check(R.id.chipRows5)
            7 -> hb.chipGroupDesktopRows.check(R.id.chipRows7)
            8 -> hb.chipGroupDesktopRows.check(R.id.chipRows8)
            else -> hb.chipGroupDesktopRows.check(R.id.chipRows6)
        }
        hb.tvDesktopGridSummary.text =
            "${prefs.desktopColumns} columnas × ${prefs.desktopRows} filas (huecos libres permitidos)"

        when {
            prefs.defaultFolderSpanX >= 2 && prefs.defaultFolderSpanY >= 2 ->
                hb.chipGroupDefaultFolderSize.check(R.id.chipFolderSize2x2)
            prefs.defaultFolderSpanX >= 2 ->
                hb.chipGroupDefaultFolderSize.check(R.id.chipFolderSize2x1)
            else ->
                hb.chipGroupDefaultFolderSize.check(R.id.chipFolderSize1x1)
        }

        val snappedFolderScale =
            ((prefs.folderTitleTextScale.coerceIn(0.75f, 1.50f) * 20f).roundToInt() / 20f)
        hb.sliderFolderTitleScale.value.let {
            if (kotlin.math.abs(it - snappedFolderScale) > 0.01f) {
                hb.sliderFolderTitleScale.value = snappedFolderScale
            }
        }
        hb.tvFolderTitleScaleValue.text = "${(snappedFolderScale * 100f).roundToInt()}%"
        hb.switchAllowWidgetOverlap.isChecked = prefs.allowWidgetOverlap
        hb.switchSmartDesktopEnabled.isChecked = prefs.smartDesktopEnabled

        when (prefs.unlockTimeoutOption) {
            UnlockTimeoutOption.THIRTY_SECONDS -> hb.chipGroupUnlockTimeout.check(R.id.chipUnlockTimeout30s)
            UnlockTimeoutOption.UNTIL_SCREEN_OFF -> hb.chipGroupUnlockTimeout.check(R.id.chipUnlockTimeoutScreenOff)
            UnlockTimeoutOption.TWO_MINUTES -> hb.chipGroupUnlockTimeout.check(R.id.chipUnlockTimeout2m)
        }
        when (prefs.privateSpaceGesture) {
            PrivateSpaceGesture.LONG_PRESS_SEARCH -> hb.chipGroupPrivateGesture.check(R.id.chipGestureLongPressSearch)
            PrivateSpaceGesture.DISABLED -> hb.chipGroupPrivateGesture.check(R.id.chipGestureDisabled)
            PrivateSpaceGesture.DOUBLE_TAP_HEADER -> hb.chipGroupPrivateGesture.check(R.id.chipGestureDoubleTap)
        }
        hb.switchHideAppLabels.isChecked = prefs.hideAppLabelsEnabled
        hb.chipHideScopeDesktop.isChecked = prefs.hideLabelsDesktop
        hb.chipHideScopeDrawer.isChecked = prefs.hideLabelsDrawer
        hb.chipHideScopeFolders.isChecked = prefs.hideLabelsFolders
        val scopeEnabled = prefs.hideAppLabelsEnabled && !prefs.quickPrivacyMode
        hb.chipHideScopeDesktop.isEnabled = scopeEnabled
        hb.chipHideScopeDrawer.isEnabled = scopeEnabled
        hb.chipHideScopeFolders.isEnabled = scopeEnabled
        hb.tvHideLabelsScopeLabel.alpha = if (scopeEnabled) 1f else 0.55f
        hb.switchQuickPrivacyMode.isChecked = prefs.quickPrivacyMode

        when (prefs.controlPanelGesture) {
            ControlPanelGesture.DOUBLE_TAP_EMPTY -> hb.chipGroupControlPanelGesture.check(R.id.chipControlGestureDoubleTap)
            ControlPanelGesture.DISABLED -> hb.chipGroupControlPanelGesture.check(R.id.chipControlGestureDisabled)
            ControlPanelGesture.SWIPE_DOWN_EMPTY -> hb.chipGroupControlPanelGesture.check(R.id.chipControlGestureSwipeDown)
        }

        when (prefs.executorPreference) {
            ExecutorPreference.AUTO -> hb.chipGroupExecutor.check(R.id.chipExecAuto)
            ExecutorPreference.ROOT -> hb.chipGroupExecutor.check(R.id.chipExecRoot)
            ExecutorPreference.SHIZUKU -> hb.chipGroupExecutor.check(R.id.chipExecShizuku)
            ExecutorPreference.NONE -> hb.chipGroupExecutor.check(R.id.chipExecNone)
        }

        when (prefs.suspendCommandMethod) {
            SuspendCommandMethod.PM_DISABLE -> hb.chipGroupMethod.check(R.id.chipMethodDisable)
            SuspendCommandMethod.PM_SUSPEND -> hb.chipGroupMethod.check(R.id.chipMethodSuspend)
        }

        when (prefs.defaultSuspendTiming) {
            DefaultSuspendTiming.ON_CLOSE -> hb.chipGroupDefaultTiming.check(R.id.chipTimingClose)
            DefaultSuspendTiming.ONE_MINUTE -> hb.chipGroupDefaultTiming.check(R.id.chipTiming1Min)
            DefaultSuspendTiming.FIVE_MINUTES -> hb.chipGroupDefaultTiming.check(R.id.chipTiming5Min)
            DefaultSuspendTiming.CUSTOM -> hb.chipGroupDefaultTiming.check(R.id.chipTimingCustom)
            DefaultSuspendTiming.NEVER -> hb.chipGroupDefaultTiming.check(R.id.chipTimingNever)
        }
        hb.chipTimingCustom.text = if (prefs.defaultSuspendTiming == DefaultSuspendTiming.CUSTOM) {
            "Personalizado (${prefs.defaultCustomDelaySeconds}s)"
        } else {
            "Personalizado"
        }

        when (prefs.screenOffSuspendTiming) {
            ScreenOffSuspendTiming.OFF -> hb.chipGroupScreenOffTiming.check(R.id.chipScreenOffOff)
            ScreenOffSuspendTiming.IMMEDIATE -> hb.chipGroupScreenOffTiming.check(R.id.chipScreenOffImmediate)
            ScreenOffSuspendTiming.ONE_MINUTE -> hb.chipGroupScreenOffTiming.check(R.id.chipScreenOff1Min)
            ScreenOffSuspendTiming.FIVE_MINUTES -> hb.chipGroupScreenOffTiming.check(R.id.chipScreenOff5Min)
            ScreenOffSuspendTiming.CUSTOM -> hb.chipGroupScreenOffTiming.check(R.id.chipScreenOffCustom)
        }
        hb.chipScreenOffCustom.text = if (prefs.screenOffSuspendTiming == ScreenOffSuspendTiming.CUSTOM) {
            getString(R.string.settings_screen_off_custom_secs, prefs.screenOffCustomDelaySeconds)
        } else {
            getString(R.string.settings_screen_off_custom)
        }
        isBindingPrefs = false
    }

    private fun refreshSystemStatus() {
        if (!isAdded || _binding == null) return
        viewLifecycleOwner.lifecycleScope.launch {
            val status = app.executorManager.getStatus()
            val ctx = context ?: return@launch
            if (!isAdded || _binding == null) return@launch
            val statusText = buildString {
                append("Motor activo: ${status.activeExecutor.displayName}\n")
                append("• Root (libsu): ${if (status.rootGranted) "Concedido" else "No disponible"}\n")
                append("• Shizuku: ")
                when {
                    status.shizukuPermissionGranted -> append("Conectado y con permiso")
                    status.shizukuRunning -> append("En ejecución (falta permiso)")
                    else -> append("No iniciado")
                }
            }
            lastExecutorBannerText = statusText
            lastShowGrantShizuku = status.shizukuRunning && !status.shizukuPermissionGranted

            val accEnabled = FrostAccessibilityService.isEnabled(ctx)
            lastAccStatusText = if (accEnabled) {
                "Servicio de accesibilidad: Activo (detección por eventos lista)"
            } else {
                "Servicio de accesibilidad: Inactivo — necesario para detectar cuándo cierras una app"
            }

            lastShowExactAlarms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                !app.alarmScheduler.canScheduleExact()
            } else {
                false
            }

            headerAdapter?.currentBinding?.let { syncHeaderState(it) }
        }
    }

    private fun updateBlurHint() {
        val ctx = context ?: return
        lastBlurHintText = when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S ->
                "Tu versión de Android usa capa translúcida ligera (el desenfoque nativo requiere Android 12+)."
            BlurHelper.isHardwareBlurSupported(ctx) ->
                "Desenfoque real Android 12+ (Window.setBackgroundBlurRadius) soportado y activo."
            else ->
                "El dispositivo tiene el desenfoque de ventanas desactivado (p. ej. ahorro de batería); usando capa translúcida."
        }
        headerAdapter?.currentBinding?.tvBlurSupportHint?.text = lastBlurHintText
    }

    private fun showProtectedBlocklistDialog() {
        val ctx = context ?: return
        val entries = app.safetyBlocklist.getDynamicBlocklist()
            .entries
            .joinToString("\n") { (pkg, reason) -> "• $reason\n   $pkg" }
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Lista de bloqueo protegida")
            .setMessage("Estas aplicaciones nunca pueden congelarse ni suspenderse para evitar dejar el teléfono inutilizable:\n\n$entries")
            .setPositiveButton(R.string.close, null)
            .showFrostThemed(viewModel.resolvedTheme.value)
    }

    private fun showAddAppPickerDialog() {
        val ctx = context ?: return
        val b = _binding ?: return
        val blocklist = app.safetyBlocklist.getDynamicBlocklist()
        val allowSystem = viewModel.preferences.value.allowSystemAppsInSuspendList
        val candidates = viewModel.apps.value.filter { candidate ->
            !candidate.inSuspendList &&
                !blocklist.containsKey(candidate.packageName) &&
                (allowSystem || !candidate.isSystemApp)
        }.toList()
        if (candidates.isEmpty()) {
            Snackbar.make(
                b.settingsRoot,
                "No hay más apps elegibles disponibles.",
                Snackbar.LENGTH_SHORT
            ).show()
            return
        }
        val labels = candidates.map { "${it.label} (${it.packageName})" }.toTypedArray()
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Añadir app a auto-congelado")
            .setItems(labels) { _, index ->
                if (!isAdded) return@setItems
                val chosen = candidates.getOrNull(index) ?: return@setItems
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    app.launcherRepository.setInSuspendList(chosen.packageName, true)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(viewModel.resolvedTheme.value)
    }

    private fun showBatchModeDialog() {
        val ctx = context ?: return
        val targets = selectedPackages.toList()
        if (targets.isEmpty()) return
        val options = arrayOf(
            "Usar ajuste global",
            "Congelar (pm disable-user + force-stop)",
            "Suspender (pm suspend, más suave)"
        )
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Modo para ${targets.size} apps")
            .setItems(options) { _, which ->
                if (!isAdded) return@setItems
                val modeOverride = when (which) {
                    1 -> 0
                    2 -> 1
                    else -> -1
                }
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    app.launcherRepository.setAppsFreezeModeBatch(targets, modeOverride)
                }
                _binding?.let { b ->
                    Snackbar.make(
                        b.settingsRoot,
                        "Modo actualizado en ${targets.size} apps.",
                        Snackbar.LENGTH_SHORT
                    ).show()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(viewModel.resolvedTheme.value)
    }

    private fun showBatchTimingDialog() {
        val ctx = context ?: return
        val targets = selectedPackages.toList()
        if (targets.isEmpty()) return
        val options = arrayOf(
            "Usar valor global por defecto",
            "Al cerrar la app",
            "A 1 minuto",
            "A 5 minutos",
            "Tiempo personalizado…",
            "Nunca"
        )
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Tiempo para ${targets.size} apps")
            .setItems(options) { _, which ->
                if (!isAdded) return@setItems
                when (which) {
                    0 -> applyBatchTiming(targets, -1, 120)
                    1 -> applyBatchTiming(targets, DefaultSuspendTiming.ON_CLOSE.code, 120)
                    2 -> applyBatchTiming(targets, DefaultSuspendTiming.ONE_MINUTE.code, 120)
                    3 -> applyBatchTiming(targets, DefaultSuspendTiming.FIVE_MINUTES.code, 120)
                    4 -> promptCustomSecondsDialog(120) { seconds ->
                        if (isAdded) {
                            applyBatchTiming(targets, DefaultSuspendTiming.CUSTOM.code, seconds)
                        }
                    }
                    5 -> applyBatchTiming(targets, DefaultSuspendTiming.NEVER.code, 120)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(viewModel.resolvedTheme.value)
    }

    private fun applyBatchTiming(targets: List<String>, modeOverride: Int, customSeconds: Int) {
        if (!isAdded) return
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            app.launcherRepository.setAppsSuspendTimingBatch(targets, modeOverride, customSeconds)
        }
        _binding?.let { b ->
            Snackbar.make(
                b.settingsRoot,
                "Temporizador actualizado en ${targets.size} apps.",
                Snackbar.LENGTH_SHORT
            ).show()
        }
    }

    private fun showBatchExceptionDialog() {
        val ctx = context ?: return
        val targets = selectedPackages.toList()
        if (targets.isEmpty()) return
        val options = arrayOf(
            "Activar excepción (mantener en segundo plano)",
            "Desactivar excepción (auto-congelar normal)"
        )
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Excepción para ${targets.size} apps")
            .setItems(options) { _, which ->
                if (!isAdded) return@setItems
                val keepAlive = (which == 0)
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    app.launcherRepository.setKeepAliveExceptionBatch(targets, keepAlive)
                }
                val msg = if (keepAlive) {
                    "Excepción activada en ${targets.size} apps."
                } else {
                    "Excepción desactivada en ${targets.size} apps."
                }
                _binding?.let { b ->
                    Snackbar.make(b.settingsRoot, msg, Snackbar.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(viewModel.resolvedTheme.value)
    }

    private fun showPerAppTimingDialog(entry: AppEntryEntity) {
        val ctx = context ?: return
        val options = arrayOf(
            "Usar valor global por defecto",
            "Al cerrar la app",
            "A 1 minuto",
            "A 5 minutos",
            "Tiempo personalizado…",
            "Nunca"
        )
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Temporizador para ${entry.label}")
            .setItems(options) { _, which ->
                if (!isAdded) return@setItems
                when (which) {
                    0 -> updateAppTiming(entry.packageName, -1, entry.customDelaySeconds)
                    1 -> updateAppTiming(entry.packageName, DefaultSuspendTiming.ON_CLOSE.code, entry.customDelaySeconds)
                    2 -> updateAppTiming(entry.packageName, DefaultSuspendTiming.ONE_MINUTE.code, entry.customDelaySeconds)
                    3 -> updateAppTiming(entry.packageName, DefaultSuspendTiming.FIVE_MINUTES.code, entry.customDelaySeconds)
                    4 -> promptCustomSecondsDialog(entry.customDelaySeconds) { seconds ->
                        if (isAdded) {
                            updateAppTiming(entry.packageName, DefaultSuspendTiming.CUSTOM.code, seconds)
                        }
                    }
                    5 -> updateAppTiming(entry.packageName, DefaultSuspendTiming.NEVER.code, entry.customDelaySeconds)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(viewModel.resolvedTheme.value)
    }

    private fun updateAppTiming(packageName: String, modeOverride: Int, customSeconds: Int) {
        if (!isAdded) return
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            app.launcherRepository.setAppSuspendTiming(packageName, modeOverride, customSeconds)
        }
    }

    private fun promptCustomSecondsDialog(
        initialSeconds: Int,
        minSeconds: Int = 5,
        maxSeconds: Int = 86400,
        title: String = "Tiempo personalizado (segundos)",
        onSaved: (Int) -> Unit
    ) {
        val ctx = context ?: return
        val activeTheme = viewModel.resolvedTheme.value
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(initialSeconds.toString())
            hint = "Segundos ($minSeconds–$maxSeconds)"
            FrostDialogStyler.styleEditText(this, activeTheme)
        }
        val container = LinearLayout(ctx).apply {
            setPadding(48, 20, 48, 8)
            addView(input)
        }
        MaterialAlertDialogBuilder(ctx)
            .setTitle(title)
            .setView(container)
            .setPositiveButton(R.string.save) { _, _ ->
                val secs = input.text.toString().toIntOrNull()?.coerceIn(minSeconds, maxSeconds)
                    ?: initialSeconds.coerceIn(minSeconds, maxSeconds)
                onSaved(secs)
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(activeTheme)
    }
}
