package com.example.ui.home

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.util.TypedValue
import com.example.databinding.ViewHomeDockBinding
import com.example.theme.ResolvedFrostTheme
import com.example.ui.util.BlurHelper
import com.example.ui.util.FrostTypographySp
import com.example.ui.util.GlassSurfaceTier

/**
 * Helper compartido para aplicar el estilo de tema al dock real (`view_home_dock.xml`)
 * tanto en MainActivity como en la vista previa en vivo de temas.
 */
object DockThemeStyler {

    fun applyTheme(dockBinding: ViewHomeDockBinding, theme: ResolvedFrostTheme) {
        BlurHelper.applyGlassSurface(
            view = dockBinding.homeDrawerHandle,
            theme = theme,
            cornerRadiusDp = theme.dockCornerRadiusDp,
            alpha = theme.dockAlpha,
            shadowElevationDp = 8f,
            tier = GlassSurfaceTier.BASE
        )
        dockBinding.ivHomeDrawerIcon.imageTintList = ColorStateList.valueOf(theme.textColor)
        dockBinding.tvHomeDrawerLabel.setTextColor(theme.textColor)
        dockBinding.tvHomeDrawerLabel.setTextSize(
            TypedValue.COMPLEX_UNIT_SP,
            (FrostTypographySp.WIDGET_TITLE * theme.textScale).coerceIn(11f, 20f)
        )
        dockBinding.tvHomeDrawerLabel.typeface = theme.typeface ?: Typeface.DEFAULT_BOLD
    }
}
