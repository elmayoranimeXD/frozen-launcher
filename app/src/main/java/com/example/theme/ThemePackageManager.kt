package com.example.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.net.Uri
import android.os.Debug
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

data class StagedThemePreview(
    val stagingDir: File,
    val spec: FrostThemeSpec,
    val warnings: List<String>,
    val backgroundBitmap: Bitmap?,
    val typeface: Typeface?,
    val totalZipBytes: Long
)

/**
 * Empaquetador, validador y exportador seguro de temas ZIP (solo datos, nunca código).
 */
object ThemePackageManager {

    const val MAX_ZIP_BYTES = 8L * 1024L * 1024L // 8 MB máx. por ZIP
    const val MAX_ZIP_ENTRIES = 24
    const val MAX_THEME_JSON_BYTES = 128 * 1024 // 128 KB
    const val MAX_IMAGE_FILE_BYTES = 4L * 1024L * 1024L // 4 MB archivo imagen
    const val MAX_FONT_FILE_BYTES = 2L * 1024L * 1024L // 2 MB fuente ttf/otf
    const val MAX_DECODED_BG_MEMORY_BYTES = 4L * 1024L * 1024L // 4 MB presupuesto RAM
    const val MAX_BG_DIMENSION_PX = 1280

    private val ALLOWED_EXTENSIONS = setOf("json", "webp", "png", "jpg", "jpeg", "ttf", "otf")

    fun inspectAndStageZip(context: Context, uri: Uri): Result<StagedThemePreview> {
        val stream = try {
            context.contentResolver.openInputStream(uri)
        } catch (t: Throwable) {
            return Result.failure(IllegalArgumentException("No se pudo abrir el archivo: ${t.message}", t))
        } ?: return Result.failure(IllegalArgumentException("No se pudo leer el archivo seleccionado."))

        return stream.use { inspectAndStageStream(context, it, uri.lastPathSegment) }
    }

