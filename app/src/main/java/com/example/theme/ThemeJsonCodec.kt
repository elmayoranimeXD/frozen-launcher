package com.example.theme

import android.graphics.Color
import com.example.data.prefs.PerformanceProfile
import com.example.data.prefs.ThemeMode
import org.json.JSONObject
import java.util.Locale

data class ThemeParseResult(
    val spec: FrostThemeSpec,
    val warnings: List<String> = emptyList()
)

/**
 * Codificador/decodificador estricto y tolerante hacia delante para `theme.json`.
 * - Valida schemaVersion = 1.
 * - Aplica límites estrictos a todos los campos numéricos.
 * - Ignora silenciosamente campos desconocidos.
 * - Sanitiza rutas relativas para fuentes e imágenes opcionales.
 */
object ThemeJsonCodec {

    const val CURRENT_SCHEMA_VERSION = 1
    const val MIN_TEXT_SCALE = 0.75f
    const val MAX_TEXT_SCALE = 1.50f
    const val MAX_BLUR_RADIUS_PX = 80
    const val MAX_ICON_RADIUS_DP = 28f
    const val MAX_CONTAINER_RADIUS_DP = 36f
    const val MAX_BORDER_WIDTH_DP = 4f
    const val MAX_ANIM_DURATION_MS = 600

    private val ALLOWED_IMAGE_EXTS = setOf("webp", "png", "jpg", "jpeg")
    private val ALLOWED_FONT_EXTS = setOf("ttf", "otf")

