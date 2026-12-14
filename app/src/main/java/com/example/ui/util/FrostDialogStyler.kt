package com.example.ui.util

import android.content.DialogInterface
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.CheckedTextView
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import com.example.theme.ResolvedFrostTheme
import com.example.theme.ThemeWidgetsSpec
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Estiliza todos los `AlertDialog` / `MaterialAlertDialogBuilder` del launcher con la superficie
 * de cristal elevada del tema activo (`GlassSurfaceTier.ELEVATED`), garantizando contraste nítido
 * tanto en Modo Claro como en Modo Oscuro.
 */
object FrostDialogStyler {

    fun style(dialog: AlertDialog, theme: ResolvedFrostTheme): AlertDialog {
        val window = dialog.window ?: return dialog
        val context = dialog.context
        val density = context.resources.displayMetrics.density
        val alpha = maxOf(theme.settingsAlpha, 224).coerceIn(0, 255)

        val bg = GlassCardDrawable(
            surfaceColor = theme.cardSurfaceColor,
            alpha = alpha,
            cornerRadiusPx = theme.floatingFolderCornerRadiusDp * density,
            borderWidthPx = maxOf(theme.folderBorderWidthDp, theme.glassBorderWidthDp) * density,
            borderColor = theme.folderBorderColor,
            borderHighlightColor = theme.glassBorderHighlightColor,
            glowStrength = theme.glassGlow,
            isDark = theme.isDark,
            widgetStyle = if (theme.widgetStyle == ThemeWidgetsSpec.STYLE_MINIMAL) {
                ThemeWidgetsSpec.STYLE_MINIMAL
            } else {
                ThemeWidgetsSpec.STYLE_GLASS
            },
            tier = GlassSurfaceTier.ELEVATED,
            glassGrainAlpha = theme.glassGrainAlpha
        )
        window.setBackgroundDrawable(bg)
        window.setDimAmount(if (theme.isDark) 0.50f else 0.30f)

        val regularTf = theme.typeface ?: Typeface.DEFAULT
        val boldTf = theme.typeface ?: Typeface.DEFAULT_BOLD

        val titleView = dialog.findViewById<TextView>(androidx.appcompat.R.id.alertTitle)
            ?: dialog.findViewById<TextView>(android.R.id.title)
        titleView?.apply {
            setTextColor(theme.textColor)
            typeface = boldTf
        }

        val messageView = dialog.findViewById<TextView>(android.R.id.message)
        messageView?.apply {
            setTextColor(theme.textSecondaryColor)
            typeface = regularTf
        }

        dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.apply {
            setTextColor(theme.accentColor)
            typeface = boldTf
        }
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE)?.apply {
            setTextColor(theme.textSecondaryColor)
            typeface = regularTf
        }
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL)?.apply {
            setTextColor(theme.textColor)
            typeface = regularTf
        }

        dialog.listView?.let { listView ->
            listView.divider = ColorDrawable(
                ColorUtils.setAlphaComponent(theme.outlineColor, if (theme.isDark) 52 else 68)
            )
            listView.dividerHeight = (1f * density).toInt().coerceAtLeast(1)

            fun styleRow(child: View) {
                when (child) {
                    is CheckedTextView -> {
                        child.setTextColor(theme.textColor)
                        child.typeface = regularTf
                        child.checkMarkTintList = ColorStateList.valueOf(theme.accentColor)
                    }
                    is TextView -> {
                        child.setTextColor(theme.textColor)
                        child.typeface = regularTf
                    }
                    is ViewGroup -> {
                        for (i in 0 until child.childCount) {
                            styleRow(child.getChildAt(i))
                        }
                    }
                }
            }

            for (i in 0 until listView.childCount) {
                styleRow(listView.getChildAt(i))
            }
            listView.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
                override fun onChildViewAdded(parent: View?, child: View?) {
                    if (child != null) styleRow(child)
                }

                override fun onChildViewRemoved(parent: View?, child: View?) = Unit
            })
        }

        return dialog
    }

    fun styleEditText(editText: EditText, theme: ResolvedFrostTheme) {
        editText.setTextColor(theme.textColor)
        editText.setHintTextColor(theme.textSecondaryColor)
        editText.typeface = theme.typeface ?: Typeface.DEFAULT
        editText.backgroundTintList = ColorStateList.valueOf(theme.accentColor)
    }
}

fun MaterialAlertDialogBuilder.showFrostThemed(theme: ResolvedFrostTheme): AlertDialog {
    val dialog = create()
    dialog.show()
    FrostDialogStyler.style(dialog, theme)
    return dialog
}
