package com.example.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.view.WindowManager
import com.example.crash.CrashReporter
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class StagedThemePreview(
    val stagingDir: File,
    val spec: FrostThemeSpec,
    val warnings: List<String>,
    val backgroundBitmap: Bitmap?,
    val typeface: Typeface?,
    val totalZipBytes: Long,
    val validationReport: ThemeValidationReport? = null
)

/**
 * Empaquetador, validador y exportador seguro de temas ZIP / JSON (solo datos, nunca código).
 */
object ThemePackageManager {

    const val MAX_ZIP_BYTES = 24L * 1024L * 1024L // 24 MB máx. descomprimido por ZIP
    const val MAX_ZIP_ENTRIES = 24
    const val MAX_THEME_JSON_BYTES = 128 * 1024 // 128 KB
    const val MAX_IMAGE_FILE_BYTES = 20L * 1024L * 1024L // 20 MB archivo imagen origen
    const val MAX_FONT_FILE_BYTES = 2L * 1024L * 1024L // 2 MB fuente ttf/otf
    const val MAX_DECODED_BG_MEMORY_BYTES = 16L * 1024L * 1024L // 16 MB presupuesto RAM (1 imagen ARGB_8888 de pantalla)
    const val MAX_BG_DIMENSION_PX = 2880
    const val MIN_TARGET_BG_DIMENSION_PX = 480
    const val BG_TARGET_MARGIN_RATIO = 1.10f
    const val MAX_IMAGE_SOURCE_DIM_PX = 16384
    const val MAX_IMAGE_SOURCE_MEGAPIXELS = 120_000_000L // 120 MP
    const val DAILY_BG_WEBP_QUALITY = 92
    const val OPTIMIZED_BG_FILENAME = "background.webp"

    private val ALLOWED_EXTENSIONS = setOf("json", "webp", "png", "jpg", "jpeg", "ttf", "otf")

    data class BackgroundBoundsInfo(
        val width: Int,
        val height: Int,
        val pixelCount: Long
    )

    fun inspectAndStageZip(
        context: Context,
        uri: Uri,
        onProgress: ((String) -> Unit)? = null
    ): Result<StagedThemePreview> {
        val sourceName = uri.lastPathSegment ?: "tema.zip"
        onProgress?.invoke("Abriendo paquete del tema…")
        val stream = try {
            context.contentResolver.openInputStream(uri)
        } catch (t: Throwable) {
            return failureWithSingleIssue(
                sourceName = sourceName,
                field = "zip",
                receivedValue = sourceName,
                problem = "No se pudo abrir el archivo: ${t.message}",
                allowedRange = "Archivo .zip legible desde almacenamiento",
                relatedFile = sourceName,
                cause = t
            )
        } ?: return failureWithSingleIssue(
            sourceName = sourceName,
            field = "zip",
            receivedValue = sourceName,
            problem = "No se pudo leer el archivo seleccionado.",
            allowedRange = "Archivo .zip válido",
            relatedFile = sourceName
        )

        return stream.use { inspectAndStageStream(context, it, uri.lastPathSegment, onProgress) }
    }