    fun inspectAndStageStream(
        context: Context,
        inputStream: InputStream,
        hintName: String? = null
    ): Result<StagedThemePreview> {
        val stagingRoot = File(context.cacheDir, "theme_staging_${UUID.randomUUID().toString().take(8)}")
        if (!stagingRoot.mkdirs()) {
            return Result.failure(IllegalStateException("No se pudo preparar directorio temporal."))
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
                        throw IllegalArgumentException(
                            "El tema supera el límite de $MAX_ZIP_ENTRIES archivos permitidos."
                        )
                    }

                    val normalizedName = entry.name.replace('\\', '/').trimStart('/')
                    if (normalizedName.isEmpty() ||
                        normalizedName.contains("..") ||
                        normalizedName.any { it.isISOControl() }
                    ) {
                        throw IllegalArgumentException("Ruta insegura dentro del ZIP: ${entry.name}")
                    }

                    val ext = normalizedName.substringAfterLast('.', "").lowercase(Locale.US)
                    if (!ALLOWED_EXTENSIONS.contains(ext)) {
                        // Ignorar archivos ocultos tipo __MACOSX o metadatos desconocidos si no son ejecutables,
                        // o rechazar ejecutables/código (.dex/.jar/.so/.apk/.sh)
                        if (normalizedName.startsWith("__MACOSX/") || normalizedName.endsWith(".DS_Store")) {
                            zis.closeEntry()
                            continue
                        }
                        throw IllegalArgumentException(
                            "Tipo de archivo no permitido en tema (solo datos): $normalizedName"
                        )
                    }

                    if (ext == "json" && normalizedName != "theme.json") {
                        // Ignoramos otros JSON auxiliares no ejecutables para compatibilidad futura
                        zis.closeEntry()
                        continue
                    }

                    val maxEntryLimit: Long = when (ext) {
                        "json" -> MAX_THEME_JSON_BYTES.toLong()
                        "ttf", "otf" -> MAX_FONT_FILE_BYTES
                        else -> MAX_IMAGE_FILE_BYTES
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
                                throw IllegalArgumentException("theme.json excede el límite de 128 KB.")
                            }
                            if (totalUncompressedBytes > MAX_ZIP_BYTES) {
                                throw IllegalArgumentException("El paquete de tema excede el máximo de 8 MB.")
                            }
                            baos.write(buffer, 0, n)
                        }
                        themeJsonText = baos.toString(StandardCharsets.UTF_8.name())
                    } else {
                        val targetFile = File(stagingRoot, normalizedName)
                        val canonicalTarget = targetFile.canonicalPath
                        if (!canonicalTarget.startsWith(canonicalRoot + File.separator)) {
                            throw IllegalArgumentException("Ruta fuera del destino permitido: $normalizedName")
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
                                    throw IllegalArgumentException(
                                        "El archivo '$normalizedName' supera su límite máximo permitido."
                                    )
                                }
                                if (totalUncompressedBytes > MAX_ZIP_BYTES) {
                                    throw IllegalArgumentException("El paquete de tema excede el máximo de 8 MB.")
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
                ?: throw IllegalArgumentException("El archivo ZIP no contiene 'theme.json' en la raíz.")

            val parseResult = ThemeJsonCodec.parse(rawJson, fallbackId = hintName).getOrThrow()
            val spec = parseResult.spec
            val warnings = parseResult.warnings.toMutableList()

            // Validar imagen de fondo si está declarada
            var previewBg: Bitmap? = null
            spec.background.imageFile?.let { bgPath ->
                val bgFile = extractedFiles[bgPath]
                    ?: throw IllegalArgumentException("Falta la imagen de fondo '$bgPath' en el ZIP.")
                val decoded = decodeSampledBackground(
                    file = bgFile,
                    maxWidth = MAX_BG_DIMENSION_PX,
                    maxHeight = MAX_BG_DIMENSION_PX,
                    maxMemoryBytes = MAX_DECODED_BG_MEMORY_BYTES
                ) ?: throw IllegalArgumentException("No se pudo decodificar la imagen de fondo '$bgPath'.")
                previewBg = decoded
            }

            // Validar fuente si está declarada
            var previewTypeface: Typeface? = null
            spec.typography.fontFile?.let { fontPath ->
                val fontFile = extractedFiles[fontPath]
                    ?: throw IllegalArgumentException("Falta el archivo de fuente '$fontPath' en el ZIP.")
                previewTypeface = loadTypefaceSafe(fontFile)
                if (previewTypeface == null) {
                    warnings.add("La fuente '$fontPath' no pudo cargarse; se usará la del sistema.")
                }
            }

            // Normalizar theme.json guardado con el ID limpio y validado
            File(stagingRoot, "theme.json").writeText(
                ThemeJsonCodec.toJson(spec),
                StandardCharsets.UTF_8
            )

            return Result.success(
                StagedThemePreview(
                    stagingDir = stagingRoot,
                    spec = spec,
                    warnings = warnings,
                    backgroundBitmap = previewBg,
                    typeface = previewTypeface,
                    totalZipBytes = totalUncompressedBytes
                )
            )
        } catch (t: Throwable) {
            stagingRoot.deleteRecursively()
            CrashReporter.recordAction("Error validando tema ZIP: ${t.message}")
            return Result.failure(t)
        }
    }

    fun decodeSampledBackground(
        file: File,
        maxWidth: Int = MAX_BG_DIMENSION_PX,
        maxHeight: Int = MAX_BG_DIMENSION_PX,
        maxMemoryBytes: Long = MAX_DECODED_BG_MEMORY_BYTES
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
            if (srcW <= 0 || srcH <= 0 || srcW > 8192 || srcH > 8192) {
                return null
            }

            var sampleSize = 1
            while ((srcW / sampleSize) > maxWidth || (srcH / sampleSize) > maxHeight) {
                sampleSize *= 2
            }

            // Presupuesto estricto de RAM (RGB_565 = 2 bytes/px)
            while ((srcW / sampleSize).toLong() * (srcH / sampleSize).toLong() * 2L > maxMemoryBytes) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
                inMutable = false
            }
            BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Throwable) {
            null
        }
    }

    fun loadTypefaceSafe(file: File): Typeface? {
        if (!file.exists() || file.length() <= 0L || file.length() > MAX_FONT_FILE_BYTES) {
            return null
        }
        return try {
            val tf = Typeface.createFromFile(file)
            if (tf == Typeface.DEFAULT) null else tf
        } catch (_: Throwable) {
            null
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

    fun measureProcessPssKb(): Long {
        return try {
            Debug.getPss()
        } catch (_: Throwable) {
            -1L
        }
    }
}
