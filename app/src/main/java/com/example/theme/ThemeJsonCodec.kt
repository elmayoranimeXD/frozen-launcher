package com.example.theme

import android.graphics.Color
import com.example.data.prefs.PerformanceProfile
import com.example.data.prefs.ThemeMode
import org.json.JSONObject
import java.util.Locale

data class ThemeParseResult(
    val spec: FrostThemeSpec,
    val warnings: List<String> = emptyList(),
    val report: ThemeValidationReport? = null
)

/**
 * Codificador/decodificador estricto y tolerante hacia delante para `theme.json`.
 * - Valida schemaVersion = 1.
 * - Registra errores bloqueantes y advertencias estructuradas (sin parsear texto con regex).
 * - Clampa valores numéricos fuera de rango generando advertencias claras.
 * - Ignora campos desconocidos generando advertencias no bloqueantes.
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
    const val MAX_NAME_LENGTH = 64
    const val MAX_VERSION_LENGTH = 32
    const val MAX_ID_LENGTH = 48
    const val MIN_GLASS_GRAIN = 0.0f
    const val MAX_GLASS_GRAIN = 0.08f
    const val DEFAULT_GLASS_GRAIN = 0.03f

    val ALLOWED_IMAGE_EXTS = setOf("webp", "png", "jpg", "jpeg")
    val ALLOWED_FONT_EXTS = setOf("ttf", "otf")

    private val KNOWN_ROOT_KEYS = setOf(
        "schemaVersion", "id", "name", "version", "mode",
        "colors", "transparency", "blur", "shapes",
        "widgets", "widgetStyle", "typography", "animations", "background", "icons"
    )
    private val KNOWN_COLOR_KEYS = setOf(
        "accent", "surface", "text", "scrim", "folderBorder", "glassBorder", "appBarTint"
    )
    private val KNOWN_TRANSPARENCY_KEYS = setOf(
        "dock", "drawer", "settings", "folders", "widgets"
    )
    private val KNOWN_BLUR_KEYS = setOf("enabled", "maxRadiusPx")
    private val KNOWN_SHAPE_KEYS = setOf(
        "iconCornerRadiusDp", "folderCornerRadiusDp", "dockCornerRadiusDp",
        "floatingFolderCornerRadiusDp", "widgetCornerRadiusDp", "appBarCornerRadiusDp",
        "folderBorderWidthDp", "glassBorderWidthDp", "glassGlow", "glassShadowAlpha"
    )
    private val KNOWN_WIDGET_KEYS = setOf("style")
    private val KNOWN_TYPO_KEYS = setOf("fontFile", "textScale")
    private val KNOWN_ANIM_KEYS = setOf(
        "profile", "drawerDurationMs", "folderDurationMs", "launchDurationMs",
        "folderOpenStyle", "folderOpenDurationMs"
    )
    private val KNOWN_BG_KEYS = setOf("imageFile", "scaleType", "focusX", "focusY")
    private val KNOWN_ICONS_KEYS = setOf("glassGrain")

    fun parse(jsonString: String, fallbackId: String? = null): Result<ThemeParseResult> {
        val report = validateAndParse(jsonString, fallbackId = fallbackId, sourceName = fallbackId ?: "theme.json")
        val spec = report.spec
        return if (report.isValid && spec != null) {
            Result.success(
                ThemeParseResult(
                    spec = spec,
                    warnings = report.warnings.map { "${it.field}: ${it.problem}" },
                    report = report
                )
            )
        } else {
            Result.failure(ThemeValidationException(report))
        }
    }

    fun validateAndParse(
        jsonString: String,
        fallbackId: String? = null,
        sourceName: String = "theme.json"
    ): ThemeValidationReport {
        val issues = mutableListOf<ThemeValidationIssue>()
        val trimmedJson = jsonString.trim()
        if (trimmedJson.isEmpty()) {
            issues.add(
                ThemeValidationIssue(
                    severity = ValidationSeverity.ERROR,
                    field = "theme.json",
                    receivedValue = "(vacío)",
                    problem = "El contenido JSON está vacío.",
                    allowedRange = "Objeto JSON válido con schemaVersion = $CURRENT_SCHEMA_VERSION y name",
                    relatedFile = "theme.json"
                )
            )
            return ThemeValidationReport(sourceName = sourceName, issues = issues, spec = null)
        }

        val root = try {
            JSONObject(trimmedJson)
        } catch (t: Throwable) {
            issues.add(
                ThemeValidationIssue(
                    severity = ValidationSeverity.ERROR,
                    field = "theme.json",
                    receivedValue = trimmedJson.take(80),
                    problem = "Sintaxis JSON inválida (${t.message ?: "error de formato"}).",
                    allowedRange = "Objeto JSON válido sin comas finales ni comentarios",
                    relatedFile = "theme.json"
                )
            )
            return ThemeValidationReport(sourceName = sourceName, issues = issues, spec = null)
        }

        checkUnknownKeys(root, null, KNOWN_ROOT_KEYS, issues)

        if (!root.has("schemaVersion") || root.isNull("schemaVersion")) {
            issues.add(
                ThemeValidationIssue(
                    severity = ValidationSeverity.ERROR,
                    field = "schemaVersion",
                    receivedValue = "(ausente)",
                    problem = "Falta el campo obligatorio 'schemaVersion'.",
                    allowedRange = "$CURRENT_SCHEMA_VERSION",
                    relatedFile = "theme.json"
                )
            )
        } else {
            val rawSchema = root.opt("schemaVersion")
            val schemaInt = when (rawSchema) {
                is Int -> rawSchema
                is Long -> rawSchema.toInt()
                is Number -> if (rawSchema.toDouble() % 1.0 == 0.0) rawSchema.toInt() else -1
                else -> -1
            }
            if (schemaInt != CURRENT_SCHEMA_VERSION) {
                issues.add(
                    ThemeValidationIssue(
                        severity = ValidationSeverity.ERROR,
                        field = "schemaVersion",
                        receivedValue = rawSchema?.toString() ?: "null",
                        problem = "Versión de esquema no compatible.",
                        allowedRange = "$CURRENT_SCHEMA_VERSION",
                        relatedFile = "theme.json"
                    )
                )
            }
        }

        val rawName = if (!root.has("name") || root.isNull("name")) {
            ""
        } else {
            val v = root.opt("name")
            if (v is String) v.trim() else v?.toString()?.trim().orEmpty()
        }
        if (rawName.isEmpty()) {
            issues.add(
                ThemeValidationIssue(
                    severity = ValidationSeverity.ERROR,
                    field = "name",
                    receivedValue = if (root.has("name")) root.opt("name")?.toString() ?: "null" else "(ausente)",
                    problem = "Falta el campo obligatorio 'name' o está vacío.",
                    allowedRange = "Texto no vacío (máx. $MAX_NAME_LENGTH caracteres)",
                    relatedFile = "theme.json"
                )
            )
        } else if (rawName.length > MAX_NAME_LENGTH) {
            issues.add(
                ThemeValidationIssue(
                    severity = ValidationSeverity.WARNING,
                    field = "name",
                    receivedValue = "${rawName.length} caracteres",
                    problem = "Supera la longitud recomendada; se recortó a $MAX_NAME_LENGTH caracteres.",
                    allowedRange = "entre 1 y $MAX_NAME_LENGTH caracteres",
                    relatedFile = "theme.json"
                )
            )
        }
        val name = rawName.take(MAX_NAME_LENGTH)

        val rawVersion = root.optNullableString("version") ?: "1.0.0"
        if (rawVersion.length > MAX_VERSION_LENGTH) {
            issues.add(
                ThemeValidationIssue(
                    severity = ValidationSeverity.WARNING,
                    field = "version",
                    receivedValue = "${rawVersion.length} caracteres",
                    problem = "Supera el máximo recomendado; se recortó a $MAX_VERSION_LENGTH caracteres.",
                    allowedRange = "entre 1 y $MAX_VERSION_LENGTH caracteres",
                    relatedFile = "theme.json"
                )
            )
        }
        val version = rawVersion.take(MAX_VERSION_LENGTH)

        val rawId = root.optNullableString("id").orEmpty()
        val safeId = sanitizeId(rawId.ifEmpty { fallbackId ?: name.ifEmpty { "custom_theme" } })

        val mode = parseMode(root.optNullableString("mode"), issues)

        val colorsObj = readSectionObject(root, "colors", issues)
        if (colorsObj != null) {
            checkUnknownKeys(colorsObj, "colors", KNOWN_COLOR_KEYS, issues)
        }
        val optionalFolderBorder = if (colorsObj != null && colorsObj.has("folderBorder") && !colorsObj.isNull("folderBorder")) {
            parseColorSource(colorsObj.opt("folderBorder"), "colors.folderBorder", issues)
        } else {
            null
        }
        val optionalGlassBorder = if (colorsObj != null && colorsObj.has("glassBorder") && !colorsObj.isNull("glassBorder")) {
            parseColorSource(colorsObj.opt("glassBorder"), "colors.glassBorder", issues)
        } else {
            null
        }
        val optionalAppBarTint = if (colorsObj != null && colorsObj.has("appBarTint") && !colorsObj.isNull("appBarTint")) {
            parseColorSource(colorsObj.opt("appBarTint"), "colors.appBarTint", issues)
        } else {
            null
        }
        val colors = ThemeColorsSpec(
            accent = parseColorSource(colorsObj?.opt("accent"), "colors.accent", issues),
            surface = parseColorSource(colorsObj?.opt("surface"), "colors.surface", issues),
            text = parseColorSource(colorsObj?.opt("text"), "colors.text", issues),
            scrim = parseColorSource(colorsObj?.opt("scrim"), "colors.scrim", issues),
            folderBorder = optionalFolderBorder,
            glassBorder = optionalGlassBorder,
            appBarTint = optionalAppBarTint
        )

        val transObj = readSectionObject(root, "transparency", issues)
        if (transObj != null) {
            checkUnknownKeys(transObj, "transparency", KNOWN_TRANSPARENCY_KEYS, issues)
        }
        val optionalWidgetsTrans = if (transObj != null && transObj.has("widgets") && !transObj.isNull("widgets")) {
            readClampedFloat(transObj, "transparency.widgets", "widgets", 0.20f, 0f, 1f, issues)
        } else {
            null
        }
        val transparency = ThemeTransparencySpec(
            dock = readClampedFloat(transObj, "transparency.dock", "dock", 0.18f, 0f, 1f, issues),
            drawer = readClampedFloat(transObj, "transparency.drawer", "drawer", 0.24f, 0f, 1f, issues),
            settings = readClampedFloat(transObj, "transparency.settings", "settings", 0.16f, 0f, 1f, issues),
            folders = readClampedFloat(transObj, "transparency.folders", "folders", 0.20f, 0f, 1f, issues),
            widgets = optionalWidgetsTrans
        )

        val blurObj = readSectionObject(root, "blur", issues)
        if (blurObj != null) {
            checkUnknownKeys(blurObj, "blur", KNOWN_BLUR_KEYS, issues)
        }
        val blurEnabled = readBoolean(blurObj, "blur.enabled", "enabled", true, issues)
        val blur = ThemeBlurSpec(
            enabled = blurEnabled,
            maxRadiusPx = readClampedInt(blurObj, "blur.maxRadiusPx", "maxRadiusPx", 56, 0, MAX_BLUR_RADIUS_PX, issues)
        )

        val shapesObj = readSectionObject(root, "shapes", issues)
        if (shapesObj != null) {
            checkUnknownKeys(shapesObj, "shapes", KNOWN_SHAPE_KEYS, issues)
        }
        val floatingFolderRadius = if (shapesObj != null &&
            shapesObj.has("floatingFolderCornerRadiusDp") &&
            !shapesObj.isNull("floatingFolderCornerRadiusDp")
        ) {
            readClampedFloat(
                shapesObj,
                "shapes.floatingFolderCornerRadiusDp",
                "floatingFolderCornerRadiusDp",
                24f,
                0f,
                MAX_CONTAINER_RADIUS_DP,
                issues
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
                "shapes.widgetCornerRadiusDp",
                "widgetCornerRadiusDp",
                24f,
                0f,
                MAX_CONTAINER_RADIUS_DP,
                issues
            )
        } else {
            null
        }
        val appBarRadius = if (shapesObj != null &&
            shapesObj.has("appBarCornerRadiusDp") &&
            !shapesObj.isNull("appBarCornerRadiusDp")
        ) {
            readClampedFloat(
                shapesObj,
                "shapes.appBarCornerRadiusDp",
                "appBarCornerRadiusDp",
                24f,
                0f,
                MAX_CONTAINER_RADIUS_DP,
                issues
            )
        } else {
            null
        }
        val shapes = ThemeShapesSpec(
            iconCornerRadiusDp = readClampedFloat(
                shapesObj, "shapes.iconCornerRadiusDp", "iconCornerRadiusDp", 14f, 0f, MAX_ICON_RADIUS_DP, issues
            ),
            folderCornerRadiusDp = readClampedFloat(
                shapesObj, "shapes.folderCornerRadiusDp", "folderCornerRadiusDp", 24f, 0f, MAX_CONTAINER_RADIUS_DP, issues
            ),
            dockCornerRadiusDp = readClampedFloat(
                shapesObj, "shapes.dockCornerRadiusDp", "dockCornerRadiusDp", 26f, 0f, MAX_CONTAINER_RADIUS_DP, issues
            ),
            floatingFolderCornerRadiusDp = floatingFolderRadius,
            widgetCornerRadiusDp = widgetRadius,
            appBarCornerRadiusDp = appBarRadius,
            folderBorderWidthDp = readClampedFloat(
                shapesObj, "shapes.folderBorderWidthDp", "folderBorderWidthDp", 1.2f, 0f, MAX_BORDER_WIDTH_DP, issues
            ),
            glassBorderWidthDp = readClampedFloat(
                shapesObj, "shapes.glassBorderWidthDp", "glassBorderWidthDp", 1.25f, 0f, MAX_BORDER_WIDTH_DP, issues
            ),
            glassGlow = readClampedFloat(
                shapesObj, "shapes.glassGlow", "glassGlow", 0.55f, 0f, 1f, issues
            ),
            glassShadowAlpha = readClampedFloat(
                shapesObj, "shapes.glassShadowAlpha", "glassShadowAlpha", 0.26f, 0f, 1f, issues
            )
        )

        val widgetsObj = readSectionObject(root, "widgets", issues)
        if (widgetsObj != null) {
            checkUnknownKeys(widgetsObj, "widgets", KNOWN_WIDGET_KEYS, issues)
        }
        val rawWidgetStyleFromObj = widgetsObj?.optNullableString("style")
        val rawWidgetStyleFromRoot = root.optNullableString("widgetStyle")
        val widgetFieldName = if (rawWidgetStyleFromObj != null) "widgets.style" else "widgetStyle"
        val rawWidgetStyle = (rawWidgetStyleFromObj ?: rawWidgetStyleFromRoot)?.lowercase(Locale.US)
        val widgetStyle = when (rawWidgetStyle) {
            null, ThemeWidgetsSpec.STYLE_GLASS -> ThemeWidgetsSpec.STYLE_GLASS
            ThemeWidgetsSpec.STYLE_SOLID -> ThemeWidgetsSpec.STYLE_SOLID
            ThemeWidgetsSpec.STYLE_MINIMAL -> ThemeWidgetsSpec.STYLE_MINIMAL
            else -> {
                issues.add(
                    ThemeValidationIssue(
                        severity = ValidationSeverity.WARNING,
                        field = widgetFieldName,
                        receivedValue = rawWidgetStyle,
                        problem = "Estilo de widgets desconocido; se usará '${ThemeWidgetsSpec.STYLE_GLASS}'.",
                        allowedRange = "\"glass\", \"solid\", \"minimal\"",
                        relatedFile = "theme.json"
                    )
                )
                ThemeWidgetsSpec.STYLE_GLASS
            }
        }
        val widgetsSpec = ThemeWidgetsSpec(style = widgetStyle)

        val typoObj = readSectionObject(root, "typography", issues)
        if (typoObj != null) {
            checkUnknownKeys(typoObj, "typography", KNOWN_TYPO_KEYS, issues)
        }
        val fontPath = validateAssetPath(
            rawPath = typoObj?.optNullableString("fontFile"),
            allowedExtensions = ALLOWED_FONT_EXTS,
            fieldName = "typography.fontFile",
            issues = issues
        )
        val typography = ThemeTypographySpec(
            fontFile = fontPath,
            textScale = readClampedFloat(
                typoObj, "typography.textScale", "textScale", 1.0f, MIN_TEXT_SCALE, MAX_TEXT_SCALE, issues
            )
        )

        val animObj = readSectionObject(root, "animations", issues)
        if (animObj != null) {
            checkUnknownKeys(animObj, "animations", KNOWN_ANIM_KEYS, issues)
        }
        val animProfile = parsePerformanceProfile(animObj?.optNullableString("profile"), issues)
        val rawFolderStyle = animObj?.optNullableString("folderOpenStyle")?.lowercase(Locale.US)
        val folderStyle = when (rawFolderStyle) {
            null, ThemeAnimationsSpec.STYLE_EXPAND -> ThemeAnimationsSpec.STYLE_EXPAND
            ThemeAnimationsSpec.STYLE_SPRING -> ThemeAnimationsSpec.STYLE_SPRING
            ThemeAnimationsSpec.STYLE_FADE -> ThemeAnimationsSpec.STYLE_FADE
            else -> {
                issues.add(
                    ThemeValidationIssue(
                        severity = ValidationSeverity.WARNING,
                        field = "animations.folderOpenStyle",
                        receivedValue = rawFolderStyle,
                        problem = "Estilo de apertura de carpeta desconocido; se usará '${ThemeAnimationsSpec.STYLE_EXPAND}'.",
                        allowedRange = "\"expand\", \"spring\", \"fade\"",
                        relatedFile = "theme.json"
                    )
                )
                ThemeAnimationsSpec.STYLE_EXPAND
            }
        }
        val optionalFolderOpenDuration = if (animObj != null &&
            animObj.has("folderOpenDurationMs") &&
            !animObj.isNull("folderOpenDurationMs")
        ) {
            readClampedInt(
                animObj,
                "animations.folderOpenDurationMs",
                "folderOpenDurationMs",
                190,
                0,
                MAX_ANIM_DURATION_MS,
                issues
            )
        } else {
            null
        }
        val animations = ThemeAnimationsSpec(
            profile = animProfile,
            drawerDurationMs = readClampedInt(
                animObj, "animations.drawerDurationMs", "drawerDurationMs", 220, 0, MAX_ANIM_DURATION_MS, issues
            ),
            folderDurationMs = readClampedInt(
                animObj, "animations.folderDurationMs", "folderDurationMs", 190, 0, MAX_ANIM_DURATION_MS, issues
            ),
            launchDurationMs = readClampedInt(
                animObj, "animations.launchDurationMs", "launchDurationMs", 200, 0, MAX_ANIM_DURATION_MS, issues
            ),
            folderOpenStyle = folderStyle,
            folderOpenDurationMs = optionalFolderOpenDuration
        )

        val bgObj = readSectionObject(root, "background", issues)
        if (bgObj != null) {
            checkUnknownKeys(bgObj, "background", KNOWN_BG_KEYS, issues)
        }
        val bgImage = validateAssetPath(
            rawPath = bgObj?.optNullableString("imageFile"),
            allowedExtensions = ALLOWED_IMAGE_EXTS,
            fieldName = "background.imageFile",
            issues = issues
        )
        val rawScaleType = bgObj?.optNullableString("scaleType")
        val scaleType = when (rawScaleType) {
            null, ThemeBackgroundSpec.SCALE_CENTER_CROP -> ThemeBackgroundSpec.SCALE_CENTER_CROP
            ThemeBackgroundSpec.SCALE_FIT_CENTER -> ThemeBackgroundSpec.SCALE_FIT_CENTER
            else -> {
                issues.add(
                    ThemeValidationIssue(
                        severity = ValidationSeverity.WARNING,
                        field = "background.scaleType",
                        receivedValue = rawScaleType,
                        problem = "Escalado de fondo desconocido; se usará '${ThemeBackgroundSpec.SCALE_CENTER_CROP}'.",
                        allowedRange = "\"centerCrop\", \"fitCenter\"",
                        relatedFile = "theme.json"
                    )
                )
                ThemeBackgroundSpec.SCALE_CENTER_CROP
            }
        }
        val focusX = readClampedFloat(
            bgObj, "background.focusX", "focusX", 0.5f, 0f, 1f, issues
        )
        val focusY = readClampedFloat(
            bgObj, "background.focusY", "focusY", 0.5f, 0f, 1f, issues
        )
        val background = ThemeBackgroundSpec(
            imageFile = bgImage,
            scaleType = scaleType,
            focusX = focusX,
            focusY = focusY
        )

        val iconsObj = readSectionObject(root, "icons", issues)
        if (iconsObj != null) {
            checkUnknownKeys(iconsObj, "icons", KNOWN_ICONS_KEYS, issues)
        }
        val iconsSpec = ThemeIconsSpec(
            glassGrain = readClampedFloat(
                iconsObj,
                "icons.glassGrain",
                "glassGrain",
                DEFAULT_GLASS_GRAIN,
                MIN_GLASS_GRAIN,
                MAX_GLASS_GRAIN,
                issues
            )
        )

        val hasBlockingErrors = issues.any { it.severity == ValidationSeverity.ERROR }
        val spec = if (hasBlockingErrors) {
            null
        } else {
            FrostThemeSpec(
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
                background = background,
                icons = iconsSpec
            )
        }
        return ThemeValidationReport(sourceName = sourceName, issues = issues, spec = spec)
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
                spec.colors.appBarTint?.let { put("appBarTint", encodeColorSource(it)) }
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
                spec.shapes.appBarCornerRadiusDp?.let {
                    put("appBarCornerRadiusDp", it.toDouble())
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
                if (spec.background.focusX != 0.5f) {
                    put("focusX", spec.background.focusX.toDouble())
                }
                if (spec.background.focusY != 0.5f) {
                    put("focusY", spec.background.focusY.toDouble())
                }
            }
        )

        root.put(
            "icons",
            JSONObject().apply {
                put("glassGrain", spec.icons.glassGrain.toDouble())
            }
        )
        return root.toString(2)
    }

    fun sanitizeId(raw: String): String {
        val cleaned = raw.lowercase(Locale.US)
            .replace(Regex("[^a-z0-9_-]+"), "_")
            .trim('_')
            .take(MAX_ID_LENGTH)
        return cleaned.ifEmpty { "custom_theme" }
    }

    fun sanitizeAssetPath(
        rawPath: String?,
        allowedExtensions: Set<String>,
        fieldName: String
    ): String? {
        val issues = mutableListOf<ThemeValidationIssue>()
        val result = validateAssetPath(rawPath, allowedExtensions, fieldName, issues)
        val firstError = issues.firstOrNull { it.severity == ValidationSeverity.ERROR }
        if (firstError != null) {
            throw IllegalArgumentException("${firstError.field}: ${firstError.problem}")
        }
        return result
    }

    private fun validateAssetPath(
        rawPath: String?,
        allowedExtensions: Set<String>,
        fieldName: String,
        issues: MutableList<ThemeValidationIssue>
    ): String? {
        val trimmed = rawPath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.contains("..") ||
            trimmed.startsWith("/") ||
            trimmed.contains("\\") ||
            trimmed.any { it.isISOControl() }
        ) {
            issues.add(
                ThemeValidationIssue(
                    severity = ValidationSeverity.ERROR,
                    field = fieldName,
                    receivedValue = trimmed,
                    problem = "Ruta no segura (contiene '..' , '/' inicial, '\\' o caracteres de control).",
                    allowedRange = "Ruta relativa segura dentro del ZIP (p. ej. 'background.webp' o 'fonts/fuente.ttf')",
                    relatedFile = trimmed
                )
            )
            return null
        }
        val ext = trimmed.substringAfterLast('.', "").lowercase(Locale.US)
        if (!allowedExtensions.contains(ext)) {
            val allowedStr = allowedExtensions.joinToString(", ") { ".$it" }
            issues.add(
                ThemeValidationIssue(
                    severity = ValidationSeverity.ERROR,
                    field = fieldName,
                    receivedValue = trimmed,
                    problem = "Extensión '.$ext' no permitida.",
                    allowedRange = allowedStr,
                    relatedFile = trimmed
                )
            )
            return null
        }
        return trimmed
    }

    private fun checkUnknownKeys(
        obj: JSONObject,
        prefix: String?,
        knownKeys: Set<String>,
        issues: MutableList<ThemeValidationIssue>
    ) {
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (!knownKeys.contains(key)) {
                val fullField = if (prefix == null) key else "$prefix.$key"
                val previewVal = obj.opt(key)?.toString()?.take(80) ?: "null"
                issues.add(
                    ThemeValidationIssue(
                        severity = ValidationSeverity.WARNING,
                        field = fullField,
                        receivedValue = previewVal,
                        problem = "Campo desconocido; se ignora para mantener compatibilidad.",
                        allowedRange = "Campos definidos en schemaVersion $CURRENT_SCHEMA_VERSION",
                        relatedFile = "theme.json"
                    )
                )
            }
        }
    }

    private fun readSectionObject(
        root: JSONObject,
        key: String,
        issues: MutableList<ThemeValidationIssue>
    ): JSONObject? {
        if (!root.has(key) || root.isNull(key)) return null
        val raw = root.opt(key)
        if (raw is JSONObject) return raw
        issues.add(
            ThemeValidationIssue(
                severity = ValidationSeverity.WARNING,
                field = key,
                receivedValue = raw?.toString()?.take(60) ?: "null",
                problem = "Se esperaba un objeto JSON; se usarán los valores predeterminados de '$key'.",
                allowedRange = "Objeto JSON { ... }",
                relatedFile = "theme.json"
            )
        )
        return null
    }

    private fun parseMode(raw: String?, issues: MutableList<ThemeValidationIssue>): ThemeMode {
        if (raw.isNullOrBlank()) return ThemeMode.SYSTEM
        return when (raw.trim().lowercase(Locale.US)) {
            "light", "claro" -> ThemeMode.LIGHT
            "dark", "oscuro" -> ThemeMode.DARK
            "auto", "system", "automatico", "automático" -> ThemeMode.SYSTEM
            else -> {
                issues.add(
                    ThemeValidationIssue(
                        severity = ValidationSeverity.WARNING,
                        field = "mode",
                        receivedValue = raw,
                        problem = "Modo desconocido; se usará 'auto'.",
                        allowedRange = "\"light\", \"dark\", \"auto\"",
                        relatedFile = "theme.json"
                    )
                )
                ThemeMode.SYSTEM
            }
        }
    }

    private fun parsePerformanceProfile(
        raw: String?,
        issues: MutableList<ThemeValidationIssue>
    ): PerformanceProfile {
        val normalized = raw?.trim()?.lowercase(Locale.US).orEmpty()
        return when (normalized) {
            "", "balanced", "equilibrado" -> PerformanceProfile.BALANCED
            "light", "ligero" -> PerformanceProfile.LIGHT
            "full", "completo" -> PerformanceProfile.FULL
            else -> {
                issues.add(
                    ThemeValidationIssue(
                        severity = ValidationSeverity.WARNING,
                        field = "animations.profile",
                        receivedValue = raw.orEmpty(),
                        problem = "Perfil desconocido; se usará 'balanced'.",
                        allowedRange = "\"light\", \"balanced\", \"full\"",
                        relatedFile = "theme.json"
                    )
                )
                PerformanceProfile.BALANCED
            }
        }
    }

    private fun parseColorSource(
        raw: Any?,
        fieldName: String,
        issues: MutableList<ThemeValidationIssue>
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
            issues.add(
                ThemeValidationIssue(
                    severity = ValidationSeverity.WARNING,
                    field = fieldName,
                    receivedValue = s,
                    problem = "Color inválido; se usará 'wallpaper'.",
                    allowedRange = "\"wallpaper\", #RRGGBB o #AARRGGBB",
                    relatedFile = "theme.json"
                )
            )
            ThemeColorSource.Wallpaper
        }
    }

    private fun encodeColorSource(source: ThemeColorSource): String = when (source) {
        ThemeColorSource.Wallpaper -> "wallpaper"
        is ThemeColorSource.Fixed -> String.format(Locale.US, "#%08X", source.argb)
    }

    private fun readBoolean(
        obj: JSONObject?,
        fullField: String,
        key: String,
        defaultVal: Boolean,
        issues: MutableList<ThemeValidationIssue>
    ): Boolean {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return defaultVal
        val raw = obj.opt(key)
        return when (raw) {
            is Boolean -> raw
            else -> {
                issues.add(
                    ThemeValidationIssue(
                        severity = ValidationSeverity.WARNING,
                        field = fullField,
                        receivedValue = raw?.toString() ?: "null",
                        problem = "Valor booleano inválido; se usará $defaultVal.",
                        allowedRange = "true o false",
                        relatedFile = "theme.json"
                    )
                )
                defaultVal
            }
        }
    }

    private fun readClampedFloat(
        obj: JSONObject?,
        fullField: String,
        key: String,
        defaultVal: Float,
        minVal: Float,
        maxVal: Float,
        issues: MutableList<ThemeValidationIssue>
    ): Float {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return defaultVal
        val rawObj = obj.opt(key)
        val rawDouble = when (rawObj) {
            is Number -> rawObj.toDouble()
            is String -> rawObj.toDoubleOrNull()
            else -> null
        }
        if (rawDouble == null || rawDouble.isNaN() || rawDouble.isInfinite()) {
            issues.add(
                ThemeValidationIssue(
                    severity = ValidationSeverity.WARNING,
                    field = fullField,
                    receivedValue = rawObj?.toString() ?: "null",
                    problem = "Valor no numérico; se usará $defaultVal.",
                    allowedRange = "entre $minVal y $maxVal",
                    relatedFile = "theme.json"
                )
            )
            return defaultVal
        }
        val f = rawDouble.toFloat()
        val clamped = f.coerceIn(minVal, maxVal)
        if (clamped != f) {
            val problemText = if (f > maxVal) {
                "Supera el límite permitido; se ajustó a $maxVal."
            } else {
                "Está por debajo del mínimo permitido; se ajustó a $minVal."
            }
            issues.add(
                ThemeValidationIssue(
                    severity = ValidationSeverity.WARNING,
                    field = fullField,
                    receivedValue = rawObj.toString(),
                    problem = problemText,
                    allowedRange = "entre $minVal y $maxVal",
                    relatedFile = "theme.json"
                )
            )
        }
        return clamped
    }

    private fun readClampedInt(
        obj: JSONObject?,
        fullField: String,
        key: String,
        defaultVal: Int,
        minVal: Int,
        maxVal: Int,
        issues: MutableList<ThemeValidationIssue>
    ): Int {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return defaultVal
        val rawObj = obj.opt(key)
        val rawNum = when (rawObj) {
            is Int -> rawObj
            is Long -> rawObj.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
            is Number -> rawObj.toDouble().toInt()
            is String -> rawObj.toIntOrNull()
            else -> null
        }
        if (rawNum == null) {
            issues.add(
                ThemeValidationIssue(
                    severity = ValidationSeverity.WARNING,
                    field = fullField,
                    receivedValue = rawObj?.toString() ?: "null",
                    problem = "Valor entero inválido; se usará $defaultVal.",
                    allowedRange = "entre $minVal y $maxVal",
                    relatedFile = "theme.json"
                )
            )
            return defaultVal
        }
        val clamped = rawNum.coerceIn(minVal, maxVal)
        if (clamped != rawNum) {
            val problemText = if (rawNum > maxVal) {
                "Supera el límite permitido; se ajustó a $maxVal."
            } else {
                "Está por debajo del mínimo permitido; se ajustó a $minVal."
            }
            issues.add(
                ThemeValidationIssue(
                    severity = ValidationSeverity.WARNING,
                    field = fullField,
                    receivedValue = rawObj.toString(),
                    problem = problemText,
                    allowedRange = "entre $minVal y $maxVal",
                    relatedFile = "theme.json"
                )
            )
        }
        return clamped
    }

    private fun JSONObject.optNullableString(key: String): String? {
        if (!has(key) || isNull(key)) return null
        val s = optString(key, "").trim()
        return if (s.isEmpty() || s.equals("null", ignoreCase = true)) null else s
    }
}