    fun inspectAndStageStream(
        context: Context,
        inputStream: InputStream,
        hintName: String? = null,
        onProgress: ((String) -> Unit)? = null
    ): Result<StagedThemePreview> {
        val sourceName = hintName ?: "tema.zip"
        onProgress?.invoke("Extrayendo archivos del tema…")
        val stagingRoot = File(context.cacheDir, "theme_staging_${UUID.randomUUID().toString().take(8)}")
        if (!stagingRoot.mkdirs()) {
            return failureWithSingleIssue(
                sourceName = sourceName,
                field = "staging",
                receivedValue = stagingRoot.name,
                problem = "No se pudo preparar directorio temporal.",
                allowedRange = "Espacio libre en caché interna",
                relatedFile = null
            )
        }

        try {
            val canonicalRoot = stagingRoot.canonicalPath
            var totalUncompressedBytes = 0L
            var entryCount = 0
            var themeJsonText: String? = null
            val extractedFiles = HashMap<String, File>()

            val buffer = ByteArray(16 * 1024)
            ZipInputStream(inputStream.buffered()).use { zis ->
                while (true) {
                    val entry: ZipEntry = zis.nextEntry ?: break
                    if (entry.isDirectory) {
                        zis.closeEntry()
                        continue
                    }

                    entryCount++
                    if (entryCount > MAX_ZIP_ENTRIES) {
                        throw ThemeValidationException(
                            ThemeValidationReport(
                                sourceName = sourceName,
                                issues = listOf(
                                    ThemeValidationIssue(
                                        severity = ValidationSeverity.ERROR,
                                        field = "zip.entries",
                                        receivedValue = "$entryCount archivos",
                                        problem = "El paquete ZIP supera el límite máximo de entradas permitidas.",
                                        allowedRange = "entre 1 y $MAX_ZIP_ENTRIES archivos",
                                        relatedFile = entry.name
                                    )
                                )
                            )
                        )
                    }

                    val rawEntryName = entry.name
                    val normalizedName = rawEntryName.replace('\\', '/').trimStart('/')
                    if (normalizedName.isEmpty() ||
                        normalizedName.contains("..") ||
                        rawEntryName.startsWith("/") ||
                        rawEntryName.contains("\\") ||
                        normalizedName.any { it.isISOControl() }
                    ) {
                        throw ThemeValidationException(
                            ThemeValidationReport(
                                sourceName = sourceName,
                                issues = listOf(
                                    ThemeValidationIssue(
                                        severity = ValidationSeverity.ERROR,
                                        field = "zip.entry",
                                        receivedValue = rawEntryName,
                                        problem = "Ruta insegura dentro del ZIP (posible Zip Slip / path traversal).",
                                        allowedRange = "Rutas relativas simples sin '..', '/' inicial ni '\\'",
                                        relatedFile = rawEntryName
                                    )
                                )
                            )
                        )
                    }

                    val ext = normalizedName.substringAfterLast('.', "").lowercase(Locale.US)
                    if (!ALLOWED_EXTENSIONS.contains(ext)) {
                        if (normalizedName.startsWith("__MACOSX/") || normalizedName.endsWith(".DS_Store")) {
                            zis.closeEntry()
                            continue
                        }
                        throw ThemeValidationException(
                            ThemeValidationReport(
                                sourceName = sourceName,
                                issues = listOf(
                                    ThemeValidationIssue(
                                        severity = ValidationSeverity.ERROR,
                                        field = "zip.entry",
                                        receivedValue = normalizedName,
                                        problem = "Tipo de archivo no permitido (los temas solo pueden contener datos, nunca código ni ejecutables).",
                                        allowedRange = "theme.json, .webp, .png, .jpg, .jpeg, .ttf, .otf",
                                        relatedFile = normalizedName
                                    )
                                )
                            )
                        )
                    }

                    if (ext == "json" && normalizedName != "theme.json") {
                        zis.closeEntry()
                        continue
                    }

                    val maxEntryLimit: Long = when (ext) {
                        "json" -> MAX_THEME_JSON_BYTES.toLong()
                        "ttf", "otf" -> MAX_FONT_FILE_BYTES
                        else -> MAX_IMAGE_FILE_BYTES
                    }
                    val maxLabel = formatBytesLimit(maxEntryLimit)

                    // Comprobar tamaño declarado antes de extraer cuando esté presente en cabecera ZIP
                    val declaredSize = entry.size
                    if (declaredSize > maxEntryLimit) {
                        throw ThemeValidationException(
                            ThemeValidationReport(
                                sourceName = sourceName,
                                issues = listOf(
                                    ThemeValidationIssue(
                                        severity = ValidationSeverity.ERROR,
                                        field = "zip.entrySize",
                                        receivedValue = formatBytesLimit(declaredSize),
                                        problem = "El archivo supera el tamaño máximo permitido antes de extraer.",
                                        allowedRange = "máx. $maxLabel",
                                        relatedFile = normalizedName
                                    )
                                )
                            )
                        )
                    }
                    if (declaredSize > 0L && totalUncompressedBytes + declaredSize > MAX_ZIP_BYTES) {
                        throw ThemeValidationException(
                            ThemeValidationReport(
                                sourceName = sourceName,
                                issues = listOf(
                                    ThemeValidationIssue(
                                        severity = ValidationSeverity.ERROR,
                                        field = "zip.totalSize",
                                        receivedValue = formatBytesLimit(totalUncompressedBytes + declaredSize),
                                        problem = "El tamaño total descomprimido supera el límite del paquete.",
                                        allowedRange = "máx. ${formatBytesLimit(MAX_ZIP_BYTES)}",
                                        relatedFile = normalizedName
                                    )
                                )
                            )
                        )
                    }

                    if (normalizedName == "theme.json") {
                        val baos = ByteArrayOutputStream()
                        var entryRead = 0L
                        while (true) {
                            val n = zis.read(buffer)
                            if (n <= 0) break
                            entryRead += n
                            totalUncompressedBytes += n
                            if (entryRead > maxEntryLimit) {
                                throw ThemeValidationException(
                                    ThemeValidationReport(
                                        sourceName = sourceName,
                                        issues = listOf(
                                            ThemeValidationIssue(
                                                severity = ValidationSeverity.ERROR,
                                                field = "theme.json",
                                                receivedValue = formatBytesLimit(entryRead),
                                                problem = "theme.json supera el límite máximo permitido.",
                                                allowedRange = "máx. $maxLabel",
                                                relatedFile = "theme.json"
                                            )
                                        )
                                    )
                                )
                            }
                            if (totalUncompressedBytes > MAX_ZIP_BYTES) {
                                throw ThemeValidationException(
                                    ThemeValidationReport(
                                        sourceName = sourceName,
                                        issues = listOf(
                                            ThemeValidationIssue(
                                                severity = ValidationSeverity.ERROR,
                                                field = "zip.totalSize",
                                                receivedValue = formatBytesLimit(totalUncompressedBytes),
                                                problem = "El paquete ZIP descomprimido excede el máximo permitido.",
                                                allowedRange = "máx. ${formatBytesLimit(MAX_ZIP_BYTES)}",
                                                relatedFile = "theme.json"
                                            )
                                        )
                                    )
                                )
                            }
                            baos.write(buffer, 0, n)
                        }
                        themeJsonText = baos.toString(StandardCharsets.UTF_8.name())
                    } else {
                        val targetFile = File(stagingRoot, normalizedName)
                        val canonicalTarget = targetFile.canonicalPath
                        if (!canonicalTarget.startsWith(canonicalRoot + File.separator)) {
                            throw ThemeValidationException(
                                ThemeValidationReport(
                                    sourceName = sourceName,
                                    issues = listOf(
                                        ThemeValidationIssue(
                                            severity = ValidationSeverity.ERROR,
                                            field = "zip.entry",
                                            receivedValue = normalizedName,
                                            problem = "La ruta resuelta escapa del directorio de destino (Zip Slip).",
                                            allowedRange = "Rutas relativas dentro del ZIP",
                                            relatedFile = normalizedName
                                        )
                                    )
                                )
                            )
                        }
                        targetFile.parentFile?.mkdirs()

                        var entryRead = 0L
                        FileOutputStream(targetFile).use { fos ->
                            while (true) {
                                val n = zis.read(buffer)
                                if (n <= 0) break
                                entryRead += n
                                totalUncompressedBytes += n
                                if (entryRead > maxEntryLimit) {
                                    throw ThemeValidationException(
                                        ThemeValidationReport(
                                            sourceName = sourceName,
                                            issues = listOf(
                                                ThemeValidationIssue(
                                                    severity = ValidationSeverity.ERROR,
                                                    field = "zip.entrySize",
                                                    receivedValue = formatBytesLimit(entryRead),
                                                    problem = "El archivo supera el tamaño máximo permitido para su tipo.",
                                                    allowedRange = "máx. $maxLabel",
                                                    relatedFile = normalizedName
                                                )
                                            )
                                        )
                                    )
                                }
                                if (totalUncompressedBytes > MAX_ZIP_BYTES) {
                                    throw ThemeValidationException(
                                        ThemeValidationReport(
                                            sourceName = sourceName,
                                            issues = listOf(
                                                ThemeValidationIssue(
                                                    severity = ValidationSeverity.ERROR,
                                                    field = "zip.totalSize",
                                                    receivedValue = formatBytesLimit(totalUncompressedBytes),
                                                    problem = "El paquete ZIP descomprimido excede el máximo permitido.",
                                                    allowedRange = "máx. ${formatBytesLimit(MAX_ZIP_BYTES)}",
                                                    relatedFile = normalizedName
                                                )
                                            )
                                        )
                                    )
                                }
                                fos.write(buffer, 0, n)
                            }
                        }
                        extractedFiles[normalizedName] = targetFile
                    }
                    zis.closeEntry()
                }
            }

            val rawJson = themeJsonText
                ?: throw ThemeValidationException(
                    ThemeValidationReport(
                        sourceName = sourceName,
                        issues = listOf(
                            ThemeValidationIssue(
                                severity = ValidationSeverity.ERROR,
                                field = "theme.json",
                                receivedValue = "(ausente)",
                                problem = "El archivo ZIP no contiene 'theme.json' en la raíz.",
                                allowedRange = "Archivo 'theme.json' obligatorio en la raíz del ZIP",
                                relatedFile = "theme.json"
                            )
                        )
                    )
                )

            val jsonReport = ThemeJsonCodec.validateAndParse(
                jsonString = rawJson,
                fallbackId = hintName,
                sourceName = sourceName
            )
            val initialSpec = jsonReport.spec
            if (!jsonReport.isValid || initialSpec == null) {
                throw ThemeValidationException(jsonReport)
            }
            var spec: FrostThemeSpec = initialSpec
            val extraIssues = mutableListOf<ThemeValidationIssue>()

            // Validar imagen de fondo si está declarada (bounds primero, luego decodificación reducida + WebP)
            var previewBg: Bitmap? = null
            spec.background.imageFile?.let { bgPath ->
                val bgFile = extractedFiles[bgPath]
                if (bgFile == null) {
                    extraIssues.add(
                        ThemeValidationIssue(
                            severity = ValidationSeverity.ERROR,
                            field = "background.imageFile",
                            receivedValue = bgPath,
                            problem = "La imagen de fondo declarada no existe dentro del ZIP.",
                            allowedRange = "Ruta existente en el ZIP o null",
                            relatedFile = bgPath
                        )
                    )
                } else {
                    onProgress?.invoke("Comprobando dimensiones de la imagen…")
                    val boundsResult = validateImageBounds(
                        file = bgFile,
                        sourceName = sourceName,
                        fieldName = "background.imageFile",
                        relatedFile = bgPath
                    )
                    boundsResult.onFailure { err ->
                        val valErr = err as? ThemeValidationException
                        if (valErr != null) {
                            extraIssues.addAll(valErr.report.blockingErrors)
                        } else {
                            extraIssues.add(
                                ThemeValidationIssue(
                                    severity = ValidationSeverity.ERROR,
                                    field = "background.imageFile",
                                    receivedValue = "$bgPath (${formatBytesLimit(bgFile.length())})",
                                    problem = err.message ?: "Imagen de fondo inválida.",
                                    allowedRange = "Imagen <= $MAX_IMAGE_SOURCE_DIM_PX px/lado y 120 MP",
                                    relatedFile = bgPath
                                )
                            )
                        }
                    }.onSuccess {
                        onProgress?.invoke("Optimizando fondo WebP a resolución de pantalla…")
                        val decoded = optimizeAndSaveBackgroundWebp(
                            sourceFile = bgFile,
                            stagingRoot = stagingRoot,
                            deleteSourceIfDifferent = true,
                            context = context,
                            preferHardwareResult = true
                        )
                        if (decoded == null) {
                            extraIssues.add(
                                ThemeValidationIssue(
                                    severity = ValidationSeverity.ERROR,
                                    field = "background.imageFile",
                                    receivedValue = "$bgPath (${formatBytesLimit(bgFile.length())})",
                                    problem = "No se pudo decodificar la imagen o excede el presupuesto de memoria.",
                                    allowedRange = "Imagen .webp/.png/.jpg/.jpeg válida <= ${formatBytesLimit(MAX_IMAGE_FILE_BYTES)}",
                                    relatedFile = bgPath
                                )
                            )
                        } else {
                            previewBg = decoded
                            spec = spec.copy(
                                background = spec.background.copy(imageFile = OPTIMIZED_BG_FILENAME)
                            )
                        }
                    }
                }
            }

            // Validar fuente si está declarada
            var previewTypeface: Typeface? = null
            spec.typography.fontFile?.let { fontPath ->
                onProgress?.invoke("Validando tipografía…")
                val fontFile = extractedFiles[fontPath]
                if (fontFile == null) {
                    extraIssues.add(
                        ThemeValidationIssue(
                            severity = ValidationSeverity.ERROR,
                            field = "typography.fontFile",
                            receivedValue = fontPath,
                            problem = "El archivo de fuente declarado no existe dentro del ZIP.",
                            allowedRange = "Ruta existente .ttf/.otf en el ZIP o null",
                            relatedFile = fontPath
                        )
                    )
                } else {
                    previewTypeface = loadTypefaceSafe(fontFile)
                    if (previewTypeface == null) {
                        extraIssues.add(
                            ThemeValidationIssue(
                                severity = ValidationSeverity.ERROR,
                                field = "typography.fontFile",
                                receivedValue = "$fontPath (${formatBytesLimit(fontFile.length())})",
                                problem = "El archivo de fuente es inválido o está corrupto.",
                                allowedRange = "Fuente .ttf o .otf válida <= ${formatBytesLimit(MAX_FONT_FILE_BYTES)}",
                                relatedFile = fontPath
                            )
                        )
                    }
                }
            }

            if (extraIssues.isNotEmpty()) {
                previewBg?.recycle()
                val combined = ThemeValidationReport(
                    sourceName = sourceName,
                    issues = jsonReport.issues + extraIssues,
                    spec = null
                )
                throw ThemeValidationException(combined)
            }

            val finalReport = ThemeValidationReport(
                sourceName = sourceName,
                issues = jsonReport.issues,
                spec = spec
            )

            File(stagingRoot, "theme.json").writeText(
                ThemeJsonCodec.toJson(spec),
                StandardCharsets.UTF_8
            )

            onProgress?.invoke("Preparando vista previa…")
            return Result.success(
                StagedThemePreview(
                    stagingDir = stagingRoot,
                    spec = spec,
                    warnings = finalReport.warnings.map { "${it.field}: ${it.problem}" },
                    backgroundBitmap = previewBg,
                    typeface = previewTypeface,
                    totalZipBytes = totalUncompressedBytes,
                    validationReport = finalReport
                )
            )
        } catch (t: Throwable) {
            stagingRoot.deleteRecursively()
            CrashReporter.recordAction("Error validando tema ZIP: ${t.message}")
            if (t is ThemeValidationException) {
                return Result.failure(t)
            }
            return failureWithSingleIssue(
                sourceName = sourceName,
                field = "zip",
                receivedValue = sourceName,
                problem = t.message ?: "Error al procesar el paquete ZIP.",
                allowedRange = "Archivo ZIP válido con theme.json en la raíz",
                relatedFile = sourceName,
                cause = t
            )
        }
    }

