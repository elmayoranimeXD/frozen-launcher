package com.example.ui.settings

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.GridLayoutManager
import com.example.FrostLauncherApp
import com.example.cache.AppIconCache
import com.example.data.db.AppEntryEntity
import com.example.data.db.DesktopItemEntity
import com.example.data.db.FolderEntity
import com.example.databinding.OverlayOpenFolderBinding
import com.example.databinding.ViewHomeDockBinding
import com.example.monitor.BatteryTelemetry
import com.example.monitor.MemoryTelemetry
import com.example.monitor.SystemTelemetrySnapshot
import com.example.theme.FocalCropHelper
import com.example.theme.StagedThemePreview
import com.example.theme.ThemeBackgroundSpec
import com.example.theme.ThemeManager
import com.example.ui.common.AppGridAdapter
import com.example.ui.home.DesktopTileModel
import com.example.ui.home.DesktopTileView
import com.example.ui.home.DesktopWidgetConfig
import com.example.ui.home.DesktopWidgetType
import com.example.ui.home.DesktopWidgetView
import com.example.ui.home.DockThemeStyler
import com.example.ui.home.FolderOverlayController
import com.example.ui.util.FrostDialogStyler
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File
import kotlin.math.roundToInt

/**
 * Muestra una vista previa en vivo y técnica de un paquete de tema `.zip`,
 * JSON pegado o fondo seleccionado antes de instalarlo o aplicarlo.
 * Reutiliza los componentes reales del launcher (escritorio, dock, carpeta abierta y widget)
 * resueltos mediante `ThemeManager.resolveThemeForPreview` sin duplicar lógica de temas.
 */
object ThemePreviewDialogHelper {

    fun showPreviewDialog(
        context: Context,
        themeManager: ThemeManager,
        staged: StagedThemePreview,
        iconCache: AppIconCache? = (context.applicationContext as? FrostLauncherApp)?.iconCache,
        onApply: (StagedThemePreview) -> Unit,
        onInstallOnly: (StagedThemePreview) -> Unit,
        onCancel: (StagedThemePreview) -> Unit
    ): AlertDialog {
        val spec = staged.spec
        val density = context.resources.displayMetrics.density
        val bgFilePath = spec.background.imageFile?.let { rel ->
            File(staged.stagingDir, rel).takeIf { it.exists() }?.absolutePath
        }
        val resolved = themeManager.resolveThemeForPreview(
            spec = spec,
            typeface = staged.typeface,
            previewBgPath = bgFilePath
        )
        val previewIconCache = iconCache ?: AppIconCache(context.applicationContext)

        fun dp(value: Float): Int = (value * density).roundToInt()

        val sampleApps = createSampleApps()
        val previewTiles = mutableListOf<DesktopTileView>()
        val sampleTelemetry = SystemTelemetrySnapshot(
            timeText = "10:30",
            dateText = "Lun, 12 May",
            battery = BatteryTelemetry(percent = 84, isCharging = false, currentMa = -390),
            memory = MemoryTelemetry(freeMb = 2940, totalMb = 8192, freePercent = 36),
            freedRamTodayKb = 384_000L,
            hasPrivilegedExecutor = true,
            capturedAtMs = 1L
        )

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(16f)
            setPadding(p, dp(10f), p, dp(8f))
        }

        // Cabecera rápida del tema
        root.addView(TextView(context).apply {
            text = "${spec.name} • v${spec.version} (${if (resolved.isDark) "Oscuro" else "Claro"})"
            textSize = 14f
            setTextColor(resolved.textColor)
            typeface = resolved.typeface ?: Typeface.DEFAULT_BOLD
        })
        root.addView(TextView(context).apply {
            text = "Vista previa real antes de aplicar: escritorio, dock, widget y carpeta abierta."
            textSize = 12f
            setTextColor(resolved.textSecondaryColor)
            typeface = resolved.typeface ?: Typeface.DEFAULT
            setPadding(0, dp(2f), 0, dp(10f))
        })

