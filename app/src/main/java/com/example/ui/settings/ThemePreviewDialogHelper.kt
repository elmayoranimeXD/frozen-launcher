package com.example.ui.settings

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.example.data.prefs.ThemeMode
import com.example.theme.ResolvedFrostTheme
import com.example.theme.StagedThemePreview
import com.example.theme.ThemeColorSource
import com.example.theme.ThemeManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.math.roundToInt

/**
 * Muestra una vista previa visual y técnica de un paquete de tema `.zip`
 * validado antes de instalarlo o aplicarlo.
 */
object ThemePreviewDialogHelper {

    fun showPreviewDialog(
        context: Context,
        themeManager: ThemeManager,
        staged: StagedThemePreview,
        onApply: (StagedThemePreview) -> Unit,
        onInstallOnly: (StagedThemePreview) -> Unit,
        onCancel: (StagedThemePreview) -> Unit
    ) {
        val spec = staged.spec
        val density = context.resources.displayMetrics.density
        val isDarkPreview = when (spec.mode) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.SYSTEM -> themeManager.resolvedTheme.value.isDark
        }
        val wp = themeManager.wallpaperColorResolver.resolveDynamicPalette(isDarkPreview)

        fun resolve(src: ThemeColorSource, wpColor: Int): Int = when (src) {
            ThemeColorSource.Wallpaper -> wpColor
            is ThemeColorSource.Fixed -> src.argb
        }

        val accent = resolve(spec.colors.accent, wp.accent)
        val surface = resolve(spec.colors.surface, wp.surface)
        val text = resolve(spec.colors.text, wp.text)
        val scrim = resolve(spec.colors.scrim, wp.scrim)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val p = (20 * density).roundToInt()
            setPadding(p, (12 * density).roundToInt(), p, (8 * density).roundToInt())
        }

        // Mini tarjeta de vista previa en vivo
        val previewCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (14 * density).roundToInt()
            setPadding(pad, pad, pad, pad)
            val cardAlpha = ResolvedFrostTheme.alphaFromTransparency(spec.transparency.folders)
                .coerceIn(140, 255)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = spec.shapes.folderCornerRadiusDp * density
                setColor(ColorUtils.setAlphaComponent(surface, cardAlpha))
                setStroke((1.5f * density).roundToInt().coerceAtLeast(1), ColorUtils.setAlphaComponent(accent, 150))
            }
        }

        val previewRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val iconSample = View(context).apply {
            val size = (44 * density).roundToInt()
            layoutParams = LinearLayout.LayoutParams(size, size)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = spec.shapes.iconCornerRadiusDp * density
                setColor(accent)
            }
        }
        previewRow.addView(iconSample)

        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = (12 * density).roundToInt()
            }
        }
        textCol.addView(TextView(context).apply {
            this.text = "${spec.name} • v${spec.version}"
            setTextColor(text)
            textSize = (15f * spec.typography.textScale).coerceIn(11f, 22f)
            typeface = staged.typeface ?: Typeface.DEFAULT_BOLD
        })
        textCol.addView(TextView(context).apply {
            this.text = "Ejemplo de etiqueta • Perfil ${spec.animations.profile.labelEs}"
            setTextColor(ColorUtils.setAlphaComponent(text, 200))
            textSize = (12f * spec.typography.textScale).coerceIn(10f, 18f)
            typeface = staged.typeface ?: Typeface.DEFAULT
        })
        previewRow.addView(textCol)
        previewCard.addView(previewRow)

        staged.backgroundBitmap?.let { bmp ->
            val bgPreview = ImageView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (76 * density).roundToInt()
                ).apply {
                    topMargin = (10 * density).roundToInt()
                }
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageBitmap(bmp)
                clipToOutline = true
            }
            previewCard.addView(bgPreview)
        }
        root.addView(previewCard)

        // Muestras de color
        val swatchRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (12 * density).roundToInt()
            }
        }
        listOf(
            "Acento" to accent,
            "Fondo" to surface,
            "Texto" to text,
            "Velo" to scrim
        ).forEach { (label, color) ->
            val chip = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            chip.addView(View(context).apply {
                val s = (24 * density).roundToInt()
                layoutParams = LinearLayout.LayoutParams(s, s)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                    setStroke((1 * density).roundToInt().coerceAtLeast(1), Color.GRAY)
                }
            })
            chip.addView(TextView(context).apply {
                this.text = label
                textSize = 11f
                setPadding(0, (4 * density).roundToInt(), 0, 0)
            })
            swatchRow.addView(chip)
        }
        root.addView(swatchRow)

        val sizeKb = (staged.totalZipBytes / 1024L).coerceAtLeast(1L)
        val details = buildString {
            append("Esquema: v${spec.schemaVersion} • Tamaño ZIP: ${sizeKb} KB\n")
            append("Modo: ${spec.mode.key} • Perfil: ${spec.animations.profile.labelEs}\n")
            append("Desenfoque: ${if (spec.blur.enabled) "Sí (máx. ${spec.blur.maxRadiusPx}px)" else "No"}\n")
            append(
                "Transparencia (0=opaco, 1=transp.): dock ${(spec.transparency.dock * 100).roundToInt()}%, " +
                    "cajón ${(spec.transparency.drawer * 100).roundToInt()}%, " +
                    "ajustes ${(spec.transparency.settings * 100).roundToInt()}%, " +
                    "carpetas ${(spec.transparency.folders * 100).roundToInt()}%\n"
            )
            append(
                "Esquinas: iconos ${spec.shapes.iconCornerRadiusDp.roundToInt()}dp, " +
                    "carpetas ${spec.shapes.folderCornerRadiusDp.roundToInt()}dp, " +
                    "dock ${spec.shapes.dockCornerRadiusDp.roundToInt()}dp\n"
            )
            append(
                "Texto: ${(spec.typography.textScale * 100).roundToInt()}% • " +
                    "Fuente: ${spec.typography.fontFile ?: "Sistema"}\n"
            )
            append("Imagen de fondo: ${spec.background.imageFile ?: "Fondo del sistema"}")
            if (staged.warnings.isNotEmpty()) {
                append("\n\nAvisos:\n• ${staged.warnings.joinToString("\n• ")}")
            }
        }
        root.addView(TextView(context).apply {
            this.text = details
            textSize = 12.5f
            setPadding(0, (12 * density).roundToInt(), 0, 0)
        })

        val scroll = ScrollView(context).apply { addView(root) }

        var handled = false
        MaterialAlertDialogBuilder(context)
            .setTitle("Vista previa: ${spec.name}")
            .setView(scroll)
            .setPositiveButton("Aplicar tema") { _, _ ->
                handled = true
                onApply(staged)
            }
            .setNeutralButton("Solo instalar") { _, _ ->
                handled = true
                onInstallOnly(staged)
            }
            .setNegativeButton("Cancelar") { _, _ ->
                handled = true
                onCancel(staged)
            }
            .setOnDismissListener {
                if (!handled) {
                    onCancel(staged)
                }
            }
            .show()
    }
}