    /**
     * Valida y prepara un tema pegando el contenido JSON directamente, opcionalmente acompañado
     * de una imagen de fondo elegida aparte desde el selector de archivos.
     */
    fun inspectAndStageJson(
        context: Context,
        jsonText: String,
        optionalBackgroundUri: Uri? = null,
        hintName: String = "tema_pegado",
        onProgress: ((String) -> Unit)? = null
    ): Result<StagedThemePreview> {
        onProgress?.invoke("Validando theme.json…")
        val stagingRoot = File(context.cacheDir, "theme_staging_${UUID.randomUUID().toString().take(8)}")
        if (!stagingRoot.mkdirs()) {
            return failureWithSingleIssue(
                sourceName = "theme.json (pegado)",
                field = "staging",
                receivedValue = stagingRoot.name,
                problem = "No se pudo preparar el directorio temporal.",
                allowedRange = "Espacio libre en caché interna",
                relatedFile = null
            )
        }

        try {
            val rawBytes = jsonText.toByteArray(StandardCharsets.UTF_8)
            if (rawBytes.size > MAX_THEME_JSON_BYTES) {
                throw ThemeValidationException(
                    ThemeValidationReport(
                        sourceName = "JSON pegado",
                        issues = listOf(
                            ThemeValidationIssue(
                                severity = ValidationSeverity.ERROR,
                                field = "theme.json",
                                receivedValue = formatBytesLimit(rawBytes.size.toLong()),
                                problem = "El JSON pegado supera el tamaño máximo permitido.",
                                allowedRange = "máx. ${formatBytesLimit(MAX_THEME_JSON_BYTES.toLong())}",
                                relatedFile = "theme.json"
                            )
                        )
                    )
                )
            }

            val report = ThemeJsonCodec.validateAndParse(
                jsonString = jsonText,
                fallbackId = hintName,
                sourceName = "JSON pegado"
            )
            val parsedSpec = report.spec
            if (!report.isValid || parsedSpec == null) {
                throw ThemeValidationException(report)
            }

            var spec: FrostThemeSpec = parsedSpec
            val extraIssues = mutableListOf<ThemeValidationIssue>()
            var previewBg: Bitmap? = null

            if (optionalBackgroundUri != null) {
                val bgResult = stageExternalBackgroundImage(
                    context = context,
                    uri = optionalBackgroundUri,
                    stagingRoot = stagingRoot,
                    onProgress = onProgress
                )
                bgResult.onSuccess { (fileName, bmp) ->
                    spec = spec.copy(background = spec.background.copy(imageFile = fileName))
                    previewBg = bmp
                }.onFailure { err ->
                    val valErr = err as? ThemeValidationException
                    if (valErr != null) {
                        extraIssues.addAll(valErr.report.blockingErrors)
                    } else {
                        extraIssues.add(
                            ThemeValidationIssue(
                                severity = ValidationSeverity.ERROR,
                                field = "background.imageFile",
                                receivedValue = optionalBackgroundUri.lastPathSegment ?: "imagen",
                                problem = err.message ?: "Imagen de fondo inválida.",
                                allowedRange = "Imagen .webp/.png/.jpg/.jpeg <= ${formatBytesLimit(MAX_IMAGE_FILE_BYTES)}",
                                relatedFile = optionalBackgroundUri.lastPathSegment
                            )
                        )
                    }
                }
            } else if (!spec.background.imageFile.isNullOrBlank()) {
                extraIssues.add(
                    ThemeValidationIssue(
                        severity = ValidationSeverity.WARNING,
                        field = "background.imageFile",
                        receivedValue = spec.background.imageFile.orEmpty(),
                        problem = "Se indicó imagen en JSON sin adjuntarla aparte; se usará el fondo del sistema salvo que elijas una imagen.",
                        allowedRange = "null o elegir imagen aparte",
                        relatedFile = spec.background.imageFile
                    )
                )
                spec = spec.copy(background = spec.background.copy(imageFile = null))
            }

            if (!spec.typography.fontFile.isNullOrBlank()) {
                extraIssues.add(
                    ThemeValidationIssue(
                        severity = ValidationSeverity.WARNING,
                        field = "typography.fontFile",
                        receivedValue = spec.typography.fontFile.orEmpty(),
                        problem = "Las fuentes personalizadas requieren importación mediante paquete ZIP; se usará la fuente del sistema.",
                        allowedRange = "null o paquete ZIP con fuente incluida",
                        relatedFile = spec.typography.fontFile
                    )
                )
                spec = spec.copy(typography = spec.typography.copy(fontFile = null))
            }

            val finalReport = ThemeValidationReport(
                sourceName = "JSON pegado",
                issues = report.issues + extraIssues,
                spec = if (extraIssues.any { it.severity == ValidationSeverity.ERROR }) null else spec
            )
            if (!finalReport.isValid) {
                previewBg?.recycle()
                throw ThemeValidationException(finalReport)
            }

            val serialized = ThemeJsonCodec.toJson(spec)
            File(stagingRoot, "theme.json").writeText(serialized, StandardCharsets.UTF_8)

            return Result.success(
                StagedThemePreview(
                    stagingDir = stagingRoot,
                    spec = spec,
                    warnings = finalReport.warnings.map { "${it.field}: ${it.problem}" },
                    backgroundBitmap = previewBg,
                    typeface = null,
                    totalZipBytes = rawBytes.size.toLong(),
                    validationReport = finalReport
                )
            )
        } catch (t: Throwable) {
            stagingRoot.deleteRecursively()
            if (t is ThemeValidationException) return Result.failure(t)
            return failureWithSingleIssue(
                sourceName = "JSON pegado",
                field = "theme.json",
                receivedValue = "texto",
                problem = t.message ?: "Error al procesar el JSON.",
                allowedRange = "Objeto JSON válido",
                relatedFile = "theme.json",
                cause = t
            )
        }
    }