    fun parse(jsonString: String, fallbackId: String? = null): Result<ThemeParseResult> {
        return try {
            val root = JSONObject(jsonString)
            if (!root.has("schemaVersion")) {
                return Result.failure(IllegalArgumentException("Falta el campo obligatorio 'schemaVersion'."))
            }
            val schemaVersion = root.optInt("schemaVersion", -1)
            if (schemaVersion != CURRENT_SCHEMA_VERSION) {
                return Result.failure(
                    IllegalArgumentException(
                        "schemaVersion=$schemaVersion no soportado (requerido: $CURRENT_SCHEMA_VERSION)."
                    )
                )
            }

            val warnings = mutableListOf<String>()

            val rawName = root.optString("name", "").trim()
            if (rawName.isEmpty()) {
                return Result.failure(IllegalArgumentException("Falta el campo obligatorio 'name'."))
            }
            val name = rawName.take(64)
            if (rawName.length > 64) warnings.add("'name' recortado a 64 caracteres.")

            val rawVersion = root.optString("version", "1.0.0").trim().ifEmpty { "1.0.0" }
            val version = rawVersion.take(32)

            val rawId = root.optString("id", "").trim()
            val safeId = sanitizeId(rawId.ifEmpty { fallbackId ?: name })

            val mode = parseMode(root.optString("mode", "auto"), warnings)

            val colorsObj = root.optJSONObject("colors")
            val optionalFolderBorder = if (colorsObj != null && colorsObj.has("folderBorder") && !colorsObj.isNull("folderBorder")) {
                parseColorSource(colorsObj.opt("folderBorder"), "colors.folderBorder", warnings)
            } else {
                null
            }
            val optionalGlassBorder = if (colorsObj != null && colorsObj.has("glassBorder") && !colorsObj.isNull("glassBorder")) {
                parseColorSource(colorsObj.opt("glassBorder"), "colors.glassBorder", warnings)
            } else {
                null
            }
            val colors = ThemeColorsSpec(
                accent = parseColorSource(colorsObj?.opt("accent"), "colors.accent", warnings),
                surface = parseColorSource(colorsObj?.opt("surface"), "colors.surface", warnings),
                text = parseColorSource(colorsObj?.opt("text"), "colors.text", warnings),
                scrim = parseColorSource(colorsObj?.opt("scrim"), "colors.scrim", warnings),
                folderBorder = optionalFolderBorder,
                glassBorder = optionalGlassBorder
            )

            val transObj = root.optJSONObject("transparency")
            val optionalWidgetsTrans = if (transObj != null && transObj.has("widgets") && !transObj.isNull("widgets")) {
                readClampedFloat(transObj, "widgets", 0.20f, 0f, 1f, warnings)
            } else {
                null
            }
            val transparency = ThemeTransparencySpec(
                dock = readClampedFloat(transObj, "dock", 0.18f, 0f, 1f, warnings),
                drawer = readClampedFloat(transObj, "drawer", 0.24f, 0f, 1f, warnings),
                settings = readClampedFloat(transObj, "settings", 0.16f, 0f, 1f, warnings),
                folders = readClampedFloat(transObj, "folders", 0.20f, 0f, 1f, warnings),
                widgets = optionalWidgetsTrans
            )

            val blurObj = root.optJSONObject("blur")
            val blur = ThemeBlurSpec(
                enabled = blurObj?.optBoolean("enabled", true) ?: true,
                maxRadiusPx = readClampedInt(blurObj, "maxRadiusPx", 56, 0, MAX_BLUR_RADIUS_PX, warnings)
            )

            val shapesObj = root.optJSONObject("shapes")
            val floatingFolderRadius = if (shapesObj != null &&
                shapesObj.has("floatingFolderCornerRadiusDp") &&
                !shapesObj.isNull("floatingFolderCornerRadiusDp")
            ) {
                readClampedFloat(
                    shapesObj,
                    "floatingFolderCornerRadiusDp",
                    24f,
                    0f,
                    MAX_CONTAINER_RADIUS_DP,
                    warnings
                )
            } else {
                null
            }
            val widgetRadius = if (shapesObj != null &&
                shapesObj.has("widgetCornerRadiusDp") &&
                !shapesObj.isNull("widgetCornerRadiusDp")
            ) {
                readClampedFloat(
                    shapesObj,
                    "widgetCornerRadiusDp",
                    24f,
                    0f,
                    MAX_CONTAINER_RADIUS_DP,
                    warnings
                )
            } else {
                null
            }
            val shapes = ThemeShapesSpec(
                iconCornerRadiusDp = readClampedFloat(
                    shapesObj, "iconCornerRadiusDp", 14f, 0f, MAX_ICON_RADIUS_DP, warnings
                ),
                folderCornerRadiusDp = readClampedFloat(
                    shapesObj, "folderCornerRadiusDp", 24f, 0f, MAX_CONTAINER_RADIUS_DP, warnings
                ),
                dockCornerRadiusDp = readClampedFloat(
                    shapesObj, "dockCornerRadiusDp", 26f, 0f, MAX_CONTAINER_RADIUS_DP, warnings
                ),
                floatingFolderCornerRadiusDp = floatingFolderRadius,
                widgetCornerRadiusDp = widgetRadius,
                folderBorderWidthDp = readClampedFloat(
                    shapesObj, "folderBorderWidthDp", 1.2f, 0f, MAX_BORDER_WIDTH_DP, warnings
                ),
                glassBorderWidthDp = readClampedFloat(
                    shapesObj, "glassBorderWidthDp", 1.25f, 0f, MAX_BORDER_WIDTH_DP, warnings
                ),
                glassGlow = readClampedFloat(
                    shapesObj, "glassGlow", 0.55f, 0f, 1f, warnings
                ),
                glassShadowAlpha = readClampedFloat(
                    shapesObj, "glassShadowAlpha", 0.26f, 0f, 1f, warnings
                )
            )

            val widgetsObj = root.optJSONObject("widgets")
            val rawWidgetStyle = (widgetsObj?.optNullableString("style")
                ?: root.optNullableString("widgetStyle")
                ?: ThemeWidgetsSpec.STYLE_GLASS)
                .lowercase(Locale.US)
            val widgetStyle = when (rawWidgetStyle) {
                ThemeWidgetsSpec.STYLE_SOLID -> ThemeWidgetsSpec.STYLE_SOLID
                ThemeWidgetsSpec.STYLE_MINIMAL -> ThemeWidgetsSpec.STYLE_MINIMAL
                else -> ThemeWidgetsSpec.STYLE_GLASS
            }
            val widgetsSpec = ThemeWidgetsSpec(style = widgetStyle)

            val typoObj = root.optJSONObject("typography")
            val fontPath = sanitizeAssetPath(
                typoObj?.optNullableString("fontFile"),
                ALLOWED_FONT_EXTS,
                "typography.fontFile"
            )
            val typography = ThemeTypographySpec(
                fontFile = fontPath,
                textScale = readClampedFloat(
                    typoObj, "textScale", 1.0f, MIN_TEXT_SCALE, MAX_TEXT_SCALE, warnings
                )
            )

            val animObj = root.optJSONObject("animations")
            val animProfile = parsePerformanceProfile(animObj?.optString("profile", "balanced"), warnings)
            val rawFolderStyle = animObj?.optString("folderOpenStyle", ThemeAnimationsSpec.STYLE_EXPAND)
                ?.trim()?.lowercase(Locale.US)
                ?: ThemeAnimationsSpec.STYLE_EXPAND
            val folderStyle = when (rawFolderStyle) {
                ThemeAnimationsSpec.STYLE_SPRING -> ThemeAnimationsSpec.STYLE_SPRING
                ThemeAnimationsSpec.STYLE_FADE -> ThemeAnimationsSpec.STYLE_FADE
                else -> ThemeAnimationsSpec.STYLE_EXPAND
            }
            val optionalFolderOpenDuration = if (animObj != null &&
                animObj.has("folderOpenDurationMs") &&
                !animObj.isNull("folderOpenDurationMs")
            ) {
                readClampedInt(animObj, "folderOpenDurationMs", 190, 0, MAX_ANIM_DURATION_MS, warnings)
            } else {
                null
            }
            val animations = ThemeAnimationsSpec(
                profile = animProfile,
                drawerDurationMs = readClampedInt(
                    animObj, "drawerDurationMs", 220, 0, MAX_ANIM_DURATION_MS, warnings
                ),
                folderDurationMs = readClampedInt(
                    animObj, "folderDurationMs", 190, 0, MAX_ANIM_DURATION_MS, warnings
                ),
                launchDurationMs = readClampedInt(
                    animObj, "launchDurationMs", 200, 0, MAX_ANIM_DURATION_MS, warnings
                ),
                folderOpenStyle = folderStyle,
                folderOpenDurationMs = optionalFolderOpenDuration
            )

            val bgObj = root.optJSONObject("background")
            val bgImage = sanitizeAssetPath(
                bgObj?.optNullableString("imageFile"),
                ALLOWED_IMAGE_EXTS,
                "background.imageFile"
            )
            val rawScaleType = bgObj?.optString("scaleType", ThemeBackgroundSpec.SCALE_CENTER_CROP)
                ?.trim()
                ?: ThemeBackgroundSpec.SCALE_CENTER_CROP
            val scaleType = if (rawScaleType == ThemeBackgroundSpec.SCALE_FIT_CENTER) {
                ThemeBackgroundSpec.SCALE_FIT_CENTER
            } else {
                ThemeBackgroundSpec.SCALE_CENTER_CROP
            }
            val background = ThemeBackgroundSpec(
                imageFile = bgImage,
                scaleType = scaleType
            )

            val spec = FrostThemeSpec(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                id = safeId,
                name = name,
                version = version,
                mode = mode,
                colors = colors,
                transparency = transparency,
                blur = blur,
                shapes = shapes,
                widgets = widgetsSpec,
                typography = typography,
                animations = animations,
                background = background
            )
            Result.success(ThemeParseResult(spec, warnings))
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    fun toJson(spec: FrostThemeSpec): String {
        val root = JSONObject()
        root.put("schemaVersion", CURRENT_SCHEMA_VERSION)
        root.put("id", spec.id)
        root.put("name", spec.name)
        root.put("version", spec.version)
        root.put("mode", spec.mode.key)

        root.put(
            "colors",
            JSONObject().apply {
                put("accent", encodeColorSource(spec.colors.accent))
                put("surface", encodeColorSource(spec.colors.surface))
                put("text", encodeColorSource(spec.colors.text))
                put("scrim", encodeColorSource(spec.colors.scrim))
                spec.colors.folderBorder?.let { put("folderBorder", encodeColorSource(it)) }
                spec.colors.glassBorder?.let { put("glassBorder", encodeColorSource(it)) }
            }
        )

        root.put(
            "transparency",
            JSONObject().apply {
                put("dock", spec.transparency.dock.toDouble())
                put("drawer", spec.transparency.drawer.toDouble())
                put("settings", spec.transparency.settings.toDouble())
                put("folders", spec.transparency.folders.toDouble())
                spec.transparency.widgets?.let { put("widgets", it.toDouble()) }
            }
        )

        root.put(
            "blur",
            JSONObject().apply {
                put("enabled", spec.blur.enabled)
                put("maxRadiusPx", spec.blur.maxRadiusPx)
            }
        )

        root.put(
            "shapes",
            JSONObject().apply {
                put("iconCornerRadiusDp", spec.shapes.iconCornerRadiusDp.toDouble())
                put("folderCornerRadiusDp", spec.shapes.folderCornerRadiusDp.toDouble())
                put("dockCornerRadiusDp", spec.shapes.dockCornerRadiusDp.toDouble())
                spec.shapes.floatingFolderCornerRadiusDp?.let {
                    put("floatingFolderCornerRadiusDp", it.toDouble())
                }
                spec.shapes.widgetCornerRadiusDp?.let {
                    put("widgetCornerRadiusDp", it.toDouble())
                }
                put("folderBorderWidthDp", spec.shapes.folderBorderWidthDp.toDouble())
                put("glassBorderWidthDp", spec.shapes.glassBorderWidthDp.toDouble())
                put("glassGlow", spec.shapes.glassGlow.toDouble())
                put("glassShadowAlpha", spec.shapes.glassShadowAlpha.toDouble())
            }
        )

        root.put(
            "widgets",
            JSONObject().apply {
                put("style", spec.widgets.style)
            }
        )

        root.put(
            "typography",
            JSONObject().apply {
                put("fontFile", spec.typography.fontFile ?: JSONObject.NULL)
                put("textScale", spec.typography.textScale.toDouble())
            }
        )

        root.put(
            "animations",
            JSONObject().apply {
                put("profile", spec.animations.profile.key)
                put("drawerDurationMs", spec.animations.drawerDurationMs)
                put("folderDurationMs", spec.animations.folderDurationMs)
                put("launchDurationMs", spec.animations.launchDurationMs)
                put("folderOpenStyle", spec.animations.folderOpenStyle)
                spec.animations.folderOpenDurationMs?.let {
                    put("folderOpenDurationMs", it)
                }
            }
        )

        root.put(
            "background",
            JSONObject().apply {
                put("imageFile", spec.background.imageFile ?: JSONObject.NULL)
                put("scaleType", spec.background.scaleType)
            }
        )
        return root.toString(2)
    }

    fun sanitizeId(raw: String): String {
        val cleaned = raw.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9_-]+"), "_")
            .trim('_')
            .take(48)
        return cleaned.ifEmpty { "custom_theme" }
    }

    fun sanitizeAssetPath(
        rawPath: String?,
        allowedExtensions: Set<String>,
        fieldName: String
    ): String? {
        val trimmed = rawPath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.contains("..") ||
            trimmed.startsWith("/") ||
            trimmed.contains("\\") ||
            trimmed.any { it.isISOControl() }
        ) {
            throw IllegalArgumentException("Ruta no segura en '$fieldName': $trimmed")
        }
        val ext = trimmed.substringAfterLast('.', "").lowercase(Locale.US)
        if (!allowedExtensions.contains(ext)) {
            throw IllegalArgumentException(
                "Extensión '.$ext' no permitida en '$fieldName' (permitidas: $allowedExtensions)."
            )
        }
        return trimmed
    }

