package com.example.ui.util

/**
 * Niveles de superficie de cristal en Frost Launcher, con opacidad, borde y sombra crecientes:
 * - BASE: dock, barra de apps, widgets del escritorio, píldora del cajón y tarjetas base.
 * - ELEVATED: carpeta flotante abierta, diálogos, vista previa y galería de estilo.
 * - FLOATING: menús contextuales emergentes, barra superior de arrastre, píldoras flotantes y banners.
 */
enum class GlassSurfaceTier {
    BASE,
    ELEVATED,
    FLOATING
}

/**
 * Escala de espaciado de 4 dp para márgenes y ritmo vertical consistentes en toda la app.
 */
object SpacingDp {
    const val XS = 4f
    const val S = 8f
    const val M = 12f
    const val L = 16f
    const val XL = 24f
}

/**
 * Jerarquía tipográfica base (en sp, escalada después por theme.textScale).
 */
object FrostTypographySp {
    const val ICON_LABEL = 12f
    const val WIDGET_TITLE = 13f
    const val BODY = 14f
    const val CAPTION = 11.5f
}

/**
 * Estados visuales unificados para iconos y elementos interactivos en escritorio, cajón, barra de apps y galería.
 */
enum class AppVisualState {
    NORMAL,
    PRESSED,
    FOCUSED,
    DRAGGING,
    DISABLED,
    FROZEN
}

/**
 * Radio concéntrico: el radio interior es el exterior menos el relleno (nunca negativo).
 */
fun concentricInnerRadiusDp(outerRadiusDp: Float, paddingDp: Float): Float {
    return (outerRadiusDp - paddingDp).coerceAtLeast(0f)
}