    /**
     * Permite elegir una imagen de fondo aparte y validarla con las mismas reglas antes de aplicarla
     * sobre el tema actual en una copia personalizada segura.
     */
    fun inspectAndStageBackgroundForSpec(
        context: Context,
        baseSpec: FrostThemeSpec,
        sourceDir: File?,
        backgroundUri: Uri,
        onProgress: ((String) -> Unit)? = null
    ): Result<StagedThemePreview> {
        val stagingRoot = File(context.cacheDir, "theme_staging_${UUID.randomUUID().toString().take(8)}")
        if (!stagingRoot.mkdirs()) {
            return failureWithSingleIssue(
                sourceName = "Imagen de fondo",
                field = "staging",
                receivedValue = stagingRoot.name,
                problem = "No se pudo preparar directorio temporal.",
                allowedRange = "Espacio libre en caché interna",
                relatedFile = null
            )
        }

        try {
            val (bgFileName, bmp) = stageExternalBackgroundImage(
                context = context,
                uri = backgroundUri,
                stagingRoot = stagingRoot,
                onProgress = onProgress
            ).getOrThrow()

            // Conservar fuente del tema origen si existía
            var typeface: Typeface? = null
            val fontRel = baseSpec.typography.fontFile
            if (!fontRel.isNullOrBlank() && sourceDir != null) {
                val srcFont = File(sourceDir, fontRel)
                if (srcFont.exists() && srcFont.isFile) {
                    val dstFont = File(stagingRoot, fontRel)
                    dstFont.parentFile?.mkdirs()
                    srcFont.copyTo(dstFont, overwrite = true)
                    typeface = loadTypefaceSafe(dstFont)
                }
            }

            val updatedId = ThemeJsonCodec.sanitizeId("${baseSpec.id}_bg")
            val updatedSpec = baseSpec.copy(
                id = updatedId,
                name = if (baseSpec.name.contains("(Fondo)")) baseSpec.name else "${baseSpec.name} (Fondo)".take(ThemeJsonCodec.MAX_NAME_LENGTH),
                background = baseSpec.background.copy(imageFile = bgFileName)
            )
            File(stagingRoot, "theme.json").writeText(
                ThemeJsonCodec.toJson(updatedSpec),
                StandardCharsets.UTF_8
            )
            val totalBytes = File(stagingRoot, bgFileName).length() +
                File(stagingRoot, "theme.json").length()
            val report = ThemeValidationReport(
                sourceName = bgFileName,
                issues = emptyList(),
                spec = updatedSpec
            )
            return Result.success(
                StagedThemePreview(
                    stagingDir = stagingRoot,
                    spec = updatedSpec,
                    warnings = emptyList(),
                    backgroundBitmap = bmp,
                    typeface = typeface,
                    totalZipBytes = totalBytes,
                    validationReport = report
                )
            )
        } catch (t: Throwable) {
            stagingRoot.deleteRecursively()
            if (t is ThemeValidationException) return Result.failure(t)
            return failureWithSingleIssue(
                sourceName = backgroundUri.lastPathSegment ?: "imagen",
                field = "background.imageFile",
                receivedValue = backgroundUri.lastPathSegment ?: "imagen",
                problem = t.message ?: "No se pudo validar la imagen seleccionada.",
                allowedRange = "Imagen .webp/.png/.jpg/.jpeg <= ${formatBytesLimit(MAX_IMAGE_FILE_BYTES)}",
                relatedFile = backgroundUri.lastPathSegment,
                cause = t
            )
        }
    }