    private fun parseMode(raw: String, warnings: MutableList<String>): ThemeMode {
        return when (raw.trim().lowercase(Locale.US)) {
            "light", "claro" -> ThemeMode.LIGHT
            "dark", "oscuro" -> ThemeMode.DARK
            "auto", "system", "automatico", "automático" -> ThemeMode.SYSTEM
            "" -> ThemeMode.SYSTEM
            else -> {
                warnings.add("mode='$raw' desconocido; usando 'auto'.")
                ThemeMode.SYSTEM
            }
        }
    }

    private fun parsePerformanceProfile(
        raw: String?,
        warnings: MutableList<String>
    ): PerformanceProfile {
        val normalized = raw?.trim()?.lowercase(Locale.US).orEmpty()
        return when (normalized) {
            "", "balanced", "equilibrado" -> PerformanceProfile.BALANCED
            "light", "ligero" -> PerformanceProfile.LIGHT
            "full", "completo" -> PerformanceProfile.FULL
            else -> {
                warnings.add("animations.profile='$raw' desconocido; usando 'balanced'.")
                PerformanceProfile.BALANCED
            }
        }
    }

    private fun parseColorSource(
        raw: Any?,
        fieldName: String,
        warnings: MutableList<String>
    ): ThemeColorSource {
        if (raw == null || raw == JSONObject.NULL) return ThemeColorSource.Wallpaper
        val s = raw.toString().trim()
        if (s.isEmpty() ||
            s.equals("wallpaper", ignoreCase = true) ||
            s.equals("from_wallpaper", ignoreCase = true) ||
            s.equals("desde_fondo", ignoreCase = true) ||
            s.equals("desde el fondo de pantalla", ignoreCase = true)
        ) {
            return ThemeColorSource.Wallpaper
        }
        return try {
            ThemeColorSource.Fixed(Color.parseColor(s))
        } catch (_: Throwable) {
            warnings.add("Color inválido en '$fieldName' ('$s'); usando wallpaper.")
            ThemeColorSource.Wallpaper
        }
    }

