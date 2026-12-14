package com.example.ui.settings

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import com.example.R
import com.example.cache.AppIconCache
import com.example.monitor.FramePerformanceMonitor
import com.example.theme.ResolvedFrostTheme
import com.example.ui.util.AppStateStyler
import com.example.ui.util.AppVisualState
import com.example.ui.util.BlurHelper
import com.example.ui.util.FrostDialogStyler
import com.example.ui.util.FrostTypographySp
import com.example.ui.util.GlassSurfaceTier
import com.example.ui.util.SpacingDp
import com.example.ui.util.concentricInnerRadiusDp
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Galería de estilo solo-debug (`BuildConfig.DEBUG`) para inspeccionar en un vistazo:
 * - Los 3 niveles de superficie de cristal (Base, Elevada, Flotante) con grano y radios concéntricos.
 * - Los 6 estados visuales de iconos (Normal, Pulsado, Enfocado, Arrastrando, Deshabilitado, Congelado)
 *   y normalización de iconos heredados.
 * - La jerarquía tipográfica escalada y controles coherentes en Modo Claro / Oscuro.
 * - Telemetría viva de luminancia en 3 bandas, PSS y porcentaje de fotogramas lentos.
 */
object StyleGalleryDialogHelper {

    fun show(
        context: Context,
        theme: ResolvedFrostTheme,
        iconCache: AppIconCache
    ): AlertDialog {
        val density = context.resources.displayMetrics.density
        fun dp(value: Float): Int = (value * density).roundToInt()

        val regularTf = theme.typeface ?: Typeface.DEFAULT
        val boldTf = theme.typeface ?: Typeface.DEFAULT_BOLD
        val titleSp = (FrostTypographySp.WIDGET_TITLE * theme.textScale).coerceIn(11f, 20f)
        val bodySp = (FrostTypographySp.BODY * theme.textScale).coerceIn(11f, 20f)
        val captionSp = (FrostTypographySp.CAPTION * theme.textScale).coerceIn(10f, 16f)
        val iconLabelSp = (FrostTypographySp.ICON_LABEL * theme.textScale).coerceIn(10f, 17f)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(SpacingDp.L), dp(SpacingDp.M), dp(SpacingDp.L), dp(SpacingDp.L))
        }

        fun addSectionTitle(text: String) {
            root.addView(
                TextView(context).apply {
                    this.text = text
                    setTextColor(theme.accentColor)
                    typeface = boldTf
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, titleSp)
                    setPadding(0, dp(SpacingDp.M), 0, dp(SpacingDp.S))
                }
            )
        }

        // Resumen del tema activo
        root.addView(
            TextView(context).apply {
                val modeLabel = if (theme.isDark) "Modo oscuro" else "Modo claro"
                text = "${theme.name} v${theme.version} • $modeLabel • ${theme.performanceProfile.labelEs}\n" +
                    "Escala: ${(theme.textScale * 100f).roundToInt()}% • Grano: ${(theme.glassGrainAlpha * 100f).roundToInt()}% • Radio icono: ${theme.iconCornerRadiusDp.roundToInt()} dp"
                setTextColor(theme.textSecondaryColor)
                typeface = regularTf
                setTextSize(TypedValue.COMPLEX_UNIT_SP, captionSp)
            }
        )

        // 1. Tres niveles de superficie de cristal + radios concéntricos
        addSectionTitle("Superficies de cristal y radios concéntricos")
        val outerRadiusDp = theme.folderCornerRadiusDp
        val cardPadDp = SpacingDp.M
        val innerRadiusDp = concentricInnerRadiusDp(outerRadiusDp, cardPadDp)

        val tiers = listOf(
            Triple(GlassSurfaceTier.BASE, "Nivel 1 · Base (dock, barra, widgets)", theme.dockAlpha),
            Triple(GlassSurfaceTier.ELEVATED, "Nivel 2 · Elevada (carpeta, diálogos)", maxOf(theme.foldersAlpha, 212)),
            Triple(GlassSurfaceTier.FLOATING, "Nivel 3 · Flotante (menús, barra flotante)", maxOf(theme.settingsAlpha, 232))
        )
        for ((tier, label, alpha) in tiers) {
            val tierCard = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(cardPadDp), dp(SpacingDp.S), dp(cardPadDp), dp(SpacingDp.S))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(SpacingDp.S)
                }
            }
            BlurHelper.applyGlassSurface(
                view = tierCard,
                theme = theme,
                cornerRadiusDp = outerRadiusDp,
                alpha = alpha,
                shadowElevationDp = 4f,
                tier = tier
            )
            tierCard.addView(
                TextView(context).apply {
                    text = label
                    setTextColor(theme.textColor)
                    typeface = boldTf
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, bodySp)
                }
            )
            val innerChip = TextView(context).apply {
                text = "Radio exterior ${outerRadiusDp.roundToInt()} dp − relleno ${cardPadDp.roundToInt()} dp = interior ${innerRadiusDp.roundToInt()} dp"
                setTextColor(theme.textSecondaryColor)
                typeface = regularTf
                setTextSize(TypedValue.COMPLEX_UNIT_SP, captionSp)
                setPadding(dp(SpacingDp.S), dp(SpacingDp.XS), dp(SpacingDp.S), dp(SpacingDp.XS))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(SpacingDp.XS)
                }
            }
            BlurHelper.applyThemedSurfaceCard(
                view = innerChip,
                surfaceColor = theme.surfaceColor,
                outlineColor = theme.outlineColor,
                cornerRadiusDp = innerRadiusDp,
                alpha = maxOf(theme.settingsAlpha, 195),
                isDark = theme.isDark
            )
            tierCard.addView(innerChip)
            root.addView(tierCard)
        }

        // 2. Seis estados visuales de apps + normalización heredada
        addSectionTitle("Estados de icono y normalización heredada")
        val legacyRaw = createSampleLegacySquareBitmap(theme.accentColor, dp(44f).coerceIn(48, 128))
        val normalizedIcon = iconCache.normalizeLegacyBitmap(legacyRaw, iconCache.iconSizePx)
        val states = listOf(
            AppVisualState.NORMAL to "Normal",
            AppVisualState.PRESSED to "Pulsado",
            AppVisualState.FOCUSED to "Enfocado",
            AppVisualState.DRAGGING to "Arrastre",
            AppVisualState.DISABLED to "Deshab.",
            AppVisualState.FROZEN to "Congelada"
        )
        for (chunk in states.chunked(3)) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = dp(SpacingDp.S)
                }
            }
            for ((state, stateLabel) in chunk) {
                val cell = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(SpacingDp.XS), dp(SpacingDp.S), dp(SpacingDp.XS), dp(SpacingDp.S))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val iconFrame = FrameLayout(context).apply {
                    val size = dp(48f)
                    layoutParams = LinearLayout.LayoutParams(size, size)
                }
                val iv = ImageView(context).apply {
                    setImageBitmap(normalizedIcon)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    contentDescription = stateLabel
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                }
                val badge = TextView(context).apply {
                    text = "❄"
                    textSize = 11f
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    setPadding(dp(3f), 0, dp(3f), 0)
                    background = android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL
                        setColor(theme.accentColor)
                    }
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM or Gravity.END
                    )
                }
                iconFrame.addView(iv)
                iconFrame.addView(badge)

                val tv = TextView(context).apply {
                    text = stateLabel
                    setTextColor(theme.textColor)
                    typeface = regularTf
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, iconLabelSp)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER_HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        topMargin = dp(SpacingDp.XS)
                    }
                }
                cell.addView(iconFrame)
                cell.addView(tv)

                AppStateStyler.applyIconState(
                    iconView = iv,
                    labelView = tv,
                    badgeView = badge,
                    containerView = cell,
                    state = state,
                    theme = theme
                )
                row.addView(cell)
            }
            root.addView(row)
        }

        // 3. Jerarquía tipográfica y controles
        addSectionTitle("Tipografía y controles del sistema")
        val typoCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(SpacingDp.M), dp(SpacingDp.M), dp(SpacingDp.M), dp(SpacingDp.M))
        }
        BlurHelper.applyGlassSurface(
            view = typoCard,
            theme = theme,
            cornerRadiusDp = theme.folderCornerRadiusDp,
            alpha = theme.settingsAlpha,
            tier = GlassSurfaceTier.BASE
        )
        typoCard.addView(
            TextView(context).apply {
                text = "Título de widget (${titleSp.roundToInt()} sp)"
                setTextColor(theme.textColor)
                typeface = boldTf
                setTextSize(TypedValue.COMPLEX_UNIT_SP, titleSp)
            }
        )
        typoCard.addView(
            TextView(context).apply {
                text = "Texto cuerpo (${bodySp.roundToInt()} sp) · Etiqueta de icono en dos líneas máx. con elipsis elegante (${iconLabelSp.roundToInt()} sp)"
                setTextColor(theme.textColor)
                typeface = regularTf
                setTextSize(TypedValue.COMPLEX_UNIT_SP, bodySp)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(SpacingDp.XS), 0, dp(SpacingDp.XS))
            }
        )
        val controlsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(SpacingDp.S)
            }
        }
        controlsRow.addView(
            MaterialButton(context).apply {
                text = "Acción"
                setTextColor(theme.onAccentColor)
                backgroundTintList = ColorStateList.valueOf(theme.accentColor)
                typeface = boldTf
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(SpacingDp.S) }
            }
        )
        controlsRow.addView(
            Chip(context).apply {
                text = "Filtro activo"
                isCheckable = true
                isChecked = true
                chipBackgroundColor = ColorStateList.valueOf(
                    ColorUtils.setAlphaComponent(theme.accentColor, if (theme.isDark) 52 else 36)
                )
                chipStrokeColor = ColorStateList.valueOf(theme.accentColor)
                chipStrokeWidth = 1.2f * density
                setTextColor(theme.accentColor)
                typeface = regularTf
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(SpacingDp.S) }
            }
        )
        controlsRow.addView(
            MaterialSwitch(context).apply {
                text = "Cristal"
                isChecked = true
                setTextColor(theme.textColor)
                typeface = regularTf
                thumbTintList = ColorStateList.valueOf(if (theme.isDark) 0xFF0A121C.toInt() else Color.WHITE)
                trackTintList = ColorStateList.valueOf(theme.accentColor)
            }
        )
        typoCard.addView(controlsRow)
        typoCard.addView(
            Slider(context).apply {
                valueFrom = 0f
                valueTo = 100f
                value = 64f
                thumbTintList = ColorStateList.valueOf(theme.accentColor)
                trackActiveTintList = ColorStateList.valueOf(theme.accentColor)
                trackInactiveTintList = ColorStateList.valueOf(
                    ColorUtils.setAlphaComponent(theme.outlineColor, 110)
                )
            }
        )
        root.addView(typoCard)

        // 4. Telemetría en vivo: luminancia 3 bandas + PSS + frames lentos
        addSectionTitle("Luminancia por bandas y telemetría")
        val lum = theme.backgroundBandLuminance
        val perf = FramePerformanceMonitor.snapshot()
        val pssMb = perf.pssKb / 1024f
        val statsText = String.format(
            Locale.US,
            "Bandas WCAG · Sup: %.2f | Med: %.2f | Inf: %.2f (%s)\n" +
                "Memoria PSS: %.1f MB • Frames lentos (>16.67 ms): %d/%d (%.1f%%)",
            lum.top,
            lum.middle,
            lum.bottom,
            if (lum.isCustomBackground) "fondo personalizado" else "estimado",
            pssMb,
            perf.slowFrames,
            perf.totalFrames,
            perf.slowFramePercent
        )
        root.addView(
            TextView(context).apply {
                text = statsText
                setTextColor(theme.textSecondaryColor)
                typeface = regularTf
                setTextSize(TypedValue.COMPLEX_UNIT_SP, captionSp)
            }
        )

        val scroll = ScrollView(context).apply {
            addView(
                root,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.style_gallery_title)
            .setView(scroll)
            .setPositiveButton(R.string.close, null)
            .create()
        dialog.show()
        return FrostDialogStyler.style(dialog, theme)
    }

    private fun createSampleLegacySquareBitmap(accentColor: Int, sizePx: Int): Bitmap {
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor
            style = Paint.Style.FILL
        }
        val pad = sizePx * 0.24f
        canvas.drawCircle(sizePx * 0.5f, sizePx * 0.5f, (sizePx * 0.5f) - pad, paint)
        return bmp
    }
}
