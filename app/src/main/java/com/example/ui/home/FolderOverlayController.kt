package com.example.ui.home

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.Typeface
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.cache.AppIconCache
import com.example.data.db.AppEntryEntity
import com.example.data.db.FolderEntity
import com.example.data.prefs.PerformanceProfile
import com.example.databinding.OverlayOpenFolderBinding
import com.example.theme.ResolvedFrostTheme
import com.example.theme.ThemeAnimationsSpec
import com.example.ui.common.AppGridAdapter
import com.example.ui.common.FolderWithApps
import com.example.ui.util.BlurHelper
import com.example.ui.util.GlassSurfaceTier
import com.example.ui.util.MotionHelper
import com.example.ui.util.showFrostThemed
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Capa translúcida flotante y redimensionable para una carpeta abierta en MainActivity.
 * - Animación de expansión (escala + fade) desde el icono de origen en el escritorio.
 * - Desenfoque de fondo por perfil (Ligero = velo, Equilibrado = fijo post-animación, Completo = animado).
 * - Tamaños predefinidos (Pequeño/Mediano/Grande) + asa en esquina para redimensionar.
 * - Ordenación por carpeta (Manual arrastrando, Alfabético, Más usados).
 */
@SuppressLint("ClickableViewAccessibility")
class FolderOverlayController(
    private val binding: OverlayOpenFolderBinding,
    private val iconCache: AppIconCache,
    sharedPool: RecyclerView.RecycledViewPool,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        fun onAppClick(app: AppEntryEntity, view: View)
        fun onAppLongPress(folderId: String, app: AppEntryEntity, view: View)
        fun onRenameFolder(folderId: String, newName: String)
        fun onAddIconsClick(folderWithApps: FolderWithApps)
        fun onCustomizeFolderClick(folderWithApps: FolderWithApps)
        fun onResizeFolderWindow(folderId: String, widthDp: Int, heightDp: Int, preset: Int)
        fun onChangeSortMode(folderId: String, sortMode: Int)
        fun onReorderApps(folderId: String, orderedPackages: List<String>)
        fun onRequestClose()
    }

    companion object {
        const val MIN_WIDTH_DP = 220
        const val MIN_HEIGHT_DP = 230
        const val PRESET_SMALL_W_DP = 260
        const val PRESET_SMALL_H_DP = 270
        const val PRESET_MEDIUM_W_DP = 328
        const val PRESET_MEDIUM_H_DP = 390
        const val PRESET_LARGE_W_DP = 380
        const val PRESET_LARGE_H_DP = 520

        fun applyThemeToBinding(
            binding: OverlayOpenFolderBinding,
            theme: ResolvedFrostTheme,
            activePreset: Int = FolderEntity.PRESET_MEDIUM,
            folderTitleScale: Float = 1.0f,
            showScrimBackground: Boolean = true
        ) {
            if (showScrimBackground) {
                val scrimAlpha = (255 - theme.foldersAlpha).coerceIn(72, 178)
                binding.root.setBackgroundColor(ColorUtils.setAlphaComponent(0xFF000000.toInt(), scrimAlpha))
            } else {
                binding.root.setBackgroundColor(0x00000000)
            }

            val cardAlpha = theme.foldersAlpha.coerceIn(72, 255)
            BlurHelper.applyGlassSurface(
                view = binding.folderOverlayCard,
                theme = theme,
                cornerRadiusDp = theme.floatingFolderCornerRadiusDp,
                alpha = cardAlpha,
                borderColor = theme.folderBorderColor,
                borderHighlightColor = theme.glassBorderHighlightColor,
                borderWidthDp = maxOf(theme.folderBorderWidthDp, theme.glassBorderWidthDp),
                shadowElevationDp = 12f,
                tier = GlassSurfaceTier.ELEVATED
            )

            binding.etOpenFolderName.setTextColor(theme.textColor)
            binding.etOpenFolderName.setHintTextColor(theme.textSecondaryColor)
            binding.etOpenFolderName.typeface = theme.typeface ?: Typeface.DEFAULT_BOLD
            val safeTitleScale = folderTitleScale.coerceIn(0.75f, 1.50f)
            val titleSp = (20f * theme.textScale * safeTitleScale).coerceIn(13f, 30f)
            binding.etOpenFolderName.setTextSize(TypedValue.COMPLEX_UNIT_SP, titleSp)

            binding.tvOpenFolderSubtitle.setTextColor(theme.textSecondaryColor)
            binding.tvOpenFolderSubtitle.typeface = theme.typeface ?: Typeface.DEFAULT

            val iconTint = ColorStateList.valueOf(theme.textColor)
            binding.btnCloseOpenFolder.imageTintList = iconTint
            binding.btnOpenFolderCustomize.imageTintList = iconTint
            binding.btnFolderResizeHandle.imageTintList = ColorStateList.valueOf(theme.textSecondaryColor)

            binding.btnOpenFolderSort.setTextColor(theme.textColor)
            binding.btnOpenFolderSort.iconTint = ColorStateList.valueOf(theme.accentColor)
            binding.btnOpenFolderSort.backgroundTintList = ColorStateList.valueOf(
                ColorUtils.setAlphaComponent(theme.accentColor, 36)
            )
            binding.btnOpenFolderAddIcons.setTextColor(theme.textColor)
            binding.btnOpenFolderAddIcons.iconTint = ColorStateList.valueOf(theme.accentColor)
            binding.btnOpenFolderAddIcons.backgroundTintList = ColorStateList.valueOf(
                ColorUtils.setAlphaComponent(theme.accentColor, 36)
            )

            stylePresetButtons(binding, theme, activePreset)
            binding.rvOpenFolderApps.itemAnimator = null
        }

        fun stylePresetButtons(
            binding: OverlayOpenFolderBinding,
            theme: ResolvedFrostTheme,
            activePreset: Int
        ) {
            stylePresetButton(binding.btnFolderPresetSmall, theme, activePreset == FolderEntity.PRESET_SMALL)
            stylePresetButton(binding.btnFolderPresetMedium, theme, activePreset == FolderEntity.PRESET_MEDIUM)
            stylePresetButton(binding.btnFolderPresetLarge, theme, activePreset == FolderEntity.PRESET_LARGE)
        }

        private fun stylePresetButton(
            button: MaterialButton,
            theme: ResolvedFrostTheme,
            selected: Boolean
        ) {
            if (selected) {
                button.backgroundTintList = ColorStateList.valueOf(
                    ColorUtils.setAlphaComponent(theme.accentColor, 48)
                )
                button.strokeColor = ColorStateList.valueOf(theme.accentColor)
                button.setTextColor(theme.accentColor)
            } else {
                button.backgroundTintList = ColorStateList.valueOf(0x00000000)
                button.strokeColor = ColorStateList.valueOf(theme.outlineColor)
                button.setTextColor(theme.textColor)
            }
        }
    }

    private var theme: ResolvedFrostTheme = ResolvedFrostTheme()
    private var globalFolderTitleScale: Float = 1.0f
    private var currentFolder: FolderWithApps? = null
    private var isTempHiddenForDrag = false
    private var openOriginBounds: Rect? = null
    private var activeDragPackage: String? = null
    private var openAnimationToken: Int = 0
    private var blurAnimator: ValueAnimator? = null
    private var hostWindow: Window? = null
    private var hostHomeContent: View? = null

    private val adapter = AppGridAdapter(iconCache)
    private lateinit var gridLayoutManager: GridLayoutManager
    private val rvLoc = IntArray(2)
    private val rootLoc = IntArray(2)

    val isVisible: Boolean
        get() = binding.root.visibility == View.VISIBLE && currentFolder != null

    init {
        val ctx = binding.root.context
        val initialCols = 3
        adapter.onAppClickListener = { app, view ->
            callbacks.onAppClick(app, view)
        }
        adapter.onAppLongClickListener = { app, view ->
            currentFolder?.folder?.id?.let { fid ->
                activeDragPackage = app.packageName
                callbacks.onAppLongPress(fid, app, view)
            }
        }

        gridLayoutManager = GridLayoutManager(ctx, initialCols).apply {
            initialPrefetchItemCount = 12
        }
        binding.rvOpenFolderApps.apply {
            layoutManager = gridLayoutManager
            this.adapter = this@FolderOverlayController.adapter
            setHasFixedSize(false)
            setItemViewCacheSize(20)
            setRecycledViewPool(sharedPool)
        }

        binding.root.setOnClickListener {
            commitTitleEdit()
            callbacks.onRequestClose()
        }
        binding.folderOverlayCard.setOnClickListener {
            // Consumir toques dentro de la ventana flotante
        }
        binding.btnCloseOpenFolder.setOnClickListener {
            commitTitleEdit()
            callbacks.onRequestClose()
        }
        binding.btnOpenFolderAddIcons.setOnClickListener {
            val folder = currentFolder ?: return@setOnClickListener
            commitTitleEdit()
            callbacks.onAddIconsClick(folder)
        }
        binding.btnOpenFolderCustomize.setOnClickListener {
            val folder = currentFolder ?: return@setOnClickListener
            commitTitleEdit()
            callbacks.onCustomizeFolderClick(folder)
        }

        binding.btnFolderPresetSmall.setOnClickListener { applyPreset(FolderEntity.PRESET_SMALL) }
        binding.btnFolderPresetMedium.setOnClickListener { applyPreset(FolderEntity.PRESET_MEDIUM) }
        binding.btnFolderPresetLarge.setOnClickListener { applyPreset(FolderEntity.PRESET_LARGE) }
        binding.btnOpenFolderSort.setOnClickListener { showSortModePicker() }

        MotionHelper.attachPressScaleFeedback(binding.btnOpenFolderSort) { theme }
        MotionHelper.attachPressScaleFeedback(binding.btnOpenFolderAddIcons) { theme }
        MotionHelper.attachPressScaleFeedback(binding.btnFolderPresetSmall) { theme }
        MotionHelper.attachPressScaleFeedback(binding.btnFolderPresetMedium) { theme }
        MotionHelper.attachPressScaleFeedback(binding.btnFolderPresetLarge) { theme }

        setupCornerResizeHandle()

        binding.etOpenFolderName.setOnEditorActionListener { v, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_DONE ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                commitTitleEdit()
                hideKeyboard(v)
                v.clearFocus()
                true
            } else {
                false
            }
        }
        binding.etOpenFolderName.setOnFocusChangeListener { v, hasFocus ->
            if (!hasFocus) {
                commitTitleEdit()
                hideKeyboard(v)
            }
        }

        applyTheme(theme)
    }

    fun bindBackdropBlur(window: Window?, homeContentView: View?) {
        hostWindow = window
        hostHomeContent = homeContentView
    }

    fun setOpenOriginBounds(rect: Rect?) {
        openOriginBounds = rect?.let { Rect(it) }
    }

    fun updateGlobalFolderTitleScale(scale: Float) {
        val safe = scale.coerceIn(0.75f, 1.50f)
        if (globalFolderTitleScale != safe) {
            globalFolderTitleScale = safe
            applyFolderTitleScale()
        }
    }

    fun updateHideLabels(hide: Boolean) {
        adapter.setHideLabels(hide, binding.rvOpenFolderApps)
    }

    fun render(folderWithApps: FolderWithApps?) {
        if (folderWithApps == null) {
            hide()
            return
        }
        val previousFolderId = currentFolder?.folder?.id
        val wasHidden = currentFolder == null || binding.root.visibility != View.VISIBLE
        currentFolder = folderWithApps
        isTempHiddenForDrag = false

        if (!binding.etOpenFolderName.hasFocus() &&
            binding.etOpenFolderName.text?.toString() != folderWithApps.folder.name
        ) {
            binding.etOpenFolderName.setText(folderWithApps.folder.name)
        }
        val count = folderWithApps.apps.size
        binding.tvOpenFolderSubtitle.text = if (count == 1) "1 aplicación" else "$count aplicaciones"

        applyFolderTitleScale()
        updateSortButtonLabel(folderWithApps.folder.sortMode)

        if (wasHidden || previousFolderId != folderWithApps.folder.id ||
            binding.folderOverlayCard.width <= 0 ||
            folderWithApps.folder.sizePreset != FolderEntity.PRESET_CUSTOM
        ) {
            applyStoredWindowDimensions(folderWithApps.folder)
        } else {
            updatePresetButtons(folderWithApps.folder.sizePreset)
        }

        adapter.submitList(folderWithApps.apps.toList())

        if (wasHidden) {
            binding.root.visibility = View.VISIBLE
            animateOpen()
        }
    }

    fun hideTemporarilyForDragOut() {
        if (currentFolder != null && binding.root.visibility == View.VISIBLE) {
            isTempHiddenForDrag = true
            openAnimationToken++
            blurAnimator?.cancel()
            binding.folderOverlayCard.animate().cancel()
            BlurHelper.clearFloatingFolderBlur(hostWindow, hostHomeContent)
            MotionHelper.setDesktopReceded(hostHomeContent, receded = false, theme = theme)
            binding.root.visibility = View.GONE
        }
    }

    fun restoreAfterCancelledDrag() {
        if (isTempHiddenForDrag && currentFolder != null) {
            isTempHiddenForDrag = false
            binding.root.visibility = View.VISIBLE
            binding.folderOverlayCard.alpha = 1f
            binding.folderOverlayCard.scaleX = 1f
            binding.folderOverlayCard.scaleY = 1f
            binding.folderOverlayCard.translationX = 0f
            binding.folderOverlayCard.translationY = 0f
            MotionHelper.setDesktopReceded(hostHomeContent, receded = true, theme = theme)
            if (theme.performanceProfile != PerformanceProfile.LIGHT) {
                BlurHelper.applyFloatingFolderBlurFixed(hostWindow, hostHomeContent, theme)
            }
        }
    }

    fun applyPredictiveBackProgress(progress: Float) {
        if (!isVisible) return
        val clamped = progress.coerceIn(0f, 1f)
        val scale = 1f - clamped * 0.08f
        binding.folderOverlayCard.scaleX = scale
        binding.folderOverlayCard.scaleY = scale
        binding.folderOverlayCard.alpha = 1f - clamped * 0.18f
    }

    fun cancelPredictiveBack() {
        if (!isVisible) return
        binding.folderOverlayCard.animate()
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(120L)
            .start()
    }

    fun getCardScreenBounds(outRect: Rect): Boolean {
        if (!isVisible) return false
        return binding.folderOverlayCard.getGlobalVisibleRect(outRect)
    }

    fun onInternalReorderMove(sourceFolderId: String, rawX: Float, rawY: Float) {
        val folder = currentFolder?.folder ?: return
        if (folder.id != sourceFolderId || folder.sortMode != FolderEntity.SORT_MANUAL) return
        val dragPkg = activeDragPackage ?: return

        adapter.beginLiveReorder()
        binding.rvOpenFolderApps.getLocationOnScreen(rvLoc)
        val localX = rawX - rvLoc[0]
        val localY = rawY - rvLoc[1]
        val targetView = binding.rvOpenFolderApps.findChildViewUnder(localX, localY) ?: return
        val targetPos = binding.rvOpenFolderApps.getChildAdapterPosition(targetView)
        if (targetPos == RecyclerView.NO_POSITION) return
        val fromPos = adapter.positionOfPackage(dragPkg)
        if (fromPos != RecyclerView.NO_POSITION && fromPos != targetPos) {
            adapter.moveLiveReorderItem(fromPos, targetPos)
        }
    }

    fun onInternalReorderEnd(sourceFolderId: String, commit: Boolean) {
        activeDragPackage = null
        val reordered = adapter.finishLiveReorder(commit)
        if (commit && reordered != null && currentFolder?.folder?.id == sourceFolderId) {
            callbacks.onReorderApps(sourceFolderId, reordered.map { it.packageName })
        }
    }

    fun updateTheme(newTheme: ResolvedFrostTheme) {
        theme = newTheme
        applyTheme(newTheme)
        adapter.updateTheme(newTheme, binding.rvOpenFolderApps)
        if (isVisible && !isTempHiddenForDrag) {
            if (newTheme.performanceProfile == PerformanceProfile.LIGHT) {
                BlurHelper.clearFloatingFolderBlur(hostWindow, hostHomeContent)
            } else {
                BlurHelper.applyFloatingFolderBlurFixed(hostWindow, hostHomeContent, newTheme)
            }
        }
    }

    fun notifyBatchReady(readyPackages: Set<String>) {
        adapter.notifyBatchReady(readyPackages, binding.rvOpenFolderApps)
    }

    fun release() {
        hide()
        hostWindow = null
        hostHomeContent = null
        binding.rvOpenFolderApps.adapter = null
        adapter.clearListeners()
    }

    private fun hide() {
        isTempHiddenForDrag = false
        activeDragPackage = null
        openOriginBounds = null
        openAnimationToken++
        blurAnimator?.cancel()
        blurAnimator = null
        adapter.finishLiveReorder(commit = false)

        if (binding.root.visibility == View.VISIBLE) {
            commitTitleEdit()
            hideKeyboard(binding.etOpenFolderName)
            binding.etOpenFolderName.clearFocus()
            binding.folderOverlayCard.animate().cancel()
            binding.folderOverlayCard.alpha = 1f
            binding.folderOverlayCard.scaleX = 1f
            binding.folderOverlayCard.scaleY = 1f
            binding.folderOverlayCard.translationX = 0f
            binding.folderOverlayCard.translationY = 0f
            binding.root.visibility = View.GONE
        }
        BlurHelper.clearFloatingFolderBlur(hostWindow, hostHomeContent)
        MotionHelper.setDesktopReceded(hostHomeContent, receded = false, theme = theme)
        currentFolder = null
        adapter.submitList(emptyList())
    }

    private fun setupCornerResizeHandle() {
        var startRawX = 0f
        var startRawY = 0f
        var startWidthPx = 0
        var startHeightPx = 0

        binding.btnFolderResizeHandle.setOnTouchListener { view, ev ->
            val folder = currentFolder?.folder ?: return@setOnTouchListener false
            val density = view.resources.displayMetrics.density
            val (maxWDp, maxHDp) = availableMaxWindowDp()
            val minWPx = (MIN_WIDTH_DP * density).toInt()
            val minHPx = (MIN_HEIGHT_DP * density).toInt()
            val maxWPx = (maxWDp * density).toInt()
            val maxHPx = (maxHDp * density).toInt()

            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    startRawX = ev.rawX
                    startRawY = ev.rawY
                    startWidthPx = binding.folderOverlayCard.width.takeIf { it > 0 }
                        ?: binding.folderOverlayCard.layoutParams.width
                    startHeightPx = binding.folderOverlayCard.height.takeIf { it > 0 }
                        ?: binding.folderOverlayCard.layoutParams.height
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - startRawX).toInt()
                    val dy = (ev.rawY - startRawY).toInt()
                    val newW = (startWidthPx + dx * 2).coerceIn(minWPx, maxWPx)
                    val newH = (startHeightPx + dy * 2).coerceIn(minHPx, maxHPx)
                    applyCardPixelDimensions(newW, newH)
                    updatePresetButtons(FolderEntity.PRESET_CUSTOM)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    val lp = binding.folderOverlayCard.layoutParams
                    val finalWDp = (lp.width / density).toInt().coerceIn(MIN_WIDTH_DP, maxWDp)
                    val finalHDp = (lp.height / density).toInt().coerceIn(MIN_HEIGHT_DP, maxHDp)
                    callbacks.onResizeFolderWindow(folder.id, finalWDp, finalHDp, FolderEntity.PRESET_CUSTOM)
                    true
                }
                else -> false
            }
        }
    }

    private fun applyPreset(preset: Int) {
        val folder = currentFolder?.folder ?: return
        val (wDp, hDp) = clampedPresetDp(preset)
        applyCardDpDimensions(wDp, hDp)
        updatePresetButtons(preset)
        callbacks.onResizeFolderWindow(folder.id, wDp, hDp, preset)
    }

    private fun applyStoredWindowDimensions(folder: FolderEntity) {
        val (wDp, hDp) = if (folder.windowWidthDp > 0 && folder.windowHeightDp > 0) {
            val (maxW, maxH) = availableMaxWindowDp()
            folder.windowWidthDp.coerceIn(MIN_WIDTH_DP, maxW) to
                folder.windowHeightDp.coerceIn(MIN_HEIGHT_DP, maxH)
        } else {
            clampedPresetDp(folder.sizePreset)
        }
        applyCardDpDimensions(wDp, hDp)
        updatePresetButtons(folder.sizePreset)
    }

    private fun clampedPresetDp(preset: Int): Pair<Int, Int> {
        val (maxW, maxH) = availableMaxWindowDp()
        val (rawW, rawH) = when (preset) {
            FolderEntity.PRESET_SMALL -> PRESET_SMALL_W_DP to PRESET_SMALL_H_DP
            FolderEntity.PRESET_LARGE -> PRESET_LARGE_W_DP to PRESET_LARGE_H_DP
            else -> PRESET_MEDIUM_W_DP to PRESET_MEDIUM_H_DP
        }
        return rawW.coerceIn(MIN_WIDTH_DP, maxW) to rawH.coerceIn(MIN_HEIGHT_DP, maxH)
    }

    private fun availableMaxWindowDp(): Pair<Int, Int> {
        val dm = binding.root.resources.displayMetrics
        val density = dm.density.coerceAtLeast(1f)
        val availWPx = binding.root.width.takeIf { it > 0 } ?: dm.widthPixels
        val availHPx = binding.root.height.takeIf { it > 0 } ?: dm.heightPixels
        val maxW = ((availWPx / density) - 24f).toInt().coerceIn(MIN_WIDTH_DP, 540)
        val maxH = ((availHPx / density) - 48f).toInt().coerceIn(MIN_HEIGHT_DP, 640)
        return maxW to maxH
    }

    private fun applyCardDpDimensions(widthDp: Int, heightDp: Int) {
        val density = binding.root.resources.displayMetrics.density
        applyCardPixelDimensions((widthDp * density).toInt(), (heightDp * density).toInt())
    }

    private fun applyCardPixelDimensions(widthPx: Int, heightPx: Int) {
        val lp = binding.folderOverlayCard.layoutParams
        if (lp.width != widthPx || lp.height != heightPx) {
            lp.width = widthPx
            lp.height = heightPx
            binding.folderOverlayCard.layoutParams = lp
        }
        val widthDp = widthPx / binding.root.resources.displayMetrics.density
        val targetCols = (widthDp / 86f).toInt().coerceIn(2, 5)
        if (gridLayoutManager.spanCount != targetCols) {
            gridLayoutManager.spanCount = targetCols
            binding.rvOpenFolderApps.requestLayout()
        }
    }

    private fun updatePresetButtons(activePreset: Int) {
        stylePresetButtons(binding, theme, activePreset)
    }

    private fun showSortModePicker() {
        val folder = currentFolder?.folder ?: return
        val labels = arrayOf(
            "Manual (arrastrar iconos)",
            "Alfabético (A–Z)",
            "Más usados"
        )
        val checked = folder.sortMode.coerceIn(0, 2)
        MaterialAlertDialogBuilder(binding.root.context)
            .setTitle("Orden dentro de la carpeta")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                callbacks.onChangeSortMode(folder.id, which)
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(theme)
    }

    private fun updateSortButtonLabel(sortMode: Int) {
        binding.btnOpenFolderSort.text = when (sortMode) {
            FolderEntity.SORT_ALPHABETICAL -> binding.root.context.getString(R.string.folder_sort_alpha)
            FolderEntity.SORT_MOST_USED -> binding.root.context.getString(R.string.folder_sort_most_used)
            else -> binding.root.context.getString(R.string.folder_sort_manual)
        }
    }

    private fun applyFolderTitleScale() {
        val folderScale = currentFolder?.folder?.titleScaleOverride
            ?.takeIf { it > 0f }
            ?.coerceIn(0.75f, 1.50f)
            ?: globalFolderTitleScale
        val sp = (20f * theme.textScale * folderScale).coerceIn(13f, 30f)
        binding.etOpenFolderName.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
    }

    private fun commitTitleEdit() {
        val folder = currentFolder ?: return
        val edited = binding.etOpenFolderName.text?.toString()?.trim().orEmpty()
        if (edited.isNotEmpty() && edited != folder.folder.name) {
            callbacks.onRenameFolder(folder.folder.id, edited)
        } else if (edited.isEmpty()) {
            binding.etOpenFolderName.setText(folder.folder.name)
        }
    }

    private fun applyTheme(t: ResolvedFrostTheme) {
        val activePreset = currentFolder?.folder?.sizePreset ?: FolderEntity.PRESET_MEDIUM
        val folderScale = currentFolder?.folder?.titleScaleOverride
            ?.takeIf { it > 0f }
            ?.coerceIn(0.75f, 1.50f)
            ?: globalFolderTitleScale
        applyThemeToBinding(
            binding = binding,
            theme = t,
            activePreset = activePreset,
            folderTitleScale = folderScale,
            showScrimBackground = true
        )
    }

    private fun animateOpen() {
        val token = ++openAnimationToken
        blurAnimator?.cancel()
        blurAnimator = null

        val profile = theme.performanceProfile
        val durationMs = when (profile) {
            PerformanceProfile.LIGHT -> minOf(theme.folderDurationMs, 120L)
            PerformanceProfile.BALANCED, PerformanceProfile.FULL -> theme.folderDurationMs
        }

        MotionHelper.setDesktopReceded(hostHomeContent, receded = true, theme = theme)

        if (profile == PerformanceProfile.LIGHT) {
            // Ligero: solo velo oscuro, sin RenderEffect ni blur de ventana
            BlurHelper.clearFloatingFolderBlur(hostWindow, hostHomeContent)
        } else if (profile == PerformanceProfile.BALANCED) {
            // Equilibrado: desenfoque fijo aplicado SOLO al terminar la animación (no por fotograma)
            BlurHelper.clearFloatingFolderBlur(hostWindow, hostHomeContent)
        }

        val origin = openOriginBounds
        val card = binding.folderOverlayCard
        val lp = card.layoutParams
        var startTx = 0f
        var startTy = 0f
        var startScale = when {
            theme.folderOpenStyle == ThemeAnimationsSpec.STYLE_FADE -> 0.96f
            profile == PerformanceProfile.LIGHT -> 0.93f
            else -> 0.82f
        }

        if (origin != null && !origin.isEmpty &&
            binding.root.width > 0 && binding.root.height > 0 &&
            theme.folderOpenStyle != ThemeAnimationsSpec.STYLE_FADE
        ) {
            binding.root.getLocationOnScreen(rootLoc)
            val centerX = rootLoc[0] + binding.root.width * 0.5f
            val centerY = rootLoc[1] + binding.root.height * 0.5f
            startTx = origin.centerX() - centerX
            startTy = origin.centerY() - centerY
            val targetW = lp.width.takeIf { it > 0 }?.toFloat() ?: (328f * binding.root.resources.displayMetrics.density)
            val ratio = (origin.width() / targetW).coerceIn(0.24f, 0.72f)
            startScale = if (profile == PerformanceProfile.LIGHT) maxOf(ratio, 0.72f) else ratio
        }

        if (durationMs <= 0L) {
            card.alpha = 1f
            card.scaleX = 1f
            card.scaleY = 1f
            card.translationX = 0f
            card.translationY = 0f
            if (profile != PerformanceProfile.LIGHT) {
                BlurHelper.applyFloatingFolderBlurFixed(hostWindow, hostHomeContent, theme)
            }
            return
        }

        val interpolator = when {
            profile == PerformanceProfile.LIGHT -> DecelerateInterpolator()
            theme.folderOpenStyle == ThemeAnimationsSpec.STYLE_SPRING -> OvershootInterpolator(0.85f)
            else -> DecelerateInterpolator(1.35f)
        }

        if (profile == PerformanceProfile.FULL && theme.blurEnabled && theme.blurMaxRadiusPx > 0) {
            val maxHomeRadius = (theme.blurMaxRadiusPx * 0.42f).toInt().coerceIn(2, 28)
            var lastRadius = -1
            blurAnimator = ValueAnimator.ofInt(0, maxHomeRadius).apply {
                duration = durationMs
                this.interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    if (openAnimationToken != token || !isVisible || isTempHiddenForDrag) return@addUpdateListener
                    val r = anim.animatedValue as Int
                    if (r != lastRadius) {
                        lastRadius = r
                        BlurHelper.applyFloatingFolderBlurStep(hostHomeContent, r)
                    }
                }
                start()
            }
        }

        card.apply {
            animate().cancel()
            translationX = startTx
            translationY = startTy
            scaleX = startScale
            scaleY = startScale
            alpha = 0f
            animate()
                .translationX(0f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .alpha(1f)
                .setDuration(durationMs)
                .setInterpolator(interpolator)
                .withEndAction {
                    if (openAnimationToken == token && isVisible && !isTempHiddenForDrag) {
                        if (profile != PerformanceProfile.LIGHT) {
                            BlurHelper.applyFloatingFolderBlurFixed(hostWindow, hostHomeContent, theme)
                        }
                    }
                }
                .start()
        }
    }

    private fun hideKeyboard(view: View) {
        val imm = view.context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(view.windowToken, 0)
    }
}