    private fun stageExternalBackgroundImage(
        context: Context,
        uri: Uri,
        stagingRoot: File,
        onProgress: ((String) -> Unit)? = null
    ): Result<Pair<String, Bitmap>> {
        val rawName = uri.lastPathSegment?.substringAfterLast('/') ?: OPTIMIZED_BG_FILENAME
        val mime = context.contentResolver.getType(uri)?.lowercase(Locale.US)
        val ext = when {
            rawName.substringAfterLast('.', "").lowercase(Locale.US) in ThemeJsonCodec.ALLOWED_IMAGE_EXTS ->
                rawName.substringAfterLast('.', "").lowercase(Locale.US)
            mime == "image/webp" -> "webp"
            mime == "image/png" -> "png"
            mime == "image/jpeg" || mime == "image/jpg" -> "jpg"
            else -> ""
        }
        if (ext.isEmpty()) {
            return failureWithSingleIssue(
                sourceName = rawName,
                field = "background.imageFile",
                receivedValue = mime ?: rawName,
                problem = "Formato de imagen no compatible.",
                allowedRange = ".webp, .png, .jpg o .jpeg",
                relatedFile = rawName
            )
        }

        onProgress?.invoke("Copiando imagen seleccionada…")
        val rawTempFile = File(stagingRoot, "raw_bg_source.$ext")
        val stream = try {
            context.contentResolver.openInputStream(uri)
        } catch (t: Throwable) {
            return failureWithSingleIssue(
                sourceName = rawName,
                field = "background.imageFile",
                receivedValue = rawName,
                problem = "No se pudo abrir la imagen: ${t.message}",
                allowedRange = "Imagen legible <= ${formatBytesLimit(MAX_IMAGE_FILE_BYTES)}",
                relatedFile = rawName,
                cause = t
            )
        } ?: return failureWithSingleIssue(
            sourceName = rawName,
            field = "background.imageFile",
            receivedValue = rawName,
            problem = "No se pudo leer la imagen seleccionada.",
            allowedRange = "Imagen válida <= ${formatBytesLimit(MAX_IMAGE_FILE_BYTES)}",
            relatedFile = rawName
        )

        var totalBytes = 0L
        val buffer = ByteArray(64 * 1024)
        stream.use { input ->
            FileOutputStream(rawTempFile).use { fos ->
                while (true) {
                    val n = input.read(buffer)
                    if (n <= 0) break
                    totalBytes += n
                    if (totalBytes > MAX_IMAGE_FILE_BYTES) {
                        rawTempFile.delete()
                        return failureWithSingleIssue(
                            sourceName = rawName,
                            field = "background.imageFile",
                            receivedValue = formatBytesLimit(totalBytes),
                            problem = "La imagen supera el tamaño máximo permitido.",
                            allowedRange = "máx. ${formatBytesLimit(MAX_IMAGE_FILE_BYTES)}",
                            relatedFile = rawName
                        )
                    }
                    fos.write(buffer, 0, n)
                }
            }
        }

        onProgress?.invoke("Comprobando dimensiones de la imagen…")
        val boundsCheck = validateImageBounds(
            file = rawTempFile,
            sourceName = rawName,
            fieldName = "background.imageFile",
            relatedFile = rawName
        )
        if (boundsCheck.isFailure) {
            rawTempFile.delete()
            return Result.failure(boundsCheck.exceptionOrNull()!!)
        }

        onProgress?.invoke("Optimizando fondo WebP a resolución de pantalla…")
        val decoded = optimizeAndSaveBackgroundWebp(
            sourceFile = rawTempFile,
            stagingRoot = stagingRoot,
            deleteSourceIfDifferent = true,
            context = context,
            preferHardwareResult = true
        )
        if (decoded == null) {
            rawTempFile.delete()
            return failureWithSingleIssue(
                sourceName = rawName,
                field = "background.imageFile",
                receivedValue = "$rawName (${formatBytesLimit(totalBytes)})",
                problem = "No se pudo decodificar la imagen.",
                allowedRange = "Imagen .webp/.png/.jpg/.jpeg válida <= ${formatBytesLimit(MAX_IMAGE_FILE_BYTES)}",
                relatedFile = rawName
            )
        }
        onProgress?.invoke("Preparando vista previa…")
        return Result.success(OPTIMIZED_BG_FILENAME to decoded)
    }