        // 1 + 2: Escenario real de Escritorio Principal + Dock
        root.addView(makeSectionTitle(context, "Escritorio y dock", dp(6f), resolved.accentColor, resolved.typeface))
        val desktopStage = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(216f)
            )
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    ColorUtils.blendARGB(resolved.accentColor, resolved.surfaceColor, 0.55f),
                    resolved.surfaceColor
                )
            ).apply {
                cornerRadius = dp(18f).toFloat()
                setStroke(dp(1f).coerceAtLeast(1), resolved.outlineColor)
            }
        }

        val bgImageView = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            FocalCropHelper.applyBackground(
                imageView = this,
                bitmap = staged.backgroundBitmap,
                scaleTypeKey = spec.background.scaleType,
                focusX = spec.background.focusX,
                focusY = spec.background.focusY
            )
        }
        desktopStage.addView(bgImageView)

        val scrimView = View(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            val baseRgb = resolved.homeScrimColor and 0x00FFFFFF
            val stops = com.example.theme.LuminanceAnalyzer.computeHomeScrimStopAlphas(
                baseScrimColor = resolved.homeScrimColor,
                bands = resolved.backgroundBandLuminance
            )
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(
                    (stops[0] shl 24) or baseRgb,
                    (stops[1] shl 24) or baseRgb,
                    (stops[2] shl 24) or baseRgb
                )
            )
        }
        desktopStage.addView(scrimView)

        val stageColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            setPadding(dp(10f), dp(12f), dp(10f), dp(10f))
        }

        val tilesRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }

        val desktopTiles = listOf(
            DesktopTileModel.AppTile(
                item = DesktopItemEntity(
                    id = DesktopItemEntity.appId(sampleApps[0].packageName),
                    itemType = DesktopItemEntity.TYPE_APP,
                    packageName = sampleApps[0].packageName,
                    page = 0,
                    column = 0,
                    row = 0
                ),
                app = sampleApps[0]
            ),
            DesktopTileModel.AppTile(
                item = DesktopItemEntity(
                    id = DesktopItemEntity.appId(sampleApps[1].packageName),
                    itemType = DesktopItemEntity.TYPE_APP,
                    packageName = sampleApps[1].packageName,
                    page = 0,
                    column = 1,
                    row = 0
                ),
                app = sampleApps[1]
            ),
            DesktopTileModel.FolderTile(
                item = DesktopItemEntity(
                    id = DesktopItemEntity.folderId("preview_folder"),
                    itemType = DesktopItemEntity.TYPE_FOLDER,
                    folderId = "preview_folder",
                    page = 0,
                    column = 2,
                    row = 0,
                    spanX = 1,
                    spanY = 1
                ),
                folder = FolderEntity(id = "preview_folder", name = "Social"),
                apps = sampleApps
            )
        )
        desktopTiles.forEach { tileModel ->
            val tileView = DesktopTileView(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                bind(
                    tile = tileModel,
                    iconCache = previewIconCache,
                    theme = resolved,
                    rowsCount = 6,
                    globalFolderTitleScale = 1.0f
                )
                isClickable = false
                isFocusable = false
            }
            previewTiles.add(tileView)
            tilesRow.addView(tileView)
        }
        stageColumn.addView(tilesRow)

        val inflater = LayoutInflater.from(context)
        val dockBinding = ViewHomeDockBinding.inflate(inflater, stageColumn, false)
        DockThemeStyler.applyTheme(dockBinding, resolved)
        dockBinding.homeDrawerHandle.isClickable = false
        dockBinding.homeDrawerHandle.isFocusable = false
        (dockBinding.root.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(6f)
        stageColumn.addView(dockBinding.root)
        desktopStage.addView(stageColumn)
        root.addView(desktopStage)

        // 3: Widget real del sistema
        root.addView(makeSectionTitle(context, "Widget propio (${spec.widgets.style})", dp(12f), resolved.accentColor, resolved.typeface))
        val previewWidgetTile = DesktopTileModel.WidgetTile(
            item = DesktopItemEntity(
                id = DesktopItemEntity.widgetId("preview_perf"),
                itemType = DesktopItemEntity.TYPE_WIDGET,
                page = 0,
                column = 0,
                row = 1,
                spanX = 4,
                spanY = 2,
                widgetType = DesktopWidgetType.PERFORMANCE.key,
                widgetConfigJson = DesktopWidgetConfig.defaultJsonFor(DesktopWidgetType.PERFORMANCE)
            ),
            widgetType = DesktopWidgetType.PERFORMANCE,
            config = DesktopWidgetConfig.defaultsFor(DesktopWidgetType.PERFORMANCE)
        )
        val widgetView = DesktopWidgetView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(132f)
            )
            bind(
                tile = previewWidgetTile,
                theme = resolved,
                columns = 4,
                rows = 6,
                telemetry = sampleTelemetry,
                resizeModeActive = false
            )
            isClickable = false
            isLongClickable = false
            isFocusable = false
        }
        root.addView(widgetView)

        // 4: Carpeta abierta real (overlay_open_folder.xml + FolderOverlayController.applyThemeToBinding)
        root.addView(makeSectionTitle(context, "Carpeta abierta", dp(12f), resolved.accentColor, resolved.typeface))
        val folderBinding = OverlayOpenFolderBinding.inflate(inflater, root, false)
        folderBinding.root.visibility = View.VISIBLE
        folderBinding.root.setPadding(dp(8f), dp(10f), dp(8f), dp(10f))
        folderBinding.root.isClickable = false
        folderBinding.root.isFocusable = false
        folderBinding.folderOverlayCard.layoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            dp(238f),
            Gravity.CENTER
        )
        folderBinding.folderOverlayCard.isClickable = false
        folderBinding.folderOverlayCard.isFocusable = false

        val folderAdapter = AppGridAdapter(previewIconCache)
        folderBinding.rvOpenFolderApps.layoutManager = GridLayoutManager(context, 4)
        folderBinding.rvOpenFolderApps.adapter = folderAdapter
        folderAdapter.updateTheme(resolved, folderBinding.rvOpenFolderApps)
        folderAdapter.submitList(sampleApps)

        folderBinding.etOpenFolderName.setText("Carpeta de ejemplo")
        folderBinding.etOpenFolderName.isEnabled = false
        folderBinding.etOpenFolderName.isFocusable = false
        folderBinding.tvOpenFolderSubtitle.text = "${sampleApps.size} aplicaciones"
        folderBinding.btnCloseOpenFolder.isClickable = false
        folderBinding.btnOpenFolderCustomize.isClickable = false
        folderBinding.btnOpenFolderAddIcons.isClickable = false
        folderBinding.btnFolderPresetSmall.isClickable = false
        folderBinding.btnFolderPresetMedium.isClickable = false
        folderBinding.btnFolderPresetLarge.isClickable = false
        folderBinding.btnOpenFolderSort.isClickable = false
        folderBinding.btnFolderResizeHandle.isClickable = false

        FolderOverlayController.applyThemeToBinding(
            binding = folderBinding,
            theme = resolved,
            activePreset = FolderEntity.PRESET_MEDIUM,
            folderTitleScale = 1.0f,
            showScrimBackground = true
        )
        (folderBinding.root.layoutParams as? LinearLayout.LayoutParams)?.apply {
            width = LinearLayout.LayoutParams.MATCH_PARENT
            height = LinearLayout.LayoutParams.WRAP_CONTENT
        }
        root.addView(folderBinding.root)

        // Muestras de color resueltas
        val swatchRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(12f)
            }
        }
        listOf(
            "Acento" to resolved.accentColor,
            "Superficie" to resolved.surfaceColor,
            "Texto" to resolved.textColor,
            "Velo" to resolved.scrimColor,
            "Borde" to resolved.glassBorderColor
        ).forEach { (label, color) ->
            val chip = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            chip.addView(View(context).apply {
                val s = dp(24f)
                layoutParams = LinearLayout.LayoutParams(s, s)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                    setStroke(dp(1f).coerceAtLeast(1), Color.GRAY)
                }
            })
            chip.addView(TextView(context).apply {
                this.text = label
                textSize = 11f
                setTextColor(resolved.textSecondaryColor)
                typeface = resolved.typeface ?: Typeface.DEFAULT
                setPadding(0, dp(4f), 0, 0)
            })
            swatchRow.addView(chip)
        }
        root.addView(swatchRow)

        val sizeKb = (staged.totalZipBytes / 1024L).coerceAtLeast(1L)
        val warningsList = staged.validationReport?.warnings?.map { issue ->
            "• ${issue.field}: ${issue.problem} (${issue.receivedValue} -> ${issue.allowedRange})"
        } ?: staged.warnings.map { "• $it" }

        val details = buildString {
            append("Esquema: v${spec.schemaVersion} • Tamaño: ${sizeKb} KB\n")
            append("Modo: ${spec.mode.key} • Perfil: ${spec.animations.profile.labelEs} • Widgets: ${spec.widgets.style}\n")
            append("Desenfoque: ${if (resolved.blurEnabled) "Activo (${resolved.blurMaxRadiusPx}px)" else "Inactivo"}\n")
            append(
                "Transparencia: dock ${(spec.transparency.dock * 100).roundToInt()}%, " +
                    "cajón ${(spec.transparency.drawer * 100).roundToInt()}%, " +
                    "ajustes ${(spec.transparency.settings * 100).roundToInt()}%, " +
                    "carpetas ${(spec.transparency.folders * 100).roundToInt()}%, " +
                    "widgets ${((spec.transparency.widgets ?: spec.transparency.folders) * 100).roundToInt()}%\n"
            )
            append(
                "Esquinas: iconos ${spec.shapes.iconCornerRadiusDp.roundToInt()}dp, " +
                    "carpetas ${spec.shapes.folderCornerRadiusDp.roundToInt()}dp, " +
                    "carpeta flotante ${(spec.shapes.floatingFolderCornerRadiusDp ?: spec.shapes.folderCornerRadiusDp).roundToInt()}dp, " +
                    "widgets ${(spec.shapes.widgetCornerRadiusDp ?: spec.shapes.folderCornerRadiusDp).roundToInt()}dp, " +
                    "dock ${spec.shapes.dockCornerRadiusDp.roundToInt()}dp\n"
            )
            append(
                "Cristal: borde ${spec.shapes.glassBorderWidthDp}dp • brillo ${(spec.shapes.glassGlow * 100).roundToInt()}% • " +
                    "sombra ${(spec.shapes.glassShadowAlpha * 100).roundToInt()}%\n"
            )
            append(
                "Texto: ${(spec.typography.textScale * 100).roundToInt()}% • " +
                    "Fuente: ${spec.typography.fontFile ?: "Sistema"}\n"
            )
            append(
                "Imagen de fondo: ${spec.background.imageFile ?: "Fondo del sistema"} " +
                    "(${spec.background.scaleType}, foco ${"%.2f".format(spec.background.focusX)}/${"%.2f".format(spec.background.focusY)})"
            )
            if (warningsList.isNotEmpty()) {
                append("\n\nAdvertencias no bloqueantes (${warningsList.size}):\n")
                append(warningsList.joinToString("\n"))
            }
        }
        root.addView(TextView(context).apply {
            this.text = details
            textSize = 12f
            setTextColor(resolved.textSecondaryColor)
            typeface = resolved.typeface ?: Typeface.DEFAULT
            setPadding(0, dp(12f), 0, 0)
        })

        val scroll = ScrollView(context).apply { addView(root) }

        fun releasePreviewResources(recycleBitmap: Boolean) {
            previewTiles.forEach { it.unbind() }
            previewTiles.clear()
            widgetView.unbind()
            folderBinding.rvOpenFolderApps.adapter = null
            folderAdapter.clearListeners()
            bgImageView.setImageDrawable(null)
            if (recycleBitmap) {
                staged.backgroundBitmap?.takeIf { !it.isRecycled }?.recycle()
            }
        }

        var handled = false
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle("Vista previa: ${spec.name}")
            .setView(scroll)
            .setPositiveButton("Aplicar tema") { _, _ ->
                handled = true
                releasePreviewResources(recycleBitmap = false)
                onApply(staged)
            }
            .setNeutralButton("Solo instalar") { _, _ ->
                handled = true
                releasePreviewResources(recycleBitmap = false)
                onInstallOnly(staged)
            }
            .setNegativeButton("Cancelar") { _, _ ->
                handled = true
                releasePreviewResources(recycleBitmap = true)
                onCancel(staged)
            }
            .setOnDismissListener {
                if (!handled) {
                    releasePreviewResources(recycleBitmap = true)
                    onCancel(staged)
                }
            }
            .create()
        dialog.show()
        FrostDialogStyler.style(dialog, resolved)
        return dialog
    }

    private fun makeSectionTitle(
        context: Context,
        title: String,
        topMarginPx: Int,
        color: Int,
        typeface: Typeface?
    ): TextView {
        return TextView(context).apply {
            text = title
            textSize = 12.5f
            setTextColor(color)
            this.typeface = typeface ?: Typeface.DEFAULT_BOLD
            setPadding(0, topMarginPx, 0, (4 * context.resources.displayMetrics.density).roundToInt())
        }
    }

    private fun createSampleApps(): List<AppEntryEntity> = listOf(
        AppEntryEntity(
            packageName = "com.preview.frost.notes",
            label = "Notas",
            componentName = "com.preview.frost.notes/.MainActivity",
            isSystemApp = false,
            folderId = "preview_folder",
            isSuspended = false
        ),
        AppEntryEntity(
            packageName = "com.preview.frost.social",
            label = "Social",
            componentName = "com.preview.frost.social/.MainActivity",
            isSystemApp = false,
            folderId = "preview_folder",
            isSuspended = true
        ),
        AppEntryEntity(
            packageName = "com.preview.frost.music",
            label = "Música",
            componentName = "com.preview.frost.music/.MainActivity",
            isSystemApp = false,
            folderId = "preview_folder",
            isSuspended = false
        ),
        AppEntryEntity(
            packageName = "com.preview.frost.gallery",
            label = "Galería",
            componentName = "com.preview.frost.gallery/.MainActivity",
            isSystemApp = false,
            folderId = "preview_folder",
            isSuspended = false
        )
    )
}