    private fun encodeColorSource(source: ThemeColorSource): String = when (source) {
        ThemeColorSource.Wallpaper -> "wallpaper"
        is ThemeColorSource.Fixed -> String.format(Locale.US, "#%08X", source.argb)
    }

    private fun readClampedFloat(
        obj: JSONObject?,
        key: String,
        defaultVal: Float,
        minVal: Float,
        maxVal: Float,
        warnings: MutableList<String>
    ): Float {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return defaultVal
        val raw = obj.optDouble(key, defaultVal.toDouble())
        if (raw.isNaN() || raw.isInfinite()) {
            warnings.add("Valor no numérico en '$key'; usando $defaultVal.")
            return defaultVal
        }
        val f = raw.toFloat()
        val clamped = f.coerceIn(minVal, maxVal)
        if (clamped != f) {
            warnings.add("'$key' ($f) limitado a [$minVal, $maxVal].")
        }
        return clamped
    }

    private fun readClampedInt(
        obj: JSONObject?,
        key: String,
        defaultVal: Int,
        minVal: Int,
        maxVal: Int,
        warnings: MutableList<String>
    ): Int {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return defaultVal
        val raw = obj.optInt(key, defaultVal)
        val clamped = raw.coerceIn(minVal, maxVal)
        if (clamped != raw) {
            warnings.add("'$key' ($raw) limitado a [$minVal, $maxVal].")
        }
        return clamped
    }

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val s = optString(key, "").trim()
        return if (s.isEmpty() || s.equals("null", ignoreCase = true)) null else s
    }
}