    /**
     * Inspecciona únicamente cabecera/dimensiones (`inJustDecodeBounds = true`) sin reservar píxeles en RAM.
     */
    fun validateImageBounds(
        file: File,
        sourceName: String = file.name,
        fieldName: String = "background.imageFile",
        relatedFile: String? = file.name
    ): Result<BackgroundBoundsInfo> {
        if (!file.exists() || file.length() <= 0L) {
            return failureWithSingleIssue(
                sourceName = sourceName,
                field = fieldName,
                receivedValue = relatedFile ?: file.name,
                problem = "El archivo de imagen está vacío o no existe.",
                allowedRange = "Imagen válida <= ${formatBytesLimit(MAX_IMAGE_FILE_BYTES)}",
                relatedFile = relatedFile
            )
        }
        if (file.length() > MAX_IMAGE_FILE_BYTES) {
            return failureWithSingleIssue(
                sourceName = sourceName,
                field = fieldName,
                receivedValue = formatBytesLimit(file.length()),
                problem = "La imagen supera el tamaño máximo en disco.",
                allowedRange = "máx. ${formatBytesLimit(MAX_IMAGE_FILE_BYTES)}",
                relatedFile = relatedFile
            )
        }
        val boundsOpts = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        try {
            BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
        } catch (t: Throwable) {
            return failureWithSingleIssue(
                sourceName = sourceName,
                field = fieldName,
                receivedValue = relatedFile ?: file.name,
                problem = "No se pudieron leer las dimensiones de la imagen: ${t.message}",
                allowedRange = "Imagen .webp/.png/.jpg/.jpeg válida",
                relatedFile = relatedFile,
                cause = t
            )
        }
        val srcW = boundsOpts.outWidth
        val srcH = boundsOpts.outHeight
        if (srcW <= 0 || srcH <= 0) {
            return failureWithSingleIssue(
                sourceName = sourceName,
                field = fieldName,
                receivedValue = relatedFile ?: file.name,
                problem = "La imagen está dañada o no tiene un formato de mapa de bits compatible.",
                allowedRange = "Imagen .webp/.png/.jpg/.jpeg válida",
                relatedFile = relatedFile
            )
        }
        if (srcW > MAX_IMAGE_SOURCE_DIM_PX || srcH > MAX_IMAGE_SOURCE_DIM_PX) {
            return failureWithSingleIssue(
                sourceName = sourceName,
                field = fieldName,
                receivedValue = "${srcW}×${srcH} px",
                problem = "Las dimensiones de la imagen superan el máximo permitido por lado.",
                allowedRange = "máx. $MAX_IMAGE_SOURCE_DIM_PX px por lado y 120 MP",
                relatedFile = relatedFile
            )
        }
        val totalPixels = srcW.toLong() * srcH.toLong()
        if (totalPixels > MAX_IMAGE_SOURCE_MEGAPIXELS) {
            val mpStr = String.format(Locale.US, "%.1f MP", totalPixels / 1_000_000.0)
            return failureWithSingleIssue(
                sourceName = sourceName,
                field = fieldName,
                receivedValue = "${srcW}×${srcH} px ($mpStr)",
                problem = "La resolución total supera el límite máximo de 120 megapíxeles.",
                allowedRange = "máx. 120 MP y $MAX_IMAGE_SOURCE_DIM_PX px por lado",
                relatedFile = relatedFile
            )
        }
        return Result.success(BackgroundBoundsInfo(srcW, srcH, totalPixels))
    }

