package com.example.ui.common

import android.app.ActivityOptions
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.provider.Settings
import android.view.LayoutInflater
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.example.FrostLauncherApp
import com.example.R
import com.example.crash.CrashReporter
import com.example.data.db.AppEntryEntity
import com.example.data.db.DesktopItemEntity
import com.example.data.db.FolderEntity
import com.example.data.db.FrozenAppEntity
import com.example.data.prefs.PerformanceProfile
import com.example.databinding.SheetAppContextBinding
import com.example.exec.CommandResult
import com.example.monitor.DetectedDisabledApp
import android.content.res.ColorStateList
import android.util.TypedValue
import androidx.core.graphics.ColorUtils
import com.example.theme.ResolvedFrostTheme
import com.example.ui.util.BlurHelper
import com.example.ui.util.FrostDialogStyler
import com.example.ui.util.FrostTypographySp
import com.example.ui.util.GlassSurfaceTier
import com.example.ui.util.HapticHelper
import com.example.ui.util.concentricInnerRadiusDp
import com.example.ui.util.showFrostThemed
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class AppActionsController(
    private val activity: AppCompatActivity,
    private val snackbarAnchor: View,
    private val launchGhostIcon: ImageView,
    private val onOpenSettings: () -> Unit,
    private val onAppLaunched: () -> Unit,
    private val isAppOnDesktop: (String) -> Boolean = { false },
    private val onToggleDesktop: (AppEntryEntity, Boolean) -> Unit = { _, _ -> },
    private val isAppHidden: (String) -> Boolean = { false },
    private val onToggleHideApp: (AppEntryEntity, Boolean) -> Unit = { _, _ -> }
) {
    private val app: FrostLauncherApp get() = activity.application as FrostLauncherApp

    private var lastUndoFolders: List<FolderEntity>? = null
    private var lastUndoApps: List<AppEntryEntity>? = null
    private var lastUndoFrozen: List<FrozenAppEntity>? = null
    private var lastUndoDesktopItems: List<DesktopItemEntity>? = null
    private var activeBottomSheet: BottomSheetDialog? = null
    private var currentTheme: ResolvedFrostTheme = ResolvedFrostTheme()

    fun updateTheme(theme: ResolvedFrostTheme) {
        currentTheme = theme
    }

    fun dismissPopups() {
        activeBottomSheet?.dismiss()
        activeBottomSheet = null
    }

    fun cancelLaunchAnimation() {
        launchGhostIcon.animate().cancel()
        launchGhostIcon.visibility = View.GONE
    }

    fun launchApp(entry: AppEntryEntity, view: View, hapticsEnabled: Boolean) {
        HapticHelper.tap(view, hapticsEnabled)

        val iconView = view.findViewById<View>(R.id.ivAppIcon) ?: view
        val launchOptionsBundle = if (iconView.width > 0 && iconView.height > 0) {
            try {
                ActivityOptions.makeScaleUpAnimation(
                    iconView,
                    0,
                    0,
                    iconView.width,
                    iconView.height
                ).toBundle()
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }

        // 1. Lanzar la animación de escala desde el icono al instante (antes de descongelar)
        playImmediateIconScaleAnimation(entry, iconView)

        // 2. Cerrar carpeta/cajón mientras se habilita en paralelo
        onAppLaunched()

        // 3. Habilitar vía Binder directo (si está congelada) y lanzar sin sondeo
        activity.lifecycleScope.launch {
            val launched = app.suspensionManager.unsuspendAndLaunch(
                packageName = entry.packageName,
                componentNameFlat = entry.componentName,
                knownSuspended = entry.isSuspended,
                knownLabel = entry.label,
                knownFreezeModeOverride = entry.freezeModeOverride,
                launchOptionsBundle = launchOptionsBundle
            )
            if (!launched) {
                cancelLaunchAnimation()
                if (entry.isSuspended) {
                    showExecutorMissingSnackbar(
                        "No se pudo descongelar ${entry.label}. Verifica Root o Shizuku."
                    )
                }
            }
        }
    }

    private fun playImmediateIconScaleAnimation(entry: AppEntryEntity, sourceIconView: View) {
        val durationMs = currentTheme.launchDurationMs
        if (durationMs <= 0L) return
        if (sourceIconView.width <= 0 || sourceIconView.height <= 0 || !snackbarAnchor.isAttachedToWindow) {
            return
        }
        val drawable = (sourceIconView as? ImageView)?.drawable?.constantState?.newDrawable()?.mutate()
        val cachedBitmap = app.iconCache.getPreloaded(entry.packageName)
        if (drawable == null && cachedBitmap == null) return

        val sourceLoc = IntArray(2)
        val rootLoc = IntArray(2)
        sourceIconView.getLocationOnScreen(sourceLoc)
        snackbarAnchor.getLocationOnScreen(rootLoc)

        val startX = (sourceLoc[0] - rootLoc[0]).toFloat()
        val startY = (sourceLoc[1] - rootLoc[1]).toFloat()

        launchGhostIcon.animate().cancel()
        app.iconCache.applyIconCornerOutline(launchGhostIcon, currentTheme.iconCornerRadiusDp)
        if (cachedBitmap != null && !cachedBitmap.isRecycled) {
            launchGhostIcon.setImageBitmap(cachedBitmap)
        } else {
            launchGhostIcon.setImageDrawable(drawable)
        }

        val lp = launchGhostIcon.layoutParams
        lp.width = sourceIconView.width
        lp.height = sourceIconView.height
        launchGhostIcon.layoutParams = lp

        launchGhostIcon.x = startX
        launchGhostIcon.y = startY
        launchGhostIcon.scaleX = 1f
        launchGhostIcon.scaleY = 1f
        launchGhostIcon.alpha = 0.96f
        launchGhostIcon.visibility = View.VISIBLE

        val targetCenterX = (snackbarAnchor.width - sourceIconView.width) / 2f
        val targetCenterY = (snackbarAnchor.height - sourceIconView.height) / 2f
        val midX = startX + (targetCenterX - startX) * 0.28f
        val midY = startY + (targetCenterY - startY) * 0.28f
        val endScale = if (currentTheme.performanceProfile == PerformanceProfile.LIGHT) 1.35f else 1.75f

        launchGhostIcon.animate()
            .x(midX)
            .y(midY)
            .scaleX(endScale)
            .scaleY(endScale)
            .alpha(0f)
            .setDuration(durationMs)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                launchGhostIcon.visibility = View.GONE
            }
            .start()
    }

    fun showContextMenu(
        entry: AppEntryEntity,
        view: View,
        hapticsEnabled: Boolean,
        onBringToFront: (() -> Unit)? = null,
        onSendToBack: (() -> Unit)? = null
    ) {
        HapticHelper.longPress(view, hapticsEnabled)
        activeBottomSheet?.dismiss()

        val sheet = BottomSheetDialog(activity)
        val binding = SheetAppContextBinding.inflate(LayoutInflater.from(activity))
        sheet.setContentView(binding.root)
        activeBottomSheet = sheet
        sheet.setOnDismissListener {
            if (activeBottomSheet == sheet) activeBottomSheet = null
        }

        val theme = currentTheme
        BlurHelper.applyGlassSurface(
            view = binding.root,
            theme = theme,
            cornerRadiusDp = theme.floatingFolderCornerRadiusDp,
            alpha = maxOf(theme.settingsAlpha, 232).coerceIn(0, 255),
            borderColor = theme.folderBorderColor,
            borderHighlightColor = theme.glassBorderHighlightColor,
            borderWidthDp = maxOf(theme.folderBorderWidthDp, theme.glassBorderWidthDp),
            shadowElevationDp = 16f,
            tier = GlassSurfaceTier.FLOATING
        )
        binding.sheetDragHandle.setBackgroundColor(theme.outlineColor)
        binding.sheetDivider.setBackgroundColor(theme.outlineColor)

        app.iconCache.applyIconCornerOutline(binding.ivSheetAppIcon, theme.iconCornerRadiusDp)
        app.iconCache.bindIcon(binding.ivSheetAppIcon, entry.packageName)
        binding.tvSheetAppName.text = entry.label
        binding.tvSheetAppName.setTextColor(theme.textColor)
        binding.tvSheetAppName.typeface = theme.typeface ?: Typeface.DEFAULT_BOLD
        binding.tvSheetAppName.setTextSize(TypedValue.COMPLEX_UNIT_SP, FrostTypographySp.WIDGET_TITLE * theme.textScale)
        binding.tvSheetPackage.text = entry.packageName
        binding.tvSheetPackage.setTextColor(theme.textSecondaryColor)
        binding.tvSheetPackage.typeface = theme.typeface ?: Typeface.DEFAULT
        binding.tvSheetPackage.setTextSize(TypedValue.COMPLEX_UNIT_SP, FrostTypographySp.CAPTION * theme.textScale)

        val pillRadius = concentricInnerRadiusDp(theme.floatingFolderCornerRadiusDp, 16f).coerceAtLeast(10f)
        BlurHelper.applyThemedSurfaceCard(
            view = binding.tvSheetStatusPill,
            surfaceColor = ColorUtils.setAlphaComponent(theme.accentColor, 34),
            outlineColor = ColorUtils.setAlphaComponent(theme.accentColor, 96),
            cornerRadiusDp = pillRadius,
            alpha = 255,
            borderWidthDp = 1f,
            isDark = theme.isDark
        )
        binding.tvSheetStatusPill.setTextColor(theme.accentColor)
        binding.tvSheetStatusPill.typeface = theme.typeface ?: Typeface.DEFAULT_BOLD
        binding.tvSheetStatusPill.setTextSize(TypedValue.COMPLEX_UNIT_SP, FrostTypographySp.CAPTION * theme.textScale)

        val bodySp = FrostTypographySp.BODY * theme.textScale
        listOf(
            binding.actionFreezeNow,
            binding.actionChangeMode,
            binding.actionToggleDesktop,
            binding.actionMoveFolder,
            binding.actionAutoSuspendToggle,
            binding.actionBringToFront,
            binding.actionSendToBack,
            binding.actionHideAppToggle,
            binding.actionAppInfo
        ).forEach { btn ->
            btn.setTextColor(theme.textColor)
            btn.typeface = theme.typeface ?: Typeface.DEFAULT
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, bodySp)
        }
        binding.actionUnfreezePermanent.setTextColor(theme.accentColor)
        binding.actionUnfreezePermanent.typeface = theme.typeface ?: Typeface.DEFAULT_BOLD
        binding.actionUnfreezePermanent.setTextSize(TypedValue.COMPLEX_UNIT_SP, bodySp)
        binding.actionUninstall.setTextColor(if (theme.isDark) 0xFFFF6B6B.toInt() else 0xFFC62828.toInt())
        binding.actionUninstall.typeface = theme.typeface ?: Typeface.DEFAULT
        binding.actionUninstall.setTextSize(TypedValue.COMPLEX_UNIT_SP, bodySp)

        val isProtected = app.safetyBlocklist.isProtected(entry.packageName)
        val modeLabel = when (entry.freezeModeOverride) {
            0 -> "Congelar"
            1 -> "Suspender"
            else -> "Global"
        }

        binding.tvSheetStatusPill.text = when {
            isProtected -> "Protegida"
            entry.isSuspended -> "Congelada"
            else -> "Activa • $modeLabel"
        }

        // Congelar (o Suspender según el modo de la app)
        binding.actionFreezeNow.visibility = if (entry.isSuspended) View.GONE else View.VISIBLE
        binding.actionFreezeNow.text = if (entry.freezeModeOverride == 1) {
            activity.getString(R.string.menu_suspend_now)
        } else {
            activity.getString(R.string.menu_freeze_now)
        }
        binding.actionFreezeNow.setOnClickListener {
            sheet.dismiss()
            activity.lifecycleScope.launch {
                if (isProtected) {
                    val reason = app.safetyBlocklist.getReason(entry.packageName) ?: "Sistema"
                    Snackbar.make(
                        snackbarAnchor,
                        "Bloqueada ($reason): nunca se congela ni suspende.",
                        Snackbar.LENGTH_LONG
                    ).show()
                    return@launch
                }
                val res = app.suspensionManager.suspendAppNow(entry.packageName)
                if (res is CommandResult.Failure) {
                    showExecutorMissingSnackbar(res.reason)
                } else {
                    Snackbar.make(snackbarAnchor, "${entry.label} congelada", Snackbar.LENGTH_SHORT).show()
                }
            }
        }

        // Descongelar de forma permanente
        binding.actionUnfreezePermanent.visibility =
            if (entry.isSuspended || entry.inSuspendList) View.VISIBLE else View.GONE
        binding.actionUnfreezePermanent.setOnClickListener {
            sheet.dismiss()
            activity.lifecycleScope.launch {
                val res = app.suspensionManager.unfreezePermanently(entry.packageName)
                if (res is CommandResult.Failure) {
                    showExecutorMissingSnackbar(res.reason)
                } else {
                    Snackbar.make(
                        snackbarAnchor,
                        "${entry.label} descongelada de forma permanente",
                        Snackbar.LENGTH_SHORT
                    ).show()
                }
            }
        }

        // Cambiar modo (Congelar vs Suspender)
        binding.actionChangeMode.text = "Cambiar modo (actual: $modeLabel)"
        binding.actionChangeMode.setOnClickListener {
            sheet.dismiss()
            showChangeModeDialog(entry)
        }

        val onDesktop = isAppOnDesktop(entry.packageName)
        binding.actionToggleDesktop.text = if (onDesktop) {
            activity.getString(R.string.menu_remove_from_desktop)
        } else {
            activity.getString(R.string.menu_add_to_desktop)
        }
        binding.actionToggleDesktop.setOnClickListener {
            sheet.dismiss()
            onToggleDesktop(entry, onDesktop)
        }

        binding.actionMoveFolder.setOnClickListener {
            sheet.dismiss()
            showMoveToFolderDialog(entry)
        }

        binding.actionAutoSuspendToggle.text = if (entry.inSuspendList) {
            activity.getString(R.string.menu_remove_auto_suspend)
        } else {
            activity.getString(R.string.menu_add_auto_suspend)
        }
        binding.actionAutoSuspendToggle.setOnClickListener {
            sheet.dismiss()
            activity.lifecycleScope.launch {
                if (!entry.inSuspendList) {
                    if (isProtected) {
                        Snackbar.make(
                            snackbarAnchor,
                            activity.getString(R.string.blocklisted_app_warning),
                            Snackbar.LENGTH_LONG
                        ).show()
                        return@launch
                    }
                    val prefs = app.preferencesRepository.getSnapshot()
                    if (entry.isSystemApp && !prefs.allowSystemAppsInSuspendList) {
                        Snackbar.make(
                            snackbarAnchor,
                            "Activa 'Permitir añadir apps de sistema' en Ajustes primero.",
                            Snackbar.LENGTH_LONG
                        ).setAction("Ajustes") {
                            onOpenSettings()
                        }.show()
                        return@launch
                    }
                }
                app.launcherRepository.setInSuspendList(entry.packageName, !entry.inSuspendList)
                val msg = if (!entry.inSuspendList) {
                    "${entry.label} añadida a auto-congelado"
                } else {
                    "${entry.label} quitada de auto-congelado"
                }
                Snackbar.make(snackbarAnchor, msg, Snackbar.LENGTH_SHORT).show()
            }
        }

        if (onBringToFront != null) {
            binding.actionBringToFront.visibility = View.VISIBLE
            binding.actionBringToFront.setOnClickListener {
                sheet.dismiss()
                onBringToFront()
            }
        } else {
            binding.actionBringToFront.visibility = View.GONE
        }

        if (onSendToBack != null) {
            binding.actionSendToBack.visibility = View.VISIBLE
            binding.actionSendToBack.setOnClickListener {
                sheet.dismiss()
                onSendToBack()
            }
        } else {
            binding.actionSendToBack.visibility = View.GONE
        }

        val currentlyHidden = isAppHidden(entry.packageName)
        if (entry.packageName == activity.packageName) {
            binding.actionHideAppToggle.visibility = View.GONE
        } else {
            binding.actionHideAppToggle.visibility = View.VISIBLE
            binding.actionHideAppToggle.text = if (currentlyHidden) {
                activity.getString(R.string.menu_unhide_app)
            } else {
                activity.getString(R.string.menu_hide_app)
            }
            binding.actionHideAppToggle.setOnClickListener {
                sheet.dismiss()
                onToggleHideApp(entry, currentlyHidden)
            }
        }
        if (currentlyHidden) {
            binding.actionToggleDesktop.visibility = View.GONE
            binding.actionMoveFolder.visibility = View.GONE
        } else {
            binding.actionToggleDesktop.visibility = View.VISIBLE
            binding.actionMoveFolder.visibility = View.VISIBLE
        }

        binding.actionAppInfo.setOnClickListener {
            sheet.dismiss()
            openAppInfo(entry.packageName)
        }

        if (entry.isSystemApp) {
            binding.actionUninstall.visibility = View.GONE
        } else {
            binding.actionUninstall.visibility = View.VISIBLE
            binding.actionUninstall.setOnClickListener {
                sheet.dismiss()
                uninstallApp(entry.packageName)
            }
        }

        sheet.show()
    }

    fun showChangeModeDialog(entry: AppEntryEntity) {
        val options = arrayOf(
            "Usar ajuste global",
            "Congelar (pm disable-user + force-stop)",
            "Suspender (pm suspend, más suave)"
        )
        val checked = when (entry.freezeModeOverride) {
            0 -> 1
            1 -> 2
            else -> 0
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle("Modo para ${entry.label}")
            .setSingleChoiceItems(options, checked) { dialog, which ->
                dialog.dismiss()
                val newOverride = when (which) {
                    1 -> 0
                    2 -> 1
                    else -> -1
                }
                activity.lifecycleScope.launch(Dispatchers.IO) {
                    app.launcherRepository.setAppFreezeMode(entry.packageName, newOverride)
                }
                val label = when (newOverride) {
                    0 -> "Congelar"
                    1 -> "Suspender"
                    else -> "Global"
                }
                Snackbar.make(
                    snackbarAnchor,
                    "Modo de ${entry.label}: $label",
                    Snackbar.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(currentTheme)
    }

    fun showImportDisabledAppsDialog(
        candidates: List<DetectedDisabledApp>,
        title: String = "Importar apps deshabilitadas",
        onDismissed: () -> Unit = {}
    ) {
        if (candidates.isEmpty()) {
            Snackbar.make(
                snackbarAnchor,
                "No se detectaron apps deshabilitadas sin importar.",
                Snackbar.LENGTH_SHORT
            ).show()
            onDismissed()
            return
        }

        val snapshot = candidates.toList()
        val labels = snapshot.map { "${it.label}\n(${it.packageName})" }.toTypedArray()
        val selectedFlags = BooleanArray(snapshot.size) { true }

        MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setMultiChoiceItems(labels, selectedFlags) { _, which, isChecked ->
                if (which in selectedFlags.indices) {
                    selectedFlags[which] = isChecked
                }
            }
            .setPositiveButton("Importar") { _, _ ->
                val chosen = snapshot.filterIndexed { index, _ ->
                    selectedFlags.getOrNull(index) == true
                }
                activity.lifecycleScope.launch {
                    val count = app.appPackageMonitor.adoptDisabledApps(chosen)
                    Snackbar.make(
                        snackbarAnchor,
                        "Importadas $count apps congeladas al launcher.",
                        Snackbar.LENGTH_LONG
                    ).show()
                    onDismissed()
                }
            }
            .setNegativeButton(R.string.cancel) { _, _ ->
                onDismissed()
            }
            .setOnCancelListener {
                onDismissed()
            }
            .showFrostThemed(currentTheme)
    }

    private fun openAppInfo(packageName: String) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:$packageName")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        activity.startActivity(intent)
    }

    private fun uninstallApp(packageName: String) {
        val intent = Intent(Intent.ACTION_DELETE).apply {
            data = Uri.parse("package:$packageName")
        }
        activity.startActivity(intent)
    }

    private fun showMoveToFolderDialog(entry: AppEntryEntity) {
        activity.lifecycleScope.launch {
            val folders = withContext(Dispatchers.IO) {
                app.launcherRepository.getFoldersOnce()
            }
            val snapshotFolders = folders.toList()
            val names = snapshotFolders.map { it.name }.toTypedArray() + "+ Nueva carpeta…"
            MaterialAlertDialogBuilder(activity)
                .setTitle("Mover '${entry.label}' a…")
                .setItems(names) { _, which ->
                    if (which == snapshotFolders.size) {
                        promptNewFolder(entry)
                    } else {
                        val chosen = snapshotFolders.getOrNull(which) ?: return@setItems
                        CrashReporter.recordAction("Mover app ${entry.packageName} -> ${chosen.name}")
                        activity.lifecycleScope.launch(Dispatchers.IO) {
                            app.launcherRepository.moveAppToFolder(
                                packageName = entry.packageName,
                                folderId = chosen.id,
                                folderName = chosen.name,
                                isCustomFolder = chosen.isCustom
                            )
                        }
                        Snackbar.make(
                            snackbarAnchor,
                            "Movida a ${chosen.name} (fijada manualmente)",
                            Snackbar.LENGTH_SHORT
                        ).show()
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .showFrostThemed(currentTheme)
        }
    }

    private fun promptNewFolder(entry: AppEntryEntity) {
        val input = EditText(activity).apply {
            hint = "Nombre de la carpeta"
            setSingleLine()
            FrostDialogStyler.styleEditText(this, currentTheme)
        }
        val container = LinearLayout(activity).apply {
            setPadding(48, 20, 48, 8)
            addView(input)
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle("Nueva carpeta")
            .setView(container)
            .setPositiveButton(R.string.save) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    val newId = "custom_${UUID.randomUUID().toString().take(8)}"
                    activity.lifecycleScope.launch(Dispatchers.IO) {
                        app.launcherRepository.moveAppToFolder(
                            packageName = entry.packageName,
                            folderId = newId,
                            folderName = name,
                            isCustomFolder = true
                        )
                    }
                    Snackbar.make(snackbarAnchor, "Carpeta '$name' creada", Snackbar.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .showFrostThemed(currentTheme)
    }

    fun triggerReorganizeWithPreview() {
        activity.lifecycleScope.launch {
            val (currentFolders, currentApps, currentFrozen, currentDesktop, overrides, metadataMap) = withContext(Dispatchers.IO) {
                val folders = app.launcherRepository.getFoldersOnce()
                val apps = app.launcherRepository.getAllAppsOnce()
                val frozen = app.launcherRepository.getFrozenAppsOnce()
                val desktop = app.launcherRepository.getDesktopItemsOnce()
                val ov = app.launcherRepository.getAllOverridesOnce().associateBy { it.packageName }
                val meta = app.appPackageMonitor.collectMetadataMap()
                Hexa(folders, apps, frozen, desktop, ov, meta)
            }

            val prefs = app.preferencesRepository.getSnapshot()
            val preview = withContext(Dispatchers.Default) {
                app.classifier.buildReorganizePreview(
                    currentApps = currentApps,
                    metadataMap = metadataMap,
                    manualOverrides = overrides,
                    existingFolders = currentFolders,
                    existingFrozen = currentFrozen
                )
            }

            val visiblePkgs = preview.updatedApps.map { it.packageName }.toSet()
            val unifiedApps = preview.updatedApps +
                preview.updatedFrozenApps.filter { !visiblePkgs.contains(it.packageName) }.map {
                    AppEntryEntity(
                        packageName = it.packageName,
                        label = it.label,
                        componentName = it.componentName,
                        isSystemApp = it.isSystemApp,
                        folderId = it.folderId
                    )
                }
            val (keptFolders, plannedDesktop) = app.launcherRepository.buildDesktopItemsForFolders(
                folders = preview.folders,
                unifiedApps = unifiedApps,
                cols = prefs.desktopColumns,
                rows = prefs.desktopRows
            )

            val countsByFolder = unifiedApps.groupingBy { it.folderId }.eachCount()
            val summaryLines = preview.folders.mapNotNull { folder ->
                val count = countsByFolder[folder.id] ?: 0
                if (count > 0) "• ${folder.name}: $count apps" else null
            }

            val message = buildString {
                append("Organización automática opcional bajo petición: agrupará apps en carpetas (mín. 3 apps por categoría; las carpetas con 1 sola app quedan sueltas en el escritorio).\n")
                append("Todas las aplicaciones (visibles y congeladas) siguen siempre disponibles en el cajón.\n\n")
                append(summaryLines.joinToString("\n"))
            }

            MaterialAlertDialogBuilder(activity)
                .setTitle("Vista previa: Organizar en carpetas")
                .setMessage(message)
                .setPositiveButton(R.string.apply) { _, _ ->
                    lastUndoFolders = currentFolders
                    lastUndoApps = currentApps
                    lastUndoFrozen = currentFrozen
                    lastUndoDesktopItems = currentDesktop
                    activity.lifecycleScope.launch(Dispatchers.IO) {
                        app.launcherRepository.replaceFullDesktopSnapshot(
                            folders = keptFolders,
                            apps = preview.updatedApps,
                            frozenApps = preview.updatedFrozenApps,
                            desktopItems = plannedDesktop
                        )
                        app.preferencesRepository.setDesktopGridMigrated(true)
                    }
                    Snackbar.make(
                        snackbarAnchor,
                        "Escritorio organizado en carpetas (${plannedDesktop.size} elementos)",
                        Snackbar.LENGTH_LONG
                    ).setAction(R.string.undo) {
                        undoLastReorganize()
                    }.show()
                }
                .setNegativeButton(R.string.cancel, null)
                .showFrostThemed(currentTheme)
        }
    }

    private fun undoLastReorganize() {
        val prevFolders = lastUndoFolders ?: return
        val prevApps = lastUndoApps ?: return
        val prevFrozen = lastUndoFrozen ?: emptyList()
        val prevDesktop = lastUndoDesktopItems ?: emptyList()
        activity.lifecycleScope.launch(Dispatchers.IO) {
            app.launcherRepository.replaceFullDesktopSnapshot(
                folders = prevFolders,
                apps = prevApps,
                frozenApps = prevFrozen,
                desktopItems = prevDesktop
            )
            lastUndoFolders = null
            lastUndoApps = null
            lastUndoFrozen = null
            lastUndoDesktopItems = null
        }
        Toast.makeText(activity, "Organización deshecha", Toast.LENGTH_SHORT).show()
    }

    fun triggerEmergencyUnsuspendAll() {
        CrashReporter.recordAction("Reactivar todas las apps")
        activity.lifecycleScope.launch {
            val result = app.suspensionManager.unsuspendAll()
            if (result.errorMessage != null && result.succeeded == 0) {
                showExecutorMissingSnackbar(result.errorMessage)
            } else if (result.attempted == 0) {
                Snackbar.make(snackbarAnchor, "No había apps congeladas ni suspendidas.", Snackbar.LENGTH_SHORT).show()
            } else {
                Snackbar.make(
                    snackbarAnchor,
                    "Reactivadas ${result.succeeded} de ${result.attempted} apps.",
                    Snackbar.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun showExecutorMissingSnackbar(reason: String) {
        Snackbar.make(snackbarAnchor, reason, Snackbar.LENGTH_LONG)
            .setAction("Ajustes") {
                onOpenSettings()
            }
            .show()
    }

    private data class Hexa<A, B, C, D, E, F>(val a: A, val b: B, val c: C, val d: D, val e: E, val f: F)
}