    /**
     * Calcula el lado objetivo de decodificación a partir del lado largo real de la pantalla del dispositivo
     * más un pequeño margen (~10%), sin superar el techo máximo del sistema.
     */
    fun resolveTargetBackgroundMaxSidePx(context: Context?): Int {
        if (context == null) return MAX_BG_DIMENSION_PX
        var maxDim = 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val wm = context.getSystemService(WindowManager::class.java)
                val bounds = wm?.maximumWindowMetrics?.bounds
                if (bounds != null) {
                    maxDim = maxOf(bounds.width(), bounds.height())
                }
            } catch (_: Throwable) {
            }
        }
        val dm = context.resources.displayMetrics
        maxDim = maxOf(maxDim, dm.widthPixels, dm.heightPixels)
        if (maxDim <= 0) return MAX_BG_DIMENSION_PX
        val withMargin = (maxDim * BG_TARGET_MARGIN_RATIO).roundToInt()
        return withMargin.coerceIn(MIN_TARGET_BG_DIMENSION_PX, MAX_BG_DIMENSION_PX)
    }

    /**
     * Calcula dimensiones objetivo respetando la relación de aspecto, el límite de lado largo,
     * el presupuesto de RAM en ARGB_8888 (4 bytes/px) y nunca ampliando por encima del origen.
     */
    fun computeTargetBackgroundSize(
        srcW: Int,
        srcH: Int,
        maxSidePx: Int,
        maxMemoryBytes: Long = MAX_DECODED_BG_MEMORY_BYTES
    ): Pair<Int, Int> {
        if (srcW <= 0 || srcH <= 0) return 1 to 1
        val longEdge = maxOf(srcW, srcH).toDouble()
        val capSide = maxSidePx.coerceAtLeast(64).toDouble()
        val sideScale = (capSide / longEdge).coerceAtMost(1.0)
        val rawBytes = srcW.toDouble() * srcH.toDouble() * 4.0
        val ramScale = if (rawBytes > maxMemoryBytes.toDouble()) {
            sqrt(maxMemoryBytes.toDouble() / rawBytes)
        } else {
            1.0
        }
        val finalScale = minOf(1.0, sideScale, ramScale)
        val targetW = (srcW * finalScale).roundToInt().coerceIn(1, srcW)
        val targetH = (srcH * finalScale).roundToInt().coerceIn(1, srcH)
        return if (targetW.toLong() * targetH.toLong() * 4L > maxMemoryBytes) {
            val adj = sqrt(maxMemoryBytes.toDouble() / (targetW.toDouble() * targetH.toDouble() * 4.0))
            (targetW * adj).toInt().coerceIn(1, targetW) to (targetH * adj).toInt().coerceIn(1, targetH)
        } else {
            targetW to targetH
        }
    }

    /**
     * Decodifica en ARGB_8888 al tamaño de pantalla (con margen y sin ampliar por encima del origen),
     * guarda una copia diaria en `background.webp` (calidad 92), analiza luminancia en copia minúscula
     * y devuelve un único Bitmap listo para mostrar (preferentemente Bitmap.Config.HARDWARE).
     */
    fun optimizeAndSaveBackgroundWebp(
        sourceFile: File,
        stagingRoot: File,
        deleteSourceIfDifferent: Boolean = true,
        context: Context? = null,
        preferHardwareResult: Boolean = true
    ): Bitmap? {
        val targetMaxSide = resolveTargetBackgroundMaxSidePx(context)
        val softwareDecoded = decodeSampledBackground(
            file = sourceFile,
            maxWidth = targetMaxSide,
            maxHeight = targetMaxSide,
            maxMemoryBytes = MAX_DECODED_BG_MEMORY_BYTES,
            context = context,
            preferHardware = false
        ) ?: return null

        val outFile = File(stagingRoot, OPTIMIZED_BG_FILENAME)
        val tempOut = File(stagingRoot, "$OPTIMIZED_BG_FILENAME.tmp")
        return try {
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
            val written = FileOutputStream(tempOut).use { fos ->
                softwareDecoded.compress(format, DAILY_BG_WEBP_QUALITY, fos)
            }
            if (!written || !tempOut.exists() || tempOut.length() <= 0L) {
                tempOut.delete()
                return if (sourceFile.canonicalPath == outFile.canonicalPath) {
                    if (preferHardwareResult) promoteToHardwareAndRecycleSource(softwareDecoded) else softwareDecoded
                } else {
                    softwareDecoded.recycle()
                    null
                }
            }
            if (outFile.exists()) {
                outFile.delete()
            }
            if (!tempOut.renameTo(outFile)) {
                tempOut.copyTo(outFile, overwrite = true)
                tempOut.delete()
            }
            if (deleteSourceIfDifferent && sourceFile.canonicalPath != outFile.canonicalPath) {
                sourceFile.delete()
            }
            val bands = LuminanceAnalyzer.analyzeBitmap(softwareDecoded)
            LuminanceAnalyzer.save(stagingRoot, bands)
            if (preferHardwareResult) {
                promoteToHardwareAndRecycleSource(softwareDecoded)
            } else {
                softwareDecoded
            }
        } catch (_: Throwable) {
            tempOut.delete()
            if (sourceFile.canonicalPath == outFile.canonicalPath) {
                if (preferHardwareResult) promoteToHardwareAndRecycleSource(softwareDecoded) else softwareDecoded
            } else {
                softwareDecoded.recycle()
                null
            }
        }
    }

    fun loadOrComputeBandLuminance(themeDir: File?, bgFile: File?): BackgroundBandLuminance? {
        if (themeDir != null) {
            LuminanceAnalyzer.loadOrNull(themeDir)?.let { return it }
        }
        val targetBg = bgFile ?: themeDir?.let { File(it, OPTIMIZED_BG_FILENAME) } ?: return null
        val computed = LuminanceAnalyzer.analyzeFileDownsampled(targetBg) ?: return null
        if (themeDir != null) {
            LuminanceAnalyzer.save(themeDir, computed)
        }
        return computed
    }

    fun decodeSampledBackground(
        file: File,
        maxWidth: Int = MAX_BG_DIMENSION_PX,
        maxHeight: Int = MAX_BG_DIMENSION_PX,
        maxMemoryBytes: Long = MAX_DECODED_BG_MEMORY_BYTES,
        context: Context? = null,
        preferHardware: Boolean = true
    ): Bitmap? {
        if (!file.exists() || file.length() <= 0L || file.length() > MAX_IMAGE_FILE_BYTES) {
            return null
        }
        return try {
            val boundsOpts = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
            val srcW = boundsOpts.outWidth
            val srcH = boundsOpts.outHeight
            if (srcW <= 0 || srcH <= 0 ||
                srcW > MAX_IMAGE_SOURCE_DIM_PX ||
                srcH > MAX_IMAGE_SOURCE_DIM_PX ||
                srcW.toLong() * srcH.toLong() > MAX_IMAGE_SOURCE_MEGAPIXELS
            ) {
                return null
            }

            val effMaxSide = if (context != null && maxWidth == MAX_BG_DIMENSION_PX && maxHeight == MAX_BG_DIMENSION_PX) {
                resolveTargetBackgroundMaxSidePx(context)
            } else {
                minOf(maxWidth, maxHeight).coerceAtLeast(64)
            }
            val (targetW, targetH) = computeTargetBackgroundSize(srcW, srcH, effMaxSide, maxMemoryBytes)

            // 1. Ruta moderna (API 28+): ImageDecoder con tamaño objetivo exacto y ARGB_8888 / HARDWARE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val decodedByImageDecoder = try {
                    val source = ImageDecoder.createSource(file)
                    ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                        decoder.setTargetSize(targetW, targetH)
                        decoder.isMutableRequired = false
                        decoder.allocator = if (preferHardware) {
                            ImageDecoder.ALLOCATOR_HARDWARE
                        } else {
                            ImageDecoder.ALLOCATOR_SOFTWARE
                        }
                    }
                } catch (_: Throwable) {
                    null
                }
                if (decodedByImageDecoder != null &&
                    !decodedByImageDecoder.isRecycled &&
                    decodedByImageDecoder.width > 0 &&
                    decodedByImageDecoder.height > 0
                ) {
                    val dw = decodedByImageDecoder.width
                    val dh = decodedByImageDecoder.height
                    if (dw <= targetW + 2 && dh <= targetH + 2 && dw <= srcW && dh <= srcH) {
                        return if (!preferHardware && decodedByImageDecoder.config == Bitmap.Config.HARDWARE) {
                            val swCopy = decodedByImageDecoder.copy(Bitmap.Config.ARGB_8888, false)
                            if (swCopy != null) {
                                decodedByImageDecoder.recycle()
                                swCopy
                            } else {
                                decodedByImageDecoder.recycle()
                                null
                            }
                        } else {
                            decodedByImageDecoder
                        }
                    } else {
                        // Si un shadow/decoder devolvió dimensiones mayores al objetivo, reducimos con filtro y reciclamos
                        val isHw = decodedByImageDecoder.config == Bitmap.Config.HARDWARE
                        if (!isHw) {
                            val clampedW = minOf(dw, targetW, srcW).coerceAtLeast(1)
                            val clampedH = minOf(dh, targetH, srcH).coerceAtLeast(1)
                            val scaled = Bitmap.createScaledBitmap(decodedByImageDecoder, clampedW, clampedH, true)
                            if (scaled !== decodedByImageDecoder) {
                                decodedByImageDecoder.recycle()
                            }
                            return if (preferHardware && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                promoteToHardwareAndRecycleSource(scaled)
                            } else {
                                scaled
                            }
                        } else {
                            decodedByImageDecoder.recycle()
                        }
                    }
                }
            }

            // 2. Ruta compatible / respaldo BitmapFactory en ARGB_8888 + escala exacta con filtro bilineal
            var sampleSize = 1
            while ((srcW / (sampleSize * 2)) >= targetW &&
                (srcH / (sampleSize * 2)) >= targetH
            ) {
                sampleSize *= 2
            }
            while ((srcW / sampleSize).toLong() * (srcH / sampleSize).toLong() * 4L > maxMemoryBytes) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inMutable = false
            }
            val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null
            val dw = decoded.width
            val dh = decoded.height
            val exactBitmap = if (dw > targetW || dh > targetH) {
                val clampedW = minOf(dw, targetW, srcW).coerceAtLeast(1)
                val clampedH = minOf(dh, targetH, srcH).coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(decoded, clampedW, clampedH, true)
                if (scaled !== decoded) {
                    decoded.recycle()
                }
                scaled
            } else {
                decoded
            }
            if (preferHardware && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                promoteToHardwareAndRecycleSource(exactBitmap)
            } else {
                exactBitmap
            }
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Throwable) {
            null
        }
    }

    private fun promoteToHardwareAndRecycleSource(source: Bitmap): Bitmap {
        if (source.isRecycled || source.config == Bitmap.Config.HARDWARE ||
            Build.VERSION.SDK_INT < Build.VERSION_CODES.O
        ) {
            return source
        }
        return try {
            val hw = source.copy(Bitmap.Config.HARDWARE, false)
            if (hw != null && hw !== source) {
                source.recycle()
                hw
            } else {
                source
            }
        } catch (_: Throwable) {
            source
        }
    }

    fun loadTypefaceSafe(file: File): Typeface? {
        if (!file.exists() || file.length() < 12L || file.length() > MAX_FONT_FILE_BYTES) {
            return null
        }
        if (!hasValidFontSignature(file)) {
            return null
        }
        return try {
            val tf = Typeface.createFromFile(file)
            if (tf == Typeface.DEFAULT) null else tf
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Comprueba las firmas binarias SFNT/TTF/OTF/TTC antes de entregar el archivo al motor nativo.
     */
    fun hasValidFontSignature(file: File): Boolean {
        return try {
            val header = ByteArray(4)
            FileInputStream(file).use { fis ->
                if (fis.read(header) < 4) return false
            }
            val tag = String(header, StandardCharsets.US_ASCII)
            val isTrueType = header[0] == 0x00.toByte() &&
                header[1] == 0x01.toByte() &&
                header[2] == 0x00.toByte() &&
                header[3] == 0x00.toByte()
            isTrueType || tag == "OTTO" || tag == "true" || tag == "typ1" || tag == "ttcf"
        } catch (_: Throwable) {
            false
        }
    }

    fun exportThemeToZip(
        spec: FrostThemeSpec,
        themeDir: File?,
        outputStream: OutputStream
    ): Result<Unit> {
        return try {
            ZipOutputStream(outputStream.buffered()).use { zos ->
                // 1. theme.json
                zos.putNextEntry(ZipEntry("theme.json"))
                zos.write(ThemeJsonCodec.toJson(spec).toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()

                // 2. Imagen de fondo opcional
                val bgRel = spec.background.imageFile
                if (!bgRel.isNullOrBlank() && themeDir != null) {
                    val bgFile = File(themeDir, bgRel)
                    if (bgFile.exists() && bgFile.isFile) {
                        zos.putNextEntry(ZipEntry(bgRel))
                        FileInputStream(bgFile).use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }

                // 3. Fuente opcional
                val fontRel = spec.typography.fontFile
                if (!fontRel.isNullOrBlank() && themeDir != null) {
                    val fontFile = File(themeDir, fontRel)
                    if (fontFile.exists() && fontFile.isFile) {
                        zos.putNextEntry(ZipEntry(fontRel))
                        FileInputStream(fontFile).use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
            }
            Result.success(Unit)
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Exporta el tema indicado reutilizando `exportThemeToZip` a un ZIP listo para compartir
     * mediante FileProvider en la caché interna.
     */
    fun buildShareableTemplateZip(
        context: Context,
        spec: FrostThemeSpec,
        themeDir: File?
    ): Result<File> {
        return try {
            val shareDir = File(context.cacheDir, "shared_themes").apply {
                if (!exists()) mkdirs()
            }
            shareDir.listFiles()?.forEach { old ->
                if (old.isFile) old.delete()
            }
            val safeId = ThemeJsonCodec.sanitizeId(spec.id.ifBlank { "frost_template" })
            val outZip = File(shareDir, "$safeId.zip")
            FileOutputStream(outZip).use { fos ->
                exportThemeToZip(spec, themeDir, fos).getOrThrow()
            }
            Result.success(outZip)
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    fun measureProcessPssKb(): Long {
        return try {
            Debug.getPss()
        } catch (_: Throwable) {
            -1L
        }
    }

    private fun <T> failureWithSingleIssue(
        sourceName: String,
        field: String,
        receivedValue: String,
        problem: String,
        allowedRange: String,
        relatedFile: String?,
        cause: Throwable? = null
    ): Result<T> {
        val report = ThemeValidationReport(
            sourceName = sourceName,
            issues = listOf(
                ThemeValidationIssue(
                    severity = ValidationSeverity.ERROR,
                    field = field,
                    receivedValue = receivedValue,
                    problem = problem,
                    allowedRange = allowedRange,
                    relatedFile = relatedFile
                )
            )
        )
        return Result.failure(ThemeValidationException(report, cause))
    }

    private fun formatBytesLimit(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
        else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    }
}
